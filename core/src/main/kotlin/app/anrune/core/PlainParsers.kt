package app.anrune.core

import java.io.ByteArrayOutputStream

internal object TxtParser {
    private val CHAPTER = Regex(
        """^\s*(?:(?:глава|часть|том|книга|chapter|part|book)\s+(?:\d+|[ivxlc]+|[а-яёa-z\-]+(?:\s+[а-яё]+)?)\s*(?:$|[.:—–\-].*)|(?:пролог|эпилог|интерлюдия|предисловие|послесловие|prologue|epilogue|interlude|foreword|afterword)\s*(?:$|[.:—–\-\d].*))""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(raw: String): ParsedBook {
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').replace('\u000C', '\n').split('\n')
        val filled = lines.filter { it.isNotBlank() }
        val blank = lines.size - filled.size
        val average = if (filled.isEmpty()) 0 else filled.sumOf { it.length } / filled.size
        // Текст с жёсткими переносами: короткие строки, абзацы разделены пустой строкой или отступом.
        val wrapped = filled.size > 5 && average in 35..90 && filled.maxOf { it.length } < 130
        val byBlank = blank * 20 > filled.size

        val paragraphs = ArrayList<String>()
        val cur = StringBuilder()
        fun flush() { cur.toString().squash().takeIf { it.isNotEmpty() }?.let(paragraphs::add); cur.setLength(0) }
        for (line in lines) {
            val indented = line.startsWith("  ") || line.startsWith("\t")
            when {
                line.isBlank() -> flush()
                !wrapped || CHAPTER.matches(line) && line.length < 100 -> { flush(); cur.append(line); flush() }
                else -> {
                    if (indented || (!byBlank && startsDialogue(line))) flush()
                    if (cur.endsWith("-") && cur.length > 1 && cur[cur.length - 2].isLetter() && line.first().isLowerCase()) cur.setLength(cur.length - 1)
                    else if (cur.isNotEmpty()) cur.append(' ')
                    cur.append(line)
                }
            }
        }
        flush()
        val headings = LinkedHashMap<Int, Int>()
        val blocks = paragraphs.mapIndexed { i, p ->
            when {
                p.length < 100 && CHAPTER.matches(p) -> { headings[i] = 1; Block(BlockType.HEADING, p) }
                p.length < 12 && p.none { it.isLetterOrDigit() } -> Block(BlockType.BREAK)
                else -> Block(BlockType.TEXT, p)
            }
        }
        return ParsedBook(BookMeta(), BookParser.splitByHeadings(blocks, headings))
    }

    private fun startsDialogue(s: String) = s.length > 1 && s[0] in "—–-" && s[1] == ' '
}

internal object Markdown {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun inline(s: String): String = esc(s)
        .replace(Regex("""`([^`]+)`"""), "<code>$1</code>")
        .replace(Regex("""!\[[^]]*]\([^)]*\)"""), "")
        .replace(Regex("""\[([^]]+)]\((https?://[^)\s"]+)[^)]*\)"""), "<a href=\"$2\">$1</a>")
        .replace(Regex("""\*\*(.+?)\*\*|(?<!\w)__(.+?)__(?!\w)""")) { "<b>${it.groupValues[1]}${it.groupValues[2]}</b>" }
        .replace(Regex("""\*(\S.*?)\*|(?<!\w)_(\S.*?)_(?!\w)""")) { "<i>${it.groupValues[1]}${it.groupValues[2]}</i>" }
        .replace(Regex("""~~(.+?)~~"""), "<s>$1</s>")

    fun toHtml(md: String): String {
        val out = StringBuilder()
        val para = ArrayList<String>()
        var code: StringBuilder? = null
        fun flush() { if (para.isNotEmpty()) out.append("<p>").append(inline(para.joinToString(" "))).append("</p>\n"); para.clear() }
        for (line in md.replace("\r\n", "\n").split('\n')) {
            val c = code
            if (line.trimStart().startsWith("```")) {
                if (c == null) { flush(); code = StringBuilder() } else { out.append("<pre>").append(esc(c.toString())).append("</pre>\n"); code = null }
                continue
            }
            if (c != null) { c.append(line).append('\n'); continue }
            val t = line.trim()
            val h = Regex("""^(#{1,6})\s+(.*?)\s*#*$""").find(t)
            val ordered = Regex("""^(\d+[.)])\s+(.*)""").find(t)
            when {
                t.isEmpty() -> flush()
                h != null -> { flush(); val n = h.groupValues[1].length; out.append("<h$n>${inline(h.groupValues[2])}</h$n>\n") }
                Regex("""^([*\-_])(\s*\1){2,}$""").matches(t) -> { flush(); out.append("<hr>\n") }
                t.startsWith(">") -> { flush(); out.append("<blockquote>${inline(t.removePrefix(">").trim())}</blockquote>\n") }
                Regex("""^[*\-+]\s+.*""").matches(t) -> { flush(); out.append("<ul><li>${inline(t.drop(1).trim())}</li></ul>\n") }
                ordered != null -> { flush(); out.append("<p>${ordered.groupValues[1]} ${inline(ordered.groupValues[2])}</p>\n") }
                else -> para += t
            }
        }
        flush()
        code?.let { out.append("<pre>").append(esc(it.toString())).append("</pre>") }
        return out.toString()
    }
}

