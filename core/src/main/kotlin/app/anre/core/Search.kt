package app.anre.core

/** Стеммер Портера для русского языка (алгоритм Snowball) с простым отсечением для английского. */
object Stemmer {
    private const val V = "аеиоуыэюя"
    private val PERFECTIVE_A = listOf("вшись", "вши", "в")
    private val PERFECTIVE = listOf("ившись", "ывшись", "ивши", "ывши", "ив", "ыв")
    private val REFLEXIVE = listOf("ся", "сь")
    private val ADJECTIVE = listOf(
        "ими", "ыми", "его", "ого", "ему", "ому", "ее", "ие", "ые", "ое", "ей", "ий", "ый", "ой", "ем", "им", "ым", "ом",
        "их", "ых", "ую", "юю", "ая", "яя", "ою", "ею",
    )
    private val PARTICIPLE_A = listOf("ем", "нн", "вш", "ющ", "щ")
    private val PARTICIPLE = listOf("ивш", "ывш", "ующ")
    private val VERB_A = listOf("ете", "йте", "ешь", "нно", "ла", "на", "ли", "ем", "ло", "но", "ет", "ют", "ны", "ть", "й", "л", "н")
    private val VERB = listOf(
        "ейте", "уйте", "ила", "ыла", "ена", "ите", "или", "ыли", "ило", "ыло", "ено", "ует", "уют", "ены", "ить", "ыть", "ишь",
        "ей", "уй", "ил", "ыл", "им", "ым", "ен", "ят", "ит", "ыт", "ую", "ю",
    )
    private val NOUN = listOf(
        "иями", "ями", "ами", "ией", "иям", "ием", "иях", "ев", "ов", "ие", "ье", "еи", "ии", "ей", "ой", "ий", "ям", "ем", "ам", "ом",
        "ах", "ях", "ию", "ью", "ия", "ья", "а", "е", "и", "й", "о", "у", "ы", "ь", "ю", "я",
    )

    fun stem(raw: String): String {
        val w = raw.lowercase().replace('ё', 'е')
        if (w.none { it in 'а'..'я' }) return latin(w)
        val rv = w.indexOfFirst { it in V } + 1
        if (rv == 0) return w
        val head = w.substring(0, rv)
        var s = w.substring(rv)
        val r2 = r1(w, r1(w, 0))

        fun cut(plain: List<String>, afterA: List<String> = emptyList()): Boolean {
            val a = plain.filter { s.endsWith(it) }.maxByOrNull { it.length }
            val b = afterA.filter { s.endsWith(it) && s.dropLast(it.length).lastOrNull().let { c -> c == 'а' || c == 'я' } }.maxByOrNull { it.length }
            val best = listOfNotNull(a, b).maxByOrNull { it.length } ?: return false
            s = s.dropLast(best.length)
            return true
        }

        if (!cut(PERFECTIVE, PERFECTIVE_A)) {
            cut(REFLEXIVE)
            if (cut(ADJECTIVE)) cut(PARTICIPLE, PARTICIPLE_A)
            else if (!cut(VERB, VERB_A)) cut(NOUN)
        }
        if (s.endsWith("и")) s = s.dropLast(1)
        for (suffix in listOf("ость", "ост")) if (s.endsWith(suffix) && head.length + s.length - suffix.length >= r2) { s = s.removeSuffix(suffix); break }
        s = when {
            s.endsWith("ейше") -> s.dropLast(4).removeDoubleN()
            s.endsWith("ейш") -> s.dropLast(3).removeDoubleN()
            s.endsWith("нн") -> s.dropLast(1)
            s.endsWith("ь") -> s.dropLast(1)
            else -> s
        }
        return head + s
    }

    private fun String.removeDoubleN() = if (endsWith("нн")) dropLast(1) else this

    private fun r1(w: String, from: Int): Int {
        for (i in from + 1 until w.length) if (w[i] !in V && w[i - 1] in V) return i + 1
        return w.length
    }

