package app.anrune.core

import org.jsoup.nodes.CDataNode
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/** Копит текст абзаца, схлопывая пробелы и сохраняя границы оформления. */
class RichText {
    private val sb = StringBuilder()
    private val marks = ArrayList<Mark>()
    val length get() = sb.length

    fun append(s: String) {
        for (c in s) {
            // Неразрывный пробел сохраняем, мягкий перенос убираем: переносы расставит система.
            if (c == '\u00AD' || c == '\uFEFF' || c == '\u200B') continue
            if (c == ' ' || c == '\n' || c == '\t' || c == '\r') {
                if (sb.isNotEmpty() && sb.last() != ' ' && sb.last() != '\n') sb.append(' ')
            } else sb.append(c)
        }
    }

    fun appendRaw(s: String) { sb.append(s) }

    fun newline() {
        while (sb.isNotEmpty() && sb.last() == ' ') sb.setLength(sb.length - 1)
        if (sb.isNotEmpty()) sb.append('\n')
    }

    fun endsWithNewline() = sb.isNotEmpty() && sb.last() == '\n'

    inline fun marked(kind: MarkKind, ref: String? = null, body: () -> Unit) {
        val start = length
        body()
        mark(start, length, kind, ref)
    }

    fun mark(start: Int, end: Int, kind: MarkKind, ref: String?) {
        if (end > start) marks += Mark(start, end, kind, ref)
    }

    fun take(type: BlockType): Block? {
        val end = sb.indexOfLast { !it.isWhitespace() } + 1
        val block = if (end == 0) null else Block(
            type, sb.substring(0, end),
            marks.mapNotNull { m -> m.copy(end = minOf(m.end, end)).takeIf { it.end > it.start } },
        )
        sb.setLength(0)
        marks.clear()
        return block
    }
}

/** Переводит HTML/XHTML в блоки. [resolve] превращает относительный адрес в ключ внутри книги. */
class HtmlBlocks(private val resolve: (String) -> String = { it }) {
    val blocks = ArrayList<Block>()
    /** id элемента → номер блока, с которого он начинается. */
    val ids = HashMap<String, Int>()
    /** Уровни заголовков h1–h6 по номеру блока. */
    val headings = LinkedHashMap<Int, Int>()

    private val text = RichText()

    fun convert(root: Element): HtmlBlocks {
        children(root, BlockType.TEXT, 0)
        flush(BlockType.TEXT)
        return this
    }

    private fun flush(type: BlockType) { text.take(type)?.let(blocks::add) }

    private fun children(e: Element, type: BlockType, depth: Int) = e.childNodes().forEach { node(it, type, depth + 1) }

    private fun node(n: Node, type: BlockType, depth: Int) {
        when (n) {
            is CDataNode -> text.append(n.text())
            is TextNode -> if (type == BlockType.CODE) text.appendRaw(n.wholeText) else text.append(n.wholeText)
            is Element -> if (depth > MAX_DEPTH) text.append(n.text()) else element(n, type, depth)
        }
    }

    private fun element(e: Element, type: BlockType, depth: Int) {
        val tag = e.normalName().substringAfter(':')
        if (tag in SKIP) return
        val id = e.id().ifEmpty { if (tag == "a") e.attr("name") else "" }
        if (id.isNotEmpty()) ids.putIfAbsent(id, blocks.size)
        when (tag) {
            "br" -> if (text.endsWithNewline()) flush(type) else text.newline()
            "hr" -> { flush(type); blocks += Block(BlockType.BREAK) }
            "img", "image" -> {
                val src = e.attr("src").ifEmpty { e.anyHref() }
                if (src.isNotEmpty() && !src.startsWith("data:")) {
                    flush(type)
                    blocks += Block(BlockType.IMAGE, ref = resolve(src))
                }
            }
            "b", "strong" -> text.marked(MarkKind.BOLD) { children(e, type, depth) }
            "i", "em", "cite", "dfn" -> text.marked(MarkKind.ITALIC) { children(e, type, depth) }
            "u", "ins" -> text.marked(MarkKind.UNDERLINE) { children(e, type, depth) }
            "s", "del", "strike" -> text.marked(MarkKind.STRIKE) { children(e, type, depth) }
            "sup" -> text.marked(MarkKind.SUP) { children(e, type, depth) }
            "sub" -> text.marked(MarkKind.SUB) { children(e, type, depth) }
            "code", "tt", "kbd" -> text.marked(MarkKind.CODE) { children(e, type, depth) }
            "a" -> link(e, type, depth)
            "h1", "h2", "h3", "h4", "h5", "h6" -> {
                flush(type)
                val at = blocks.size
                children(e, BlockType.HEADING, depth)
                flush(BlockType.HEADING)
                if (blocks.size > at) headings[at] = tag[1] - '0'
            }
            "table" -> table(e, type, depth)
            "blockquote" -> block(e, BlockType.QUOTE, depth, type)
            "pre" -> block(e, BlockType.CODE, depth, type)
            "li" -> {
                flush(type)
                text.append(if (e.parent()?.normalName() == "ol") "${e.elementSiblingIndex() + 1}. " else "• ")
                // Пустой пункт не должен оставить одинокий маркер.
                if (e.hasText()) { children(e, BlockType.LIST, depth); flush(BlockType.LIST) } else text.take(type)
            }
            in BLOCKS -> block(e, type, depth, type)
            else -> children(e, type, depth)
        }
    }

