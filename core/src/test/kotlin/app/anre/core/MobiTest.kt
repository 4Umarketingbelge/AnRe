package app.anre.core

import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Книги Kindle. Образцы сделаны программой calibre из одной и той же книги. */
class MobiTest {
    private fun sample(name: String) = File("src/test/resources/formats/$name")

    private fun check(name: String) {
        val f = sample(name)
        assertEquals(BookFormat.MOBI, BookParser.detect(f, name))
        val images = HashMap<String, ByteArray>()
        val b = BookParser.parse(f, name) { n, i -> images[n] = i.readBytes() }
        assertEquals(listOf("Свет маяка", "Анна Рунина", "ru"), listOf(b.meta.title, b.meta.author, b.meta.language), name)
        assertEquals("История смотрителя.", b.meta.annotation)
        val chapters = b.chapters.filter { it.title.startsWith("Глава") }
        assertEquals((1..7).map { "Глава $it. Ночь $it" }, chapters.map { it.title }, name)
        for ((i, c) in chapters.withIndex()) {
            val c1 = i + 1
            assertEquals(30, c.blocks.count { it.text.startsWith("Абзац $c1.") }, "$name, глава $c1")
            assertTrue(c.blocks.single { it.text.startsWith("Абзац $c1.30.") }.text.endsWith("."))
        }
        val note = chapters[1].blocks.single { it.text.startsWith("Слово со сноской") }
        assertEquals("Слово со сноской[1] и курсив, жирный.", note.text)
        assertTrue(note.marks.any { it.kind == MarkKind.ITALIC } && note.marks.any { it.kind == MarkKind.BOLD }, "$name ${note.marks}")
        assertTrue(b.notes[note.marks.single { it.kind == MarkKind.NOTE }.ref].orEmpty().contains("Здесь пояснение к слову."), "$name ${b.notes}")
        val at = chapters[2].blocks.indexOfFirst { it.type == BlockType.IMAGE }
        assertEquals("После карты.", chapters[2].blocks[at + 1].text)
        assertTrue(images.getValue(chapters[2].blocks[at].ref!!).size > 100)
        assertTrue(images.getValue(b.cover!!).let { it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte() })
        assertEquals("Свет маяка", java.nio.channels.FileChannel.open(f.toPath()).use { BookPeek.peek(it, name) }.single().meta.title)
    }

    @Test fun oldMobi() = check("old.mobi")
    /** Редкое сжатие HUFF/CDIC, которым пользовался сам магазин Kindle. */
    @Test fun huffman() = check("huff.mobi")
    @Test fun bothInOne() = check("both.mobi")
    @Test fun azw3() = check("new.azw3")

    /** Испорченные файлы дают понятную ошибку или часть текста, но не падение и не зависание. */
    @Test fun damaged() {
        val r = Random(5)
        for (name in listOf("old.mobi", "both.mobi", "new.azw3", "huff.mobi")) {
            val good = sample(name).readBytes()
            repeat(60) { n ->
                val b = if (n % 4 == 0) good.copyOf(r.nextInt(80, good.size)) else good.copyOf().also { x -> repeat(1 + r.nextInt(30)) { x[r.nextInt(if (n % 2 == 0) 3000 else x.size)] = r.nextInt().toByte() } }
                val f = File.createTempFile("bad", ".mobi").apply { writeBytes(b) }
                try { BookParser.parse(f, name, BookFormat.MOBI) } catch (e: BookException) { /* понятная ошибка */ } finally { f.delete() }
            }
        }
        val locked = sample("new.azw3").readBytes()
        val zero = ((locked[78].toInt() and 0xFF) shl 24) or ((locked[79].toInt() and 0xFF) shl 16) or ((locked[80].toInt() and 0xFF) shl 8) or (locked[81].toInt() and 0xFF)
        locked[zero + 13] = 2
        val f = File.createTempFile("drm", ".azw3").apply { writeBytes(locked) }
        assertEquals(BookError.DRM, assertFailsWith<BookException> { BookParser.parse(f, "drm.azw3") }.error)
        f.delete()
    }
}
