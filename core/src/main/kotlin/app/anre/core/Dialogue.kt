package app.anre.core

import kotlinx.serialization.Serializable

enum class Gender { UNKNOWN, MALE, FEMALE }

/** Кусок абзаца: слова автора или реплика. Куски идут подряд и покрывают абзац целиком. */
data class SpeechPart(val start: Int, val end: Int, val speech: Boolean, val speaker: String = "", val gender: Gender = Gender.UNKNOWN)

/** Виды текста, для которых читатель может задать своё оформление. */
@Serializable
enum class TextKind { SPEECH, THOUGHT, LETTER, CHAT, PHRASE }

data class KindSpan(val start: Int, val end: Int, val kind: TextKind, /** Номер своего правила для PHRASE. */ val rule: Int = -1)

/** Отличает реплики от слов автора по правилам русской и английской пунктуации и догадывается, кто говорит. */
object Dialogue {
    private const val DASH = "—–"
    private val JOINT = Regex("""([.,!?…:;»"”]|\.\.\.)\s+[—–-]\s+""")

    /** Границы реплик и слов автора внутри одного абзаца. */
    fun parts(t: String): List<SpeechPart> {
        val first = t.indexOfFirst { !it.isWhitespace() }
        if (first < 0) return emptyList()
        if (t[first] in DASH || t[first] == '-' && t.getOrNull(first + 1) == ' ') return dashed(t)
        return quoted(t)
    }

    /** «— Реплика, — сказал он. — Реплика.» */
    private fun dashed(t: String): List<SpeechPart> {
        val out = ArrayList<SpeechPart>()
        var from = 0
        var speech = true
        for (m in JOINT.findAll(t, 1)) {
            val next = t.getOrNull(m.range.last + 1) ?: break
            val mark = m.value[0]
            // «…мой друг, — всегда говорил…»: после запятой слова автора начинаются со строчной буквы.
            if (speech && mark == ',' && next.isUpperCase()) continue
            if (speech && mark == ';') continue
            // «Он встал, — и вышел»: после слов автора реплика продолжается строчной только вслед за запятой.
            if (!speech && mark == '.' && next.isLowerCase()) continue
            val cut = m.range.last + 1
            out += SpeechPart(from, cut, speech)
            from = cut
            speech = !speech
        }
        out += SpeechPart(from, t.length, speech)
        return out
    }

    private val PAIRS = mapOf('«' to '»', '“' to '”', '„' to '“', '"' to '"')

    /** «Реплика», — сказал он. Он сказал: «Реплика». Названия в кавычках репликами не считаются. */
    private fun quoted(t: String): List<SpeechPart> {
        val out = ArrayList<SpeechPart>()
        var from = 0
        var i = 0
        while (i < t.length) {
            val close = PAIRS[t[i]]
            if (close == null) { i++; continue }
            var end = -1
            var depth = 0
            for (k in i + 1 until t.length) {
                if (t[k] == t[i] && t[i] != close) depth++
                else if (t[k] == close && depth-- == 0) { end = k; break }
            }
            if (end < 0) { if (t[i] == '"' || i > 0 || t.length < 3) { i++; continue }; end = t.length - 1 }
            val inside = t.substring(i + 1, end)
            val after = t.substring(end + 1).trimStart()
            val said = inside.any { it.isLetter() } && (
                inside.lastOrNull { !it.isWhitespace() }?.let { it in ",.!?…—-" } == true || after.startsWith(", —") || after.startsWith(", –") || after.startsWith("— ") ||
                    t.substring(0, i).trimEnd().endsWith(':')
                )
            if (said) {
                if (i > from) out += SpeechPart(from, i, false)
                val stop = minOf(end + 1, t.length)
                out += SpeechPart(i, stop, true)
                from = stop
            }
            i = maxOf(end + 1, i + 1)
        }
        if (from < t.length) out += SpeechPart(from, t.length, false)
        return out
    }

