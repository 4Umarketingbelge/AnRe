package app.anre

import android.content.Context
import androidx.compose.ui.test.*
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import app.anre.data.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.robolectric.annotation.Config

/** Книги по домашней сети: из браузера и с другого устройства. */
@Config(qualifiers = "ru-w393dp-h873dp-xxhdpi")
class LanTest : UiTest() {
    private inner class Device(name: String) {
        val dir = File(app.cacheDir, "lan-$name").apply { mkdirs() }
        val dao = Room.inMemoryDatabaseBuilder(app as Context, AnreDb::class.java).allowMainThreadQueries().build().dao()
        val library = Library(app, dao, BookFiles(dir, dir))
        val lan = LanShare(app, library, CoroutineScope(Dispatchers.Default)).also { all += it }
        fun open(): String { lan.open(); val end = System.currentTimeMillis() + 5000; while (lan.loopback == null || lan.now.value == null) { check(System.currentTimeMillis() < end); Thread.sleep(10) }; return lan.loopback!! }
        suspend fun add(text: String, name: String): Book = (library.import(file("$name-${dir.name}", text), name).single() as ImportResult.Added).book
        suspend fun titles() = dao.allBooks().map { it.title }.sorted()
    }
    private val all = ArrayList<LanShare>()
    @After fun closeAll() { all.forEach { it.stop() }; app.lan.stop() }

    private fun http(url: String, body: ByteArray? = null): Pair<Int, String> = (URL(url).openConnection() as HttpURLConnection).run {
        if (body != null) { requestMethod = "POST"; doOutput = true; setFixedLengthStreamingMode(body.size); outputStream.use { it.write(body) } }
        responseCode to ((if (responseCode < 400) inputStream else errorStream)?.readBytes()?.decodeToString().orEmpty())
    }
    private fun upload(at: String, name: String, body: ByteArray) = http("$at/upload?name=" + URLEncoder.encode(name, "UTF-8").replace("+", "%20"), body).second

