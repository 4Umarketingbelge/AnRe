package app.anre

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import app.anre.core.DayPart
import app.anre.core.HabitBook
import app.anre.core.Hero
import app.anre.core.MeasureKind
import app.anre.data.ThemeMode
import app.anre.ui.HeroRune
import app.anre.ui.findOptions
import app.anre.ui.SettingsPart
import app.anre.ui.heroRuneProgress
import app.anre.ui.measureValue
import app.anre.work.HabitAlarm
import app.anre.work.HabitReceiver
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.ZonedDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Привычки: выключены, пока не попросят, живут на главной, напоминают и растят героя. */
class HabitsTest : UiTest() {
    private fun book() = runBlocking { app.habits.book.first() }
    private val today get() = HabitBook.heroDay(ZonedDateTime.now())
    private fun turnOn() { app.habits.turn(true); eventually("набор привычек") { book().on } }
    private fun allow() = shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    private val shade get() = shadowOf(app.getSystemService(NotificationManager::class.java))

    /** Две недели из жизни героя. */
    private fun history() = runBlocking {
        app.habits.update { b ->
            var x = b.copy(since = today.minusDays(14).toString())
            for (d in 14L downTo 1L) {
                val at = ZonedDateTime.now().minusDays(d)
                val day = HabitBook.heroDay(at).toString()
                x = x.copy(steps = x.steps + (day to 4000 + (d * 700).toInt()))
                for (h in x.active) if ((d + h.id.length) % 9 != 0L) x = x.mark(h.id, true, at)
            }
            x.copy(steps = x.steps + (today.toString() to 3120), seenLevel = 20)
                .measure(MeasureKind.WEIGHT, 82.5, today.minusDays(14)).measure(MeasureKind.WEIGHT, 81.2, today).measure(MeasureKind.HEIGHT, 180.0, today)
        }
    }

