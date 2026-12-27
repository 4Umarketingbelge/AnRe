package app.anre.core

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HabitsTest {
    private val zone = ZoneId.of("Asia/Tbilisi")
    private fun t(day: Int, h: Int, m: Int = 0) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, zone)
    private val ZonedDateTime.ms get() = toInstant().toEpochMilli()
    private val day = LocalDate.of(2026, 12, 20)
    private val teeth = Habit("teeth", "Зубы", DayPart.MORNING)
    private val rest = Habit("rest", "Разминка", DayPart.DAY, HabitKind.BREAK, HeroTrait.AGILITY)
    private val walk = Habit("walk", "", DayPart.EVENING, HabitKind.STEPS, HeroTrait.ENDURANCE)
    private val shower = Habit("shower", "Душ", DayPart.EVENING)
    private val book = HabitBook(on = true, since = "2026-12-20", habits = listOf(teeth, rest, walk, shower))

    @Test fun remindsOnceAndOnlyAboutWhatIsLeft() {
        assertEquals(emptyList(), book.tick(t(20, 7, 59)).parts)
        val a = book.tick(t(20, 8, 7))
        assertEquals(listOf(DayPart.MORNING), a.parts)
        assertEquals(emptyList(), a.book.tick(t(20, 8, 30)).parts, "второй раз не напоминаем")
        assertEquals(listOf(DayPart.MORNING), a.book.tick(t(21, 8, 0)).parts, "на другой день — снова")
        assertEquals(emptyList(), book.mark("teeth", true, t(20, 7)).tick(t(20, 8)).parts, "уже сделано")
        assertEquals(emptyList(), book.tick(t(20, 12, 30)).parts, "телефон был выключен всё утро")
    }

    @Test fun snoozeComesBack() {
        val b = book.tick(t(20, 8)).book.snooze(DayPart.MORNING, t(20, 8, 5))
        assertEquals(t(20, 8, 35).ms, b.next(t(20, 8, 5)))
        assertEquals(emptyList(), b.tick(t(20, 8, 20)).parts)
        val c = b.tick(t(20, 8, 36))
        assertEquals(listOf(DayPart.MORNING), c.parts)
        assertEquals(emptyList(), c.book.tick(t(20, 8, 50)).parts)
    }

    @Test fun showerAfterMidnightBelongsToTheEvening() {
        val b = book.mark("shower", true, t(21, 1, 30))
        assertTrue(b.done(shower, day)); assertFalse(b.done(shower, day.plusDays(1)))
        assertEquals(DayPart.EVENING, b.partAt(t(21, 1, 30)))
    }

    private val boot = t(20, 6).ms
    /** Отсчёты шагомера каждые 15 минут начиная с 11:00. */
    private fun walkBy(steps: List<Int>): Pair<HabitBook, ZonedDateTime> {
        var b = book; var sum = 0L; var at = t(20, 11)
        steps.forEachIndexed { i, n -> sum += n; at = t(20, 11).plusMinutes(15L * i); b = b.walked(sum, boot, at) }
        return b to at
    }

    @Test fun breakIsOfferedOnlyToThoseWhoSit() {
        walkBy(listOf(1000, 0, 10, 0, 20)).let { (b, at) -> assertTrue(b.tick(at).rest); assertFalse(b.tick(at).book.tick(at.plusMinutes(1)).rest) }
        walkBy(listOf(1000, 0, 400, 0, 20)).let { (b, at) -> assertFalse(b.tick(at).rest, "ходил") }
        walkBy(listOf(1000, 0, 10)).let { (b, at) -> assertNull(b.sitting(at)); assertFalse(b.tick(at).rest, "прошло всего полчаса") }
    }

    @Test fun withoutTheSensorBreakGoesByTheClock() {
        assertFalse(book.tick(t(20, 12, 30)).rest)
        assertTrue(book.tick(t(20, 13)).rest)
        assertFalse(book.copy(restAt = t(20, 12).ms).tick(t(20, 13)).rest, "недавно размялся")
        assertFalse(book.tick(t(20, 18, 30)).rest, "рабочий день кончился")
    }

    @Test fun stepsAreCountedPerDayAndSurviveReboot() {
        var b = book.walked(1200, boot, t(20, 9))
        assertEquals(1200, b.stepsOn(day))
        b = b.walked(3000, boot, t(20, 12))
        // Телефон перезагрузили: счёт пошёл с нуля.
        b = b.walked(500, t(20, 13).ms, t(20, 14))
        assertEquals(3500, b.stepsOn(day)); assertFalse(b.done(walk, day))
        b = b.walked(2100, t(20, 13).ms, t(20, 19))
        assertEquals(5100, b.stepsOn(day)); assertTrue(b.done(walk, day))
        assertTrue(b.mark("walk", false, t(20, 20)).done(walk, day), "пройденное не отменяется")
        // Два часа до четырёх утра и четыре после: треть шагов — вчерашние.
        b = b.walked(2100, t(20, 13).ms, t(21, 2)).walked(2700, t(20, 13).ms, t(21, 8))
        assertEquals(5300, b.stepsOn(day)); assertEquals(400, b.stepsOn(day.plusDays(1)))
    }

    @Test fun oldStepsAreNotGivenToANewHero() {
        assertEquals(0, book.walked(90_000, t(10, 9).ms, t(20, 9)).stepsOn(day))
        val b = book.walked(1200, boot, t(20, 9)).copy(counter = -1).walked(1300, boot, t(20, 10))
        assertEquals(1200, b.stepsOn(day), "трекер выключили и включили снова")
    }

    @Test fun wakesUpWhenNeeded() {
        assertEquals(t(20, 6).ms, book.next(t(20, 2)))
        assertEquals(t(20, 8).ms, book.next(t(20, 7, 30)))
        assertEquals(t(20, 12, 15).ms, book.next(t(20, 12)), "днём следим, не засиделся ли")
        val plain = book.copy(habits = listOf(teeth))
        assertEquals(t(21, 8).ms, plain.next(t(20, 9)))
        assertNull(plain.copy(on = false).next(t(20, 9))); assertNull(plain.copy(remind = false).next(t(20, 9)))
    }

    @Test fun heroGrows() {
        var b = book.mark("teeth", true, t(20, 8))
        assertEquals(10, Hero.of(b, emptyMap()).xp)
        b = b.mark("walk", true, t(20, 20)).mark("shower", true, t(20, 21))
        assertEquals(setOf("2026-12-20"), b.whole, "разминка нужна не каждый день")
        val hero = Hero.of(b, mapOf(day to 60, day.minusDays(1) to 600))
        assertEquals(10 + 20 + 10 + Hero.WHOLE_DAY + 20, hero.xp, "чтение до начала пути не считается")
        assertEquals(20, hero.traits[HeroTrait.WISDOM])
        // Снятая отметка забирает и опыт, а удалённая привычка — нет.
        assertEquals(10, Hero.of(b.mark("walk", false, t(20, 21)).mark("shower", false, t(20, 21)), emptyMap()).xp)
        assertEquals(55, Hero.of(b.copy(habits = b.habits.map { it.copy(gone = true) }), emptyMap()).xp)
        assertEquals(listOf(1, 1, 2, 2, 3, 5), listOf(0, 99, 100, 299, 300, 1000).map(Hero::level))
        Hero(150, emptyMap()).let { assertEquals(listOf(2, 50, 200), listOf(it.level, it.into, it.span)) }
    }

    @Test fun streaksAndMerge() {
        val b = book.copy(whole = setOf("2026-12-10", "2026-12-11", "2026-12-12", "2026-12-18", "2026-12-19"))
        assertEquals(2, b.streak(day)); assertEquals(3, b.bestStreak()); assertEquals(0, b.streak(day.plusDays(1)))
        val other = book.copy(marks = mapOf("2026-12-19" to setOf("teeth")), steps = mapOf("2026-12-19" to 700), counter = 5, measures = listOf(Measure("2026-12-01", MeasureKind.WEIGHT, 80.0)))
        val m = b.mark("shower", true, t(19, 22)).merge(other)
        assertEquals(setOf("teeth", "shower"), m.marks["2026-12-19"]); assertEquals(700, m.steps["2026-12-19"]); assertEquals(80.0, m.latest(MeasureKind.WEIGHT)!!.value)
        assertEquals(-1, HabitBook().merge(other).counter, "счётчик чужого телефона не переносится")
    }
}
