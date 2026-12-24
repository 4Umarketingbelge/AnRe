package app.anre.core

import app.anre.core.TextDecoder.startsWith
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.File

object BookParser {
    val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    private val BOOK_EXT = setOf(
        "fb2", "epub", "txt", "pdf", "docx", "html", "htm", "xhtml", "md", "markdown", "rtf", "odt", "cbz",
        "doc", "mobi", "azw", "azw3", "prc", "djvu", "djv", "cbr",
    )
    val IMPORT_EXT = BOOK_EXT + "zip"

    fun extension(name: String) = name.substringAfterLast('.', "").lowercase()

    /** Формат определяется по содержимому; имя помогает только там, где сигнатуры нет. */
    fun detect(file: File, name: String): BookFormat =
        detect(file.inputStream().use { it.readAtMost(4096) }, name) { SafeZip(file).use(::detectZip) }

    internal fun detect(head: ByteArray, name: String, zip: () -> BookFormat): BookFormat {
        if (head.isEmpty()) throw BookException(BookError.EMPTY)
        val ext = extension(name)
        fun has(s: String, at: Int = 0) = head.size >= at + s.length && s.indices.all { head[at + it].toInt() == s[it].code }
        return when {
            String(head, 0, minOf(1024, head.size), Charsets.ISO_8859_1).contains("%PDF-") -> BookFormat.PDF
            has("PK") -> zip()
            has("Rar!") -> BookFormat.CBR
            has("AT&T") -> BookFormat.DJVU
            has("{\\rtf") -> BookFormat.RTF
            has("BOOKMOBI", 60) -> BookFormat.MOBI
            head.startsWith(0xD0, 0xCF, 0x11, 0xE0) -> BookFormat.DOC
            else -> {
                val text = TextDecoder.decode(head).trimStart().lowercase()
                when {
                    "<fictionbook" in text || ext == "fb2" -> BookFormat.FB2
                    text.startsWith("<!doctype html") || "<html" in text || ext in setOf("html", "htm", "xhtml") -> BookFormat.HTML
                    ext in setOf("md", "markdown") -> BookFormat.MARKDOWN
                    ext == "txt" || looksLikeText(TextDecoder.decode(head)) -> BookFormat.TXT
                    else -> BookFormat.UNKNOWN
                }
            }
        }
    }

    private fun looksLikeText(s: String) = s.count { it < ' ' && it !in "\n\r\t\u000C" } * 50 < s.length

    internal fun detectZip(zip: ZipSource): BookFormat {
        val mime = if ("mimetype" in zip) zip.bytes("mimetype", 1024)?.decodeToString().orEmpty() else ""
        return when {
            "META-INF/container.xml" in zip && "opendocument" !in mime -> BookFormat.EPUB
            "word/document.xml" in zip -> BookFormat.DOCX
            "opendocument.text" in mime -> BookFormat.ODT
            innerBooks(zip).isNotEmpty() -> BookFormat.ARCHIVE
            zip.names.any { extension(it) in IMAGE_EXT } -> BookFormat.CBZ
            else -> BookFormat.UNKNOWN
        }
    }

    internal fun innerBooks(zip: ZipSource) =
        zip.names.filter { extension(it) in BOOK_EXT && !it.startsWith("__MACOSX") && !it.substringAfterLast('/').startsWith(".") }

    /** Распаковывает книги из обычного ZIP (в том числе .fb2.zip) по одной. */
    fun extractArchive(file: File, tempDir: File, onBook: (name: String, book: File) -> Unit) = SafeZip(file, Limits.FILE).use { zip ->
        for (name in innerBooks(zip)) {
            val temp = File.createTempFile("inner", ".book", tempDir)
            try {
                zip.open(name, Limits.UNPACKED)?.use { s -> temp.outputStream().use { s.copyTo(it) } }
                onBook(name.substringAfterLast('/'), temp)
            } finally {
                temp.delete()
            }
        }
    }

    /** Разбирает текстовую книгу. Для PDF, DJVU и комиксов возвращает только название. */
    fun parse(file: File, name: String, format: BookFormat = detect(file, name), sink: AssetSink = AssetSink { _, _ -> }): ParsedBook {
        if (!format.supported || format == BookFormat.ARCHIVE) throw BookException(BookError.UNSUPPORTED, format.label)
        if (!format.isPaged && format != BookFormat.FB2 && format !in ZIPPED && format != BookFormat.MOBI && file.length() > Limits.TEXT) throw BookException(BookError.TOO_LARGE)
        fun read() = when (format) {
            BookFormat.FB2 -> Fb2Parser.parse(file, sink)
            BookFormat.EPUB -> SafeZip(file).use { EpubParser(it, sink).parse() }
            BookFormat.DOCX -> SafeZip(file).use { DocxParser(it, sink).parse() }
            BookFormat.ODT -> SafeZip(file).use { OdtParser(it, sink).parse() }
            BookFormat.HTML -> html(Jsoup.parse(text(file)))
            BookFormat.MARKDOWN -> html(Jsoup.parse(Markdown.toHtml(text(file))))
            BookFormat.RTF -> RtfParser.parse(file.readBytes())
            BookFormat.MOBI -> java.nio.channels.FileChannel.open(file.toPath()).use { MobiParser(it, sink).parse() }
            BookFormat.TXT -> TxtParser.parse(text(file))
            else -> ParsedBook(BookMeta(), emptyList())
        }
        val raw = try {
            // Самодельные файлы бывают с тысячами вложенных незакрытых тегов: обычного стека не хватает.
            try { read() } catch (e: StackOverflowError) { onDeepStack(::read) }
        } catch (e: BookException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw BookException(BookError.TOO_LARGE, "out of memory", e)
        } catch (e: StackOverflowError) {
            throw BookException(BookError.DAMAGED, "nested too deep", e)
        } catch (e: Exception) {
            throw BookException(BookError.DAMAGED, e.message ?: e.javaClass.simpleName, e)
        }
        val chapters = if (format.isPaged) emptyList() else splitHuge(raw.chapters.filter { it.blocks.isNotEmpty() })
        if (!format.isPaged && chapters.isEmpty()) throw BookException(BookError.EMPTY)
        val meta = raw.meta.copy(
            title = raw.meta.title.squash().ifEmpty { titleFromName(name) },
            author = raw.meta.author.squash(),
            language = raw.meta.language.trim().take(2).lowercase(),
        )
        return raw.copy(meta = meta, chapters = chapters)
    }

