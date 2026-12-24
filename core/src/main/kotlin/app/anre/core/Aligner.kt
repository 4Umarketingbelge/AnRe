package app.anre.core

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/** Соответствие кусков: абзацы [left] оригинала — это абзацы [right] перевода. Один из диапазонов может быть пустым. */
data class Pairing(val left: IntRange, val right: IntRange)

/**
 * Сопоставляет две книги по длине абзацев (способ Гейла и Чёрча): у перевода длинного абзаца длина тоже большая.
 * Знать языки для этого не нужно, поэтому подходят любые две.
 */
object Aligner {
    /** [a], [b] — длины. Кусок может отсутствовать с одной стороны, а два соседних — сливаться в один. */
    fun align(a: IntArray, b: IntArray): List<Pairing> {
        if (a.isEmpty() || b.isEmpty()) return if (a.isEmpty() && b.isEmpty()) emptyList() else listOf(Pairing(a.indices, b.indices))
        val ratio = (b.sumOf { it.toLong() } + 1.0) / (a.sumOf { it.toLong() } + 1.0)
        // Далеко от прямой пути не бывает: полоса держит память в разумных пределах даже у глав в тысячи абзацев.
        val band = maxOf(BAND, abs(a.size - b.size) + 40).coerceAtMost(maxOf(a.size, b.size))
        val w = band * 2 + 1
        val cost = Array(a.size + 1) { DoubleArray(w) { Double.MAX_VALUE } }
        val from = Array(a.size + 1) { ByteArray(w) }
        fun mid(i: Int) = (i.toLong() * b.size / a.size).toInt()
        fun col(i: Int, j: Int) = j - mid(i) + band
        fun at(i: Int, j: Int): Double = if (i < 0 || j < 0 || col(i, j) !in 0 until w) Double.MAX_VALUE else cost[i][col(i, j)]
        val sa = IntArray(a.size + 1).also { s -> a.forEachIndexed { i, x -> s[i + 1] = s[i] + x } }
        val sb = IntArray(b.size + 1).also { s -> b.forEachIndexed { i, x -> s[i + 1] = s[i] + x } }
        for (i in 0..a.size) for (j in maxOf(0, mid(i) - band)..minOf(b.size, mid(i) + band)) {
            if (i == 0 && j == 0) { cost[0][col(0, 0)] = 0.0; continue }
            var best = Double.MAX_VALUE
            var move = 0
            MOVES.forEachIndexed { k, (di, dj, price) ->
                val prev = at(i - di, j - dj)
                if (prev == Double.MAX_VALUE) return@forEachIndexed
                val c = prev + price + if (di == 0 || dj == 0) 0.0 else mismatch(sa[i] - sa[i - di], sb[j] - sb[j - dj], ratio)
                if (c < best) { best = c; move = k }
            }
            cost[i][col(i, j)] = best
            from[i][col(i, j)] = move.toByte()
        }
        val out = ArrayList<Pairing>()
        var i = a.size
        var j = b.size
        while (i > 0 || j > 0) {
            val (di, dj) = MOVES[from[i][col(i, j)].toInt()]
            out += Pairing(i - di until i, j - dj until j)
            i -= di; j -= dj
        }
        return out.asReversed()
    }

    /** Главы сопоставляются по номерам в заголовках, а если их нет — тоже по длине. */
    fun chapters(a: List<Pair<String, Int>>, b: List<Pair<String, Int>>, shift: Int = 0): List<Pairing> {
        val na = a.map { ChapterNumber.of(it.first) }
        val nb = b.map { t -> ChapterNumber.of(t.first)?.let { it - shift } }
        val ka = anchors(na)
        val kb = anchors(nb)
        val common = ka.keys.filter { it in kb }
        // Номера годятся, только если идут по порядку и есть у большинства глав обеих книг.
        val pairs = common.map { ka.getValue(it) to kb.getValue(it) }.sortedBy { it.first }
        val rising = pairs.zipWithNext().all { (x, y) -> x.second < y.second }
        if (pairs.size * 2 < minOf(a.size, b.size) || !rising || pairs.isEmpty()) return align(lengths(a), lengths(b))
        val out = ArrayList<Pairing>()
        fun between(x: IntRange, y: IntRange) {
            if (x.isEmpty() && y.isEmpty()) return
            align(lengths(a.slice(x)), lengths(b.slice(y))).mapTo(out) { Pairing(shift(it.left, x.first), shift(it.right, y.first)) }
        }
        var pa = 0
        var pb = 0
        for ((x, y) in pairs) { between(pa until x, pb until y); out += Pairing(x..x, y..y); pa = x + 1; pb = y + 1 }
        between(pa until a.size, pb until b.size)
        return out
    }

