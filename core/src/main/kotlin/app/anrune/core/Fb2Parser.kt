package app.anrune.core

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.util.Base64

internal object Fb2Parser {
    fun parse(xml: String, sink: AssetSink): ParsedBook {
        // Разборщик jsoup терпит незакрытые теги, которыми грешат самодельные FB2.
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val root = doc.children().firstOrNull { it.local() == "fictionbook" }
            ?: throw BookException(BookError.DAMAGED, "no FictionBook element")
        val info = root.child("description")?.child("title-info")
        val coverRef = info?.child("coverpage")?.child("image")?.anyHref()?.removePrefix("#")
        val images = HashSet<String>()
        root.childrenNamed("binary").forEach { b ->
            val id = b.id()
            if (id.isNotEmpty()) runCatching { Base64.getMimeDecoder().decode(b.wholeText()) }.getOrNull()
                ?.takeIf { it.isNotEmpty() }?.let { sink.put(id, ByteArrayInputStream(it)); images += id }
            b.empty()
        }
        val bodies = root.childrenNamed("body")
        val noteBodies = bodies.filter { it.attr("name").lowercase() in setOf("notes", "comments", "footnotes") }
        val notes = HashMap<String, String>()
        noteBodies.flatMap { it.allNamed("section") }.filter { it.id().isNotEmpty() }.forEach { s ->
            notes["#" + s.id()] = s.children().filter { it.local() != "title" }.joinToString("\n") { it.text() }
                .ifBlank { s.text() }
        }
        val out = ArrayList<Chapter>()
        (bodies - noteBodies.toSet()).forEach { Body(out).run(it) }
        return ParsedBook(meta(info), out, notes, coverRef?.takeIf { it in images })
    }

    private fun meta(info: Element?): BookMeta {
        if (info == null) return BookMeta()
        fun person(e: Element) = listOf("first-name", "middle-name", "last-name")
            .mapNotNull { e.child(it)?.text()?.trim()?.ifEmpty { null } }.joinToString(" ")
            .ifEmpty { e.child("nickname")?.text().orEmpty() }
        val seq = info.child("sequence")
        return BookMeta(
            title = info.child("book-title")?.text().orEmpty(),
            author = info.childrenNamed("author").map(::person).filter { it.isNotBlank() }.joinToString(", "),
            series = seq?.attr("name").orEmpty(),
            seriesIndex = seq?.attr("number")?.replace(',', '.')?.toDoubleOrNull(),
            genre = info.childrenNamed("genre").joinToString(", ") { it.text() },
            language = info.child("lang")?.text().orEmpty(),
            annotation = info.child("annotation")?.children()?.joinToString("\n") { it.text() }.orEmpty(),
            translator = info.childrenNamed("translator").joinToString(", ", transform = ::person),
        )
    }

    private class Body(private val out: MutableList<Chapter>) {
        private var blocks = ArrayList<Block>()
        private var title = ""
        private var level = 0
        private val text = RichText()

        fun run(body: Element) {
            content(body, 0)
            close()
        }

        private fun close() {
            if (blocks.isNotEmpty()) out += Chapter(title.squash().take(200), level, blocks)
            blocks = ArrayList()
            title = ""
        }

        private fun content(e: Element, depth: Int) {
            for (c in e.children()) when (c.local()) {
                "section" -> {
                    val heading = c.child("title")?.text()?.squash().orEmpty()
                    if (heading.isEmpty() && depth > 0) {
                        // Безымянная вложенная секция — сцена внутри главы.
                        if (blocks.isNotEmpty() && blocks.last().type !in setOf(BlockType.BREAK, BlockType.HEADING)) blocks += Block(BlockType.BREAK)
                        content(c, depth)
                    } else {
                        close()
                        title = heading
                        level = depth
                        content(c, if (depth < 8) depth + 1 else depth)
                    }
                }
                "title" -> {
                    if (title.isEmpty()) title = c.text()
                    c.childrenNamed("p").ifEmpty { listOf(c) }.forEach { paragraph(it, BlockType.HEADING) }
                }
                else -> block(c, BlockType.TEXT)
            }
        }

        private fun block(e: Element, type: BlockType) {
            when (e.local()) {
                "p" -> paragraph(e, type)
                "v" -> paragraph(e, BlockType.POEM)
                "subtitle" -> paragraph(e, BlockType.SUBTITLE)
                "text-author" -> paragraph(e, BlockType.QUOTE)
                "date" -> paragraph(e, type)
                "empty-line" -> if (blocks.lastOrNull()?.type != BlockType.BREAK) blocks += Block(BlockType.BREAK)
                "image" -> blocks += Block(BlockType.IMAGE, ref = e.anyHref().removePrefix("#"))
                "epigraph", "cite", "annotation" -> e.children().forEach { block(it, BlockType.QUOTE) }
                "poem", "stanza", "title" -> e.children().forEach { block(it, if (e.local() == "title") BlockType.SUBTITLE else type) }
                "table" -> blocks += HtmlBlocks.tableBlock(
                    e.childrenNamed("tr").map { tr -> tr.childrenNamed("td", "th").map { it.text() } },
                )
                else -> if (e.hasText()) paragraph(e, type)
            }
        }

        private fun paragraph(e: Element, type: BlockType) {
            inline(e, type)
            text.take(type)?.let(blocks::add)
        }

        private fun inline(e: Element, type: BlockType) {
            for (n in e.childNodes()) when (n) {
                is TextNode -> text.append(n.wholeText)
                is Element -> when (n.local()) {
                    "strong" -> text.marked(MarkKind.BOLD) { inline(n, type) }
                    "emphasis" -> text.marked(MarkKind.ITALIC) { inline(n, type) }
                    "strikethrough" -> text.marked(MarkKind.STRIKE) { inline(n, type) }
                    "sup" -> text.marked(MarkKind.SUP) { inline(n, type) }
                    "sub" -> text.marked(MarkKind.SUB) { inline(n, type) }
                    "code" -> text.marked(MarkKind.CODE) { inline(n, type) }
                    "a" -> {
                        val href = n.anyHref()
                        when {
                            href.startsWith("#") -> text.marked(MarkKind.NOTE, href) { inline(n, type) }
                            href.startsWith("http") -> text.marked(MarkKind.LINK, href) { inline(n, type) }
                            else -> inline(n, type)
                        }
                    }
                    "image" -> {
                        text.take(type)?.let(blocks::add)
                        blocks += Block(BlockType.IMAGE, ref = n.anyHref().removePrefix("#"))
                    }
                    // Незакрытый <p>: следующий абзац оказался внутри предыдущего.
                    "p", "empty-line", "subtitle", "section", "poem", "cite" -> {
                        text.take(type)?.let(blocks::add)
                        if (n.local() == "section") content(n, 1) else block(n, type)
                    }
                    else -> inline(n, type)
                }
            }
        }
    }
}
