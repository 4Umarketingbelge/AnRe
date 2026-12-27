package app.anre.core

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

enum class DayPart { MORNING, DAY, EVENING }

/** STEPS засчитывается сама по шагомеру, BREAK напоминает о себе, когда читатель долго сидит. */
enum class HabitKind { CHECK, STEPS, BREAK }

/** Черты героя. Мудрость растёт от чтения, остальные — от привычек. */
enum class HeroTrait { STRENGTH, ENDURANCE, AGILITY, CARE, WISDOM }

@Serializable
data class Habit(
    val id: String, val name: String, val part: DayPart, val kind: HabitKind = HabitKind.CHECK, val trait: HeroTrait = HeroTrait.CARE,
    /** Удалённая привычка остаётся в списке: опыт за неё уже заработан. */
    val gone: Boolean = false,
)

enum class MeasureKind(val range: ClosedFloatingPointRange<Double>) {
    WEIGHT(20.0..400.0), HEIGHT(50.0..260.0), WAIST(30.0..250.0), PULSE(30.0..220.0), PUSHUPS(0.0..1000.0)
}

@Serializable data class Measure(val day: String, val kind: MeasureKind, val value: Double)

/** Сколько шагов прибавилось к моменту [at]. */
@Serializable data class StepSample(val at: Long, val added: Int)

