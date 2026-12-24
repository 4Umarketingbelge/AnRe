package app.anre

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.test.core.app.ActivityScenario
import app.anre.core.BookError
import app.anre.core.BookException
import app.anre.core.BookFormat
import app.anre.data.Book
import app.anre.data.ImportResult
import app.anre.data.openPages
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** MOBI, AZW3, DJVU и CBR: от файла до страницы на экране. */
class FormatsTest : UiTest() {
    private val samples = File("../core/src/test/resources/formats")
    private fun add(path: String, name: String = path.substringAfterLast('/')): Book = runBlocking {
        val f = File(samples, path).copyTo(File(app.cacheDir, name), true)
        assertIs<ImportResult.Added>(app.library.import(f, name).single(), name).book
    }
    private val leftovers get() = File(app.cacheDir, "import").list().orEmpty().toList()

    @Test fun kindleBooksBecomeOrdinaryText() = runBlocking<Unit> {
        for (n in listOf("old.mobi", "both.mobi", "new.azw3", "huff.mobi")) {
            val b = add(n)
            assertEquals("MOBI", b.format, n)
            assertTrue(b.chapters > 1 && b.words > 100, n)
            assertTrue(app.files.chapter(app.files.content(b.id), 1).blocks.isNotEmpty(), n)
            assertTrue(app.files.source(b.id)!!.readBytes().contentEquals(File(samples, n).readBytes()), n)
            app.library.delete(b.id)
        }
    }

    @Test fun comicPagesGoInOrder() = runBlocking<Unit> {
        for ((n, order) in listOf("rar/comic-solid.rar" to listOf(1, 2, 3, 10, 11), "rar/comic.rar" to listOf(1, 2))) {
            val b = add(n, "Комикс ${order.size}.cbr")
            assertEquals(order.size, b.chapters)
            assertTrue(b.cover > 0)
            openPages(app.files.source(b.id)!!, BookFormat.CBR, app.cacheDir).use { p ->
                // Туда, обратно и вразнобой: в сплошном архиве назад вернуться нельзя, но читатель этого не замечает.
                for (i in order.indices.toList() + order.indices.reversed() + 0) assertEquals(order[i] * 20, Color.red(p.render(i, 120)!!.getPixel(2, 2)), "$n: $i")
            }
            assertEquals(emptyList(), leftovers)
        }
    }

    @Test fun scannedPageLooksLikeTheOriginal() = runBlocking<Unit> {
        val b = add("djvu/shared.djvu", "Дом у края.djvu")
        assertEquals("Дом у края", b.title)
        assertEquals(2, b.chapters)
        assertTrue(b.cover > 0)
        openPages(app.files.source(b.id)!!, BookFormat.DJVU, app.cacheDir).use { p ->
            val a = p.render(1, 600)!!
            assertEquals(600 to 800, a.width to a.height)
            assertEquals(null, p.render(7, 600))
        }
        val color = add("djvu/jpeg.djvu")
        openPages(app.files.source(color.id)!!, BookFormat.DJVU, app.cacheDir).use { p -> assertTrue(Color.red(p.render(0, 300)!!.getPixel(5, 5)) > 200, "фон из JPEG") }
    }

    @Test fun protectedAndForeignArchivesAreExplained() = runBlocking<Unit> {
        suspend fun error(path: String, name: String) = assertIs<ImportResult.Failed>(app.library.import(File(samples, path).copyTo(File(app.cacheDir, name), true), name).single()).error
        assertEquals(BookError.DRM, error("rar/p5.rar", "с паролем.cbr"))
        assertEquals(BookError.EMPTY, error("rar/rar4-solid.rar", "не комикс.cbr"))
        assertEquals(emptyList(), leftovers)
        assertEquals(emptyList(), app.files.root.list()!!.toList())
    }

    @Test fun djvuOpensOnScreen() {
        val b = add("djvu/shared.djvu", "Дом у края.djvu")
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            eventually("белая страница с чёрными буквами") { picture().let { p -> val w = p.width; val h = p.height; count(p) { it > 240 } > w * h / 2 && Color.red(p.getPixel(w / 2, h * 7 / 10)) > 240 } }
            shot("66-djvu")
        }
    }

    /** Одна испорченная страница: на её месте объяснение, остальные читаются. */
    @Test fun damagedPageDoesNotCloseTheBook() {
        val png = ByteArrayOutputStream().also { Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val cbz = File(app.cacheDir, "c.cbz")
        ZipOutputStream(cbz.outputStream()).use { z -> listOf("1.png" to png, "2.png" to ByteArray(500) { 7 }, "3.png" to png).forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        val b = runBlocking { assertIs<ImportResult.Added>(app.library.import(cbz, "c.cbz").single()).book }
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            eventually("первая страница") { picture().let { p -> Color.red(p.getPixel(p.width / 2, p.height / 2)) > 200 } }
            rule.onAllNodes(isRoot()).onFirst().performTouchInput { click(Offset(width * 0.95f, height * 0.5f)) }
            await("Страница 2 повреждена")
        }
        assertFailsWith<BookException> { openPages(File(samples, "rar/p5.rar"), BookFormat.CBR, app.cacheDir) }
    }

    private fun count(p: Bitmap, what: (Int) -> Boolean): Int { val a = IntArray(p.width * p.height); p.getPixels(a, 0, p.width, 0, 0, p.width, p.height); return a.count { what(Color.red(it)) } }
}
