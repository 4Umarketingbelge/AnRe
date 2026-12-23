package app.anrune.core

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

data class SessionInfo(val bookId: String, val start: Long, val durationMs: Long, val words: Int)

data class Summary(
    val timeMs: Long,
    val words: Int,
    val books: Int,
    val sessions: Int,
    val averageSessionMs: Long,
    val wordsPerMinute: Int,
    val bestMonth: YearMonth?,
)

class ReadingStats(private val sessions: List<SessionInfo>, private val zone: ZoneId = ZoneId.systemDefault()) {
    private fun day(s: SessionInfo): LocalDate = Instant.ofEpochMilli(s.start).atZone(zone).toLocalDate()

    val byDay: Map<LocalDate, Long> = sessions.groupBy(::day).mapValues { (_, l) -> l.sumOf { it.durationMs } }

    fun summary(from: LocalDate, to: LocalDate): Summary {
        val s = sessions.filter { day(it) in from..to }
        val time = s.sumOf { it.durationMs }
        return Summary(
            time, s.sumOf { it.words }, s.map { it.bookId }.distinct().size, s.size,
            if (s.isEmpty()) 0 else time / s.size, wordsPerMinute(s),
            s.groupBy { YearMonth.from(day(it)) }.maxByOrNull { (_, l) -> l.sumOf { it.durationMs } }?.key,
        )
    }

    /** Дней подряд с чтением; сегодняшний пропуск серию ещё не прерывает. */
    fun streak(today: LocalDate): Int {
        var d = if ((byDay[today] ?: 0) > 0) today else today.minusDays(1)
        var n = 0
        while ((byDay[d] ?: 0) > 0) { n++; d = d.minusDays(1) }
        return n
    }

    companion object {
        const val DEFAULT_WPM = 200

        fun wordsPerMinute(s: List<SessionInfo>): Int {
            // Перелистывание без чтения и забытый экран искажают скорость.
            val ok = s.filter { it.durationMs >= 30_000 && it.words > 0 && it.words * 60_000L / it.durationMs in 40..900 }
            val time = ok.sumOf { it.durationMs }
            return if (time == 0L) 0 else (ok.sumOf { it.words.toLong() } * 60_000 / time).toInt()
        }

        fun minutesLeft(words: Int, wpm: Int): Int = if (words <= 0) 0 else maxOf(1, words / (if (wpm > 0) wpm else DEFAULT_WPM))
    }
}
