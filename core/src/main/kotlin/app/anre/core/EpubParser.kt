package app.anre.core

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.net.URLDecoder

internal fun parseXml(s: String): Document = Jsoup.parse(s, "", Parser.xmlParser())

/** Путь внутри архива относительно файла [base]; фрагмент после # сохраняется. */
internal fun resolvePath(base: String, href: String): String {
    val frag = href.substringAfter('#', "")
    val path = href.substringBefore('#').substringBefore('?').let {
        runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrDefault(it)
    }
    val full = when {
        path.isEmpty() -> base
        path.startsWith("/") -> path.drop(1)
        else -> base.substringBeforeLast('/', "") + "/" + path
    }
    val parts = ArrayList<String>()
    for (p in full.split('/')) when (p) {
        "", "." -> {}
        ".." -> parts.removeLastOrNull()
        else -> parts += p
    }
    return parts.joinToString("/") + if (frag.isEmpty()) "" else "#$frag"
}

internal class EpubParser(private val zip: ZipSource, private val sink: AssetSink = AssetSink { _, _ -> }) {
    private data class Item(val path: String, val type: String, val props: String)
    private data class TocEntry(val target: String, val title: String, val level: Int)

    /** Только карточка книги: главы не читаются. */
    fun peek(): BookMeta {
        checkDrm()
        return meta(parseXml(zip.text(opfPath())!!))
    }

    private fun opfPath(): String {
        val container = parseXml(zip.text("META-INF/container.xml") ?: throw BookException(BookError.DAMAGED))
        return container.allNamed("rootfile").firstOrNull()?.attr("full-path")?.takeIf { it in zip }
            ?: zip.names.firstOrNull { it.endsWith(".opf", true) }
            ?: throw BookException(BookError.DAMAGED, "no OPF")
    }

    fun parse(): ParsedBook {
        checkDrm()
        val opfPath = opfPath()
        val opf = parseXml(zip.text(opfPath)!!)
        val manifest = opf.allNamed("item").associate {
            it.id() to Item(resolvePath(opfPath, it.attr("href")), it.attr("media-type"), it.attr("properties"))
        }
        val spine = opf.allNamed("itemref").mapNotNull { manifest[it.attr("idref")] }.distinctBy { it.path }
            .filter { it.path in zip && "nav" !in it.props.split(' ') }
            .ifEmpty { manifest.values.filter { "html" in it.type && it.path in zip } }

        val toc = toc(manifest, opf)
        val docs = spine.map { item ->
            val conv = HtmlBlocks { href -> if ("://" in href) href else resolvePath(item.path, href) }
            conv.convert(Jsoup.parse(zip.text(item.path)!!).body())
            item.path to conv
        }
        val byPath = docs.toMap()
        val notes = HashMap<String, String>()
        docs.flatMap { it.second.blocks }.flatMap { it.marks }.filter { it.kind == MarkKind.NOTE }.mapNotNull { it.ref }.distinct().forEach { ref ->
            val target = byPath[ref.substringBefore('#')] ?: return@forEach
            val at = target.ids[ref.substringAfter('#')] ?: return@forEach
            target.blocks.getOrNull(at)?.let { notes[ref] = it.text }
        }

        val chapters = ArrayList<Chapter>()
        for ((path, conv) in docs) {
            val here = toc.filter { it.target.substringBefore('#') == path }
            val starts = here.mapNotNull { t ->
                val frag = t.target.substringAfter('#', "")
                val at = if (frag.isEmpty()) 0 else conv.ids[frag] ?: return@mapNotNull null
                Triple(at, t.title, t.level)
            }.distinctBy { it.first }.sortedBy { it.first }
            when {
                starts.isNotEmpty() -> chapters += BookParser.cut(conv.blocks, starts)
                toc.isEmpty() -> chapters += BookParser.splitByHeadings(conv.blocks, conv.headings)
                // Файл без записи в оглавлении: заголовок берём из самого текста.
                else -> chapters += Chapter(conv.headings.keys.firstOrNull()?.let { conv.blocks[it].text.squash() }.orEmpty(), 0, conv.blocks)
            }
        }

        val cover = cover(opf, manifest)
        val used = chapters.flatMap { c -> c.blocks.mapNotNull { b -> b.ref.takeIf { b.type == BlockType.IMAGE } } }.toSet() + setOfNotNull(cover)
        used.filter { it in zip }.forEach { p -> zip.open(p, Limits.ASSET)?.use { sink.put(p, it) } }
        return ParsedBook(meta(opf), chapters, notes, cover)
    }