    @Test fun offUntilAsked() {
        shelf()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Город под дождём"); assertFalse(shown("Привычки"))
            assertNull(shadowOf(app.getSystemService(AlarmManager::class.java)).nextScheduledAlarm)
            rule.onNodeWithText("Опции").performClick(); await("Привычки")
            rule.onNodeWithText("Привычки").performClick(); await("Трекер привычек")
            rule.onNodeWithText("Трекер привычек").performClick()
            await("Почистить зубы"); shot("95-habits-settings")
            assertEquals(6, book().active.size)
            assertNotNull(shadowOf(app.getSystemService(AlarmManager::class.java)).nextScheduledAlarm, "следующее напоминание назначено")
        }
    }

    @Test fun habitsLiveOnTheHomeScreen() {
        shelf(); turnOn(); history()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Привычки"); await("опыта"); shot("96-habits-home")
        }
    }

    @Test fun markingGivesExperience() {
        turnOn()
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).setAction(MainActivity.HABITS)).use {
            await("Странник"); await("Почистить зубы")
            rule.onNodeWithText("Почистить зубы").performClick()
            eventually("отметка") { "teeth" in book().marks[today.toString()].orEmpty() }
            await("10 из 100 опыта")
            rule.onNodeWithText("Почистить зубы").performClick()
            eventually("отметка снята") { "teeth" !in book().marks[today.toString()].orEmpty() }
        }
    }

    /** Само окно ввода здесь не открыть: мигающий курсор внутри диалога не даёт среде проверок успокоиться. */
    @Test fun measuresAreReadAsTyped() {
        assertEquals(listOf(81.5, 81.5, null, null, null), listOf("81,5", " 81.5 ", "900", "", "много").map { measureValue(MeasureKind.WEIGHT, it) })
        assertEquals(null, measureValue(MeasureKind.HEIGHT, "NaN"))
    }

    @Test fun newLevelIsCongratulatedOnce() {
        turnOn()
        runBlocking { app.habits.update { b -> (1L..9L).fold(b) { x, d -> x.mark("teeth", true, ZonedDateTime.now().minusDays(d)) } } }
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).setAction(MainActivity.HABITS)).use {
            await("90 из 100 опыта"); assertFalse(shown("Новый уровень"))
            rule.onNodeWithText("Почистить зубы").performClick()
            await("Новый уровень: 2. Странник"); assertEquals(2, book().seenLevel)
        }
    }

    /** Шаги приходят от датчика и сами закрывают вечернюю прогулку. */
    @Test fun stepsCloseTheWalk() {
        val manager = app.getSystemService(SensorManager::class.java)
        shadowOf(manager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_STEP_COUNTER))
        shadowOf(app).grantPermissions(android.Manifest.permission.ACTIVITY_RECOGNITION)
        turnOn()
        fun steps(n: Float) {
            app.scope.launch { app.habits.tick() }
            val at = book().counterAt
            eventually("шагов $n") {
                shadowOf(manager).sendSensorEventToListeners(SensorEventBuilder.newBuilder().setSensor(manager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)!!).setValues(floatArrayOf(n)).build())
                book().counter == n.toLong() && book().counterAt >= at
            }
        }
        steps(1000f); val was = book().stepsOn(today)
        steps(4500f); assertEquals(was + 3500, book().stepsOn(today))
        steps(6500f); assertTrue("walk" in book().marks[today.toString()].orEmpty())
    }

    @Test fun heroScreenWithHistory() {
        shelf(); turnOn(); history()
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).setAction(MainActivity.HABITS)).use {
            await("Почистить зубы"); shot("97-hero")
            seek("Последние семь дней"); shot("98-hero-measures")
            seek("Гар"); shot("99-hero-runes")
        }
    }

    @Test @Config(qualifiers = "ru-w393dp-h873dp-notnight-xhdpi") fun lightAndInk() {
        shelf(); turnOn(); history()
        settings { it.copy(themeMode = ThemeMode.LIGHT) }
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).setAction(MainActivity.HABITS)).use {
            await("Почистить зубы"); shot("97-hero-light")
            settings { it.copy(eink = true) }; rule.waitForIdle(); shot("97-hero-ink")
        }
    }

    @Test fun reminderCanBeAnsweredFromTheShade() {
        allow(); turnOn()
        val now = ZonedDateTime.now()
        HabitAlarm.show(app, book(), HabitBook.Tick(book(), listOf(DayPart.MORNING), true), now)
        val all = shade.allNotifications
        assertEquals(setOf("Доброе утро, герой", "Размяться"), all.map { it.extras.getString(Notification.EXTRA_TITLE) }.toSet())
        val morning = all.first { it.extras.getString(Notification.EXTRA_TITLE) == "Доброе утро, герой" }
        assertEquals("Почистить зубы\nСделать зарядку", morning.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
        assertEquals(listOf("Всё сделано", "Через 30 минут"), morning.actions.map { it.title.toString() })
        morning.actions[1].actionIntent.send()
        eventually("отложено") { book().snoozed.containsKey(DayPart.MORNING) }
        morning.actions[0].actionIntent.send()
        eventually("всё отмечено") { book().marks[today.toString()] == setOf("teeth", "exercise") }
        assertTrue(book().snoozed.isEmpty())
        all.first { it !== morning }.actions.single().actionIntent.send()
        eventually("размялся") { "rest" in book().marks[today.toString()].orEmpty() }
        eventually("шторка пуста") { shade.allNotifications.isEmpty() }
    }

    @Test fun withoutPermissionNothingIsShown() {
        turnOn()
        HabitAlarm.show(app, book(), HabitBook.Tick(book(), listOf(DayPart.EVENING), false), ZonedDateTime.now())
        assertTrue(shade.allNotifications.isEmpty())
    }

    /** Приёмник объявлен в манифесте и после перезагрузки снова ставит будильник. */
    @Test fun alarmReturnsAfterReboot() {
        turnOn()
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        app.getSystemService(AlarmManager::class.java).cancel(HabitReceiver.intent(app, HabitReceiver.TICK))
        assertNull(alarms.nextScheduledAlarm)
        app.sendBroadcast(Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(app.packageName))
        eventually("будильник") { alarms.nextScheduledAlarm != null }
    }

    @Test fun backupKeepsTheHero() = runBlocking<Unit> {
        turnOn(); history()
        val was = book()
        val zip = ByteArrayOutputStream().also { app.backup.export(it, false) }.toByteArray()
        app.habits.update { HabitBook() }
        app.backup.restore(ByteArrayInputStream(zip), false)
        val now = book()
        assertEquals(Hero.of(was, emptyMap()).xp, Hero.of(now, emptyMap()).xp); assertTrue(now.xpIsReal())
        assertEquals(81.2, now.latest(MeasureKind.WEIGHT)!!.value); assertTrue(now.on)
        app.backup.restore(ByteArrayInputStream(zip), false)
        assertEquals(now.copy(counter = 0, samples = emptyList()), book().copy(counter = 0, samples = emptyList()), "второй раз ничего не удваивает")
    }
    private fun HabitBook.xpIsReal() = Hero.of(this, emptyMap()).xp > 300

    @Test fun runesAreEarned() {
        val none = heroRuneProgress(HabitBook(), Hero.of(HabitBook(), emptyMap()))
        assertTrue(none.all { (r, n) -> n < r.goal })
        turnOn(); history()
        val b = book()
        val got = heroRuneProgress(b, Hero.of(b, emptyMap())).filter { (r, n) -> n >= r.goal }.keys
        assertTrue(HeroRune.AC in got && HeroRune.OS in got && HeroRune.IOR in got, got.toString())
        assertFalse(HeroRune.GAR in got || HeroRune.STAN in got)
    }
    @Test fun optionIsFoundBySearch() = assertEquals(SettingsPart.HABITS, findOptions("привычки") { app.getString(it) }.first().part)
}
