package app.anrune.core

data class TextVolume(val words: Int, val chars: Int, val charsNoSpaces: Int) {
    /** Авторский лист — 40 000 знаков с пробелами. */
    val authorSheets: Double get() = chars / 40_000.0
    operator fun plus(o: TextVolume) = TextVolume(words + o.words, chars + o.chars, charsNoSpaces + o.charsNoSpaces)
}

data class Repeat(val block: Int, val first: IntRange, val second: IntRange, val word: String)

object AuthorTools {
    fun volume(c: Chapter): TextVolume = c.blocks.fold(TextVolume(0, 0, 0)) { acc, b ->
        acc + TextVolume(words(b.text).count(), b.text.length, b.text.count { !it.isWhitespace() })
    }

    private val COMMON = setOf("котор", "тольк", "когда", "чтоб", "потом", "перед", "после", "через", "очень", "сейчас", "была", "этого")

    /** Однокоренные по форме слова, стоящие ближе [window] слов друг к другу в одном абзаце. */
    fun repeats(c: Chapter, window: Int = 12): List<Repeat> = c.blocks.flatMapIndexed { bi, b ->
        val last = HashMap<String, Pair<Int, Word>>()
        val out = ArrayList<Repeat>()
        words(b.text).forEachIndexed { i, w ->
            if (w.end - w.start < 5) return@forEachIndexed
            val word = b.text.substring(w.start, w.end)
            val stem = Stemmer.stem(word)
            if (stem.length < 4 || stem in COMMON) return@forEachIndexed
            last[stem]?.let { (at, p) -> if (i - at <= window) out += Repeat(bi, p.start until p.end, w.start until w.end, word) }
            last[stem] = i to w
        }
        out
    }
}
