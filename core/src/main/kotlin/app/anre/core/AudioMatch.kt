package app.anre.core

/**
 * Переход между текстом и записью. Главы сопоставляются по номерам и длине, внутри главы место считается по доле:
 * чтец читает почти с одной скоростью. Поэтому попадание примерное — обычно в пределах страницы-двух.
 */
class AudioMatch(text: List<Pair<String, Int>>, audio: List<Pair<String, Int>>, /** Места, которые совместил сам читатель: знаки от начала книги — миллисекунды. */ fixed: List<Pair<Long, Long>> = emptyList()) {
    private val chars = sums(text)
    private val time = sums(audio)
    private val points: List<Pair<Long, Long>>

    init {
        val auto = ArrayList<Pair<Long, Long>>()
        // Пустые главы (обложка, посвящение) не должны сбивать счёт.
        for (p in Aligner.chapters(text, audio)) if (!p.left.isEmpty() && !p.right.isEmpty()) auto += chars[p.left.first] to time[p.right.first]
        val ends = listOf(0L to 0L, chars.last() to time.last())
        // Точка читателя главнее рассчитанных рядом с ней и тех, что ей противоречат.
        val own = fixed.filter { it.first in 0..chars.last() && it.second in 0..time.last() }
        val near = maxOf(1L, chars.last() / 200)
        val kept = (auto + ends).filter { p -> own.none { o -> kotlin.math.abs(o.first - p.first) < near || (o.first < p.first) != (o.second < p.second) } }
        points = rising((kept + own).distinct().sortedWith(compareBy({ it.first }, { it.second })))
    }

    /** Знаки от начала книги → миллисекунды от начала записи, и обратно. */
    fun toAudio(at: Long): Long = map(at, points)
    fun toText(ms: Long): Long = map(ms, points.map { it.second to it.first })

    private fun map(x: Long, p: List<Pair<Long, Long>>): Long {
        if (p.isEmpty()) return 0
        val i = p.indexOfLast { it.first <= x }
        if (i < 0) return p.first().second
        val (x0, y0) = p[i]
        val (x1, y1) = p.getOrNull(i + 1) ?: return y0
        return if (x1 == x0) y0 else y0 + ((x - x0).toDouble() / (x1 - x0) * (y1 - y0)).toLong()
    }

    private fun rising(l: List<Pair<Long, Long>>): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        for (p in l) if (out.isEmpty() || p.first > out.last().first && p.second > out.last().second) out += p
        return out
    }

    private fun sums(l: List<Pair<String, Int>>) = LongArray(l.size + 1).also { s -> l.forEachIndexed { i, x -> s[i + 1] = s[i] + x.second } }
}
