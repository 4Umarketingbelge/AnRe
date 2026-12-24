package app.anre

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import app.anre.core.Limits
import app.anre.data.BookFiles
import app.anre.data.Http
import app.anre.data.ImportResult
import app.anre.data.Insecure
import app.anre.data.NotABook
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.net.ssl.SSLException
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import app.anre.core.Wikisource
import app.anre.data.HttpError
import app.anre.data.SiteMarks
import app.anre.data.Sources

/** Каталог, устроенный как большие русские библиотеки: 20 книг на страницу, первой у книги идёт ссылка на автора. */
@Config(qualifiers = "ru-w393dp-h873dp-xxhdpi")
class CatalogTest : UiTest() {
    private val asked = ConcurrentLinkedQueue<String>()
    private val server = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    private val root = "http://127.0.0.1:${server.localPort}"
    private class Reply(val type: String, val body: ByteArray, val code: Int = 200, val location: String? = null)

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
                            val r = answer(path)
                            val head = "HTTP/1.1 ${r.code} X\r\nContent-Type: ${r.type}\r\nContent-Length: ${r.body.size}\r\nConnection: close\r\n" + (r.location?.let { "Location: $it\r\n" } ?: "") + "\r\n"
                            c.getOutputStream().run { write(head.toByteArray()); write(r.body); flush() }
                        }
                    }
                }
            }
        }
    }

    /** Картинки готовим и один раз читаем в потоке теста: родная часть Robolectric, впервые вызванная из фонового потока, роняет всю JVM. */
    private lateinit var pictures: List<ByteArray>
    @Before fun draw() {
        pictures = List(7) { n ->
            ByteArrayOutputStream().also { o -> Bitmap.createBitmap(120, 175, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF203040.toInt() + n * 0x1A1410) }.compress(Bitmap.CompressFormat.PNG, 90, o) }.toByteArray()
        }
        val f = app.files.temp().apply { writeBytes(pictures[0]) }
        assertEquals(120 to 175, BookFiles.size(f))
        assertNotNull(BookFiles.decode(f, 360))
    }

    @After fun stop() = server.close()

    private fun feed(title: String, body: String) =
        Reply("application/atom+xml", """<?xml version="1.0" encoding="utf-8"?><feed xmlns="http://www.w3.org/2005/Atom"><title>$title</title>$body</feed>""".toByteArray())

    private fun book(n: Int) = """<entry><title>Книга $n</title><id>tag:book:$n</id><author><name>Анна Рунина</name></author>
        <link href="/opds/author/5" rel="related" type="application/atom+xml" title="Все книги автора Анна Рунина"/>
        <link href="/b/$n" rel="alternate" type="text/html" title="Книга на сайте"/><category term="Приключения" label="Приключения"/>
        <content type="text/html">&lt;p&gt;История смотрителя маяка № $n.&lt;/p&gt;Формат: fb2</content>
        <link href="/i/$n.jpg" rel="http://opds-spec.org/image/thumbnail" type="image/jpeg"/>
        <link href="/b/$n/fb2" rel="http://opds-spec.org/acquisition/open-access" type="application/fb2+zip"/>
        <link href="/b/$n/epub" rel="http://opds-spec.org/acquisition/open-access" type="application/epub+zip"/></entry>"""

    private fun answer(path: String): Reply {
        val n = Regex("""\d+""").find(path)?.value?.toInt() ?: 0
        fun go(title: String, to: String) = """<entry><title>$title</title><id>$to</id><link href="$to" type="application/atom+xml;profile=opds-catalog"/></entry>"""
        return when {
            // Как у больших библиотек: поиск даёт сперва разделы, авторов и только потом серии с книгами.
            path == "/lib" -> feed("Большая библиотека", """<link href="/lib/search?q={searchTerms}" rel="search" type="application/atom+xml"/>""" + go("Новинки", "/opds/new/0"))
            path.startsWith("/lib/search?q=") -> feed("Поиск", go("Поиск авторов", "/lib/authors") + go("Поиск книг", "/lib/books"))
            path == "/lib/books" -> feed("Книги", "")
            path == "/lib/authors" -> feed("Авторы", go("Рунина Ольга", "/lib/other") + go("Рунина Анна Игоревна", "/lib/anna"))
            path == "/lib/other" -> Reply("text/plain", ByteArray(0), 500)
            path == "/lib/anna" -> feed("Рунина", go("Книги по алфавиту", "/opds/new/0") + go("Книги по сериям", "/lib/series"))
            path == "/lib/series" -> feed("Серии", go("Южные ветра", "/opds/new/1") + go("Северные маяки", "/lib/lights"))
            path == "/lib/lights" -> feed("Северные маяки", (1..4).joinToString("") { book(it).replace("Книга $it", "Маяк $it").replace("Формат: fb2", "Серия: Северные маяки #$it") })
            path == "/opds" -> feed("Библиотека", """<entry><title>Новинки</title><id>new</id><link href="/opds/new/0" type="application/atom+xml;profile=opds-catalog"/></entry>""")
            path.startsWith("/opds/new/") -> feed("Новинки", (if (n < 2) """<link href="/opds/new/${n + 1}" rel="next" type="application/atom+xml;profile=opds-catalog"/>""" else "") + (1..20).joinToString("") { book(n * 20 + it) })
            path.startsWith("/i/") -> Reply("image/jpeg", pictures[n % pictures.size])
            path == "/b/13/fb2" -> Reply("text/html; charset=utf-8", "<html><body><p>Книга недоступна</p></body></html>".toByteArray())
            path.endsWith("/fb2") -> Reply("", ByteArray(0), 302, "/files/$n")
            path.startsWith("/files/") -> Reply("application/zip", ByteArrayOutputStream().also { o ->
                ZipOutputStream(o).use { z -> z.putNextEntry(ZipEntry("kniga.$n.fb2")); z.write(fb2("Книга $n", "Рунина", 2).toByteArray()) }
            }.toByteArray())
            else -> Reply("text/plain", ByteArray(0), 404)
        }
    }

    private fun tap(text: String) = rule.onAllNodesWithText(text).onFirst().performClick()

    @Test fun bookFromCatalogIsDownloadedAndOpened() {
        settings { it.copy(network = true) }
        runBlocking { app.sources.addFeed("$root/opds") }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Сеть"); tap("Сеть")
            await("Библиотека"); tap("Библиотека")
            await("Новинки"); tap("Новинки")
            await("Книга 1"); rule.waitUntil(10_000) { asked.any { it.startsWith("/i/") } }
            shot("50-catalog")
            // Следующие страницы приходят сами.
            seek("Книга 45")
            assertTrue("/opds/new/2" in asked)
            shot("51-catalog-more")
            bringUp("Книга 45"); rule.mainClock.advanceTimeBy(1000); tap("Книга 45")
            await("История смотрителя маяка № 45."); await("Скачать FB2"); shot("52-catalog-book")
            assertTrue(asked.none { it.startsWith("/opds/author") }, "нажатие на книгу не уводит к автору")
            tap("Скачать FB2")
            await("Читать"); shot("53-catalog-got")
            assertEquals("Книга 45", runBlocking { app.dao.books().first() }.single().title)
            tap("Читать")
            await("Абзац 1.1.")
            // Возврат приводит в то же место списка, а не в его начало.
            it.onActivity { a -> a.onBackPressedDispatcher.onBackPressed() }
            await("Уже на полке")
            assertEquals(1, asked.count { p -> p == "/opds/new/0" })
        }
    }

    /** Есть тома 1, 2 и 4: пропуск виден, и том находится в своём каталоге. */
    @Test fun missingVolumeIsFoundInOwnCatalogues() {
        settings { it.copy(network = true) }
        runBlocking { app.sources.addFeed("$root/lib"); app.sources.addFeed("$root/opds") }
        for (n in listOf(1, 2, 4)) importBook(fb2("Том $n", number = n, chapters = 2), "$n.fb2")
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Книги"); tap("Книги")
            await("Том 4"); tap("Том 4")
            await("Северные маяки #4"); tap("Северные маяки #4")
            await("Не хватает томов: 3"); shot("57-gap")
            rule.onAllNodesWithText("Нет тома 3").onFirst().performClick()
            await("Похоже, это он"); await("Маяк 3")
            rule.mainClock.advanceTimeBy(1000); shot("58-gap-found")
            assertTrue(asked.none { a -> a == "/lib/other" } || asked.size < 40)
            tap("Маяк 3"); await("Скачать FB2"); tap("Скачать FB2")
            await("Читать")
            // Файл назвал свой цикл сам; у книги без цикла он ставится по запросу.
            assertEquals(4, runBlocking { app.dao.allBooks() }.count { b -> b.series == "Северные маяки" })
        }
    }

    /** Известные библиотеки видны сразу, а нужный раздел любого каталога закрепляется рядом с ними. */
    @Test fun librariesAndPinnedSections() {
        settings { it.copy(network = true) }
        runBlocking { app.sources.addFeed("$root/opds") }
        fun feeds() = runBlocking { app.dao.allFeeds() }.map { it.title }.sorted()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Сеть"); tap("Сеть")
            await("Бесплатные библиотеки"); shot("55-libraries")
            seek("Викитека"); tap("Викитека")
            // Разделы Викитеки известны заранее, запрос к сайту для них не нужен.
            await("Романы"); await("Повести"); shot("56-wikisource")
            awaitButton("Закрепить в каталогах")
            rule.onNodeWithContentDescription("Закрепить в каталогах").performClick()
            eventually("каталог закреплён") { feeds() == listOf("Библиотека", "Викитека") }
            it.onActivity { a -> a.onBackPressedDispatcher.onBackPressed() }
            // Закреплённые каталоги читаются из базы и сдвигают список: нажимаем, когда он встал на место.
            await("OPDS · "); rule.mainClock.advanceTimeBy(1000); rule.waitForIdle()
            seek("Библиотека"); tap("Библиотека")
            await("Новинки"); tap("Новинки"); await("Книга 1")
            awaitButton("Закрепить в каталогах")
            rule.onNodeWithContentDescription("Закрепить в каталогах").performClick()
            eventually("раздел закреплён") { feeds() == listOf("Библиотека", "Викитека", "Новинки") }
            awaitButton("Убрать из каталогов"); shot("57-pinned")
            rule.onNodeWithContentDescription("Убрать из каталогов").performClick()
            eventually("раздел убран") { feeds() == listOf("Библиотека", "Викитека") }
        }
    }

    /** Викитека просит заходить реже: ждём, сколько сказано, и показываем книги, а не ошибку. */
    @Test fun busySiteIsAskedAgain() = runBlocking<Unit> {
        val tried = ArrayList<String>()
        var wait = "1"
        val http = Http(app, open = { url ->
            tried += url
            val body = (if (tried.size < 3) "too many" else """{"query":{"pages":[{"title":"На Луне (Циолковский)","index":1}]}}""").toByteArray()
            object : HttpURLConnection(URL(url)) {
                override fun getResponseCode() = if (body.size < 10) 429 else 200
                override fun getInputStream() = body.inputStream()
                override fun getContentLengthLong() = body.size.toLong()
                override fun getContentType() = "application/json"
                override fun getHeaderField(name: String?): String? = wait.takeIf { name == "Retry-After" }
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun connect() = Unit
            }
        }) { true }
        val sources = Sources(app.library, http, SiteMarks(app))
        val novels = sources.feed(Wikisource.ROOT).entries.first { it.title == "Романы" }.navigation!!.url
        assertTrue(tried.isEmpty())
        assertEquals("На Луне", sources.feed(novels).entries.single().title)
        assertEquals(listOf(novels, novels, novels), tried)
        // Долгого ожидания без объяснений быть не должно.
        wait = "600"; tried.clear()
        assertEquals(429, assertFailsWith<HttpError> { sources.feed(novels) }.code)
    }

    @Test fun webPageIsNotTakenForABook() = runBlocking<Unit> {
        settings { it.copy(network = true) }
        assertFailsWith<NotABook> { app.sources.importUrl("$root/b/13/fb2", "Книга 13", "application/fb2+zip") }
        assertTrue(app.dao.books().first().isEmpty())
        assertIs<ImportResult.Added>(app.sources.importUrl("$root/b/14/fb2", "Книга 14", "application/fb2+zip").single())
    }

    @Test fun coversAreCachedAndMissingOnesAreHarmless() = runBlocking<Unit> {
        settings { it.copy(network = true) }
        assertNotNull(app.catalog.cover("$root/i/3.jpg"))
        assertNotNull(app.catalog.cover("$root/i/3.jpg"))
        assertEquals(1, asked.count { it == "/i/3.jpg" })
        assertEquals(null, app.catalog.cover("$root/nothing"))
    }

    /** Без шифрования файл скачивается, только если читатель сам на это согласился. */
    @Test fun plainHttpNeedsConsent() = runBlocking<Unit> {
        val tried = ArrayList<String>()
        val http = Http(app, open = { url ->
            tried += url
            object : HttpURLConnection(URL(url)) {
                private val real = URL("$root/files/5").openConnection() as HttpURLConnection
                override fun getResponseCode() = if (url.startsWith("https")) throw SSLException("plain") else real.responseCode
                override fun getInputStream() = real.inputStream
                override fun getContentLengthLong() = real.contentLengthLong
                override fun getContentType() = real.contentType
                override fun getHeaderField(name: String?): String? = real.getHeaderField(name)
                override fun disconnect() = real.disconnect()
                override fun usingProxy() = false
                override fun connect() = Unit
            }
        }) { true }
        val to = app.files.temp()
        assertFailsWith<Insecure> { http.get("http://files.example.org/a.zip", to, Limits.FILE) }
        assertEquals(listOf("https://files.example.org/a.zip"), tried)
        http.get("http://files.example.org/a.zip", to, Limits.FILE, insecure = true)
        assertTrue(to.length() > 100)
        // Обычный сбой https не превращается в предложение отказаться от шифрования.
        assertFailsWith<SSLException> { http.get("https://files.example.org/a.zip", to, Limits.FILE, insecure = true) }
    }

    /** Страница меняется, пока палец ещё на ползунке, и остаётся видна над панелью. */
    @Test fun styleChangesAreVisibleWhileDragging() {
        val b = shelf()
        ActivityScenario.launch<MainActivity>(MainActivity.bookIntent(app, b.id)).use {
            await("Абзац 3.6.")
            fun height() = rule.onAllNodesWithText("Абзац 3.7.", substring = true).fetchSemanticsNodes().firstOrNull()?.size?.height ?: 0
            rule.onAllNodes(isRoot()).onFirst().performTouchInput { down(Offset(width * 0.5f, height * 0.5f)); up() }
            rule.mainClock.advanceTimeBy(1000)
            awaitButton("Оформление")
            rule.onNodeWithContentDescription("Оформление").performClick()
            await("Кегль")
            assertEquals(1, rule.onAllNodes(isRoot()).fetchSemanticsNodes().size, "панель — не отдельное окно и ничего не затемняет")
            bringUp("Кегль")
            val before = height()
            val slider = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).onFirst()
            slider.performTouchInput { down(Offset(width * 0.3f, height / 2f)); moveTo(Offset(width * 0.5f, height / 2f)); moveTo(Offset(width * 0.62f, height / 2f)) }
            rule.waitUntil(10_000) { height() != before }
            shot("54-style-live")
            slider.performTouchInput { up() }
            it.onActivity { a -> a.onBackPressedDispatcher.onBackPressed() }
            rule.waitUntil(5_000) { !shown("Кегль") }
            assertTrue(shown("Абзац"), "«Назад» закрывает панель, а не книгу")
        }
    }

    /** В настройках вне книги над ползунками стоит образец страницы. */
    @Test fun settingsShowSamplePage() {
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Опции"); tap("Опции"); await("Оформление"); tap("Оформление")
            seek("Оформление страницы"); bringUp("Оформление страницы")
            tap("Оформление страницы")
            await("Глава первая"); await("Снег шёл весь вечер"); shot("55-style-sample")
        }
    }

    private fun bringUp(text: String) {
        repeat(12) {
            val y = rule.onAllNodesWithText(text).onFirst().fetchSemanticsNode().boundsInRoot
            if (y.height > 0 && y.bottom < rule.onAllNodes(isRoot()).fetchSemanticsNodes().first().size.height * 0.9f) return
            rule.onAllNodes(isRoot()).onFirst().performTouchInput { pull() }
            rule.waitForIdle()
        }
    }

    private fun androidx.compose.ui.test.TouchInjectionScope.pull() {
        down(Offset(width * 0.5f, height * 0.9f)); repeat(8) { moveBy(Offset(0f, -height * 0.03f)) }; advanceEventTime(300); up()
    }
}