/** Привычки, отметки и показатели героя. Дни записаны как 2026-12-27. */
@Serializable
data class HabitBook(
    val on: Boolean = false,
    /** С какого дня герой в пути: чтение до этого дня опыта не даёт. */
    val since: String = "",
    val habits: List<Habit> = emptyList(),
    val marks: Map<String, Set<String>> = emptyMap(),
    /** Дни, когда сделано всё намеченное. */
    val whole: Set<String> = emptySet(),
    val steps: Map<String, Int> = emptyMap(),
    val measures: List<Measure> = emptyList(),
    val stepGoal: Int = 5000,
    val remind: Boolean = true,
    // Минуты от полуночи
    val morningAt: Int = 8 * 60,
    val dayFrom: Int = 11 * 60,
    val dayTo: Int = 18 * 60,
    val eveningAt: Int = 20 * 60,
    val sitMinutes: Int = 60,
    /** Уровень, с которым читателя уже поздравили. */
    val seenLevel: Int = 1,
    // Состояние этого устройства: в копию не попадает
    val counter: Long = -1,
    val counterAt: Long = 0,
    val samples: List<StepSample> = emptyList(),
    val told: Map<DayPart, String> = emptyMap(),
    val snoozed: Map<DayPart, Long> = emptyMap(),
    /** Когда последний раз разминались или получали напоминание об этом. */
    val restAt: Long = 0,
) {
    val active: List<Habit> get() = habits.filter { !it.gone }
    fun of(part: DayPart) = active.filter { it.part == part }
    fun done(h: Habit, day: LocalDate) = h.id in marks[day.toString()].orEmpty()
    fun stepsOn(day: LocalDate) = steps[day.toString()] ?: 0
    fun latest(kind: MeasureKind) = measures.filter { it.kind == kind }.maxByOrNull { it.day }
    /** Незаконченное в этой части дня. Разминка сюда не входит: она нужна, только если долго сидеть. */
    fun left(part: DayPart, day: LocalDate) = of(part).filter { it.kind != HabitKind.BREAK && !done(it, day) }

    val needsSteps: Boolean get() = active.any { it.kind != HabitKind.CHECK }
    private val rests: Boolean get() = active.any { it.kind == HabitKind.BREAK }

    fun partAt(now: ZonedDateTime): DayPart {
        val m = now.hour * 60 + now.minute
        return when { m < DAY_STARTS * 60 || m >= dayTo -> DayPart.EVENING; m < dayFrom -> DayPart.MORNING; else -> DayPart.DAY }
    }

    private fun partMinutes(p: DayPart) = when (p) { DayPart.MORNING -> morningAt; DayPart.DAY -> (dayFrom + dayTo) / 2; DayPart.EVENING -> eveningAt }

    fun mark(id: String, done: Boolean, now: ZonedDateTime): HabitBook {
        val day = heroDay(now)
        val h = habits.firstOrNull { it.id == id } ?: return this
        // Пройденные шаги отменить нельзя: шагомер тут же отметил бы их снова.
        if (!done && h.kind == HabitKind.STEPS && stepsOn(day) >= stepGoal) return this
        val own = marks[day.toString()].orEmpty()
        val rested = if (done && h.kind == HabitKind.BREAK) copy(restAt = now.millis) else this
        return rested.copy(marks = marks + (day.toString() to if (done) own + id else own - id)).weigh(day)
    }

    fun markAll(part: DayPart, now: ZonedDateTime) = left(part, heroDay(now)).fold(copy(snoozed = snoozed - part)) { b, h -> b.mark(h.id, true, now) }
    fun snooze(part: DayPart, now: ZonedDateTime) = copy(snoozed = snoozed + (part to now.plusMinutes(SNOOZE).millis))

    /** Изменился список привычек или отметка — заново решаем, закончен ли день. */
    fun weigh(day: LocalDate): HabitBook {
        val must = active.filter { it.kind != HabitKind.BREAK }
        val key = day.toString()
        return copy(whole = if (must.isNotEmpty() && must.all { done(it, day) }) whole + key else whole - key)
    }

    fun measure(kind: MeasureKind, value: Double, day: LocalDate) =
        copy(measures = measures.filter { it.kind != kind || it.day != day.toString() } + Measure(day.toString(), kind, value))

    /** [count] — шаги с включения телефона, [bootAt] — когда его включили. */
    fun walked(count: Long, bootAt: Long, now: ZonedDateTime): HabitBook {
        val today = heroDay(now)
        val rebooted = counter >= 0 && (count < counter || bootAt > counterAt + 60_000)
        val from = if (counter < 0 || rebooted) bootAt else counterAt
        val added = when {
            // Первое знакомство: чужие дни герою не засчитываем, а уже посчитанный сегодняшний — не удваиваем.
            counter < 0 -> if (heroDay(at(bootAt, now)) == today && today.toString() !in steps) count else 0
            rebooted -> count
            else -> count - counter
        }.coerceIn(0, 200_000).toInt()
        // Шаги, накопленные за ночь и через границу дня, делятся по времени.
        val start = today.atStartOfDay(now.zone).plusHours(DAY_STARTS.toLong()).millis
        val mine = if (counter < 0 || from >= start) added else (added.toLong() * (now.millis - start) / (now.millis - from).coerceAtLeast(1)).toInt()
        var out = steps + (today.toString() to stepsOn(today) + mine)
        if (added > mine) heroDay(at(from, now)).toString().let { d -> out = out + (d to (out[d] ?: 0) + added - mine) }
        val next = copy(steps = out, counter = count, counterAt = now.millis, samples = samples.filter { it.at in now.millis - 4 * HOUR..now.millis } + StepSample(now.millis, added))
        if (next.stepsOn(today) < stepGoal) return next
        return next.active.filter { it.kind == HabitKind.STEPS && !next.done(it, today) }.fold(next) { b, h -> b.mark(h.id, true, now) }
    }

    /** Сидит ли читатель уже [sitMinutes]; null — шагомер молчит или наблюдаем слишком недолго. */
    fun sitting(now: ZonedDateTime): Boolean? {
        val from = now.millis - sitMinutes * MINUTE
        if (samples.none { it.at <= from + 5 * MINUTE } || samples.none { it.at > now.millis - 2 * MINUTE }) return null
        return samples.filter { it.at > from }.sumOf { it.added } < FEW_STEPS
    }

    class Tick(val book: HabitBook, val parts: List<DayPart>, val rest: Boolean)

    /** Что пора напомнить прямо сейчас. */
    fun tick(now: ZonedDateTime): Tick {
        if (!on || !remind) return Tick(this, emptyList(), false)
        val day = heroDay(now)
        var b = this
        val parts = ArrayList<DayPart>()
        for (p in DayPart.entries) {
            val at = day.atStartOfDay(now.zone).plusMinutes(partMinutes(p).toLong())
            // Телефон был выключен: через четыре часа напоминать уже поздно.
            val due = b.told[p] != day.toString() && !now.isBefore(at) && now.isBefore(at.plusHours(4))
            val again = b.snoozed[p]?.let { it <= now.millis } == true
            if (due) b = b.copy(told = b.told + (p to day.toString()))
            if (again) b = b.copy(snoozed = b.snoozed - p)
            if ((due || again) && b.left(p, day).isNotEmpty()) parts += p
        }
        val m = now.hour * 60 + now.minute
        var rest = false
        if (rests && m in dayFrom until dayTo) {
            val since = now.millis - maxOf(restAt, day.atStartOfDay(now.zone).plusMinutes(dayFrom.toLong()).millis)
            // Без шагомера неизвестно, сидит ли читатель, поэтому по часам напоминаем вдвое реже.
            rest = when (sitting(now)) { true -> since >= sitMinutes * MINUTE; false -> false; null -> since >= 2 * sitMinutes * MINUTE }
            if (rest) b = b.copy(restAt = now.millis)
        }
        return Tick(b, parts, rest)
    }

    /** Когда проснуться в следующий раз; null — незачем. */
    fun next(now: ZonedDateTime): Long? {
        if (!on || !remind && !needsSteps) return null
        val out = ArrayList<Long>()
        val m = now.hour * 60 + now.minute
        val midnight = now.toLocalDate().atStartOfDay(now.zone)
        if (remind) {
            for (p in DayPart.entries) if (of(p).any { it.kind != HabitKind.BREAK }) for (d in 0L..1L) {
                val at = midnight.plusDays(d).plusMinutes(partMinutes(p).toLong())
                if (at.isAfter(now)) out += at.millis
            }
            out += snoozed.values.map { maxOf(it, now.millis + MINUTE) }
            if (rests) out += if (m in dayFrom until dayTo) now.plusMinutes(15).millis else midnight.plusDays(if (m < dayFrom) 0 else 1).plusMinutes(dayFrom.toLong()).millis
        }
        // Ночью шаги не считаем, чтобы не будить телефон.
        if (needsSteps) out += if (now.hour < 6) midnight.plusHours(6).millis else now.plusHours(1).millis
        return out.minOrNull()
    }

    /** Подряд идущие дни до сегодняшнего; незаконченный сегодняшний день ряд не рвёт. */
    fun streak(today: LocalDate, good: (LocalDate) -> Boolean = { it.toString() in whole }): Int {
        var d = if (good(today)) today else today.minusDays(1)
        var n = 0
        while (good(d)) { n++; d = d.minusDays(1) }
        return n
    }

    fun bestStreak(): Int {
        val days = whole.map(LocalDate::parse).toSet()
        return days.filter { it.minusDays(1) !in days }.maxOfOrNull { d -> generateSequence(d) { it.plusDays(1) }.takeWhile { it in days }.count() } ?: 0
    }

    /** Копия с другого устройства или из прошлого: ничего из сделанного не теряется. */
    fun merge(o: HabitBook): HabitBook {
        if (habits.isEmpty()) return o.portable()
        val known = habits.map { it.id }.toSet()
        return copy(
            since = listOf(since, o.since).filter { it.isNotEmpty() }.minOrNull().orEmpty(),
            habits = habits + o.habits.filter { it.id !in known },
            marks = (marks.keys + o.marks.keys).associateWith { marks[it].orEmpty() + o.marks[it].orEmpty() },
            whole = whole + o.whole,
            steps = (steps.keys + o.steps.keys).associateWith { maxOf(steps[it] ?: 0, o.steps[it] ?: 0) },
            measures = measures + o.measures.filter { m -> measures.none { it.day == m.day && it.kind == m.kind } },
            seenLevel = maxOf(seenLevel, o.seenLevel),
        )
    }

    /** Без того, что относится только к этому телефону. */
    fun portable() = copy(counter = -1, counterAt = 0, samples = emptyList(), told = emptyMap(), snoozed = emptyMap(), restAt = 0)

    companion object {
        /** День героя начинается в четыре утра: душ после полуночи — ещё вчерашний вечер. */
        const val DAY_STARTS = 4
        const val SNOOZE = 30L
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
        /** Дойти до кухни и обратно — ещё не разминка. */
        private const val FEW_STEPS = 150

        fun heroDay(now: ZonedDateTime): LocalDate = now.minusHours(DAY_STARTS.toLong()).toLocalDate()
        private val ZonedDateTime.millis get() = toInstant().toEpochMilli()
        private fun at(ms: Long, like: ZonedDateTime) = Instant.ofEpochMilli(ms).atZone(like.zone)
    }
}

