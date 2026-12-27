package app.anre.work

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import app.anre.MainActivity
import app.anre.R
import app.anre.app
import app.anre.core.DayPart
import app.anre.core.Habit
import app.anre.core.HabitBook
import app.anre.core.HabitKind
import kotlinx.coroutines.launch
import java.time.ZonedDateTime

/** Напоминания о привычках. Будильник один: он ставится на ближайшее событие и после него переставляется. */
object HabitAlarm {
    private const val CHANNEL = "habits"
    private const val TAG = "habits"
    private const val REST = 100

    fun plan(context: Context, b: HabitBook) {
        val am = context.getSystemService(AlarmManager::class.java)
        val wake = HabitReceiver.intent(context, HabitReceiver.TICK)
        val at = b.next(ZonedDateTime.now())
        // Точное время потребовало бы отдельного разрешения, а несколько минут здесь ничего не меняют.
        if (at == null) am.cancel(wake) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, wake)
    }

    fun name(c: Context, h: Habit, b: HabitBook): String = if (h.kind == HabitKind.STEPS) c.getString(R.string.habit_steps_goal, b.stepGoal) else h.name

    fun show(c: Context, b: HabitBook, due: HabitBook.Tick, now: ZonedDateTime) {
        if (due.parts.isEmpty() && !due.rest) return
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.habits), NotificationManager.IMPORTANCE_DEFAULT))
        fun base(title: String, text: String) = NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_rune).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(PendingIntent.getActivity(c, 12, Intent(c, MainActivity::class.java).setAction(MainActivity.HABITS), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        val day = HabitBook.heroDay(now)
        for (p in due.parts) {
            val text = b.left(p, day).joinToString("\n") { h -> name(c, h, b) + if (h.kind == HabitKind.STEPS && b.stepsOn(day) > 0) " · " + c.getString(R.string.habit_steps_now, b.stepsOn(day)) else "" }
            nm.notify(
                TAG, p.ordinal,
                base(c.getString(when (p) { DayPart.MORNING -> R.string.habits_morning_call; DayPart.DAY -> R.string.habits_day_call; DayPart.EVENING -> R.string.habits_evening_call }), text)
                    .addAction(0, c.getString(R.string.habits_all_done), HabitReceiver.intent(c, HabitReceiver.DONE, p))
                    .addAction(0, c.getString(R.string.habits_later), HabitReceiver.intent(c, HabitReceiver.LATER, p)).build(),
            )
        }
        val rest = b.active.firstOrNull { it.kind == HabitKind.BREAK }
        if (due.rest && rest != null) nm.notify(
            TAG, REST,
            base(rest.name, c.getString(if (b.sitting(now) == true) R.string.habits_rest_sitting else R.string.habits_rest_clock))
                .addAction(0, c.getString(R.string.habits_done), HabitReceiver.intent(c, HabitReceiver.RESTED)).build(),
        )
    }

    fun cancel(c: Context, p: DayPart) = c.getSystemService(NotificationManager::class.java).cancel(TAG, p.ordinal)
    fun cancelRest(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(TAG, REST)
}

/** Будильник, кнопки в напоминании и системные события, после которых будильник надо поставить заново. */
class HabitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.app
        val part = intent.getStringExtra(PART)?.let { p -> DayPart.entries.firstOrNull { it.name == p } }
        val pending = goAsync()
        app.scope.launch {
            try {
                val now = ZonedDateTime.now()
                when (intent.action) {
                    DONE -> part?.let { p -> app.habits.update { it.markAll(p, now) }; HabitAlarm.cancel(context, p) }
                    LATER -> part?.let { p -> app.habits.update { it.snooze(p, now) }; HabitAlarm.cancel(context, p) }
                    RESTED -> { app.habits.update { b -> b.active.filter { it.kind == HabitKind.BREAK }.fold(b) { x, h -> x.mark(h.id, true, now) } }; HabitAlarm.cancelRest(context) }
                    else -> app.habits.tick()
                }
            } finally { pending?.finish() }
        }
    }

    companion object {
        const val TICK = "app.anre.habits.TICK"
        const val DONE = "app.anre.habits.DONE"
        const val LATER = "app.anre.habits.LATER"
        const val RESTED = "app.anre.habits.RESTED"
        private const val PART = "part"

        fun intent(c: Context, action: String, part: DayPart? = null): PendingIntent = PendingIntent.getBroadcast(
            c, part?.ordinal ?: 0, Intent(c, HabitReceiver::class.java).setAction(action).putExtra(PART, part?.name), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