    private fun checkDrm() {
        if ("META-INF/rights.xml" in zip || "META-INF/license.lcpl" in zip) throw BookException(BookError.DRM)
        val enc = zip.text("META-INF/encryption.xml") ?: return
        // Обфускация шрифтов чтению не мешает.
        val onlyFonts = parseXml(enc).allNamed("encryptionmethod")
            .all { m -> m.attr("Algorithm").lowercase().let { "font" in it || "obfuscation" in it } }
        if (!onlyFonts) throw BookException(BookError.DRM)
    }

    private fun toc(manifest: Map<String, Item>, opf: Document): List<TocEntry> {
        val out = ArrayList<TocEntry>()
        manifest.values.firstOrNull { "nav" in it.props.split(' ') }?.let { nav ->
            val doc = Jsoup.parse(zip.text(nav.path) ?: return@let)
            val root = doc.select("nav").firstOrNull { it.attr("epub:type") == "toc" } ?: doc.selectFirst("nav") ?: return@let
            for (a in root.select("a[href]")) {
                val level = a.parents().takeWhile { it !== root }.count { it.normalName() == "ol" } - 1
                out += TocEntry(resolvePath(nav.path, a.attr("href")), a.text(), level.coerceAtLeast(0))
            }
        }
        if (out.isNotEmpty()) return out
        val ncx = opf.allNamed("spine").firstOrNull()?.attr("toc")?.let(manifest::get)
            ?: manifest.values.firstOrNull { "ncx" in it.type } ?: return out
        fun walk(e: Element, level: Int) {
            for (p in e.childrenNamed("navpoint")) {
                val src = p.child("content")?.attr("src").orEmpty()
                if (src.isNotEmpty()) out += TocEntry(resolvePath(ncx.path, src), p.child("navlabel")?.text().orEmpty(), level)
                walk(p, level + 1)
            }
        }
        zip.text(ncx.path)?.let { x -> parseXml(x).allNamed("navmap").firstOrNull()?.let { walk(it, 0) } }
        return out
    }

    private fun cover(opf: Document, manifest: Map<String, Item>): String? {
        val id = opf.allNamed("meta").firstOrNull { it.attr("name") == "cover" }?.attr("content")
        val item = manifest.values.firstOrNull { "cover-image" in it.props } ?: manifest[id]
            ?: manifest.entries.firstOrNull { "cover" in it.key.lowercase() && it.value.type.startsWith("image/") }?.value
        return item?.path?.takeIf { it in zip && item.type.startsWith("image/") }
    }

    /** Викитека пишет в имя автора его роль и годы жизни. */
    private val ROLE = Regex("""^авторъ? | \(\d{4}[—–-]\d{4}\)$""")

    private fun meta(opf: Document): BookMeta {
        fun all(name: String) = opf.allNamed(name).filter { it.tagName().startsWith("dc:", true) }.map { it.text() }.filter { it.isNotBlank() }
        fun named(name: String) = opf.allNamed("meta").firstOrNull { it.attr("name") == name }?.attr("content")
        fun prop(name: String) = opf.allNamed("meta").firstOrNull { it.attr("property") == name }?.text()
        return BookMeta(
            title = all("title").firstOrNull().orEmpty(),
            author = all("creator").joinToString(", ") { it.replace(ROLE, "") },
            series = named("calibre:series") ?: prop("belongs-to-collection").orEmpty(),
            seriesIndex = (named("calibre:series_index") ?: prop("group-position"))?.toDoubleOrNull(),
            genre = all("subject").joinToString(", "),
            language = all("language").firstOrNull().orEmpty(),
            annotation = Jsoup.parse(all("description").firstOrNull().orEmpty()).text(),
        )
    }
}
