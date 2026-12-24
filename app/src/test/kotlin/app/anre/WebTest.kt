package app.anre

import android.content.Intent
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import app.anre.data.HttpError
import app.anre.data.ImportResult
import app.anre.data.NotABook
import app.anre.data.UpdateResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import androidx.work.testing.WorkManagerTestInitHelper

/** Маленький сайт на этом же компьютере. */
internal class Site(private val answer: (String) -> Pair<Int, String>) {
    val asked = ConcurrentLinkedQueue<String>()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val root = "http://127.0.0.1:${server.localPort}"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        socket.use { c ->
                            val input = c.getInputStream().bufferedReader()
                            val path = input.readLine().split(' ')[1]
                            while (input.readLine().isNotEmpty()) Unit
                            asked += path
                            val (code, text) = answer(path)
                            val body = text.toByteArray()
                            c.getOutputStream().run { write("HTTP/1.1 $code X\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }
                        }
                    }
                }
            }
        }
    }

    fun stop() = server.close()
}

/** Фанфик по ссылке «Поделиться». */
class WebTest : UiTest() {
    private var count = 5
    private var broken = 0
    private val site = Site { path ->
        val n = path.substringAfterLast('/').toIntOrNull() ?: 0
        when {
            path == "/work/12345" -> 200 to page("Свет маяка", """<div><b>Фэндом:</b> <a href="/f">Шерлок</a></div><ul class="chapters">${(1..count).joinToString("") { "<li><a href='/work/12345/$it'>Глава $it. Ветер</a></li>" }}</ul>""")
            path.startsWith("/work/12345/") && n == broken -> 404 to "нет"
            path.startsWith("/work/12345/") -> 200 to page("Свет маяка", chapter(n))
            path.startsWith("/chain/") -> 200 to page("Цепь", "<h2>Глава $n</h2>" + chapter(n) + (if (n > 1) "<a href='/chain/${n - 1}'>Назад</a>" else "") + (if (n < 4) "<a href='/chain/${n + 1}'>Далее</a>" else ""))
            path == "/login" -> 200 to page("Вход", "<p>Войдите, чтобы читать.</p>")
            else -> 403 to "нельзя"
        }
    }

    private fun page(title: String, body: String) = "<html><head><title>$title</title></head><body><h1>$title</h1><a rel=author href='/u'>Анна Рунина</a>$body</body></html>"
    private fun chapter(n: Int) = "<div class='text'>" + (1..8).joinToString("") { "<p>${paragraph(n, it)}</p>" } + "</div>"

    init { settings { it.copy(network = true) }; app.sources.pause = 1; WorkManagerTestInitHelper.initializeTestWorkManager(app) }
    @After fun stop() = site.stop()

    @Test fun workWithChapterList() = runBlocking<Unit> {
        val b = assertIs<ImportResult.Added>(app.sources.importUrl("${site.root}/work/12345").single()).book
        assertEquals(listOf("Свет маяка", "Анна Рунина", "Шерлок", "${site.root}/work/12345"), listOf(b.title, b.author, b.fandom, b.sourceUrl))
        val content = app.files.content(b.id)
        assertEquals((1..5).map { "Глава $it. Ветер" }, app.files.index(content).chapters.map { it.title })
        assertEquals(paragraph(3, 2), app.files.chapter(content, 2).blocks[2].text)
        // Пока глав столько же, сайт спрашиваем один раз и ничего не скачиваем заново.
        site.asked.clear()
        assertEquals(UpdateResult.Same, app.sources.checkBook(b))
        assertEquals(listOf("/work/12345"), site.asked.toList())
        count = 7
        assertEquals(2, assertIs<UpdateResult.Appended>(app.sources.checkBook(b)).count)
        assertEquals(7, current(b).chapters)
    }

    /** Поделились серединой: предыдущие главы тоже попадают в книгу. */
    @Test fun chainOfChapters() = runBlocking<Unit> {
        val b = assertIs<ImportResult.Added>(app.sources.importUrl("${site.root}/chain/3").single()).book
        assertEquals((1..4).map { "Глава $it" }, app.files.index(app.files.content(b.id)).chapters.map { it.title })
    }

    /** Обрыв не оставляет половину книги, а вторая попытка не скачивает готовое заново. */
    @Test fun failureLeavesNothingAndResumes() = runBlocking<Unit> {
        broken = 4
        assertFailsWith<HttpError> { app.sources.importUrl("${site.root}/work/12345") }
        assertTrue(app.dao.allBooks().isEmpty())
        broken = 0
        site.asked.clear()
        app.sources.importUrl("${site.root}/work/12345")
        assertEquals(listOf("/work/12345", "/work/12345/4", "/work/12345/5"), site.asked.toList())
        assertEquals(5, app.dao.allBooks().single().chapters)
    }

    @Test fun pageWithoutTextIsNotABook() = runBlocking<Unit> {
        assertFailsWith<NotABook> { app.sources.importUrl("${site.root}/login") }
        assertTrue(app.dao.allBooks().isEmpty())
    }

    @Test fun shareShowsProgressAndResult() {
        val share = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Смотри, что нашла: ${site.root}/work/12345.")
        ActivityScenario.launch<MainActivity>(share).use {
            eventually("книга скачана") { app.sources.web.value?.results != null }
            await("Свет маяка"); await("Читать"); shot("60-shared")
            rule.onNodeWithText("Читать").performClick()
            await("Абзац 1.1.")
            assertNull(app.sources.web.value)
        }
    }

    @Test fun refusalIsExplained() {
        val share = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "${site.root}/closed")
        ActivityScenario.launch<MainActivity>(share).use { await("Сайт не отдаёт текст приложениям"); shot("61-refused") }
    }
}