internal object RtfParser {
    private val SKIP = setOf(
        "fonttbl", "colortbl", "stylesheet", "info", "pict", "header", "footer", "headerl", "headerr", "footerl", "footerr",
        "listtable", "listoverridetable", "generator", "themedata", "object", "fldinst", "xmlnstbl", "rsidtbl", "datastore",
    )
    private class State(var skip: Boolean = false, var bold: Boolean = false, var italic: Boolean = false, var uc: Int = 1, var outline: Int? = null) {
        fun copy() = State(skip, bold, italic, uc, outline)
    }

    fun parse(bytes: ByteArray): ParsedBook {
        val s = String(bytes, Charsets.ISO_8859_1)
        var charset = charset("windows-1251")
        val blocks = ArrayList<Block>()
        val headings = LinkedHashMap<Int, Int>()
        val text = RichText()
        val pending = ByteArrayOutputStream()
        val stack = ArrayList<State>()
        var st = State()
        var i = 0
        var skipChars = 0

        fun emit(t: String) {
            if (st.skip) return
            val a = text.length
            text.append(t)
            if (st.bold) text.mark(a, text.length, MarkKind.BOLD, null)
            if (st.italic) text.mark(a, text.length, MarkKind.ITALIC, null)
        }
        fun flushBytes() { if (pending.size() > 0) { emit(String(pending.toByteArray(), charset)); pending.reset() } }
        fun paragraph() {
            val level = st.outline
            text.take(if (level != null) BlockType.HEADING else BlockType.TEXT)?.let { if (level != null) headings[blocks.size] = level + 1; blocks += it }
        }

        while (i < s.length) {
            when (val c = s[i]) {
                '{' -> { flushBytes(); stack += st; st = st.copy(); i++ }
                '}' -> { flushBytes(); st = stack.removeLastOrNull() ?: st; i++ }
                '\r', '\n' -> i++
                '\\' -> {
                    val n = s.getOrNull(i + 1) ?: break
                    when {
                        n == '\'' -> {
                            val b = s.substring(minOf(i + 2, s.length), minOf(i + 4, s.length)).toIntOrNull(16)
                            if (skipChars > 0) skipChars-- else if (b != null) pending.write(b)
                            i += 4
                        }
                        n.isLetter() -> {
                            flushBytes()
                            var j = i + 1
                            while (j < s.length && s[j] in 'a'..'z' || j < s.length && s[j] in 'A'..'Z') j++
                            val word = s.substring(i + 1, j)
                            val numStart = j
                            if (j < s.length && s[j] == '-') j++
                            while (j < s.length && s[j].isDigit()) j++
                            val num = s.substring(numStart, j).toIntOrNull()
                            if (j < s.length && s[j] == ' ') j++
                            i = j
                            when (word) {
                                "ansicpg" -> num?.let { runCatching { charset = charset("windows-$it") } }
                                "par", "sect", "page" -> if (!st.skip) paragraph()
                                "pard" -> st.outline = null
                                "outlinelevel" -> st.outline = num?.takeIf { it < 6 }
                                "line" -> if (!st.skip) text.newline()
                                "tab", "cell" -> emit(" ")
                                "b" -> st.bold = num != 0
                                "i" -> st.italic = num != 0
                                "plain" -> { st.bold = false; st.italic = false }
                                "uc" -> st.uc = num ?: 1
                                "u" -> if (num != null) { emit((num and 0xFFFF).toChar().toString()); skipChars = st.uc }
                                "emdash" -> emit("—"); "endash" -> emit("–")
                                "lquote" -> emit("‘"); "rquote" -> emit("’")
                                "ldblquote" -> emit("“"); "rdblquote" -> emit("”")
                                "bin" -> i += (num ?: 0).coerceAtLeast(0)
                                in SKIP -> st.skip = true
                            }
                        }
                        n == '*' -> { st.skip = true; i += 2 }
                        n == '~' -> { flushBytes(); emit("\u00A0"); i += 2 }
                        n == '\\' || n == '{' || n == '}' -> { pending.write(n.code); i += 2 }
                        n == '\n' || n == '\r' -> { flushBytes(); if (!st.skip) paragraph(); i += 2 }
                        else -> i += 2
                    }
                }
                else -> { if (skipChars > 0) skipChars-- else pending.write(c.code); i++ }
            }
        }
        flushBytes()
        paragraph()
        val chapters = if (headings.isNotEmpty()) BookParser.splitByHeadings(blocks, headings)
        else TxtParser.parse(blocks.joinToString("\n\n") { it.text }).chapters.takeIf { it.size > 1 } ?: listOf(Chapter("", 0, blocks))
        return ParsedBook(BookMeta(), chapters)
    }
}
