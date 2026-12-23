package app.anrune.core

import kotlinx.serialization.Serializable

@Serializable
data class ReplaceRule(val from: String, val to: String, val caseSensitive: Boolean = true, val inflect: Boolean = true)

/** Текст для показа и таблица соответствия: позиции и заметки хранятся по исходному тексту. */
class DisplayText(val text: String, private val edits: List<Edit>) {
    data class Edit(val rawStart: Int, val rawEnd: Int, val start: Int, val end: Int)

    fun toRaw(pos: Int): Int = map(pos, { it.start }, { it.end }, { it.rawStart }, { it.rawEnd })
    fun toDisplay(pos: Int): Int = map(pos, { it.rawStart }, { it.rawEnd }, { it.start }, { it.end })

    private inline fun map(pos: Int, a: (Edit) -> Int, b: (Edit) -> Int, toA: (Edit) -> Int, toB: (Edit) -> Int): Int {
        var shift = 0
        for (e in edits) {
            if (pos <= a(e)) break
            if (pos < b(e)) return (toA(e) + pos - a(e)).coerceAtMost(toB(e))
            shift = toB(e) - b(e)
        }
        return pos + shift
    }

    fun marks(raw: List<Mark>): List<Mark> =
        if (edits.isEmpty()) raw else raw.map { it.copy(start = toDisplay(it.start), end = toDisplay(it.end)) }
}

class Replacer(rules: List<ReplaceRule>) {
    private class Compiled(val rule: ReplaceRule, val regex: Regex, val toStem: String)

    private val compiled = rules.filter { it.from.isNotBlank() }.sortedByDescending { it.from.length }.map { r ->
        val opts = if (r.caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
        val from = r.from.trim()
        if (r.inflect && from.last().isLetter()) {
            Compiled(r, Regex("$LEFT${Regex.escape(from.dropEnding())}($ENDINGS)?$RIGHT", opts), r.to.trim().dropEnding())
        } else Compiled(r, Regex(LEFT + Regex.escape(from) + RIGHT, opts), "")
    }
    val isEmpty get() = compiled.isEmpty()

    fun apply(raw: String): DisplayText {
        if (compiled.isEmpty()) return DisplayText(raw, emptyList())
        val found = ArrayList<Pair<IntRange, String>>()
        for (c in compiled) for (m in c.regex.findAll(raw)) {
            if (found.any { it.first.first <= m.range.last && m.range.first <= it.first.last }) continue
            val from = c.rule.from.trim()
            val to = c.rule.to.trim()
            val out = when {
                !c.rule.inflect || !from.last().isLetter() || m.value.equals(from, true) -> to
                else -> c.toStem + m.groupValues[1]
            }
            found += m.range to if (!c.rule.caseSensitive && m.value.first().isUpperCase()) out.replaceFirstChar { it.uppercaseChar() } else out
        }
        if (found.isEmpty()) return DisplayText(raw, emptyList())
        found.sortBy { it.first.first }
        val sb = StringBuilder()
        val edits = ArrayList<DisplayText.Edit>()
        var pos = 0
        for ((r, out) in found) {
            sb.append(raw, pos, r.first)
            edits += DisplayText.Edit(r.first, r.last + 1, sb.length, sb.length + out.length)
            sb.append(out)
            pos = r.last + 1
        }
        sb.append(raw, pos, raw.length)
        return DisplayText(sb.toString(), edits)
    }

    private fun String.dropEnding() = if (length > 2 && last().lowercaseChar() in "аяоеыийьую") dropLast(1) else this

    companion object {
        private const val LEFT = """(?<![\p{L}\p{N}])"""
        private const val RIGHT = """(?![\p{L}\p{N}])"""
        private const val ENDINGS = "ами|ями|ого|его|ому|ему|ыми|ими|ой|ей|ою|ею|ом|ем|ём|ов|ев|ам|ям|ах|ях|ым|им|ых|их|ую|юю|ая|яя|ое|ее|ые|ие|ый|ий|а|я|у|ю|е|ы|и|о|ь|й"

        /** Строки вида «Снегг=Снейп». */
        fun parseRules(text: String): List<ReplaceRule> = text.lines().mapNotNull { line ->
            val (a, b) = line.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            if (a.isBlank()) null else ReplaceRule(a.trim(), b.trim())
        }
    }
}

@Serializable
enum class CleanRule { EMPTY_LINES, REPEATED_HEADINGS, LINKS, ADS, TECHNICAL, TRANSLATOR_NOTES, READER_ADDRESS }

/** Находит лишние абзацы. Текст не меняется: блоки только скрываются при показе. */
object Cleaner {
    private val url = Regex("""(https?://|www\.)\S+""", RegexOption.IGNORE_CASE)
    private val ads = Regex("""(реклама|промокод|скидк[аи] по|подпис(ывайтесь|аться) на (наш|мой|канал|телеграм)|наш (канал|паблик|телеграм)|поддержать автора|boosty|patreon|читайте (также|продолжение) на)""", RegexOption.IGNORE_CASE)
    private val technical = Regex("""(файл (скачан|загружен)|скачано с|спасибо,? что скачали|конвертир|конец ознакомительного|приятного чтения|оставить отзыв|все книги автора|библиотек[аеи] .{0,40}\.(ru|org|net|com))""", RegexOption.IGNORE_CASE)
    private val translator = Regex("""^\W*(прим(\.|ечани[ея]) ?(пер(\.|евод)|от пер)|п/п|от переводчика|t/?n\b|translator'?s? note)""", RegexOption.IGNORE_CASE)
    private val reader = Regex("""^\W*(от автора|примечани[ея] автора|прим\. ?авт|a/?n\b|author'?s? note|дорогие (читатели|друзья)|жду (ваших )?(отзывов|комментариев)|ставьте (лайк|нравится)|всем спасибо)""", RegexOption.IGNORE_CASE)

    fun hidden(chapter: Chapter, rules: Set<CleanRule>): Map<Int, CleanRule> {
        if (rules.isEmpty()) return emptyMap()
        val out = LinkedHashMap<Int, CleanRule>()
        var prev: Block? = null
        val seenHeadings = HashSet<String>()
        chapter.blocks.forEachIndexed { i, b ->
            val t = b.text.trim()
            val rule = when {
                b.type == BlockType.BREAK -> CleanRule.EMPTY_LINES.takeIf { prev == null || prev?.type == BlockType.BREAK || i == chapter.blocks.lastIndex }
                b.type == BlockType.HEADING -> CleanRule.REPEATED_HEADINGS.takeIf { !seenHeadings.add(t.lowercase()) }
                i <= 3 && t.isNotEmpty() && t.equals(chapter.title, true) -> CleanRule.REPEATED_HEADINGS.takeIf { t.lowercase() in seenHeadings }
                b.type == BlockType.IMAGE || b.type == BlockType.TABLE || t.length > 600 -> null
                translator.containsMatchIn(t) -> CleanRule.TRANSLATOR_NOTES
                reader.containsMatchIn(t) -> CleanRule.READER_ADDRESS
                technical.containsMatchIn(t) && t.length < 300 -> CleanRule.TECHNICAL
                ads.containsMatchIn(t) && t.length < 300 -> CleanRule.ADS
                url.containsMatchIn(t) && url.replace(t, "").trim().length < 40 -> CleanRule.LINKS
                else -> null
            }
            if (rule != null && rule in rules) out[i] = rule else prev = b
        }
        return out
    }
}