    private const val SAY = "сказа|спроси|переспроси|ответи|произн[её]с|произнес|крикну|закрича|крича|воскликну|прошепта|шепну|шепта|пробормота|бормота|добави|продолжи|замети|буркну|хмыкну|усмехну|ухмыльну|улыбну|кивну|вздохну|проговори|говори|заговори|поинтересова|уточни|отозва|возрази|согласи|протяну|фыркну|рявкну|проворча|ворча|выдохну|позва|поясни|объясни|напомни|предложи|попроси|приказа|велел|веле|выдави|простона|всхлипну|засмея|рассмея|смея|нахмури|пожа|покача|поздорова|поблагодари|призна|сообщи|заяви|объяви|броси|процеди|прохрипе|прорыча|пропе|прошипе|нача|закончи|подтверди|повтори|удиви|возмути|пообеща|обеща|переби|окликну|скомандова|огрызну|съязви"
    private val VERB = Regex("(?<!\\p{L})(?:$SAY)(?:\\p{L}*?)(лась|лся|ла|л|ли|лись|)(?!\\p{L})", RegexOption.IGNORE_CASE)
    private val ENGLISH = Regex("""\b(said|says|asked|replied|answered|whispered|shouted|muttered|added|continued|cried|murmured|yelled|exclaimed|laughed|sighed|snapped|called)\b""", RegexOption.IGNORE_CASE)
    private val WORD = Regex("""\p{L}[\p{L}'’-]*""")
    private val SHE = setOf("она", "she", "девушка", "женщина", "девочка", "старуха", "мать", "мама", "бабушка", "сестра")
    private val HE = setOf("он", "he", "мужчина", "парень", "юноша", "мальчик", "старик", "отец", "папа", "дед", "брат")

    /** Кто говорит, по словам автора: имя рядом с глаголом речи и род этого глагола. */
    internal fun author(text: String): Pair<String, Gender>? {
        val verb = VERB.find(text) ?: ENGLISH.find(text) ?: return null
        val words = WORD.findAll(text).toList()
        val at = words.indexOfFirst { it.range.first >= verb.range.first }.takeIf { it >= 0 } ?: return null
        var gender = when {
            verb.groupValues[1].lowercase() in setOf("ла", "лась") || verb.value.endsWith("есла") -> Gender.FEMALE
            verb.groupValues[1].lowercase() in setOf("л", "лся") || verb.value.lowercase().endsWith("нёс") || verb.value.lowercase().endsWith("нес") -> Gender.MALE
            else -> Gender.UNKNOWN
        }
        // Сначала смотрим сразу после глагола, потом перед ним: «сказал Рон», «Гермиона вздохнула».
        for (k in listOf(at + 1, at - 1, at + 2, at - 2)) {
            val w = words.getOrNull(k)?.value ?: continue
            if (k != at && text.substring(minOf(words[k].range.last, words[at].range.last) + 1, maxOf(words[k].range.first, words[at].range.first)).any { it in ".!?…" }) continue
            val low = w.lowercase()
            if (low in SHE || low in HE) { if (gender == Gender.UNKNOWN) gender = if (low in SHE) Gender.FEMALE else Gender.MALE; return "" to gender }
            if (w[0].isUpperCase() && w.length > 1 && !(k < at && opensSentence(text, words[k].range.first) && low in STARTS)) return w to gender
        }
        return "" to gender
    }

    private val STARTS = setOf("и", "но", "а", "затем", "потом", "тут", "тогда", "вдруг", "наконец", "then", "and", "but")

    /**
     * Реплики целой главы. Если слов автора нет, собеседники чередуются: так устроен обычный диалог.
     * Имена приводятся к первой встреченной форме: «сказал Рон» и «ответил Рону» — один голос.
     */
    fun scene(texts: List<String>): List<List<SpeechPart>> {
        val names = HashMap<String, String>()
        var last: Pair<String, Gender>? = null
        var other: Pair<String, Gender>? = null
        var quiet = 0
        return texts.map { t ->
            val p = parts(t)
            if (p.none { it.speech }) { if (++quiet > 2) { last = null; other = null }; return@map p }
            quiet = 0
            val found = p.filter { !it.speech }.firstNotNullOfOrNull { author(t.substring(it.start, it.end)) }?.let { (n, g) ->
                val name = if (n.isEmpty()) "" else names.getOrPut(Stemmer.stem(n)) { n }
                // «Она усмехнулась»: имени нет, но рядом есть собеседник того же рода.
                if (name.isEmpty()) listOfNotNull(other, last).firstOrNull { it.second == g && g != Gender.UNKNOWN } ?: (name to g) else name to g
            }
            val who = found ?: other ?: ("" to Gender.UNKNOWN)
            if (who != last) { other = last; last = who }
            p.map { if (it.speech) it.copy(speaker = who.first, gender = who.second) else it }
        }
    }

