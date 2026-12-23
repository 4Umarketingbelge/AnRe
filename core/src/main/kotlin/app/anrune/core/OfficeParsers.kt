package app.anrune.core

import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

internal class DocxParser(private val zip: SafeZip, private val sink: AssetSink) {
    private val rels = zip.text("word/_rels/document.xml.rels")?.let(::parseXml)?.allNamed("relationship")
        ?.associate { it.attr("Id") to it.attr("Target") }.orEmpty()
    private val headingStyles: Map<String, Int> = zip.text("word/styles.xml")?.let(::parseXml)?.allNamed("style")?.mapNotNull { s ->
        val outline = s.allNamed("outlinelvl").firstOrNull()?.attr("w:val")?.toIntOrNull()?.plus(1)
        val byName = Regex("""(?:heading|заголовок) (\d)""").find(s.child("name")?.attr("w:val").orEmpty().lowercase())?.groupValues?.get(1)?.toInt()
        (outline ?: byName)?.let { s.attr("w:styleId") to it }
    }?.toMap().orEmpty()

    private val blocks = ArrayList<Block>()
    private val headings = LinkedHashMap<Int, Int>()
    private val text = RichText()

    fun parse(): ParsedBook {
        val body = parseXml(zip.text("word/document.xml")!!).allNamed("body").firstOrNull() ?: throw BookException(BookError.DAMAGED)
        body(body)
        val notes = HashMap<String, String>()
        for (kind in listOf("footnote", "endnote")) zip.text("word/${kind}s.xml")?.let(::parseXml)?.allNamed(kind)?.forEach {
            notes["#$kind-${it.attr("w:id")}"] = it.allNamed("p").joinToString("\n") { p -> p.allNamed("t").joinToString("") { t -> t.wholeText() } }.trim()
        }
        val core = zip.text("docProps/core.xml")?.let(::parseXml)
        fun prop(n: String) = core?.allNamed(n)?.firstOrNull()?.text().orEmpty()
        return ParsedBook(
            BookMeta(prop("title"), prop("creator"), language = prop("language"), annotation = prop("description"), genre = prop("subject")),
            BookParser.splitByHeadings(blocks, headings).ifEmpty { listOf(Chapter("", 0, blocks)) }, notes,
        )
    }

    private fun body(e: Element) {
        for (c in e.children()) when (c.local()) {
            "p" -> paragraph(c)
            "tbl" -> blocks += HtmlBlocks.tableBlock(c.childrenNamed("tr").map { r ->
                r.childrenNamed("tc").map { tc -> tc.allNamed("p").joinToString(" ") { p -> p.allNamed("t").joinToString("") { it.wholeText() } }.trim() }
            })
            "sdt", "sdtcontent", "ins", "customxml" -> body(c)
        }
    }

    private fun paragraph(p: Element) {
        val props = p.child("ppr")
        val level = props?.child("outlinelvl")?.attr("w:val")?.toIntOrNull()?.plus(1)
            ?: headingStyles[props?.child("pstyle")?.attr("w:val")]
        if (props?.child("numpr") != null && level == null) text.append("• ")
        val isHeading = level != null && level in 1..6
        val type = when {
            isHeading -> BlockType.HEADING
            props?.child("numpr") != null -> BlockType.LIST
            else -> BlockType.TEXT
        }
        runs(p, type)
        text.take(type)?.let {
            if (isHeading) headings[blocks.size] = level!!
            blocks += it
        }
    }

    private fun runs(e: Element, type: BlockType) {
        for (c in e.children()) when (c.local()) {
            "r" -> run(c, type)
            "hyperlink" -> {
                val target = rels[c.attr("r:id")]
                if (target?.startsWith("http") == true) text.marked(MarkKind.LINK, target) { runs(c, type) } else runs(c, type)
            }
            "ins", "smarttag", "sdt", "sdtcontent" -> runs(c, type)
        }
    }

