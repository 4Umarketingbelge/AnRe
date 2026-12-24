package app.anre.core

import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ParsersTest {
    private val cp1251 = charset("windows-1251")
    private val russian = "Глава 1\n\nСнег шёл весь вечер, и дорога к маяку пропала из виду.\n\nГлава 2\n\nУтром стало тихо."

    @Test fun detectsRussianEncodings() {
        for (cs in listOf("windows-1251", "KOI8-R", "IBM866", "UTF-8", "UTF-16LE", "UTF-16BE")) {
            assertEquals(russian, TextDecoder.decode(russian.toByteArray(charset(cs))), cs)
        }
    }

    @Test fun splitsTxtIntoChapters() {
        val book = parse(temp(".txt", russian.toByteArray(cp1251)), "Маяк.txt")
        assertEquals(listOf("Глава 1", "Глава 2"), book.chapters.map { it.title })
        assertEquals("Маяк", book.meta.title)
    }

    @Test fun joinsHardWrappedLines() {
        val para = "Снег шёл весь вечер, и дорога к маяку совсем про-\nпала из виду, а смотритель всё не зажигал огня и\nтолько ходил по берегу взад и вперёд до полуночи."
        val book = parse(temp(".txt", List(4) { para }.joinToString("\n\n").toByteArray()), "a.txt")
        assertEquals(4, book.chapters.single().blocks.size)
        assertTrue("пропала из виду, а смотритель" in book.chapters[0].blocks[0].text)
    }

    @Test fun parsesFb2WithNotesAndImages() {
        val assets = HashMap<String, Int>()
        val book = parse(temp(".fb2", FB2.toByteArray(cp1251)), "x.fb2") { n, s -> assets[n] = s.readBytes().size }
        assertEquals(BookMeta("Север", "Анна Рунина", "Маяки", 2.0, "sf", "ru"), book.meta)
        assertEquals(listOf("Север", "Глава 1", "Глава 2"), book.chapters.map { it.title })
        val p = book.chapters[1].blocks[1]
        assertEquals("Шёл мокрый снег[1].", p.text)
        assertEquals("мокрый", p.marks.first { it.kind == MarkKind.ITALIC }.let { p.text.substring(it.start, it.end) })
        assertEquals("Примечание о снеге.", book.notes[p.marks.first { it.kind == MarkKind.NOTE }.ref])
        assertTrue(book.chapters[1].blocks.any { it.text == "Безымянная сцена." })
        assertEquals(mapOf("c.png" to 8), assets)
        assertEquals("c.png", book.cover)
    }

    @Test fun survivesBrokenFb2() {
        val book = parse(temp(".fb2", "<FictionBook><body><section><title><p>Раз</title><p>Текст<p>Ещё</section>".toByteArray()), "x.fb2")
        val all = book.chapters.flatMap { it.blocks }.joinToString(" ") { it.text }
        assertTrue("Текст" in all && "Ещё" in all, all)
    }

    @Test fun extractsBooksFromZip() {
        val f = zip(".fb2.zip", "a.fb2" to FB2.toByteArray(cp1251), "b.txt" to "Привет, мир".toByteArray(), "readme.nfo" to ByteArray(3))
        assertEquals(BookFormat.ARCHIVE, BookParser.detect(f, "x.fb2.zip"))
        val titles = ArrayList<String>()
        BookParser.extractArchive(f, f.parentFile) { n, b -> titles += parse(b, n).meta.title }
        assertEquals(listOf("Север", "b"), titles)
    }

    private fun epub(vararg extra: Pair<String, ByteArray>) = zip(
        ".epub",
        "mimetype" to "application/epub+zip".toByteArray(),
        "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="OPS/c.opf"/></rootfiles></container>""".toByteArray(),
        "OPS/c.opf" to """<package xmlns:dc="x"><metadata><dc:title>Книга</dc:title><dc:creator>автор Иван Автор (1880—1932)</dc:creator><dc:language>ru-RU</dc:language>
            <meta name="calibre:series" content="Цикл"/><meta name="calibre:series_index" content="3.0"/></metadata>
            <manifest><item id="a" href="z%20first.xhtml" media-type="application/xhtml+xml"/><item id="b" href="a.xhtml" media-type="application/xhtml+xml"/>
            <item id="n" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/><item id="i" href="i/p.png" media-type="image/png" properties="cover-image"/></manifest>
            <spine><itemref idref="a"/><itemref idref="b"/></spine></package>""".toByteArray(),
        "OPS/z first.xhtml" to """<html><head><title>x</title></head><body><h1>Первая</h1><p>Текст<a epub:type="noteref" href="a.xhtml#n1">1</a></p><img src="i/p.png"/></body></html>""".toByteArray(),
        "OPS/a.xhtml" to """<html><body><h1 id="s1">Вторая</h1><p>Раз</p><h1 id="s2">Третья</h1><p>Два</p><aside id="n1"><p>Сноска</p></aside></body></html>""".toByteArray(),
        "OPS/nav.xhtml" to """<html><body><nav epub:type="toc"><ol><li><a href="z%20first.xhtml">Первая</a></li><li><a href="a.xhtml#s1">Вторая</a><ol><li><a href="a.xhtml#s2">Третья</a></li></ol></li></ol></nav></body></html>""".toByteArray(),
        "OPS/i/p.png" to ByteArray(5), *extra,
    )

    @Test fun readsEpubInSpineOrder() {
        val assets = ArrayList<String>()
        val book = parse(epub(), "x.epub") { n, _ -> assets += n }
        assertEquals(listOf("Первая" to 0, "Вторая" to 0, "Третья" to 1), book.chapters.map { it.title to it.level })
        assertEquals("Цикл" to 3.0, book.meta.series to book.meta.seriesIndex)
        assertEquals("ru", book.meta.language)
        assertEquals("Иван Автор", book.meta.author)
        assertEquals("Сноска", book.notes["OPS/a.xhtml#n1"])
        assertEquals(listOf("OPS/i/p.png"), assets)
        assertEquals("OPS/i/p.png", book.cover)
    }

    @Test fun refusesDrm() {
        val e = assertFailsWith<BookException> { parse(epub("META-INF/rights.xml" to ByteArray(1)), "x.epub") }
        assertEquals(BookError.DRM, e.error)
    }

    @Test fun parsesDocx() {
        val f = zip(
            ".docx",
            "word/document.xml" to """<w:document><w:body>
                <w:p><w:pPr><w:pStyle w:val="1"/></w:pPr><w:r><w:t>Глава</w:t></w:r></w:p>
                <w:p><w:r><w:t xml:space="preserve">Слово </w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>жирное</w:t></w:r><w:r><w:footnoteReference w:id="2"/></w:r></w:p>
                <w:tbl><w:tr><w:tc><w:p><w:r><w:t>a</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>b</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:body></w:document>""".toByteArray(),
            "word/styles.xml" to """<w:styles><w:style w:styleId="1"><w:name w:val="heading 1"/></w:style></w:styles>""".toByteArray(),
            "word/footnotes.xml" to """<w:footnotes><w:footnote w:id="2"><w:p><w:r><w:t>Сноска</w:t></w:r></w:p></w:footnote></w:footnotes>""".toByteArray(),
        )
        val book = parse(f, "x.docx")
        assertEquals("Глава", book.chapters.single().title)
        val p = book.chapters[0].blocks[1]
        assertEquals("Слово жирное[2]", p.text)
        assertEquals("жирное", p.marks.first { it.kind == MarkKind.BOLD }.let { p.text.substring(it.start, it.end) })
        assertEquals("Сноска", book.notes["#footnote-2"])
        assertEquals(listOf(listOf("a", "b")), book.chapters[0].blocks[2].rows)
    }

    @Test fun parsesHtmlMarkdownRtfOdt() {
        val html = parse(temp(".html", "<html><head><title>Т</title></head><body><nav>Меню</nav><h1>Т</h1><h2>Один</h2><p>a<br><br>b</p><h2>Два</h2><p>c</p></body></html>".toByteArray()), "x.html")
        assertEquals(listOf("Т", "Один", "Два"), html.chapters.map { it.title })
        assertEquals(listOf("Один", "a", "b"), html.chapters[1].blocks.map { it.text })

        val md = parse(temp(".md", "# Один\n\nТекст **жирный** и [сайт](https://e.org)\n\n# Два\n\n- пункт".toByteArray()), "x.md")
        assertEquals(listOf("Один", "Два"), md.chapters.map { it.title })
        assertEquals(listOf(MarkKind.BOLD to null, MarkKind.LINK to "https://e.org"), md.chapters[0].blocks[1].marks.map { it.kind to it.ref })
        assertEquals("• пункт", md.chapters[1].blocks[1].text)

        val rtf = parse(temp(".rtf", """{\rtf1\ansi\ansicpg1251{\fonttbl{\f0 Arial;}}\'cf\'f0\'e8\'e2\'e5\'f2, {\b \u1084?\u1080?\u1088?}!\par Two\par}""".toByteArray()), "x.rtf")
        assertEquals(listOf("Привет, мир!", "Two"), rtf.chapters.single().blocks.map { it.text })

        val odt = parse(zip(".odt", "mimetype" to "application/vnd.oasis.opendocument.text".toByteArray(),
            "content.xml" to "<office:document-content><office:body><office:text><text:h text:outline-level=\"1\">Глава</text:h><text:p>Раз<text:s/>два</text:p></office:text></office:body></office:document-content>".toByteArray()), "x.odt")
        assertEquals(listOf("Глава", "Раз два"), odt.chapters.single().blocks.map { it.text })
    }

    @Test fun detectsUnsupportedAndPagedFormats() {
        assertEquals(BookFormat.PDF, BookParser.detect(temp(".x", "%PDF-1.7 ...".toByteArray()), "x"))
        assertEquals(BookFormat.CBZ, BookParser.detect(zip(".cbz", "1.jpg" to ByteArray(3)), "x.cbz"))
        val doc = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0, 0)
        assertEquals(BookError.UNSUPPORTED, assertFailsWith<BookException> { parse(temp(".doc", doc), "x.doc") }.error)
        assertEquals(BookError.EMPTY, assertFailsWith<BookException> { parse(temp(".txt", ByteArray(0)), "x.txt") }.error)
        assertEquals(BookError.DAMAGED, assertFailsWith<BookException> { parse(temp(".epub", "PK\u0003\u0004мусор".toByteArray()), "x.epub") }.error)
    }

    @Test fun limitsInput() {
        assertEquals(100, ByteArray(100).inputStream().readLimited(100).size)
        assertEquals(BookError.TOO_LARGE, assertFailsWith<BookException> { ByteArray(101).inputStream().readLimited(100) }.error)
        val bomb = java.io.File.createTempFile("bomb", ".zip").apply { deleteOnExit() }
        ZipOutputStream(bomb.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("a.txt"))
            val mb = ByteArray(1024 * 1024)
            repeat(40) { z.write(mb) }
        }
        SafeZip(bomb).use { assertFailsWith<BookException> { it.bytes("a.txt") } }
    }

    @Test fun resolvesPathsInsideArchive() {
        assertEquals("OPS/i/a b.png", resolvePath("OPS/t/c.xhtml", "../i/a%20b.png"))
        assertEquals("etc/x#f", resolvePath("a.html", "../../etc/x#f"))
        assertEquals("https://example.org/a?b=%D0%B0", UrlPolicy.normalize("http://example.org/a?b=%D0%B0"))
        assertEquals("https://files.example.org/x", UrlPolicy.normalize("http://files.example.org:443/x"))
        assertNull(UrlPolicy.normalize("http://example.org:8080/a"))
        assertEquals("http://192.168.1.5:8080/opds", UrlPolicy.normalize("http://192.168.1.5:8080/opds"))
        assertEquals("https://example.org", UrlPolicy.normalize("example.org"))
        assertNull(UrlPolicy.normalize("file:///etc/passwd"))
        assertEquals("https://10.evil.com", UrlPolicy.normalize("http://10.evil.com"))
    }
}
