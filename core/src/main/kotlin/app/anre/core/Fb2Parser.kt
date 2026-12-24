package app.anre.core

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Base64

internal object Fb2Parser {
    /** Рисунки уходят в [sink] сразу при чтении, поэтому иллюстрированная книга не раздувает память. */
    fun parse(file: File, sink: AssetSink): ParsedBook {
        val head = file.inputStream().use { it.readAtMost(4) }
        // В UTF-16 разметку побайтно не найти; такие файлы редки и читаются целиком.
        if (head.size >= 2 && (head[0].toInt() == 0 || head[1].toInt() == 0 || head[0].toInt() and 0xFE == 0xFE)) return parse(TextDecoder.decode(file.inputStream().use { it.readLimited(Limits.TEXT) }), sink)
        val images = HashSet<String>()
        val text = file.inputStream().buffered(64 * 1024).use { s -> Fb2Images(s) { name, data -> sink.put(name, data); images += name }.text() }
        return parse(TextDecoder.decode(text), sink, images)
    }

    /** Карточка книги по началу файла. */
    fun peek(input: InputStream): BookMeta {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var from = 0
        while (out.size() < PEEK) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            val s = String(out.toByteArray(), from, out.size() - from, Charsets.ISO_8859_1)
            val end = s.indexOf("</description>")
            if (end >= 0) {
                // Обрезка ровно по тегу: иначе половина буквы на стыке сбила бы определение кодировки.
                val doc = parseXml(TextDecoder.decode(out.toByteArray().copyOf(from + end)))
                return meta(doc.allNamed("title-info").firstOrNull())
            }
            from = maxOf(0, out.size() - 20)
        }
        return BookMeta()
    }

    private const val PEEK = 2 * 1024 * 1024

    fun parse(xml: String, sink: AssetSink, ready: Set<String> = emptySet()): ParsedBook {
        // Разборщик jsoup терпит незакрытые теги, которыми грешат самодельные FB2.
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val root = doc.children().firstOrNull { it.local() == "fictionbook" }
            ?: throw BookException(BookError.DAMAGED, "no FictionBook element")
        val info = root.child("description")?.child("title-info")
        val coverRef = info?.child("coverpage")?.child("image")?.anyHref()?.removePrefix("#")
        val images = HashSet(ready)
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

/** Отделяет текст FB2 от вложенных рисунков, читая файл один раз. */
private class Fb2Images(private val input: InputStream, private val onImage: (String, InputStream) -> Unit) {
    private val tag = "<binary".toByteArray()

    fun text(): ByteArray {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (true) {
            val b = input.read()
            if (b < 0) { out.write(tag, 0, matched); break }
            if (b == tag[matched].toInt()) { if (++matched < tag.size) continue; matched = 0; image(); continue }
            if (matched > 0) { out.write(tag, 0, matched); matched = 0 }
            // Символ, сорвавший совпадение, может сам начинать новое.
            if (b == '<'.code) matched = 1 else out.write(b)
            if (out.size() > Limits.TEXT) throw BookException(BookError.TOO_LARGE)
        }
        return out.toByteArray()
    }

    private fun image() {
        val head = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return
            if (b == '>'.code) break
            if (head.length < 1000) head.append(b.toChar())
        }
        if (head.endsWith("/")) return
        val id = Regex("""\bid\s*=\s*["']([^"']*)["']""").find(String(head.toString().toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8))?.groupValues?.get(1).orEmpty()
        val body = Until()
        if (id.isNotEmpty()) try {
            val decoded = java.io.PushbackInputStream(Base64.getMimeDecoder().wrap(body), 1)
            val first = decoded.read()
            if (first >= 0) { decoded.unread(first); onImage(id, LimitedInputStream(decoded, Limits.ASSET)) }
        } catch (e: IOException) {
            // Один испорченный рисунок не повод отказываться от книги.
        }
        while (body.read() >= 0) { /* дочитываем до закрывающего тега */ }
        while (true) { val b = input.read(); if (b < 0 || b == '>'.code) break }
    }

    private inner class Until : InputStream() {
        private var ended = false
        override fun read(): Int {
            if (ended) return -1
            val b = input.read()
            if (b < 0 || b == '<'.code) { ended = true; return -1 }
            return b
        }
    }
}

internal fun InputStream.readAtMost(n: Int): ByteArray {
    val b = ByteArray(n)
    var at = 0
    while (at < n) { val r = read(b, at, n - at); if (r < 0) break; at += r }
    return if (at == n) b else b.copyOf(at)
}