    // ---------- Виды текста ----------

    private val THINK = Regex("""(подума|думал|думала|мысл|пронеслось|промелькну|мелькну|thought|wondered)""", RegexOption.IGNORE_CASE)
    private val GREETING = Regex("""^\s*(дорог(ой|ая|ие)|мил(ый|ая)|уважаем(ый|ая|ые)|здравствуй(те)?|привет|dear|my dear)[\s,][^.?…]{0,60}[,!.:]?\s*$""", RegexOption.IGNORE_CASE)
    private val FAREWELL = Regex("""^\s*(тво(й|я|и)|ваш(а|и)?|с любовью|с уважением|искренне|навеки|целую|обнимаю|yours|sincerely|love|with love|best regards|regards)([\s,].{0,60})?$""", RegexOption.IGNORE_CASE)
    private val CHAT = Regex("""^\s*(\[?\d{1,2}[:.]\d{2}(:\d{2})?]?\s*)?(@?[\p{L}\p{N}_.\- ]{1,24}?)(\s*[\[(]?\d{1,2}:\d{2}[])]?)?\s*:\s+\S""")
    private val STAMP = Regex("""^\s*\[?\d{1,2}:\d{2}""")

    class Phrases(patterns: List<String>) {
        private val list = patterns.mapIndexedNotNull { i, p -> p.trim().takeIf { it.isNotEmpty() }?.let { i to Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(it) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE) } }
        fun find(t: String) = list.flatMap { (i, r) -> r.findAll(t).map { KindSpan(it.range.first, it.range.last + 1, TextKind.PHRASE, i) } }
    }

    /** Что где в главе: реплики, мысли, письма, переписка. Считаются только виды из [wanted]. */
    fun kinds(blocks: List<Block>, wanted: Set<TextKind>, phrases: List<String> = emptyList()): List<List<KindSpan>> {
        val whole = arrayOfNulls<TextKind>(blocks.size)
        fun plain(i: Int) = blocks[i].type == BlockType.TEXT || blocks[i].type == BlockType.QUOTE
        if (TextKind.CHAT in wanted) {
            var i = 0
            while (i < blocks.size) {
                if (!plain(i)) { i++; continue }
                val names = ArrayList<String>()
                var k = i
                while (k < blocks.size && plain(k)) { val m = CHAT.find(blocks[k].text) ?: break; names += m.groupValues[3].trim().lowercase(); k++ }
                // Одно двоеточие ничего не значит; переписка — это несколько строк подряд, и имена в ней повторяются.
                if (k - i >= 3 && (names.distinct().size < names.size || STAMP.containsMatchIn(blocks[i].text))) for (n in i until k) whole[n] = TextKind.CHAT
                i = maxOf(k, i + 1)
            }
        }
        if (TextKind.LETTER in wanted) for (i in blocks.indices) {
            if (whole[i] != null) continue
            if (blocks[i].type == BlockType.QUOTE) { whole[i] = TextKind.LETTER; continue }
            if (blocks[i].type != BlockType.TEXT || !GREETING.matches(blocks[i].text) || blocks[i].text.trimStart().first() in "$DASH«\"“") continue
            val end = (i + 1..minOf(i + 40, blocks.lastIndex)).takeWhile { blocks[it].type != BlockType.HEADING }.firstOrNull { FAREWELL.matches(blocks[it].text) } ?: continue
            for (n in i..end) if (blocks[n].type == BlockType.TEXT) whole[n] = TextKind.LETTER
            // Подпись и постскриптум под прощанием.
            var n = end + 1
            while (n < blocks.size && blocks[n].type == BlockType.TEXT && n <= end + 2 && (blocks[n].text.length < 40 && blocks[n].text.trimStart().firstOrNull()?.let { it !in DASH } == true && blocks[n].text.split(' ').size <= 3 && blocks[n].text.trimEnd().last() !in ".!?…:" || Regex("""^\s*(P\.? ?S|П\.? ?С|З\.? ?Ы)\.?""").containsMatchIn(blocks[n].text))) whole[n++] = TextKind.LETTER
        }
        val own = Phrases(phrases)
        return blocks.mapIndexed { i, b ->
            val t = b.text
            if (t.isEmpty() || b.type == BlockType.HEADING || b.type == BlockType.SUBTITLE || b.type == BlockType.CODE || b.type == BlockType.TABLE) return@mapIndexed emptyList()
            val out = ArrayList<KindSpan>()
            val kind = whole[i]
            if (kind != null) out += KindSpan(0, t.length, kind)
            else if (TextKind.SPEECH in wanted || TextKind.THOUGHT in wanted) {
                val p = parts(t)
                p.forEachIndexed { n, part ->
                    if (!part.speech) {
                        // Курсив внутри слов автора — обычно мысли. Отдельное слово курсивом — просто ударение.
                        if (TextKind.THOUGHT in wanted) for (m in b.marks) if (m.kind == MarkKind.ITALIC && m.start >= part.start && m.end <= part.end && t.substring(m.start, m.end).count { it == ' ' } >= 2) out += KindSpan(m.start, m.end, TextKind.THOUGHT)
                        return@forEachIndexed
                    }
                    val near = listOfNotNull(p.getOrNull(n - 1), p.getOrNull(n + 1)).filter { !it.speech }.any { x -> THINK.containsMatchIn(t.substring(x.start, x.end).let { s -> if (x.start < part.start) s.takeLast(60) else s.take(60) }) }
                    if (near && t[part.start] !in DASH) { if (TextKind.THOUGHT in wanted) out += KindSpan(part.start, part.end, TextKind.THOUGHT) }
                    else if (TextKind.SPEECH in wanted) out += KindSpan(part.start, part.end, TextKind.SPEECH)
                }
            }
            if (phrases.isNotEmpty()) out += own.find(t)
            out
        }
    }
}