    private fun latin(w: String): String {
        val s = w.removeSuffix("'s").removeSuffix("’s")
        for (e in listOf("ing", "ed", "es", "s")) if (s.length - e.length >= 3 && s.endsWith(e) && !s.endsWith("ss")) return s.dropLast(e.length)
        return s
    }
}

data class Word(val start: Int, val end: Int)

fun words(text: String): Sequence<Word> = sequence {
    var i = 0
    while (i < text.length) {
        if (!text[i].isLetterOrDigit()) { i++; continue }
        val start = i
        while (i < text.length && (text[i].isLetterOrDigit() || text[i] in "'’-" && i + 1 < text.length && text[i + 1].isLetterOrDigit())) i++
        yield(Word(start, i))
    }
}

/** Поисковый запрос: точная подстрока либо последовательность слов в любых формах. */
class Query(raw: String, private val wordForms: Boolean) {
    private val exact = fold(raw.trim())
    private val stems = words(raw).map { Stemmer.stem(raw.substring(it.start, it.end)) }.toList()
    val isEmpty get() = exact.isEmpty()
    /** Отпечатки слов запроса для [WordIndex]. Пусто — искать по указателю нельзя. */
    val hashes: List<Int> = stems.map(WordIndex::hash)
    /** Указатель знает только целые слова. Точная строка может стоять и внутри слова, поэтому без форм слов он лишь подсказывает, с чего начать. */
    val indexed get() = wordForms && hashes.isNotEmpty()

    /** Быстрая проверка главы, ещё не разобранной из JSON. true — возможно, есть. */
    fun mayContain(raw: String): Boolean = exact.any { it == '"' || it == '\\' || it < ' ' } || fold(raw).contains(exact)

    fun find(text: String): List<IntRange> {
        if (isEmpty) return emptyList()
        if (!wordForms || stems.isEmpty()) {
            val hay = fold(text)
            return generateSequence(hay.indexOf(exact)) { hay.indexOf(exact, it + exact.length) }
                .takeWhile { it >= 0 }.map { it until it + exact.length }.toList()
        }
        val ws = words(text).toList()
        if (ws.size < stems.size) return emptyList()
        val have = ws.map { Stemmer.stem(text.substring(it.start, it.end)) }
        return (0..ws.size - stems.size).filter { i -> stems.indices.all { have[i + it] == stems[it] } }
            .map { ws[it].start until ws[it + stems.size - 1].end }
    }

    // Посимвольно, чтобы позиции совпадали с исходной строкой.
    private fun fold(s: String) = String(CharArray(s.length) { i -> s[i].lowercaseChar().let { if (it == 'ё') 'е' else it } })
}

/** Делит абзац на предложения для чтения вслух. */
fun sentences(text: String): List<IntRange> {
    val out = ArrayList<IntRange>()
    var start = 0
    var i = 0
    fun push(end: Int) {
        var a = start
        var b = end
        while (a < b && text[a].isWhitespace()) a++
        while (b > a && text[b - 1].isWhitespace()) b--
        if (b > a) out += a until b
        start = end
    }
    while (i < text.length) {
        if (text[i] in ".!?…\n") {
            var j = i + 1
            while (j < text.length && text[j] in ".!?…»”\")") j++
            var k = j
            while (k < text.length && text[k].isWhitespace()) k++
            val next = text.getOrNull(k)
            val word = text.substring(start, i).takeLastWhile { it.isLetter() }
            // «А. С. Пушкин», «т. е.» — точка после одной буквы не завершает предложение.
            val abbreviation = text[i] == '.' && word.length == 1 && j == i + 1
            val boundary = text[i] == '\n' || next == null || k > j && !abbreviation && (next.isUpperCase() || next.isDigit() || next in "«\"“—–-…")
            if (boundary) push(j)
            i = j
        } else i++
    }
    push(text.length)
    return out
}