    /** То же, но с поправками читателя: глава [Pair.first] точно начинается там же, где [Pair.second]. */
    fun chapters(a: List<Pair<String, Int>>, b: List<Pair<String, Int>>, fixed: List<Pair<Int, Int>>): List<Pairing> {
        // Противоречивые поправки не должны перемешать книгу: берём только идущие по порядку.
        var pa = 0
        var pb = 0
        val points = fixed.filter { it.first in a.indices && it.second in b.indices }.sortedBy { it.first }.filter { (x, y) -> (x >= pa && y >= pb).also { if (it) { pa = x + 1; pb = y + 1 } } }
        val out = ArrayList<Pairing>()
        pa = 0; pb = 0
        var d = 0
        for ((x, y) in points + (a.size to b.size)) {
            if (x > pa || y > pb) chapters(a.subList(pa, x), b.subList(pb, y), d).mapTo(out) { Pairing(shift(it.left, pa), shift(it.right, pb)) }
            if (x == a.size) break
            out += Pairing(x..x, y..y)
            // Номера глав в переводе сдвинуты: дальше сдвигаем и мы.
            d = (ChapterNumber.of(b[y].first) ?: 0) - (ChapterNumber.of(a[x].first) ?: ChapterNumber.of(b[y].first) ?: 0)
            pa = x + 1; pb = y + 1
        }
        return out
    }

    private fun lengths(l: List<Pair<String, Int>>) = IntArray(l.size) { l[it].second }
    private fun shift(r: IntRange, d: Int) = r.first + d..r.last + d
    /** Номер, который повторяется («Глава 1» в каждой части), опорой быть не может. */
    private fun anchors(n: List<Int?>): Map<Int, Int> = n.withIndex().filter { it.value != null }.groupBy({ it.value!! }, { it.index }).filter { it.value.size == 1 }.mapValues { it.value[0] }

    /** Чем сильнее длины расходятся с общим отношением книг, тем дороже такая пара. */
    private fun mismatch(x: Int, y: Int, ratio: Double): Double {
        val want = x * ratio
        val mean = (want + y + 2) / 2
        // У длинных глав расхождение растёт вместе с длиной, а не с её корнем.
        val d = (y - want) / sqrt(mean * VARIANCE + mean * mean * 0.01)
        return 0.5 * d * d + 0.1 * ln(1 + abs(d))
    }

    private data class Move(val di: Int, val dj: Int, val price: Double)
    private val MOVES = listOf(Move(1, 1, 0.12), Move(1, 0, 6.2), Move(0, 1, 6.2), Move(1, 2, 3.1), Move(2, 1, 3.1), Move(2, 2, 5.2), Move(1, 3, 5.0), Move(3, 1, 5.0))
    private const val VARIANCE = 6.8
    private const val BAND = 120
}

/** Номер главы из заголовка: «Глава 12», «XII», «Глава двенадцатая», «Chapter Twelve». */
object ChapterNumber {
    fun of(title: String): Int? {
        val t = title.lowercase().replace('ё', 'е').trim()
        if (t.isEmpty() || t.length > 120) return null
        Regex("""^(?:[^\d]{0,24}?)(\d{1,4})(?!\d)""").find(t)?.let { m ->
            // «2001 год» и «Три дня в мае 1812 года» — не номера.
            if (m.groupValues[1].length < 4) return m.groupValues[1].toInt()
        }
        val ws = Regex("[a-zа-я]+(?:-[a-z]+)?").findAll(t).map { it.value }.toList()
        val at = ws.indexOfFirst { it in HEADS }
        val rest = if (at >= 0) ws.drop(at + 1) else ws.takeIf { it.size == 1 }.orEmpty()
        val first = rest.firstOrNull() ?: return null
        roman(first)?.let { return it }
        russian(rest)?.let { return it }
        ENGLISH.indexOf(first).takeIf { it >= 0 }?.let { return it + 1 }
        return null
    }

    private fun roman(s: String): Int? {
        if (s.any { it !in "ivxlc" }) return null
        val v = s.map { when (it) { 'i' -> 1; 'v' -> 5; 'x' -> 10; 'l' -> 50; else -> 100 } }
        val n = v.indices.sumOf { i -> if (i + 1 < v.size && v[i] < v[i + 1]) -v[i] else v[i] }
        return n.takeIf { it in 1..399 }
    }

    private fun russian(ws: List<String>): Int? {
        fun one(w: String) = UNITS.indexOfFirst { w.startsWith(it) && w.length - it.length in 2..3 }.takeIf { it >= 0 }?.plus(1)
        val w = ws[0]
        TENS.entries.firstOrNull { w == it.key }?.let { (_, n) -> return ws.getOrNull(1)?.let(::one)?.takeIf { it < 10 }?.plus(n) ?: n }
        TENTHS.entries.firstOrNull { w.startsWith(it.key) }?.let { return it.value }
        return one(w)
    }

    private val HEADS = setOf("глава", "часть", "книга", "chapter", "part", "book", "том", "раздел")
    private val UNITS = listOf("перв", "втор", "трет", "четверт", "пят", "шест", "седьм", "восьм", "девят", "десят", "одиннадцат", "двенадцат", "тринадцат", "четырнадцат", "пятнадцат", "шестнадцат", "семнадцат", "восемнадцат", "девятнадцат")
    private val TENS = mapOf("двадцать" to 20, "тридцать" to 30, "сорок" to 40, "пятьдесят" to 50, "шестьдесят" to 60, "семьдесят" to 70, "восемьдесят" to 80, "девяносто" to 90)
    private val TENTHS = mapOf("двадцат" to 20, "тридцат" to 30, "сороков" to 40, "пятидесят" to 50, "шестидесят" to 60, "семидесят" to 70, "восьмидесят" to 80, "девяност" to 90, "сот" to 100)
    private val ENGLISH = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty",
        "twenty-one", "twenty-two", "twenty-three", "twenty-four", "twenty-five", "twenty-six", "twenty-seven", "twenty-eight", "twenty-nine", "thirty")
}
