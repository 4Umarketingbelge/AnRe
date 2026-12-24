package app.anre

import android.Manifest
import android.content.pm.PackageManager
import app.anre.data.Http
import app.anre.data.UpdateRejected
import app.anre.data.Updater
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Новая версия со страницы проекта. Есть только в сборке github. */
@RunWith(RobolectricTestRunner::class)
class UpdateTest {
    private class Reply(val body: ByteArray, val type: String = "application/octet-stream", val code: Int = 200)
    private class Fake(url: String, val r: Reply) : HttpURLConnection(URL(url)) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = r.code
        override fun getContentType() = r.type
        override fun getContentLengthLong() = r.body.size.toLong()
        override fun getHeaderField(name: String): String? = null
        override fun getInputStream() = ByteArrayInputStream(r.body)
    }

    private val app = testApp
    private val site = HashMap<String, Reply>()
    private val http by lazy { Http(app, { url -> Fake(url, site[url] ?: Reply(ByteArray(0), code = 404)) }) { true } }
    @After fun finish() = app.finish()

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

    @Test fun mayInstallItself() {
        val asked = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertTrue(Manifest.permission.REQUEST_INSTALL_PACKAGES in asked)
    }
}
