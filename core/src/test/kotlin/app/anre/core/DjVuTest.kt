package app.anre.core

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Страницы сверяются с тем, что рисует эталонная программа ddjvu: рядом с каждым образцом лежит её картинка. */
class DjVuTest {
    private val dir = File("src/test/resources/formats/djvu")
    private val jpeg = { b: ByteArray -> ImageIO.read(b.inputStream())?.let(::raster) }
    private fun raster(i: BufferedImage) = Raster(i.width, i.height, i.getRGB(0, 0, i.width, i.height, null, 0, i.width))
    private fun open(name: String) = DjVu(File(dir, "$name.djvu"), jpeg)

    private fun apart(name: String, page: Int = 0): Double {
        val want = raster(ImageIO.read(File(dir, "$name.png")))
        val got = open(name).use { d -> assertEquals(want.width to want.height, d.size(page), name); d.render(page, want.width) }
        assertEquals(want.width to want.height, got.width to got.height, name)
        var sum = 0L
        for (i in want.pixels.indices) for (s in 0..16 step 8) sum += Math.abs((want.pixels[i] shr s and 0xFF) - (got.pixels[i] shr s and 0xFF))
        return sum / 3.0 / want.pixels.size
    }

    @Test fun blackPagesMatchExactly() {
        assertEquals(0.0, apart("many", 1))
        assertEquals(0.0, apart("shared"), "общий словарь букв и поправки к ним")
        assertEquals(3, open("many").use { it.count })
    }

    @Test fun colorMatches() {
        for (n in listOf("photo", "gray", "palette", "layers", "jpeg", "turned")) { val d = apart(n); assertTrue(d < 1.0, "$n: $d") }
    }

    @Test fun smallerPageKeepsTheSameLook() {
        for (n in listOf("many", "photo", "layers")) open(n).use { d ->
            val (w, h) = d.size(0)
            val full = d.render(0, w)
            for (part in listOf(2, 3, 7)) {
                val r = d.render(0, w / part)
                assertEquals(w / part, r.width)
                assertTrue(Math.abs(r.height - h / part) <= 1)
                val a = full.pixels.map { it and 0xFF }.average(); val b = r.pixels.map { it and 0xFF }.average()
                assertTrue(Math.abs(a - b) < 4, "$n 1/$part: $a и $b")
            }
            assertEquals(w, d.render(0, w * 3).width, "крупнее скана страница не бывает")
        }
    }

    @Test fun damagedFilesFailClearly() {
        val r = Random(5)
        for (f in dir.listFiles()!!.filter { it.extension == "djvu" }) {
            val good = f.readBytes()
            repeat(60) { n ->
                val b = if (n % 4 == 0) good.copyOf(r.nextInt(5, good.size)) else good.copyOf().also { x -> repeat(1 + r.nextInt(6)) { x[r.nextInt(if (n % 2 == 0) minOf(120, x.size) else x.size)] = r.nextInt().toByte() } }
                val t = File.createTempFile("bad", ".djvu").apply { writeBytes(b) }
                val from = System.nanoTime()
                try { DjVu(t, jpeg).use { d -> for (i in 0 until minOf(3, d.count)) { d.size(i); d.render(i, 200) } } } catch (e: BookException) { /* понятная ошибка */ } finally { t.delete() }
                val ms = (System.nanoTime() - from) / 1_000_000
                assertTrue(ms < 8000, "${f.name} $n: $ms мс")
            }
        }
        assertFailsWith<BookException> { File.createTempFile("none", ".djvu").apply { writeText("AT&TFORM") }.let { DjVu(it) } }
    }
}
