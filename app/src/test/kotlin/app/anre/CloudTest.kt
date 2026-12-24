package app.anre

import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import app.anre.core.BookError
import app.anre.data.Cloud
import app.anre.data.CloudClosed
import app.anre.data.CloudFolder
import app.anre.data.Http
import app.anre.data.NotABook
import app.anre.data.UpdateRejected
import app.anre.data.Updater
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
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

/** Папки Google Диска и Dropbox и новая версия с GitHub. Вместо сети — готовые ответы. */
@Config(qualifiers = "ru-w393dp-h873dp-xxhdpi")
class CloudTest : UiTest() {
    private class Reply(val body: ByteArray, val type: String = "application/octet-stream", val code: Int = 200, val headers: Map<String, String> = emptyMap())
    private class Fake(url: String, val r: Reply) : HttpURLConnection(URL(url)) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = r.code
        override fun getContentType() = r.type
        override fun getContentLengthLong() = r.body.size.toLong()
        override fun getHeaderField(name: String) = r.headers[name]
        override fun getInputStream() = ByteArrayInputStream(r.body)
    }

    private val asked = ConcurrentLinkedQueue<String>()
    private val site = HashMap<String, Reply>()
    private val http by lazy { Http(app, { url -> asked += url; Fake(url, site[url] ?: Reply(ByteArray(0), code = 404)) }) { true } }
    private val cloud by lazy { Cloud(app.library, http) { link, title -> titles += link to title } }
    private val titles = ArrayList<Pair<String, String>>()

    private fun id(n: Int) = "folder-or-file-%04d".format(n)
    private fun folder(n: Int, title: String, vararg entries: Triple<Int, String, Boolean>) {
        site["https://drive.google.com/embeddedfolderview?id=${id(n)}#list"] = Reply(
            ("<html><head><title>$title</title></head><body>" + entries.joinToString("") { (i, name, dir) ->
                val href = if (dir) "https://drive.google.com/drive/folders/${id(i)}" else "https://drive.google.com/file/d/${id(i)}/view?usp=drive_web"
                """<div class="flip-entry"><a href="$href"><div class="flip-entry-title">$name</div></a></div>"""
            } + "</body></html>").toByteArray(), "text/html; charset=utf-8",
        )
    }
    private fun fileUrl(n: Int) = "https://drive.usercontent.google.com/download?id=${id(n)}&export=download&confirm=t"
    private fun book(n: Int, title: String) { site[fileUrl(n)] = Reply(fb2(title, "Рунина", 2).toByteArray()) }
    private val link = "https://drive.google.com/drive/folders/${id(1)}?usp=sharing"
    private fun titles() = runBlocking { app.dao.allBooks() }.map { it.title }.sorted()

    @Test fun driveFolderWithNestedOnes() = runBlocking<Unit> {
        folder(1, "Книги", Triple(2, "Маяк.fb2", false), Triple(3, "Фанфики", true), Triple(4, "обложка.jpg", false))
        folder(3, "Фанфики", Triple(5, "Тень.fb2", false), Triple(6, "Ещё глубже", true), Triple(7, "Маяк (копия).fb2", false))
        // Папка с ярлыком на саму себя не должна зациклить обход.
        folder(6, "Ещё глубже", Triple(8, "Лёд.fb2", false), Triple(1, "Книги", true))
        book(2, "Маяк"); book(5, "Тень"); book(7, "Маяк"); book(8, "Лёд")
        val r = cloud.sync(listOf(link))
        assertNull(r.stopped)
        assertEquals(listOf(4, 3, 1, 0), listOf(r.seen, r.added, r.duplicates, r.failedCount))
        assertEquals(listOf("Лёд", "Маяк", "Тень"), titles())
        assertEquals("Книги/Фанфики/Ещё глубже", app.dao.allBooks().single { it.title == "Лёд" }.folder)
        assertTrue(app.dao.allBooks().all { it.ready }, "книги из облака сразу лежат в библиотеке")
        assertEquals(listOf(link to "Книги"), titles)

        // Второй раз скачивается только новое, даже дубликат не качается снова.
        asked.clear()
        folder(6, "Ещё глубже", Triple(8, "Лёд.fb2", false), Triple(9, "Новая.fb2", false)); book(9, "Новая")
        assertEquals(1, cloud.sync(listOf(link)).added)
        assertEquals(listOf(fileUrl(9)), asked.filter { "download" in it })

        // Папку убрали и добавили снова: проверяется всё, но лишних копий не появляется.
        cloud.forget(link)
        assertEquals(5, cloud.sync(listOf(link)).duplicates)
    }

    @Test fun oneBadFileDoesNotStopTheRest() = runBlocking<Unit> {
        folder(1, "Книги", Triple(2, "Запрет.fb2", false), Triple(3, "Маяк.fb2", false), Triple(4, "Битая.epub", false), Triple(5, "Закрытая", true))
        site[fileUrl(2)] = Reply("<html>Quota exceeded</html>".toByteArray(), "text/html; charset=utf-8")
        book(3, "Маяк")
        site[fileUrl(4)] = Reply(ByteArray(500) { 7 })
        val r = cloud.sync(listOf(link))
        assertNull(r.stopped)
        assertEquals(listOf(1, 2, 1), listOf(r.added, r.failedCount, r.lostFolders))
        assertEquals(BookError.NETWORK, r.failed.single { it.first == "Запрет.fb2" }.second)
        // Недоступный сегодня файл в другой день скачается.
        book(2, "Запрет")
        assertEquals(1, cloud.sync(listOf(link)).added)
    }

    @Test fun stopsWhenNothingIsGiven() = runBlocking<Unit> {
        folder(1, "Книги", *Array(40) { Triple(10 + it, "Книга $it.fb2", false) })
        for (n in 10..49) site[fileUrl(n)] = Reply("<html>Quota exceeded</html>".toByteArray(), "text/html")
        val r = cloud.sync(listOf(link))
        assertIs<NotABook>(r.stopped)
        assertTrue(asked.size < 15, "запросов: ${asked.size}")
        assertTrue(!r.running)
    }

    @Test fun closedFolderIsExplained() = runBlocking<Unit> {
        assertIs<CloudClosed>(cloud.sync(listOf(link)).stopped)
        val box = "https://www.dropbox.com/scl/fo/abc/Hash?rlkey=k&dl=0"
        site["https://www.dropbox.com/scl/fo/abc/Hash?rlkey=k&dl=1"] = Reply("<!DOCTYPE html><html></html>".toByteArray(), "text/html; charset=utf-8")
        assertIs<CloudClosed>(cloud.sync(listOf(box)).stopped)
        // Рядом с закрытой папкой открытая всё равно проверяется.
        folder(1, "Книги", Triple(2, "Маяк.fb2", false)); book(2, "Маяк")
        val r = cloud.sync(listOf(box, link))
        assertIs<CloudClosed>(r.stopped)
        assertEquals(1, r.added)
    }

    @Test fun dropboxFolder() = runBlocking<Unit> {
        fun zip(vararg f: Pair<String, String>) = ByteArrayOutputStream().also { o ->
            ZipOutputStream(o).use { z -> z.putNextEntry(ZipEntry("/")); z.closeEntry(); for ((n, t) in f) { z.putNextEntry(ZipEntry(n)); if (t.isNotEmpty()) z.write(t.toByteArray()); z.closeEntry() } }
        }.toByteArray()
        val url = "https://www.dropbox.com/scl/fo/abc/Hash?rlkey=k&dl=1"
        val inside = "https://uc1.dl.dropboxusercontent.com/zip_download_get/x"
        fun serve(body: ByteArray) { site[url] = Reply(ByteArray(0), code = 302, headers = mapOf("Location" to inside)); site[inside] = Reply(body, "application/zip", headers = mapOf("Content-Disposition" to "attachment; filename=\"Books.zip\"; filename*=UTF-8''%D0%9A%D0%BD%D0%B8%D0%B3%D0%B8.zip")) }
        val mayak = "Маяк.fb2" to fb2("Маяк", "Рунина", 2)
        val shade = "Фанфики/Про маяк/Тень.fb2" to fb2("Тень", "Рунина", 2)
        serve(zip(mayak, "Фанфики/" to "", shade, "Фанфики/заметки.docx.tmp" to "x"))
        val r = cloud.sync(listOf("https://www.dropbox.com/scl/fo/abc/Hash?rlkey=k&dl=0"))
        assertNull(r.stopped)
        assertEquals(listOf("Маяк", "Тень"), titles())
        assertEquals("Книги/Фанфики/Про маяк", app.dao.allBooks().single { it.title == "Тень" }.folder)
        serve(zip(mayak, shade, "Лёд.fb2" to fb2("Лёд", "Рунина", 2)))
        cloud.sync(listOf("https://www.dropbox.com/scl/fo/abc/Hash?rlkey=k&dl=0")).let { assertEquals(listOf(3, 1, 0), listOf(it.seen, it.added, it.duplicates)) }
    }

    @Test fun newVersionComesFromProjectPage() = runBlocking<Unit> {
        val updater = Updater(app, http)
        // Пока проект закрыт, GitHub отвечает, что его нет.
        assertTrue(assertFailsWith<UpdateRejected> { updater.check("", false) }.closed)
        fun release(build: Int) { site["https://api.github.com/repos/4Umarketingbelge/AnRe/releases/latest"] = Reply("""{"body":"Новое","assets":[{"name":"AnRe-3.0.0-$build.apk","browser_download_url":"https://github.com/a.apk"}]}""".toByteArray(), "application/json") }
        release(BuildConfig.VERSION_CODE)
        assertNull(updater.check("", false))
        release(BuildConfig.VERSION_CODE + 1)
        val found = updater.check("", false)!!
        assertEquals("Новое", found.notes)
        // Пробная версия видна только тем, кто её попросил.
        site["https://api.github.com/repos/4Umarketingbelge/AnRe/releases?per_page=10"] = Reply("""[{"prerelease":true,"body":"Проба","assets":[{"name":"AnRe-3.0.0-${BuildConfig.VERSION_CODE + 2}.apk","browser_download_url":"https://github.com/b.apk"}]}]""".toByteArray(), "application/json")
        assertEquals("Проба", updater.check("", true)!!.notes)
        assertEquals("Новое", updater.check("", false)!!.notes)
        // Подменённый файл не ставится.
        site["https://github.com/a.apk"] = Reply("не приложение".toByteArray())
        assertTrue(!assertFailsWith<UpdateRejected> { updater.download(found) }.closed)
    }

    @Test fun workerDownloadsInBackground() = runBlocking<Unit> {
        settings { it.copy(network = true, clouds = listOf(CloudFolder("https://drive.google.com/drive/my-drive"))) }
        val work = androidx.work.testing.TestListenableWorkerBuilder<app.anre.work.CloudWorker>(app, androidx.work.workDataOf("links" to arrayOf("https://drive.google.com/drive/my-drive"))).build()
        assertEquals(androidx.work.ListenableWorker.Result.success(), work.doWork())
        assertIs<app.anre.data.BadAddress>(app.library.scan.value!!.stopped)
    }

    @Test fun cloudFolderInOptions() {
        settings { it.copy(network = true, clouds = listOf(CloudFolder(link, "Мои книги"))) }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Опции")
            rule.onNodeWithText("Опции").performClick(); await("Книги и папки"); rule.onNodeWithText("Книги и папки").performClick(); await("Мои книги")
            seek("Распознавать фандом"); shot("54-cloud-options")
        }
        runBlocking { assertEquals("Мои книги", app.settings.data.first().clouds.single().title) }
    }
}
