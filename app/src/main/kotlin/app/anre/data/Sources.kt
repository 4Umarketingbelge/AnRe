package app.anre.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.anre.core.BookException
import app.anre.core.BookParser
import app.anre.core.Feed
import app.anre.core.FeedParser
import app.anre.core.FicLinks
import app.anre.core.Limits
import app.anre.core.TextDecoder
import app.anre.core.UrlPolicy
import app.anre.core.copyLimited
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class NetworkDisabled : IOException("network is off")
class BadAddress : IOException("address is not allowed")
class HttpError(val code: Int) : IOException("HTTP $code")

/** Единственное место, где приложение выходит в сеть, и только после явного разрешения в настройках. */
class Http(private val context: Context, private val allowed: suspend () -> Boolean) {
    class Download(val file: File, val name: String, val type: String, val url: String)

    suspend fun get(rawUrl: String, to: File, limit: Long): Download = withContext(Dispatchers.IO) {
        if (!allowed()) throw NetworkDisabled()
        var url = UrlPolicy.normalize(rawUrl) ?: throw BadAddress()
        repeat(6) {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                // Перенаправления проходят ту же проверку, что и исходный адрес.
                c.instanceFollowRedirects = false
                c.connectTimeout = 15_000
                c.readTimeout = 30_000
                c.setRequestProperty("User-Agent", "AnRe/3.0")
                val code = c.responseCode
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: throw HttpError(code)
                    url = UrlPolicy.normalize(FeedParser.resolve(url, next)) ?: throw BadAddress()
                    return@repeat
                }
                if (code != 200) throw HttpError(code)
                val expected = c.contentLengthLong
                val got = c.inputStream.use { s -> to.outputStream().use { s.copyLimited(it, limit) } }
                if (expected >= 0 && got < expected) throw IOException("connection lost")
                val type = c.contentType.orEmpty()
                return@withContext Download(to, fileName(c.getHeaderField("Content-Disposition"), url, type), type, url)
            } finally {
                c.disconnect()
            }
        }
        throw IOException("too many redirects")
    }

    fun onWifi(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    private fun fileName(disposition: String?, url: String, type: String): String {
        val header = disposition?.let {
            Regex("""filename\*=(?:UTF-8|utf-8)''([^;]+)""").find(it)?.groupValues?.get(1)?.let { v -> runCatching { URLDecoder.decode(v, "UTF-8") }.getOrNull() }
                ?: Regex("""filename="?([^";]+)"?""").find(it)?.groupValues?.get(1)
        }
        val name = (header ?: runCatching { URLDecoder.decode(URL(url).path, "UTF-8") }.getOrDefault("")).trimEnd('/').substringAfterLast('/').ifEmpty { "book" }
        if (BookParser.extension(name) in BookParser.IMPORT_EXT) return name
        val ext = when {
            "fictionbook" in type || "fb2" in type -> "fb2"
            "epub" in type -> "epub"
            "html" in type -> "html"
            "pdf" in type -> "pdf"
            "zip" in type -> "zip"
            "plain" in type -> "txt"
            else -> return name
        }
        return "$name.$ext"
    }
}

data class CheckReport(val books: List<Pair<Book, UpdateResult>>, val items: List<FeedItem>, val errors: Int)

class Sources(private val library: Library, private val http: Http) {
    private val dao = library.dao

    suspend fun importUrl(url: String): List<ImportResult> {
        val temp = library.files.temp()
        return try {
            val d = http.get(FicLinks.direct(url), temp, Limits.FILE)
            library.import(temp, d.name, sourceUrl = url)
        } finally { temp.delete() }
    }

    suspend fun feed(url: String): Feed {
        val temp = library.files.temp()
        return try {
            val d = http.get(url, temp, 8L * 1024 * 1024)
            withContext(Dispatchers.Default) { FeedParser.parse(TextDecoder.decode(temp.readBytes()), d.url) }
        } finally { temp.delete() }
    }

    suspend fun addFeed(url: String): Feed {
        val clean = UrlPolicy.normalize(url) ?: throw BadAddress()
        val feed = feed(clean)
        dao.save(FeedSource(clean, feed.title.ifBlank { clean }, feed.isOpds, subscribed = !feed.isOpds, checkedAt = System.currentTimeMillis()))
        // Записи, существовавшие до подписки, новыми не считаются.
        if (!feed.isOpds) dao.insertItems(feed.entries.map { it.item(clean, unread = false) })
        return feed
    }

    suspend fun removeFeed(url: String) { dao.deleteFeed(url); dao.deleteFeedItems(url) }

    private fun app.anre.core.FeedEntry.item(feed: String, unread: Boolean) =
        FeedItem(feed, id, title, (page ?: downloads.firstOrNull())?.url.orEmpty(), System.currentTimeMillis(), unread)

    /** null — книга не изменилась или не проверялась. Скачанный не до конца файл в библиотеку не попадает. */
    suspend fun checkBook(book: Book): UpdateResult {
        val temp = library.files.temp()
        try {
            val d = http.get(FicLinks.direct(book.sourceUrl), temp, Limits.FILE)
            val r = library.offerUpdate(book.id, temp, d.name)
            library.edit(book.id) { it.copy(checkedAt = System.currentTimeMillis()) }
            dao.log(CheckLog(at = System.currentTimeMillis(), title = book.title, result = describe(r), failed = false))
            return r
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            dao.log(CheckLog(at = System.currentTimeMillis(), title = book.title, result = describe(e), failed = true))
            throw e
        } finally { temp.delete() }
    }

    suspend fun checkAll(): CheckReport {
        var errors = 0
        val books = ArrayList<Pair<Book, UpdateResult>>()
        for (b in dao.subscribedBooks()) {
            try {
                val r = checkBook(b)
                if (r != UpdateResult.Same) books += b to r
            } catch (e: CancellationException) { throw e } catch (e: Exception) { errors++ }
        }
        val items = ArrayList<FeedItem>()
        for (f in dao.allFeeds().filter { it.subscribed }) {
            try {
                val known = dao.knownItems(f.url).toSet()
                val fresh = feed(f.url).entries.filter { it.id !in known }.map { it.item(f.url, unread = true) }
                dao.insertItems(fresh)
                dao.save(f.copy(checkedAt = System.currentTimeMillis()))
                dao.log(CheckLog(at = System.currentTimeMillis(), title = f.title, result = "+${fresh.size}", failed = false))
                items += fresh
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                errors++
                dao.log(CheckLog(at = System.currentTimeMillis(), title = f.title, result = describe(e), failed = true))
            }
        }
        dao.trimChecks()
        return CheckReport(books, items, errors)
    }

    private fun describe(r: UpdateResult) = when (r) {
        UpdateResult.Same -> "="
        is UpdateResult.Appended -> "+${r.count}"
        is UpdateResult.NeedsReview -> "+${r.diff.added.size} ~${r.diff.changed.size} −${r.diff.removed.size}"
    }
    private fun describe(e: Exception) = when (e) {
        is HttpError -> "HTTP ${e.code}"
        is BookException -> e.error.name
        else -> e.message ?: e.javaClass.simpleName
    }

}
