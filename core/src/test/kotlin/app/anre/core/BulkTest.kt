package app.anre.core

import java.io.File
import java.nio.channels.FileChannel
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Быстрый обход, большие и испорченные файлы, перенос из Moon+, папка Диска. */
class BulkTest {
    private fun temp(bytes: ByteArray, ext: String = ".bin") = File.createTempFile("bulk", ext).apply { deleteOnExit(); writeBytes(bytes) }
    private fun zip(vararg e: Pair<String, ByteArray>, stored: Boolean = false) = temp(ByteArray(0), ".zip").also { f ->
        ZipOutputStream(f.outputStream()).use { z ->
            e.forEach { (n, b) ->
                z.putNextEntry(ZipEntry(n).apply { if (stored) { method = ZipEntry.STORED; size = b.size.toLong(); crc = java.util.zip.CRC32().also { it.update(b) }.value } })
                z.write(b); z.closeEntry()
            }
        }
    }
    private fun peek(f: File, name: String) = FileChannel.open(f.toPath()).use { BookPeek.peek(it, name) }
    private fun fb2(title: String, body: String = "<section><p>Текст</p></section>", tail: String = "") =
        """<?xml version="1.0" encoding="windows-1251"?><FictionBook xmlns:l="x"><description><title-info><author><first-name>Анна</first-name><last-name>Рунина</last-name></author><book-title>$title</book-title><coverpage><image l:href="#c.jpg"/></coverpage><lang>ru</lang><sequence name="Маяки" number="2"/></title-info></description><body>$body</body>$tail</FictionBook>"""
    private val cp1251 = charset("windows-1251")

    @Test fun peekReadsFb2CardAndSameBookInZip() {
        val bytes = fb2("Север").toByteArray(cp1251)
        val plain = peek(temp(bytes), "x.fb2").single()
        assertEquals(BookMeta("Север", "Анна Рунина", "Маяки", 2.0, language = "ru"), plain.meta)
        for (stored in listOf(false, true)) {
            val packed = peek(zip("dir/x.fb2" to bytes, stored = stored), "x.fb2.zip").single()
            assertEquals("dir/x.fb2", packed.entry)
            assertEquals(plain.mark, packed.mark, "та же книга внутри архива узнаётся")
            assertEquals(plain.meta, packed.meta)
        }
    }

    @Test fun peekDoesNotReadWholeFile() {
        val f = temp(fb2("Том", tail = "<binary id=\"c.jpg\">" + "QUJD".repeat(3_000_000) + "</binary>").toByteArray(cp1251))
        var read = 0L
        val ch = FileChannel.open(f.toPath())
        val counting = object : java.nio.channels.SeekableByteChannel by ch { override fun read(dst: java.nio.ByteBuffer) = ch.read(dst).also { read += it } }
        assertEquals("Том", BookPeek.peek(counting, "a.fb2").single().meta.title)
        assertTrue(read < 300_000, "прочитано $read из ${f.length()}")
    }

