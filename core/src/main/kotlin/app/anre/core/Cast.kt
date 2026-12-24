package app.anre.core

/** Имя или название из книги: где впервые встретилось и сколько раз — только в уже прочитанной части. */
data class CastEntry(val name: String, val count: Int, val first: Anchor, val last: Anchor)

/** Стоит ли слово в начале фразы, где большая буква ни о чём не говорит. */
internal fun opensSentence(t: String, at: Int): Boolean {
    var i = at - 1
    while (i >= 0 && (t[i].isWhitespace() || t[i] in "«\"“„'(—–-")) i--
    return i < 0 || t[i] in ".!?…:;»"
}

/** Собирает действующих лиц прямо из текста. Дальше места чтения не заглядывает, поэтому сюжет не выдаёт. */
class CastBuilder {
    private class Seen(val forms: HashMap<String, Int> = HashMap(), var inside: Int = 0, var count: Int = 0, val first: Anchor, var last: Anchor)
    private val seen = HashMap<String, Seen>()
    private val lower = HashMap<String, Int>()

    fun add(chapter: Int, blocks: List<Block>, until: Int = Int.MAX_VALUE) {
        for ((i, b) in blocks.withIndex()) {
            if (i > until) return
            if (b.type == BlockType.HEADING || b.type == BlockType.CODE) continue
            val t = b.text
            for (w in words(t)) {
                val word = t.substring(w.start, w.end)
                if (word.length < 3) continue
                val stem = Stemmer.stem(word)
                if (!word[0].isUpperCase() || word.length > 3 && word.all { it.isUpperCase() }) { lower.merge(stem, 1, Int::plus); continue }
                val at = Anchor(chapter, i, w.start)
                val s = seen.getOrPut(stem) { Seen(first = at, last = at) }
                s.count++
                s.last = at
                s.forms.merge(word, 1, Int::plus)
                if (!opensSentence(t, w.start)) s.inside++
            }
        }
    }

    /** Именем считается слово, которое пишут с большой буквы и в середине фразы, а с маленькой почти не пишут. */
    fun result(min: Int = 3, limit: Int = 60): List<CastEntry> = seen.entries.asSequence()
        .filter { (stem, s) -> s.count >= min && s.inside * 4 >= s.count && (lower[stem] ?: 0) * 5 <= s.count }
        .sortedByDescending { it.value.count }.take(limit)
        .map { (_, s) -> CastEntry(s.forms.maxWith(compareBy({ it.value }, { -it.key.length })).key, s.count, s.first, s.last) }.toList()
}