    private fun run(r: Element, type: BlockType) {
        val p = r.child("rpr")
        fun on(name: String) = p?.child(name)?.let { it.attr("w:val") !in setOf("0", "false", "none") } == true
        val start = text.length
        for (c in r.children()) when (c.local()) {
            "t" -> text.append(c.wholeText())
            "tab" -> text.append(" ")
            "br", "cr" -> if (c.attr("w:type") != "page") text.newline()
            "footnotereference", "endnotereference" -> {
                val kind = c.local().removeSuffix("reference")
                text.marked(MarkKind.NOTE, "#$kind-${c.attr("w:id")}") { text.append("[${c.attr("w:id")}]") }
            }
            "drawing", "pict" -> {
                val id = c.allNamed("blip").firstOrNull()?.attr("r:embed") ?: c.allNamed("imagedata").firstOrNull()?.attr("r:id")
                val path = rels[id]?.let { resolvePath("word/document.xml", it) }
                if (path != null && path in zip) {
                    text.take(type)?.let(blocks::add)
                    zip.open(path, Limits.ASSET)?.use { sink.put(path, it) }
                    blocks += Block(BlockType.IMAGE, ref = path)
                }
            }
        }
        val end = text.length
        if (start <= end) {
            if (on("b")) text.mark(start, end, MarkKind.BOLD, null)
            if (on("i")) text.mark(start, end, MarkKind.ITALIC, null)
            if (on("u")) text.mark(start, end, MarkKind.UNDERLINE, null)
            if (on("strike")) text.mark(start, end, MarkKind.STRIKE, null)
        }
    }
}

internal class OdtParser(private val zip: SafeZip, private val sink: AssetSink) {
    private val blocks = ArrayList<Block>()
    private val headings = LinkedHashMap<Int, Int>()
    private val notes = HashMap<String, String>()
    private val text = RichText()
    private val bold = HashSet<String>()
    private val italic = HashSet<String>()

    fun parse(): ParsedBook {
        val doc = parseXml(zip.text("content.xml") ?: throw BookException(BookError.DAMAGED))
        doc.allNamed("style").forEach { s ->
            val p = s.child("text-properties") ?: return@forEach
            if (p.attr("fo:font-weight") == "bold") bold += s.attr("style:name")
            if (p.attr("fo:font-style") == "italic") italic += s.attr("style:name")
        }
        val body = doc.allNamed("text").firstOrNull { it.tagName() == "office:text" } ?: throw BookException(BookError.DAMAGED)
        walk(body, BlockType.TEXT)
        val meta = zip.text("meta.xml")?.let(::parseXml)
        fun prop(n: String) = meta?.allNamed(n)?.firstOrNull()?.text().orEmpty()
        return ParsedBook(
            BookMeta(prop("title"), prop("initial-creator").ifEmpty { prop("creator") }, language = prop("language")),
            BookParser.splitByHeadings(blocks, headings).ifEmpty { listOf(Chapter("", 0, blocks)) }, notes,
        )
    }

    private fun walk(e: Element, type: BlockType) {
        for (c in e.children()) when (c.local()) {
            "h" -> { val at = blocks.size; emit(c, BlockType.HEADING); if (blocks.size > at) headings[at] = c.attr("text:outline-level").toIntOrNull() ?: 1 }
            "p" -> emit(c, type)
            "list-item" -> { text.append("• "); walk(c, BlockType.LIST); text.take(BlockType.LIST) }
            "table" -> blocks += HtmlBlocks.tableBlock(c.allNamed("table-row").map { r -> r.childrenNamed("table-cell").map { it.text() } })
            "tracked-changes", "sequence-decls", "forms" -> {}
            else -> walk(c, type)
        }
    }

    private fun emit(e: Element, type: BlockType) { inline(e, type); text.take(type)?.let(blocks::add) }

    private fun inline(e: Element, type: BlockType) {
        for (n in e.childNodes()) when (n) {
            is TextNode -> text.append(n.wholeText)
            is Element -> when (n.local()) {
                "s", "tab" -> text.append(" ")
                "line-break" -> text.newline()
                "span" -> {
                    val start = text.length
                    inline(n, type)
                    val style = n.attr("text:style-name")
                    if (style in bold) text.mark(start, text.length, MarkKind.BOLD, null)
                    if (style in italic) text.mark(start, text.length, MarkKind.ITALIC, null)
                }
                "note" -> {
                    val key = "#note-${notes.size + 1}"
                    notes[key] = n.allNamed("note-body").firstOrNull()?.text().orEmpty()
                    text.marked(MarkKind.NOTE, key) { text.append("[${n.allNamed("note-citation").firstOrNull()?.text().orEmpty()}]") }
                }
                "image" -> {
                    val path = n.anyHref()
                    if (path in zip) {
                        text.take(type)?.let(blocks::add)
                        zip.open(path, Limits.ASSET)?.use { sink.put(path, it) }
                        blocks += Block(BlockType.IMAGE, ref = path)
                    }
                }
                else -> inline(n, type)
            }
        }
    }
}
