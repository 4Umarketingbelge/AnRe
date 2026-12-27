package app.anre.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import app.anre.R
import app.anre.core.DayPart
import app.anre.core.Habit
import app.anre.core.HabitBook
import app.anre.core.HabitKind
import app.anre.core.HeroTrait
import app.anre.work.HabitAlarm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.ZonedDateTime
import kotlin.coroutines.resume

private object HabitsSerializer : Serializer<HabitBook> {
    override val defaultValue = HabitBook()
    override suspend fun readFrom(input: InputStream): HabitBook = try {
        AppJson.decodeFromString(HabitBook.serializer(), input.readBytes().decodeToString())
    } catch (e: SerializationException) {
        throw CorruptionException("habits", e)
    }
    override suspend fun writeTo(t: HabitBook, output: OutputStream) = output.write(AppJson.encodeToString(HabitBook.serializer(), t).encodeToByteArray())
}

/** Привычки: хранение, шагомер и напоминания. Сами правила — в [HabitBook]. */
class Habits(private val context: Context, private val scope: CoroutineScope) {
    private val store: DataStore<HabitBook> = DataStoreFactory.create(HabitsSerializer, ReplaceFileCorruptionHandler { HabitBook() }) { File(context.filesDir, "habits.json") }
    val book get() = store.data

    private val sensors = context.getSystemService(SensorManager::class.java)
    private val counter: Sensor? get() = sensors?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
    val hasCounter get() = counter != null
    fun stepsAllowed() = Build.VERSION.SDK_INT < 29 || context.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    suspend fun update(change: (HabitBook) -> HabitBook): HabitBook {
        val b = store.updateData { change(it) }
        HabitAlarm.plan(context, b)
        return b
    }

    fun edit(change: (HabitBook) -> HabitBook) { scope.launch { update(change); watch() } }

    fun turn(on: Boolean) = edit { b ->
        val now = ZonedDateTime.now()
        if (!on) b.copy(on = false)
        else b.copy(
            on = true, since = b.since.ifEmpty { HabitBook.heroDay(now).toString() }, habits = b.habits.ifEmpty { preset() },
            // Пока привычки были выключены, шаги никто не считал: начинаем заново.
            counter = -1, samples = emptyList(), restAt = now.toInstant().toEpochMilli(),
        )
    }

    fun preset(): List<Habit> {
        fun habit(id: String, name: Int, part: DayPart, trait: HeroTrait, kind: HabitKind = HabitKind.CHECK) = Habit(id, context.getString(name), part, kind, trait)
        return listOf(
            habit("teeth", R.string.habit_teeth, DayPart.MORNING, HeroTrait.CARE),
            habit("exercise", R.string.habit_exercise, DayPart.MORNING, HeroTrait.STRENGTH),
            habit("rest", R.string.habit_rest, DayPart.DAY, HeroTrait.AGILITY, HabitKind.BREAK),
            habit("walk", R.string.habit_walk, DayPart.EVENING, HeroTrait.ENDURANCE, HabitKind.STEPS),
            habit("stretch", R.string.habit_stretch, DayPart.EVENING, HeroTrait.AGILITY),
            habit("shower", R.string.habit_shower, DayPart.EVENING, HeroTrait.CARE),
        )
    }

    fun mark(id: String, done: Boolean) {
        scope.launch {
            val now = ZonedDateTime.now()
            val b = update { it.mark(id, done, now) }
            // Напоминание о том, что уже сделано, только мешает.
            val h = b.habits.firstOrNull { it.id == id } ?: return@launch
            if (h.kind == HabitKind.BREAK) HabitAlarm.cancelRest(context)
            else if (b.left(h.part, HabitBook.heroDay(now)).isEmpty()) HabitAlarm.cancel(context, h.part)
        }
    }

    /** Считывает шаги, показывает напоминания, которым пришло время, и назначает следующее пробуждение. */
    suspend fun tick() {
        val was = book.first()
        if (!was.on) { HabitAlarm.plan(context, was); return }
        val count = if (was.needsSteps) read() else null
        val now = ZonedDateTime.now()
        var due: HabitBook.Tick? = null
        val b = update { old ->
            val walked = if (count == null) old else old.walked(count, now.toInstant().toEpochMilli() - SystemClock.elapsedRealtime(), now)
            walked.tick(now).also { due = it }.book
        }
        due?.let { HabitAlarm.show(context, b, it, now) }
    }

    /** Показание шагомера с включения телефона; null — его нет, он молчит или к нему не пустили. */
    private suspend fun read(): Long? {
        val s = counter ?: return null
        if (!stepsAllowed()) return null
        return withTimeoutOrNull(3_000) {
            suspendCancellableCoroutine { c ->
                val once = object : SensorEventListener {
                    override fun onSensorChanged(e: SensorEvent) { sensors?.unregisterListener(this); if (c.isActive) c.resume(e.values[0].toLong()) }
                    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
                }
                c.invokeOnCancellation { sensors?.unregisterListener(once) }
                if (sensors?.registerListener(once, s, SensorManager.SENSOR_DELAY_FASTEST) != true && c.isActive) c.resume(null)
            }
        }
    }

    private var watching = false
    private var seenAt = 0L
    /** Датчик может не считать шаги, пока их никто не слушает. Заодно число на экране не отстаёт от ходьбы. */
    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val now = SystemClock.elapsedRealtime()
            if (now - seenAt < 60_000) return
            seenAt = now
            scope.launch { tick() }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    /** Включает или выключает наблюдение за шагами вслед за настройками и разрешением. */
    suspend fun watch() {
        val b = book.first()
        val want = b.on && b.needsSteps && stepsAllowed()
        if (want == watching) return
        if (want) counter?.let { watching = sensors?.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL, 60_000_000) == true }
        else { sensors?.unregisterListener(listener); watching = false }
    }
}