    @Test fun peekHandlesEveryKindOfFile() {
        val epub = zip(
            "mimetype" to "application/epub+zip".toByteArray(), "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="o/c.opf"/></rootfiles></container>""".toByteArray(),
            "o/c.opf" to """<package><metadata><dc:title>Море</dc:title><dc:creator>Орлов</dc:creator></metadata><manifest/><spine/></package>""".toByteArray(),
        )
        assertEquals("Море" to "Орлов", peek(epub, "a.epub").single().meta.let { it.title to it.author })
        assertEquals("Дом у реки", peek(temp("Просто текст".toByteArray()), "Дом_у_реки.txt").single().meta.title)
        assertEquals(BookFormat.CBZ, peek(zip("1.jpg" to ByteArray(9)), "k.cbz").single().format)
        assertEquals(emptyList(), peek(zip("setup.exe" to ByteArray(9)), "x.zip"))
        assertEquals(BookError.EMPTY, assertFailsWith<BookException> { peek(temp(ByteArray(0)), "a.fb2") }.error)
        assertEquals(BookError.DAMAGED, assertFailsWith<BookException> { peek(temp(ByteArray(60) + "BOOKMOBI".toByteArray()), "a.mobi") }.error)
        assertEquals(BookError.UNSUPPORTED, assertFailsWith<BookException> { peek(temp(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte()) + ByteArray(600)), "a.doc") }.error)
        val drm = zip("META-INF/container.xml" to "<container/>".toByteArray(), "META-INF/rights.xml" to ByteArray(2))
        assertEquals(BookError.DRM, assertFailsWith<BookException> { peek(drm, "a.epub") }.error)
    }

    /** Случайно испорченные файлы дают ошибку книги, но никогда — постороннее исключение. */
    @Test fun garbageNeverEscapesAsCrash() {
        val r = Random(5)
        val samples = listOf(
            "a.fb2" to fb2("Север", "<section><title><p>1</p></title><p>Абзац</p></section>".repeat(30), "<binary id=\"c.jpg\">QUJD</binary>").toByteArray(cp1251),
            "a.epub" to zip("META-INF/container.xml" to """<container><rootfile full-path="c.opf"/></container>""".toByteArray(), "c.opf" to """<package><metadata><dc:title>Т</dc:title></metadata><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>""".toByteArray(), "a.xhtml" to "<html><body><p>Текст</p></body></html>".toByteArray()).readBytes(),
            "a.zip" to zip("a.fb2" to fb2("Архив").toByteArray(cp1251), "b.txt" to ByteArray(5000) { 65 }).readBytes(),
            "a.rtf" to "{\\rtf1\\ansi\\ansicpg1251 \\'cf\\'f0 {\\b x}\\par}".toByteArray(),
            "a.docx" to zip("word/document.xml" to "<w:document><w:body><w:p><w:r><w:t>Раз</w:t></w:r></w:p></w:body></w:document>".toByteArray()).readBytes(),
        )
        for ((name, good) in samples) repeat(400) { i ->
            var b = good.copyOf()
            repeat(1 + r.nextInt(12)) { b[r.nextInt(b.size)] = r.nextInt().toByte() }
            if (i % 3 == 0) b = b.copyOf(r.nextInt(b.size) + 1)
            val f = temp(b)
            try { peek(f, name) } catch (_: java.io.IOException) {}
            try {
                val format = BookParser.detect(f, name)
                if (format == BookFormat.ARCHIVE) BookParser.extractArchive(f, f.parentFile) { _, _ -> } else BookParser.parse(f, name, format)
            } catch (_: java.io.IOException) {}
            f.delete()
        }
    }

    @Test fun deepNestingIsReadNotCrashed() {
        val book = BookParser.parse(temp(fb2("Глубина", "<section>" + "<p>абзац".repeat(20_000) + "</section>").toByteArray(cp1251)), "a.fb2")
        assertTrue(book.chapters.sumOf { it.blocks.size } > 1000)
    }

    /** 60 МБ рисунков: прежде такой файл отклонялся из-за размера. */
    @Test fun imagesDoNotCountAsText() {
        val image = ByteArray(5_000_000).also { Random(1).nextBytes(it); it[0] = 1 }
        val code = Base64.getMimeEncoder().encodeToString(image)
        val f = temp(ByteArray(0))
        f.outputStream().buffered().use { o ->
            o.write(fb2("Альбом").substringBefore("</FictionBook>").toByteArray(cp1251))
            repeat(9) { o.write("<binary content-type=\"image/jpeg\" id=\"${if (it == 0) "c" else "p$it"}.jpg\">\n$code\n</binary>".toByteArray()) }
            o.write("</FictionBook>".toByteArray())
        }
        val sizes = HashMap<String, Int>()
        var cover: ByteArray? = null
        val book = BookParser.parse(f, "a.fb2") { n, s -> s.readBytes().let { sizes[n] = it.size; if (n == "c.jpg") cover = it } }
        assertEquals(9, sizes.size)
        assertEquals("c.jpg", book.cover)
        assertContentEquals(image, cover)
    }

    @Test fun readsMoonBackup() {
        val f = zip(
            "com.flyersoft.moonreaderp/_names.list" to "x".toByteArray(),
            "com.flyersoft.moonreaderp/1.tag" to "SQLite format 3\u0000остальное".toByteArray(),
            "com.flyersoft.moonreaderp/2.tag" to """<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><float name="fontSize" value="21.0" /><int name="fontColor" value="-14540254" /><int name="backgroundColor" value="-659" /><boolean name="fontBold" value="true" /><int name="leftMargin" value="30" /><int name="lineSpace" value="900" /><string name="fontName">Georgia</string><int name="что-то" value="5" /></map>""".toByteArray(),
            "com.flyersoft.moonreaderp/3.tag" to """<?xml version='1.0' encoding='utf-8'?><map><string name="/sdcard/books/затишье.fb2">1703471974608*12@0#4321:39.2%</string><string name="/sdcard/Books/б.epub">3@1#0:100%</string><string name="пусто">нет</string></map>""".toByteArray(),
        )
        val m = MoonBackup.read(f, f.parentFile)
        assertEquals(1, m.databases.size); m.databases.forEach { it.delete() }
        assertEquals(21f, m.style.fontSize)
        assertEquals(true, m.style.bold)
        assertEquals(30, m.style.left)
        assertEquals(0xFF222222, m.style.ink)
        assertNull(m.style.lineSpace, "нелепое значение не переносится")
        assertEquals("Georgia", m.style.font)
        assertEquals(mapOf("затишье.fb2" to 0.392f, "б.epub" to 1f), m.positions.associate { it.fileName to Math.round(it.progress * 1000) / 1000f })
        assertFailsWith<BookException> { MoonBackup.read(temp("просто файл".toByteArray()), f.parentFile) }
    }

    @Test fun findsNewestBuildInDriveFolder() {
        val html = listOf("AnRe-3.0.0-alpha02-30102.apk" to "AAAAAAAAAAAA", "AnRe-3.0.0-alpha02-30117.apk" to "BBBBBBBBBBBB", "Другое-99999.apk" to "CCCCCCCCCCCC", "заметки.txt" to "DDDDDDDDDDDD")
            .joinToString("") { (n, id) -> """<div class="flip-entry" id="entry-$id"><a href="https://drive.google.com/file/d/$id/view?usp=drive_web"><div class="flip-entry-title">$n</div></a></div>""" }
        val files = DriveFolder.list("<html><body>$html</body></html>").files
        assertEquals(DriveFolder.fileUrl("BBBBBBBBBBBB"), DriveFolder.newest(files, 30102)?.url)
        assertNull(DriveFolder.newest(files, 30117))
        assertEquals("1AbC_def-GHIjk", DriveFolder.id("https://drive.google.com/drive/folders/1AbC_def-GHIjk?usp=sharing"))
        assertNull(DriveFolder.id("https://example.com/"))
    }

    @Test fun readsNestedDriveFolders() {
        val l = DriveFolder.list(
            """<html><head><title>Книги</title></head><body><div class="flip-entry"><a href="https://drive.google.com/drive/folders/1oow464Z4Et95RAwtRZn6"><div class="flip-entry-title">Фанфики</div></a></div>
            <div class="flip-entry"><a href="https://drive.google.com/file/d/15bpMH3clXwBJf9cdG/view?usp=drive_web"><div class="flip-entry-title">Маяк.fb2</div></a></div>
            <div class="flip-entry"><a href="https://docs.google.com/document/d/1xxxxxxxxxxxx/edit"><div class="flip-entry-title">Черновик</div></a></div></body></html>""",
        )
        assertEquals("Книги", l.title)
        assertEquals(listOf(DriveFile("1oow464Z4Et95RAwtRZn6", "Фанфики", true), DriveFile("15bpMH3clXwBJf9cdG", "Маяк.fb2")), l.files)
    }

    @Test fun understandsCloudLinks() {
        assertEquals(CloudLink.Drive("1oow464Z4Et95RAwtRZn6"), CloudLink.parse(" https://drive.google.com/drive/u/0/folders/1oow464Z4Et95RAwtRZn6?usp=sharing "))
        assertEquals(CloudLink.Drive("1oow464Z4Et95RAwtRZn6"), CloudLink.parse("drive.google.com/open?id=1oow464Z4Et95RAwtRZn6"))
        assertEquals(CloudLink.Dropbox("https://www.dropbox.com/scl/fo/abc/Hash?rlkey=k1&st=x&dl=1", true), CloudLink.parse("https://www.dropbox.com/scl/fo/abc/Hash?rlkey=k1&st=x&dl=0"))
        assertEquals(CloudLink.Dropbox("https://www.dropbox.com/sh/abc/Hash?dl=1", true), CloudLink.parse("https://www.dropbox.com/sh/abc/Hash"))
        assertEquals("dropbox:https://www.dropbox.com/scl/fo/abc/Hash", CloudLink.parse("https://dropbox.com/scl/fo/abc/Hash?rlkey=другой".replace("другой", "k2"))?.key)
        // Адрес из строки браузера открыт только владельцу.
        for (bad in listOf("", "привет", "https://www.dropbox.com/home/Книги", "https://example.com/drive.google.com/drive/folders/1oow464Z4Et95RAwtRZn6", "https://drive.google.com/drive/my-drive")) assertNull(CloudLink.parse(bad), bad)
    }

    @Test fun findsNewestRelease() {
        val json = """{"tag_name":"v3","body":"Что нового","assets":[{"name":"AnRe-3.0.0-alpha04-30105.apk","size":1,"browser_download_url":"https://github.com/x/y/releases/download/v3/AnRe-3.0.0-alpha04-30105.apk"},{"name":"notes.txt","browser_download_url":"https://github.com/n"}]}"""
        assertEquals(AppRelease("AnRe-3.0.0-alpha04-30105.apk", 30105, "https://github.com/x/y/releases/download/v3/AnRe-3.0.0-alpha04-30105.apk", "Что нового"), Releases.newest(json, 30104))
        assertNull(Releases.newest(json, 30105))
        // В списке вместе с пробными берём самую новую, в каком бы порядке их ни прислали.
        val trial = json.replace("30105", "30107")
        assertEquals(30107, Releases.newestOf("[$json,$trial]", 30104)!!.build)
        assertNull(Releases.newestOf("[$json,$trial]", 30107))
        assertNull(Releases.newestOf("[]", 1))
    }
}