/** Герой — сам читатель. Опыт каждый раз считается заново по отметкам, шагам и чтению. */
class Hero(val xp: Int, val traits: Map<HeroTrait, Int>) {
    val level = level(xp)
    /** Опыт внутри уровня и сколько его нужно до следующего. */
    val into = xp - need(level)
    val span = need(level + 1) - need(level)
    fun traitLevel(t: HeroTrait) = 1 + (traits[t] ?: 0) / TRAIT_STEP

    companion object {
        private const val TRAIT_STEP = 50
        const val WHOLE_DAY = 15

        /** Сколько всего опыта нужно для уровня: 0, 100, 300, 600, 1000… */
        fun need(level: Int) = 50 * level * (level - 1)
        fun level(xp: Int): Int { var n = 1; while (xp >= need(n + 1)) n++; return n }
        fun reward(k: HabitKind) = if (k == HabitKind.STEPS) 20 else 10

        /** [minutes] — минуты чтения по дням. */
        fun of(b: HabitBook, minutes: Map<LocalDate, Int>): Hero {
            val got = HeroTrait.entries.associateWith { 0 }.toMutableMap()
            fun add(t: HeroTrait, n: Int) { got[t] = got.getValue(t) + n }
            val byId = b.habits.associateBy { it.id }
            for (ids in b.marks.values) for (id in ids) byId[id]?.let { add(it.trait, reward(it.kind)) }
            // Балл за тысячу шагов, но не больше десяти в день; за чтение — балл за три минуты, до двух часов.
            for (n in b.steps.values) add(HeroTrait.ENDURANCE, (n / 1000).coerceAtMost(10))
            if (b.since.isNotEmpty()) { val from = LocalDate.parse(b.since); for ((d, m) in minutes) if (d >= from) add(HeroTrait.WISDOM, (m / 3).coerceAtMost(40)) }
            return Hero(got.values.sum() + b.whole.size * WHOLE_DAY, got)
        }
    }
}