    private fun <T> onDeepStack(block: () -> T): T {
        var result: Result<T>? = null
        Thread(null, { result = runCatching(block) }, "deep-parse", 64L * 1024 * 1024).apply { start(); join() }
        return result!!.getOrThrow()
    }

    private val ZIPPED = setOf(BookFormat.EPUB, BookFormat.DOCX, BookFormat.ODT)
    private fun text(file: File) = TextDecoder.decode(file.readBytes())

    fun titleFromName(name: String): String {
        var s = name.substringAfterLast('/')
        while (extension(s) in IMPORT_EXT) s = s.substringBeforeLast('.')
        return s.replace('_', ' ').squash().ifEmpty { name }
    }

    private fun html(doc: Document): ParsedBook {
        fun meta(key: String) = doc.selectFirst("meta[name=$key], meta[property=$key]")?.attr("content").orEmpty()
        val root = articleRoot(doc)
        val conv = HtmlBlocks().convert(root)
        val notes = HashMap<String, String>()
        conv.blocks.flatMap { it.marks }.filter { it.kind == MarkKind.NOTE }.mapNotNull { it.ref }.distinct().forEach { ref ->
            conv.ids[ref.substringAfter('#')]?.let(conv.blocks::getOrNull)?.let { notes[ref] = it.text }
        }
        // Рисунки обычной веб-страницы лежат снаружи файла, показать их нечем.
        val blocks = conv.blocks
        val chapters = splitByHeadings(blocks, conv.headings).map { c -> c.copy(blocks = c.blocks.filter { it.type != BlockType.IMAGE }) }
        return ParsedBook(
            BookMeta(
                title = meta("og:title").ifEmpty { doc.title() },
                author = meta("author"),
                language = doc.selectFirst("html")?.attr("lang").orEmpty(),
                annotation = meta("description"),
            ), chapters, notes,
        )
    }

    /** На странице сайта отбрасывает меню и подвал, если основной текст явно выделен. */
    private fun articleRoot(doc: Document): org.jsoup.nodes.Element {
        val body = doc.body()
        val all = body.text().length
        val main = doc.select("article, main, [role=main], #chapters, .userstuff").maxByOrNull { it.text().length }
        if (main != null && main.text().length * 2 > all) return main
        doc.select("nav, body > header, body > footer").remove()
        return body
    }

    fun splitByHeadings(blocks: List<Block>, headings: Map<Int, Int>): List<Chapter> {
        // Заголовок единственного верхнего уровня — это название книги, главы лежат ниже.
        val counts = headings.values.groupingBy { it }.eachCount().toSortedMap()
        val level = counts.entries.firstOrNull { it.value > 1 }?.key ?: counts.keys.firstOrNull() ?: 0
        val starts = headings.filter { it.value <= level }.keys.sorted()
        return cut(blocks, starts.map { Triple(it, blocks[it].text, 0) })
    }

    /** Режет список блоков в указанных местах: номер блока, заголовок, уровень. */
    fun cut(blocks: List<Block>, starts: List<Triple<Int, String, Int>>, leadTitle: String = ""): List<Chapter> {
        val out = ArrayList<Chapter>()
        val first = starts.firstOrNull()?.first ?: blocks.size
        if (first > 0) out += Chapter(leadTitle, 0, blocks.subList(0, first).toList())
        starts.forEachIndexed { i, (at, title, level) ->
            val end = starts.getOrNull(i + 1)?.first ?: blocks.size
            if (end > at) out += Chapter(title.squash().take(200), level, blocks.subList(at, end).toList())
        }
        return out
    }

    /** Длинный текст без деления на главы режется на части, иначе его дорого верстать. */
    private fun splitHuge(chapters: List<Chapter>): List<Chapter> = chapters.flatMap { ch ->
        if (ch.chars <= HUGE) return@flatMap listOf(ch)
        val parts = ArrayList<MutableList<Block>>().apply { add(ArrayList()) }
        var size = 0
        for (b in ch.blocks) {
            if (size > PART) { parts += ArrayList<Block>(); size = 0 }
            parts.last() += b
            size += b.text.length
        }
        parts.mapIndexed { i, p ->
            Chapter(if (i == 0) ch.title else "${ch.title} · ${i + 1}".removePrefix(" · "), ch.level, p)
        }
    }

    private const val HUGE = 200_000
    private const val PART = 60_000
}

internal fun String.squash() = trim().replace(Regex("""[\s\u00A0]+"""), " ")
