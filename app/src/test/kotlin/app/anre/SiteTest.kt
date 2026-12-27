package app.anre

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.work.testing.WorkManagerTestInitHelper
import app.anre.data.Book
import app.anre.data.HttpError
import app.anre.data.ImportResult
import app.anre.data.NotABook
import app.anre.data.SiteFile
import app.anre.data.SiteForbids
import app.anre.data.SiteOnly
import app.anre.data.UpdateResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Author.Today, Фикбук и другие сайты. Вместо сети — готовые ответы. */
@Config(qualifiers = "ru-w393dp-h873dp-xxhdpi")
class SiteTest : UiTest() {
    private class Reply(val body: ByteArray, val type: String, val code: Int = 200, val headers: Map<String, String> = emptyMap())
    private class Fake(val address: String, val r: Reply) : HttpURLConnection(URL(address)) {
        val sent = HashMap<String, String>()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun setRequestProperty(key: String, value: String) { sent[key] = value }
        override fun getResponseCode() = r.code
        override fun getContentType() = r.type
        override fun getContentLengthLong() = r.body.size.toLong()
        override fun getHeaderField(name: String) = r.headers[name]
        override fun getInputStream() = ByteArrayInputStream(r.body)
    }

    private val asked = ConcurrentLinkedQueue<Fake>()
    private val site = HashMap<String, Reply>()
    private val work = "https://author.today/work/668074"
    private val link = "https://author.today/work/download?id=668074&format=fb2"
    private val agent = "Mozilla/5.0 (Linux; Android 16; wv)"

    init {
        settings { it.copy(network = true) }
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        app.sources.pause = 1
        (app as TestApp).net = { url -> Fake(url, site[url] ?: Reply(ByteArray(0), "text/html", 404)).also { asked += it } }
        CookieManager.getInstance().setCookie("https://author.today/", "LoginCookie=abc")
    }

    @After fun forget() { CookieManager.getInstance().removeAllCookies(null); app.sources.forgetSites() }