    @Test fun browserSendsBooks() = runBlocking<Unit> {
        val d = Device("phone")
        val at = d.open()
        val page = http("$at/").second
        assertTrue("Перетащите сюда" in page && "{" + "drop}" !in page, page.take(300))
        System.getProperty("anre.screenshots").orEmpty().ifEmpty { null }?.let { File(it).mkdirs(); File(it, "lan-page.html").writeText(page) }
        val book = fb2("Свет маяка").encodeToByteArray()
        assertTrue("\"added\"" in upload(at, "Свет + маяк №1.fb2", book))
        assertTrue("\"known\"" in upload(at, "копия.fb2", book))
        assertTrue("\"failed\"" in upload(at, "фото.jpg", ByteArray(5000) { (it * 7).toByte() }))
        assertTrue("\"failed\"" in upload(at, "", ByteArray(0)))
        val zip = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> for (n in 1..3) { z.putNextEntry(ZipEntry("$n.fb2")); z.write(fb2("Том $n", chapters = 1, number = n).encodeToByteArray()); z.closeEntry() } } }.toByteArray()
        assertTrue("\"count\":3" in upload(at, "цикл.zip", zip))
        assertEquals(listOf("Свет маяка", "Том 1", "Том 2", "Том 3"), d.titles())
        assertEquals(4, d.lan.now.value!!.added)
        // Много файлов сразу: каждый на месте, лишних нет.
        (1..12).map { n -> Thread { upload(at, "п$n.fb2", fb2("Параллель $n", chapters = 1).encodeToByteArray()) }.apply { start(); if (n % 4 == 0) Thread.sleep(300) } }.forEach { it.join() }
        assertEquals(16, d.dao.allBooks().size)
        assertEquals(0, File(d.dir, "import").listFiles().orEmpty().size, "временных файлов не осталось")
        d.lan.stop()
        assertNull(d.lan.now.value)
        Thread.sleep(200); assertFailsWith<IOException> { http("$at/") }
    }

    @Test fun booksMoveWithPlacesAndNotes() = runBlocking<Unit> {
        val a = Device("a"); val b = Device("b")
        val one = a.add(fb2("Свет маяка"), "1.fb2")
        a.add(fb2("Лёд", chapters = 2), "2.fb2")
        val common = a.add(fb2("Общая", chapters = 3), "3.fb2"); val mine = b.add(fb2("Общая", chapters = 3), "другое имя.fb2")
        b.add(fb2("Только здесь", chapters = 1), "4.fb2")
        a.dao.update(a.dao.book(one.id)!!.copy(title = "Моё название", series = "Мой цикл", rating = 4, favorite = true, status = BookStatus.READING, openedAt = 900, chapter = 3, block = 2, progress = 0.6f, prefs = BookPrefs(pair = "x", replacements = false).encode()))
        a.dao.save(Note("n1", one.id, NoteKind.HIGHLIGHT, 1, 1, 1, 0, 5, "цитата", "мысль", 5))
        a.dao.save(Note("n2", common.id, NoteKind.BOOKMARK, 0, 2, 1, 0, 0, "", "", 5))
        a.dao.setPosition(common.id, 2, 4, 0, "", "", 0.9f, 2000); b.dao.setPosition(mine.id, 1, 0, 0, "", "", 0.3f, 1000)
        val at = a.open()
        val shelf = b.lan.shelf(at)
        assertEquals(3, shelf.books.size); assertEquals(setOf(common.id), b.lan.known(shelf))
        var last = 0 to 0
        val r = b.lan.copy(at, shelf, setOf(one.id), true) { n, of -> last = n to of }
        assertEquals(listOf(1, 1, 0), listOf(r.added, r.updated, r.failed.size)); assertEquals(1 to 1, last)
        assertEquals(listOf("Моё название", "Общая", "Только здесь"), b.titles())
        val got = b.dao.allBooks().single { it.title == "Моё название" }
        assertEquals(listOf<Any?>("Мой цикл", 4, true, BookStatus.READING, 3, 2, 900L), listOf(got.series, got.rating, got.favorite, got.status, got.chapter, got.block, got.openedAt))
        assertEquals("" to false, BookPrefs.decode(got.prefs).let { it.pair to it.replacements })
        assertEquals(setOf("n1" to got.id, "n2" to mine.id), b.dao.allNotes().map { it.id to it.bookId }.toSet())
        assertEquals(2 to 4, b.dao.book(mine.id)!!.let { it.chapter to it.block })
        // Второй раз ничего не портит, а более свежее место здесь не откатывается.
        b.dao.setPosition(mine.id, 0, 1, 0, "", "", 0.1f, 5000)
        val again = b.lan.copy(at, shelf, setOf(one.id), true) { _, _ -> }
        assertEquals(listOf(0, 0), listOf(again.added, again.updated)); assertEquals(3, b.dao.allBooks().size)
        assertEquals(0 to 1, b.dao.book(mine.id)!!.let { it.chapter to it.block })
        // Другое устройство ушло: говорим, что именно не перенеслось.
        a.lan.stop(); Thread.sleep(200)
        val lost = b.lan.copy(at, shelf, shelf.books.map { it.id }.toSet(), true) { _, _ -> }
        assertTrue(lost.broken); assertEquals(3, lost.failed.size)
        assertFailsWith<IOException> { b.lan.shelf(at) }
    }

    @Test fun screens() {
        val a = Device("tablet")
        runBlocking { a.add(fb2("Свет маяка"), "1.fb2"); a.add(fb2("Лёд", "Лесная", 2), "2.fb2") }
        val at = a.open()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Добавить"); rule.onAllNodesWithText("Добавить").onFirst().performClick()
            await("Книги по Wi-Fi"); shot("90-add-menu"); rule.onNodeWithText("Книги по Wi-Fi").performClick()
            eventually("раздача включилась") { app.lan.loopback != null }
            assertTrue("added" in upload(app.lan.loopback!!, "z.fb2", fb2("С компьютера", chapters = 1).encodeToByteArray()))
            await("С компьютера"); await("Получено: 1"); shot("91-lan")
            rule.onNodeWithText("Забрать книги с другого устройства").performClick()
            await("Адрес")
            rule.onNode(hasSetTextAction()).performTextInput("example.org"); rule.onNodeWithText("Подключиться").performClick()
            await("Это не похоже на адрес"); shot("92-lan-bad")
            rule.onNode(hasSetTextAction()).performTextReplacement(at.removePrefix("http://")); rule.onNodeWithText("Подключиться").performClick()
            await("Забрать книг: 2"); shot("93-lan-shelf")
            rule.onNodeWithText("Лёд").performClick(); await("Забрать книг: 1")
            rule.onNodeWithText("Забрать книг: 1").performClick()
            await("Добавлено книг: 1"); shot("94-lan-done")
            assertEquals(setOf("С компьютера", "Свет маяка"), runBlocking { app.dao.allBooks() }.map { it.title }.toSet())
            rule.onNodeWithText("К библиотеке").performClick(); await("Свет маяка")
            // Экран закрыт — через несколько секунд раздача выключается сама.
            eventually("раздача выключилась") { app.lan.now.value == null }
        }
    }
}