    private fun block(e: Element, inner: BlockType, depth: Int, outer: BlockType) {
        // <li><p>…</p></li>: маркер списка остаётся в том же абзаце.
        if (!(outer == BlockType.LIST && text.length in 1..5)) flush(outer)
        children(e, inner, depth)
        flush(inner)
    }

    private fun link(e: Element, type: BlockType, depth: Int) {
        val href = e.attr("href")
        val note = '#' in href && (
            e.attr("epub:type") == "noteref" || e.attr("role") == "doc-noteref" || NOTE_LABEL.matches(e.text().trim())
        )
        when {
            note -> text.marked(MarkKind.NOTE, resolve(href)) { children(e, type, depth) }
            href.startsWith("http://") || href.startsWith("https://") ->
                text.marked(MarkKind.LINK, href) { children(e, type, depth) }
            else -> children(e, type, depth)
        }
    }

    private fun table(e: Element, type: BlockType, depth: Int) {
        val rows = e.select("tr").map { tr ->
            tr.children().filter { it.normalName() == "td" || it.normalName() == "th" }.map { it.text() }
        }.filter { it.isNotEmpty() }
        // Таблица в одну колонку или с рисунками обычно служит вёрсткой — читаем как текст.
        if (rows.isEmpty() || rows.all { it.size < 2 } || e.selectFirst("img, table table") != null) {
            block(e, type, depth, type)
        } else {
            flush(type)
            blocks += tableBlock(rows)
        }
    }

    companion object {
        private const val MAX_DEPTH = 200
        private val NOTE_LABEL = Regex("""[\[({]?\s*(\d{1,4}|\*{1,4}|[ivx]{1,5})\s*[])}]?""")
        private val SKIP = setOf("script", "style", "head", "title", "noscript", "template", "iframe", "form", "button")
        private val BLOCKS = setOf(
            "p", "div", "section", "article", "main", "header", "footer", "aside", "body", "ul", "ol", "dl", "dt",
            "dd", "figure", "figcaption", "center", "address", "nav", "tr", "td", "th", "tbody", "thead", "details",
            "summary", "svg", "caption",
        )

        fun tableBlock(rows: List<List<String>>) =
            Block(BlockType.TABLE, rows.joinToString("\n") { it.joinToString(" | ") }, rows = rows)
    }
}

/** href с любым префиксом пространства имён: l:href, xlink:href… */
internal fun Element.anyHref(): String =
    attributes().firstOrNull { it.key == "href" || it.key.endsWith(":href") }?.value.orEmpty()

internal fun Element.local(): String = tagName().substringAfter(':').lowercase()
internal fun Element.childrenNamed(vararg names: String) = children().filter { it.local() in names }
internal fun Element.child(name: String) = children().firstOrNull { it.local() == name }
internal fun Element.allNamed(name: String): List<Element> = allElements.filter { it.local() == name }
internal fun Element.attrLocal(name: String): String =
    attributes().firstOrNull { it.key.substringAfter(':').equals(name, true) }?.value.orEmpty()