    private fun page(url: String, html: String, code: Int = 200) { site[url] = Reply("<html><head><title>Свет маяка</title></head><body><h1>Свет маяка</h1>$html</body></html>".toByteArray(), "text/html; charset=utf-8", code) }
    private fun contents(chapters: Int) = page(work, "<ul class='table-of-content'>" + (1..chapters).joinToString("") { "<li><a href='/reader/668074/$it'>Глава $it</a></li>" } + "</ul>")
    private fun file(chapters: Int) {
        val zip = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { it.putNextEntry(ZipEntry("svet.fb2")); it.write(fb2(chapters = chapters).toByteArray()) } }
        site[link] = Reply(zip.toByteArray(), "application/zip", headers = mapOf("Content-Disposition" to "attachment; filename=\"svet_mayaka.fb2.zip\""))
    }
    private fun take(listed: Int): SiteFile = runBlocking { app.sources.fromSite(link, "https://author.today/reader/668074/3", agent, listed) }
    private fun taken(chapters: Int, listed: Int = chapters): Book { file(chapters); return current(assertIs<ImportResult.Added>(assertIs<SiteFile.Shelf>(take(listed)).result).book) }

    @Test fun buttonOnSitePutsBookOnShelf() {
        val b = taken(3)
        assertEquals(listOf("Свет маяка", work, "true", "3"), listOf(b.title, b.sourceUrl, b.subscribed.toString(), b.chapters.toString()))
        assertEquals(listOf("LoginCookie=abc", agent), asked.last().sent.let { listOf(it["Cookie"], it["User-Agent"]) })
    }

    @Test fun signInDoesNotLeaveItsSite() = runBlocking<Unit> {
        file(3)
        val real = site.getValue(link)
        site["https://cdn.example.com/f.zip"] = real
        site[link] = Reply(ByteArray(0), "text/html", 302, mapOf("Location" to "https://cdn.example.com/f.zip"))
        app.sources.fromSite(link, work, agent)
        val last = asked.last()
        assertEquals("https://cdn.example.com/f.zip", last.address)
        assertNull(last.sent["Cookie"]); assertNull(last.sent["Referer"])
    }

    /** Автор дописал главы: файл берём той же ссылкой, место чтения и книга остаются. */
    @Test fun newChaptersAreAddedByThemselves() = runBlocking<Unit> {
        val b = taken(3); contents(3)
        asked.clear()
        assertEquals(UpdateResult.Same, app.sources.checkBook(b))
        assertEquals(listOf(work), asked.map { it.address }, "пока глав столько же, файл не просим")
        assertNull(asked.first().sent["Cookie"], "оглавление открыто всем, вход для него не нужен")
        contents(5); file(5)
        assertEquals(2, assertIs<UpdateResult.Appended>(app.sources.checkBook(current(b))).count)
        assertEquals(5, current(b).chapters)
        assertEquals(UpdateResult.Same, app.sources.checkBook(current(b)))
    }

    /** Главы платные: в файле их нет. Сообщаем один раз и ведём на сайт. */
    @Test fun paidChaptersAreOnlyAnnounced() = runBlocking<Unit> {
        val b = taken(3); contents(5)
        assertEquals(UpdateResult.OnSite(2), app.sources.checkBook(b))
        assertEquals(UpdateResult.Same, app.sources.checkBook(current(b)), "второй раз о том же не говорим")
        assertEquals(listOf(2, 3), current(b).let { listOf(it.newChapters, it.chapters) })
        contents(6)
        assertEquals(UpdateResult.OnSite(3), app.sources.checkBook(current(b)))
        app.sources.seenOnSite(current(b))
        assertEquals(0, current(b).newChapters)
        assertEquals(UpdateResult.Same, app.sources.checkBook(current(b)))
    }

    @Test fun oldSignInDoesNotBreakTheCheck() = runBlocking<Unit> {
        val b = taken(3); contents(4)
        site[link] = Reply("<html><body>Войдите</body></html>".toByteArray(), "text/html")
        assertEquals(UpdateResult.OnSite(1), app.sources.checkBook(b))
        site[link] = Reply(ByteArray(0), "text/html", 403)
        assertEquals(UpdateResult.Same, app.sources.checkBook(current(b)))
        // Читатель скачал файл на сайте сам: книга дописана, напоминание снято.
        file(4)
        assertEquals(1, assertIs<UpdateResult.Appended>(assertIs<SiteFile.Update>(take(4)).result).count)
        assertEquals(1, runBlocking { app.dao.allBooks() }.size)
        assertEquals(3, current(b).firstNewChapter)
    }

    /** Книгу принесли файлом раньше и только потом указали ссылку. */
    @Test fun bookAddedByHandIsComparedByTitles() = runBlocking<Unit> {
        val b = importBook(fb2(chapters = 3)); contents(5)
        app.library.edit(b.id) { it.copy(sourceUrl = "https://author.today/reader/668074/1", subscribed = true) }
        assertEquals(UpdateResult.OnSite(2), app.sources.checkBook(current(b)))
    }

    @Test fun pageInsteadOfFileIsNotABook() = runBlocking<Unit> {
        page(link, "<p>Скачивание запрещено автором</p>")
        assertFailsWith<NotABook> { app.sources.fromSite(link, work, agent) }
        assertTrue(app.dao.allBooks().isEmpty())
    }

    /** Фикбук: файл платный, поэтому по главам книгу не собираем, а следим за оглавлением. */
    @Test fun watchedWorkWithoutFile() = runBlocking<Unit> {
        val fic = "https://ficbook.net/readfic/415130"
        fun parts(n: Int) = page(fic, "<ul class='list-of-fanfic-parts'>" + (1..n).joinToString("") { "<li><a href='/readfic/415130/$it#part_content'>Часть $it</a></li>" } + "</ul>")
        parts(2)
        assertFailsWith<SiteOnly> { app.sources.importUrl("$fic/1") }
        assertTrue(asked.isEmpty(), "к сайту даже не обращались")
        app.sources.addFeed("https://ficbook.net/readfic/415130/2#part_content")
        assertEquals(listOf(fic to "Свет маяка"), app.dao.allFeeds().map { it.url to it.title })
        assertTrue(app.sources.checkAll().items.isEmpty())
        parts(4)
        assertEquals(listOf("Часть 3", "Часть 4"), app.sources.checkAll().items.map { it.title })
        page(fic, "", 403)
        assertEquals(1, app.sources.checkAll().errors)
    }

    @Test fun closedSiteIsLeftAlone() = runBlocking<Unit> {
        assertFailsWith<SiteForbids> { app.sources.importUrl("https://www.royalroad.com/fiction/1/x") }
        assertTrue(asked.isEmpty())
    }

    /** Самиздат сам предлагает файл всем: берём и обновляем без участия читателя. */
    @Test fun samizdatWorkIsTakenAndUpdated() = runBlocking<Unit> {
        val at = "https://samlib.ru/k/kamber/miss_granger.shtml"
        val fb2 = "https://samlib.ru/img/k/kamber/kamber--miss_granger.fb2.zip"
        page(at, "<b>Скачать: <a href='/img/k/kamber/kamber--miss_granger.fb2.zip'>FB2</a>, <a href='/img/k/kamber/kamber--miss_granger.epub'>Epub</a></b>")
        file(3); site[fb2] = site.getValue(link)
        val b = assertIs<ImportResult.Added>(app.sources.importUrl(at).single()).book
        assertEquals(at, b.sourceUrl)
        file(4); site[fb2] = site.getValue(link)
        assertEquals(1, assertIs<UpdateResult.Appended>(app.sources.checkBook(b)).count)
    }

    @Test fun ao3GivesHtml() = runBlocking<Unit> {
        val url = "https://archiveofourown.org/downloads/77/work.html"
        fun ao3(n: Int) { site[url] = Reply(("<html><head><title>Light</title></head><body><div id='preface'><h1>Light</h1><div class='byline'>by <a rel='author'>Ann</a></div></div><div id='chapters' class='userstuff'>" +
            (1..n).joinToString("") { "<div class='meta group'><h2 class='heading'>Chapter $it</h2></div><div class='userstuff'><p>${paragraph(it, 1)}</p></div>" } + "</div></body></html>").toByteArray(), "text/html; charset=utf-8") }
        ao3(2)
        val b = assertIs<ImportResult.Added>(app.sources.importUrl("https://archiveofourown.org/works/77/chapters/5").single()).book
        assertEquals(listOf("Light", "Ann", "2"), listOf(b.title, b.author, b.chapters.toString()))
        ao3(3)
        assertEquals(1, assertIs<UpdateResult.Appended>(app.sources.checkBook(b)).count)
        site[url] = Reply("<h1>Shields are up!</h1>".toByteArray(), "text/html", 403)
        assertFailsWith<HttpError> { app.sources.checkBook(current(b)) }
    }

    // ---------- Экран ----------

    private fun web(v: View): WebView? = v as? WebView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { web(g.getChildAt(it)) } }
    private fun ActivityScenario<MainActivity>.web(block: (WebView) -> Unit) = onActivity { block(web(it.window.decorView)!!) }

    @Test fun downloadOnPageShowsBookAndOpensIt() {
        file(3); contents(3)
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            await("Сеть"); rule.onNodeWithText("Сеть").performClick()
            await("Сайты с книгами"); shot("92-sites")
            rule.onNodeWithText("Author.Today").performClick()
            await("где вы остановились"); shot("93-site")
            s.web { w ->
                assertEquals("https://author.today/", shadowOf(w).lastLoadedUrl)
                assertTrue(w.settings.javaScriptEnabled && !w.settings.allowFileAccess && !w.settings.allowContentAccess)
                w.webViewClient.onPageStarted(w, "$work", null)
            }
            awaitButton("Следить за новыми главами")
            s.web { w -> shadowOf(w).downloadListener.onDownloadStart(link, agent, "", "application/zip", 1) }
            eventually("книга скачана") { runBlocking { app.dao.allBooks() }.size == 1 && shown("Читать") }
            shot("94-site-taken")
            rule.onNodeWithText("Читать").performClick()
            await("Абзац 1.1.")
        }
    }

    /** Библиотека на Author.Today: следим сразу за всем списком, повторное нажатие ничего не удваивает. */
    @Test fun libraryIsFollowedWhole() = runBlocking<Unit> {
        val b = taken(3); contents(3)
        app.library.edit(b.id) { it.copy(subscribed = false) }
        for (n in 1..2) page("https://author.today/work/$n", "<ul class='table-of-content'><li><a href='/reader/$n/1'>Глава 1</a></li></ul>")
        val list = listOf("https://author.today/work/1", "https://author.today/work/1?x", "https://author.today/work/2", "https://author.today/work/3", work)
        assertEquals(3, app.sources.followAll(list), "книгу 3 с сайта сняли")
        assertEquals(3, app.sources.followAll(list))
        assertEquals(listOf("https://author.today/work/1", "https://author.today/work/2"), app.dao.allFeeds().map { it.url }.sorted())
        assertTrue(current(b).subscribed)
    }

    @Test fun ownLibraryIsRememberedAndForgotten() {
        app.sources.rememberLibrary("https://example.com/u/a/library"); assertNull(app.sources.siteLibrary.value)
        app.sources.rememberLibrary("https://author.today/u/reader/library")
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            await("Подписки"); rule.onNodeWithText("Подписки").performClick()
            awaitButton("Следить за всеми книгами на странице"); shot("97-site-library")
            s.web { w -> assertEquals("https://author.today/u/reader/library", shadowOf(w).lastLoadedUrl) }
        }
        app.sources.forgetSites(); assertNull(app.sources.siteLibrary.value)
    }

    /** Вкладка открывается там, где читатель остановился, ничего не ставит на полку и прячется. */
    @Test fun tabKeepsPlaceAndHides() {
        contents(1)
        runBlocking { app.sources.addFeed(work); contents(3); app.sources.checkAll() }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            await("Подписки"); rule.onNodeWithText("Подписки").performClick()
            await("где вы остановились")
            // Число новых глав приходит из базы своим чередом, иногда позже самой страницы.
            rule.waitUntil(10_000) { rule.onAllNodes(androidx.compose.ui.test.hasStateDescription("2 новые главы")).fetchSemanticsNodes().size == 1 }
            shot("98-author-today")
            val chapter = "https://author.today/reader/668074/2"
            s.web { w ->
                assertEquals("https://author.today/", shadowOf(w).lastLoadedUrl)
                w.webViewClient.onPageStarted(w, chapter, null)
                w.webViewClient.onPageStarted(w, "https://author.today/account/login", null)
                w.webViewClient.onPageStarted(w, "https://vk.example.com/login", null)
            }
            await("vk.example.com")
            rule.onNodeWithText("Главная").performClick(); eventually("главная") { !shown("vk.example.com") }
            rule.onNodeWithText("Подписки").performClick(); awaitButton("Не следить за новыми главами")
            s.web { w -> assertEquals(chapter, shadowOf(w).lastLoadedUrl) }
            settings { it.copy(authorTodayTab = false) }
            eventually("вкладки нет") { !shown("Подписки") }
        }
        assertTrue(runBlocking { app.dao.allBooks() }.isEmpty())
    }

    @Test fun tabExplainsNetwork() {
        settings { it.copy(network = false) }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Подписки"); rule.onNodeWithText("Подписки").performClick()
            await("Здесь откроется Author.Today"); shot("99-author-today-off")
        }
        assertTrue(asked.isEmpty())
    }

    @Test fun refusedDownloadIsExplained() {
        val share = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Читаю: $work")
        ActivityScenario.launch<MainActivity>(share).use { s ->
            await("где вы остановились")
            s.web { w -> shadowOf(w).downloadListener.onDownloadStart("blob:https://author.today/1", agent, "", "application/zip", 1) }
            await("Сайт не отдал файл")
        }
    }

    @Test fun bellFollowsAndUnfollows() {
        contents(2)
        val share = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, work)
        ActivityScenario.launch<MainActivity>(share).use {
            awaitButton("Следить за новыми главами")
            rule.onNodeWithContentDescription("Следить за новыми главами").performClick()
            await("Проверка в фоне выключена"); shot("95-site-follow")
            rule.onNodeWithText("Включить").performClick()
            eventually("проверка включена") { runBlocking { app.settings.data.first() }.backgroundChecks }
            rule.onNode(hasContentDescription("Не следить за новыми главами")).performClick()
            eventually("подписки нет") { runBlocking { app.dao.allFeeds() }.isEmpty() }
        }
    }

    @Test fun announcedChaptersLeadToTheSite() {
        val b = taken(3); contents(5)
        runBlocking { app.sources.checkBook(b) }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Новых глав на сайте: 2"); shot("96-site-news")
            rule.onNodeWithText("Открыть на сайте").performClick()
            await("Author.Today")
            eventually("напоминание снято") { current(b).newChapters == 0 }
        }
    }
}