/** Насколько трудно читать этот текст: 1 — обычная проза. Нужна, чтобы страница двигалась в ритме чтения. */
object Rhythm {
    fun weight(text: String): Float {
        val w = words(text).toList()
        if (w.isEmpty()) return 1f
        val length = w.sumOf { it.end - it.start }.toFloat() / w.size
        val sentences = sentences(text).size.coerceAtLeast(1)
        val long = w.count { it.end - it.start >= 11 }.toFloat() / w.size
        // Короткие реплики пролетают, длинные периоды с редкими словами требуют остановки.
        return (0.62f + 0.045f * length + 0.0075f * (w.size.toFloat() / sentences).coerceAtMost(45f) + 0.6f * long).coerceIn(0.75f, 1.7f)
    }

    /** Сколько миллисекунд нужно на этот текст при скорости [wpm]. */
    fun millis(text: String, wpm: Float): Long {
        val n = words(text).count()
        if (n == 0) return 0
        return (n / wpm.coerceAtLeast(30f) * 60_000 * weight(text)).toLong() + PAUSE
    }

    /** Взгляд задерживается на конце абзаца. */
    private const val PAUSE = 180L
}

/** Вечерний режим: 0 — день, 1 — глубокий вечер. Меняется плавно, чтобы переход не был заметен. */
object Evening {
    fun level(minute: Int, from: Int, until: Int): Float {
        val day = 24 * 60
        val length = Math.floorMod(until - from, day).let { if (it == 0) day else it }.coerceAtMost(day - 60)
        // Теплеть начинает за час до вечера, полной силы достигает через час после.
        val since = Math.floorMod(minute - (from - 60), day)
        val left = length + 60 - since
        if (since >= length + 60) return 0f
        return minOf(since / 120f, left / 30f).coerceIn(0f, 1f)
    }
}
