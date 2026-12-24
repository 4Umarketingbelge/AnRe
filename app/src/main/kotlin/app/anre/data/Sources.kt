package app.anre.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.anre.core.BookException
import app.anre.core.BookParser
import app.anre.core.Feed
import app.anre.core.FeedParser
import app.anre.core.Ao3File
import app.anre.core.BookSite
import app.anre.core.BookSites
import app.anre.core.Completion
import app.anre.core.FicLinks
import app.anre.core.Limits
import app.anre.core.TextDecoder
import app.anre.core.UrlPolicy
import app.anre.core.copyLimited
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import app.anre.core.WebBook
import app.anre.core.WebPage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.jsoup.nodes.Element
import app.anre.core.Wikisource
import app.anre.core.FreeLibraries

class NetworkDisabled : IOException("network is off")
class BadAddress : IOException("address is not allowed")
/** Сайт не умеет https. Скачивать ли без шифрования, решает читатель. */
class Insecure : IOException("https is not supported")
class NotABook : IOException("got a web page instead of a book")
/** Книгу с этого сайта берут на его странице, а не по ссылке. */
class SiteOnly(val url: String) : IOException("the file is taken on the site itself")
/** Правила сайта запрещают программам читать его страницы. */
class SiteForbids : IOException("the site does not allow apps")
/** [wait] — через сколько секунд сайт просит зайти снова. */
class HttpError(val code: Int, val wait: Int? = null) : IOException("HTTP $code")

/** Единственное место, где приложение выходит в сеть, и только после явного разрешения в настройках. */
class Http(
    private val context: Context,
    private val open: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection },
    private val allowed: suspend () -> Boolean,
) {
    class Download(val file: File, val name: String, val type: String, val url: String)

    suspend fun get(rawUrl: String, to: File, limit: Long, insecure: Boolean = false, patience: Int = 30_000, headers: Map<String, String> = emptyMap()): Download = withContext(Dispatchers.IO) {
        if (!allowed()) throw NetworkDisabled()
        fun address(raw: String) = (if (insecure && UrlPolicy.isWeb(raw.trim())) raw.trim() else UrlPolicy.normalize(raw)) ?: throw BadAddress()
        var plain = UrlPolicy.isWeb(rawUrl.trim())
        var url = address(rawUrl)
        val home = URL(url).host
        repeat(6) {
            val c = open(url)
            // Дочитанное соединение остаётся открытым для следующего запроса: каталог с обложками не должен выглядеть для сайта как атака.
            var clean = false
            try {
                // Перенаправления проходят ту же проверку, что и исходный адрес.
                c.instanceFollowRedirects = false
                c.connectTimeout = 15_000
                c.readTimeout = patience
                c.setRequestProperty("User-Agent", "AnRe/3.0")
                // Вход читателя принадлежит только тому сайту, где он вошёл: по перенаправлению на чужой адрес он не уходит.
                if (URL(url).host == home) headers.forEach(c::setRequestProperty)
                val code = try { c.responseCode } catch (e: IOException) {
                    throw if (plain && url.startsWith("https:", ignoreCase = true) && e !is UnknownHostException) Insecure() else e
                }
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: throw HttpError(code)
                    FeedParser.resolve(url, next).let { plain = UrlPolicy.isWeb(it); url = address(it) }
                    clean = runCatching { c.inputStream.use { it.copyLimited(java.io.ByteArrayOutputStream(), 16 * 1024) } }.isSuccess
                    return@repeat
                }
                if (code != 200) throw HttpError(code, c.getHeaderField("Retry-After")?.trim()?.toIntOrNull())
                val expected = c.contentLengthLong
                val got = c.inputStream.use { s -> to.outputStream().use { s.copyLimited(it, limit) } }
                if (expected >= 0 && got < expected) throw IOException("connection lost")
                clean = true
                val type = c.contentType.orEmpty()
                return@withContext Download(to, fileName(c.getHeaderField("Content-Disposition"), url, type), type, url)
            } finally {
                if (!clean) c.disconnect()
            }
        }
        throw IOException("too many redirects")
    }

    fun onWifi(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    companion object {
        fun fileName(disposition: String?, url: String, type: String): String {
            val header = disposition?.let {
                Regex("""filename\*=(?:UTF-8|utf-8)''([^;]+)""").find(it)?.groupValues?.get(1)?.let { v -> runCatching { URLDecoder.decode(v, "UTF-8") }.getOrNull() }
                    ?: Regex("""filename="?([^";]+)"?""").find(it)?.groupValues?.get(1)
            }
            val name = (header ?: runCatching { URLDecoder.decode(URL(url).path, "UTF-8") }.getOrDefault("")).trimEnd('/').substringAfterLast('/').ifEmpty { "book" }
            if (BookParser.extension(name) in BookParser.IMPORT_EXT) return name
            val ext = when {
                "fictionbook" in type || "fb2" in type -> "fb2"
                "epub" in type -> "epub"
                "mobipocket" in type -> "mobi"
                "html" in type -> "html"
                "pdf" in type -> "pdf"
                "zip" in type -> "zip"
                "plain" in type -> "txt"
                else -> return name
            }
            return "$name.$ext"
        }
    }
}

/** Как идёт скачивание произведения, которым поделились из браузера. */
data class WebState(val url: String, val title: String = "", val done: Int = 0, val total: Int = 0, val results: List<ImportResult>? = null, val error: Exception? = null) {
    val running get() = results == null && error == null
}

data class CheckReport(val books: List<Pair<Book, UpdateResult>>, val items: List<FeedItem>, val errors: Int)

/** Что известно о книгах с сайтов: сколько глав оглавления уже в книге и какой ссылкой читатель взял файл. */
class SiteMarks(context: Context) {
    private val prefs = context.getSharedPreferences("sites", Context.MODE_PRIVATE)
    fun have(work: String): Int? = prefs.getInt("have $work", -1).takeIf { it >= 0 }
    fun have(work: String, chapters: Int) = prefs.edit { putInt("have $work", chapters) }
    fun file(work: String): String? = prefs.getString("file $work", null)
    fun file(work: String, url: String) = prefs.edit { putString("file $work", url) }
    /** Страница «Моя библиотека» на Author.Today. */
    var library: String?
        get() = prefs.getString("library", null)
        set(v) = prefs.edit { putString("library", v) }
    /** Страница, на которой читатель оставил вкладку Author.Today. */
    var last: String?
        get() = prefs.getString("last", null)
        set(v) = prefs.edit { putString("last", v) }
    fun hint(site: BookSite) = !prefs.getBoolean("hint ${site.name}", false)
    fun hintSeen(site: BookSite) = prefs.edit { putBoolean("hint ${site.name}", true) }
    fun clear() = prefs.edit { clear() }
}

/** Чем кончилось скачивание на странице сайта. */
sealed interface SiteFile {
    data class Shelf(val result: ImportResult) : SiteFile
    data class Update(val book: Book, val result: UpdateResult) : SiteFile
}

class Sources(private val library: Library, private val http: Http, val marks: SiteMarks, private val cookies: (String) -> String? = { null }) {
    private val dao = library.dao

    /** [title] и [type] известны, когда книга взята из каталога. */
    suspend fun importUrl(url: String, title: String = "", type: String = "", insecure: Boolean = false): List<ImportResult> {
        if (BookSites.isClosed(url)) throw SiteForbids()
        if (BookSites.of(url)?.direct == false) throw SiteOnly(url)
        val temp = library.files.temp()
        return try {
            var d = http.get(FicLinks.direct(url), temp, Limits.FILE, insecure)
            if (isPage(d) && BookSites.of(url) == BookSite.AO3) d = ao3(d, temp)
            // Вместо недоступной книги сайты часто присылают обычную страницу: на полке ей не место.
            else if (isPage(d)) d = if (type.isNotEmpty() && "html" !in type) throw NotABook() else assemble(d, temp, insecure) ?: throw NotABook()
            library.import(temp, bookName(d.name, title), sourceUrl = url)
        } finally { temp.delete() }
    }

    /** Файл AO3 — одна большая страница: раскладываем её на главы. */
    private suspend fun ao3(d: Http.Download, temp: File): Http.Download {
        val html = withContext(Dispatchers.Default) { Ao3File.book(TextDecoder.decode(temp.readBytes()), d.url) } ?: throw NotABook()
        temp.writeText(html)
        return Http.Download(temp, "ao3.html", "text/html", d.url)
    }

    // ---------- Сайты, где читатель берёт файл сам ----------

    /** Скачивает файл, кнопку которого читатель нажал на странице сайта [page], с его же входом. [listed] — сколько глав показывает эта страница. */
    suspend fun fromSite(url: String, page: String, agent: String, listed: Int = 0): SiteFile {
        val temp = library.files.temp()
        return try {
            val d = http.get(url, temp, Limits.FILE, headers = buildMap { put("User-Agent", agent); put("Referer", page); cookies(url)?.let { put("Cookie", it) } })
            accept(d, url, page, listed)
        } finally { temp.delete() }
    }

    /** Файл уже на устройстве: ставит его на полку или дописывает главы в книгу, которая на ней стоит. */
    suspend fun accept(file: Http.Download, url: String, page: String, listed: Int = 0): SiteFile {
        var d = file
        if (isPage(d)) d = if (BookSites.of(page) == BookSite.AO3) ao3(d, d.file) else throw NotABook()
        val site = BookSites.of(page)
        val work = site?.work(page) ?: site?.work(url)
        val own = if (work == null) null else dao.allBooks().firstOrNull { it.ready && !it.bookFormat.isPaged && site?.work(it.sourceUrl) == work }
        val r = if (own != null) {
            val u = library.offerUpdate(own.id, d.file, d.name)
            if (u == UpdateResult.Same && announced(own)) dao.clearNew(own.id)
            SiteFile.Update(own, u)
        } else {
            val got = library.import(d.file, d.name, sourceUrl = work.orEmpty()).firstOrNull() ?: ImportResult.Failed(d.name, app.anre.core.BookError.EMPTY)
            // За дописываемой книгой следим сразу, законченная уже не изменится.
            when (got) {
                is ImportResult.Added -> if (work != null && got.book.completion != Completion.DONE.name) library.edit(got.book.id) { it.copy(subscribed = true) }
                is ImportResult.Duplicate -> if (work != null && got.book.sourceUrl.isEmpty()) library.edit(got.book.id) { it.copy(sourceUrl = work) }
                else -> {}
            }
            SiteFile.Shelf(got)
        }
        if (work != null && (r as? SiteFile.Shelf)?.result !is ImportResult.Failed) {
            marks.file(work, url)
            if (listed > 0) marks.have(work, listed)
            // Книга теперь на полке, отдельная лента её глав больше не нужна.
            removeFeed(work)
        }
        return r
    }

    /** О главах сообщено, но в книге их ещё нет. */
    private fun announced(b: Book) = !b.pending && b.newChapters > 0 && b.firstNewChapter == null

    /** Читатель пошёл на сайт за новыми главами: больше о них не напоминаем. */
    suspend fun seenOnSite(b: Book) {
        if (!announced(b)) return
        val work = BookSites.of(b.sourceUrl)?.work(b.sourceUrl) ?: return
        marks.have(work)?.let { marks.have(work, it + b.newChapters) }
        dao.clearNew(b.id)
    }

    /** Сверяет книгу с оглавлением на странице, открытой всем. Входит на сайт от имени читателя только там, где файл разрешено взять повторно. */
    private suspend fun checkSite(book: Book, site: BookSite, work: String): UpdateResult {
        val toc = feed(work).entries.map { it.title }
        val have = marks.have(work) ?: BookSites.have(toc, library.files.index(library.files.content(book.id)).chapters.map { it.title }).also { marks.have(work, it) }
        val fresh = toc.size - have
        if (fresh <= 0) return UpdateResult.Same
        val link = marks.file(work).takeIf { site.renews }
        val cookie = link?.let(cookies)
        if (link != null && cookie != null) {
            val temp = library.files.temp()
            try {
                val d = http.get(link, temp, Limits.FILE, headers = mapOf("Cookie" to cookie, "Referer" to work))
                val r = if (isPage(d)) UpdateResult.Same else library.offerUpdate(book.id, temp, d.name)
                if (r != UpdateResult.Same) { marks.have(work, toc.size); return r }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { /* Вход устарел или автор закрыл скачивание: скажем о главах, а файл читатель возьмёт сам. */ } finally { temp.delete() }
        }
        if (announced(book) && book.newChapters == fresh) return UpdateResult.Same
        if (!book.pending) library.edit(book.id) { it.copy(newChapters = fresh, firstNewChapter = null) }
        return UpdateResult.OnSite(fresh)
    }

    fun forgetSites() { marks.clear(); siteLibrary.value = null }

    val siteLibrary = MutableStateFlow(marks.library)
    fun rememberLibrary(url: String) { if (BookSites.isLibrary(url)) { marks.library = url; siteLibrary.value = url } }

    /** Следит за каждой книгой из списка. Возвращает, за сколькими получилось: книгу могли снять с публикации. */
    suspend fun followAll(works: List<String>): Int {
        val feeds = dao.allFeeds().map { it.url }.toSet()
        val books = dao.allBooks().filter { it.sourceUrl.isNotEmpty() }
        var count = 0
        for (w in works.mapNotNull { u -> BookSites.of(u)?.work(u) }.distinct()) {
            val own = books.firstOrNull { BookSites.of(it.sourceUrl)?.work(it.sourceUrl) == w }
            if (own != null) library.edit(own.id) { it.copy(subscribed = true) }
            else if (w !in feeds) try { addFeed(w); delay(pause) } catch (e: HttpError) { continue } catch (e: NotABook) { continue }
            count++
        }
        return count
    }

    // ---------- Произведение с сайта ----------

    val web = MutableStateFlow<WebState?>(null)
    /** Сайт не должен принять нас за атаку: между главами выдерживаем паузу. */
    internal var pause = 400L

    /** Ссылка из меню «Поделиться»: скачивает все главы и ставит книгу на полку. Ход виден в [web]. */
    suspend fun share(url: String) {
        web.value = WebState(url)
        val end = try { val got = importUrl(url); (web.value ?: WebState(url)).copy(results = got) } catch (e: CancellationException) { throw e } catch (e: Exception) { (web.value ?: WebState(url)).copy(error = e) }
        web.value = end
    }

    private fun isPage(d: Http.Download) = "html" in d.type.lowercase()

    /** Собирает книгу из страниц сайта в [temp]. null — новых глав нет ([known] — сколько их уже есть). */
    private suspend fun assemble(d: Http.Download, temp: File, insecure: Boolean, known: Int = 0): Http.Download? {
        suspend fun parse(f: File, url: String) = withContext(Dispatchers.Default) { WebPage.parse(TextDecoder.decode(f.readBytes()), url) }
        // Обрыв на сотой главе не должен стоить девяноста девяти скачанных.
        val saved = File(temp.parentFile, "web-" + key(d.url))
        if (System.currentTimeMillis() - saved.lastModified() > 6 * 3_600_000L) saved.deleteRecursively()
        suspend fun page(url: String): WebPage {
            val f = File(saved, key(url))
            if (!f.exists()) {
                saved.mkdirs()
                val part = File(saved, "part")
                for (attempt in 1..4) {
                    delay(pause)
                    try { http.get(url, part, 16L * 1024 * 1024, insecure); break } catch (e: IOException) {
                        val again = e !is NetworkDisabled && e !is BadAddress && e !is Insecure && (e !is HttpError || e.code == 429 || e.code >= 500)
                        if (attempt == 4 || !again) throw e
                        delay(attempt * pause * (if (e is HttpError) 20 else 5))
                    }
                }
                if (!part.renameTo(f)) throw IOException("rename")
            }
            return parse(f, url)
        }

        var start = parse(temp, d.url)
        // Если сайт сам предлагает файл этой книги, он лучше собранного из страниц.
        for (f in start.files) try {
            val file = http.get(f.url, temp, Limits.FILE, insecure)
            if (!isPage(file)) { saved.deleteRecursively(); return file }
        } catch (e: HttpError) { /* Файл только для своих: собираем по главам. */ }
        // Поделились одной из глав: полный список лежит на странице оглавления.
        if (start.chapters.isEmpty()) start.contents?.let { url ->
            val list = try { page(url) } catch (e: HttpError) { null }
            if (list != null && list.chapters.any { it.url == start.url }) start = list
        }
        if (start.chapters.isNotEmpty() && start.chapters.size <= known) return null
        val parts = ArrayList<WebBook.Part>()
        fun report(total: Int) { web.update { s -> s?.copy(title = start.title, done = parts.size, total = total) } }
        if (start.chapters.isNotEmpty()) {
            var empty = 0
            for (link in start.chapters.take(MAX_CHAPTERS)) {
                report(start.chapters.size)
                val p = if (link.url == start.url) start else page(link.url)
                if (p.text == null) empty++
                parts += WebBook.Part(WebBook.chapterTitle(link.title, p.chapter, start.title, parts.size + 1), p.text ?: Element("div"))
            }
            // Вместо текста сайт показывает вход или просьбу подтвердить возраст.
            if (empty * 2 > parts.size) throw NotABook()
        } else {
            if (start.text == null) throw NotABook()
            val chain = ArrayDeque(listOf(start))
            val seen = hashSetOf(start.url)
            while (chain.size < MAX_CHAPTERS) { val p = chain.first().previous?.takeIf(seen::add)?.let { page(it) }?.takeIf { it.text != null } ?: break; chain.addFirst(p); web.update { it?.copy(title = start.title, done = chain.size) } }
            while (chain.size < MAX_CHAPTERS) { val p = chain.last().next?.takeIf(seen::add)?.let { page(it) }?.takeIf { it.text != null } ?: break; chain.addLast(p); web.update { it?.copy(title = start.title, done = chain.size) } }
            if (chain.size <= known) return null
            for (p in chain) parts += WebBook.Part(if (chain.size == 1) "" else WebBook.chapterTitle("", p.chapter, start.title, parts.size + 1), p.text!!)
        }
        report(parts.size)
        val name = start.title.ifEmpty { start.url.trimEnd('/').substringAfterLast('/') }
        temp.writeText(withContext(Dispatchers.Default) { WebBook.html(name, start.author, start.about, start.url, parts) })
        saved.deleteRecursively()
        return Http.Download(temp, name.replace('/', ' ').take(120) + ".html", "text/html", start.url)
    }

    private fun key(url: String) = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Адреса вроде /b/123/fb2 не дают имени файла: тогда называем его по каталогу. */
    private fun bookName(name: String, title: String): String {
        val stem = BookParser.titleFromName(name).lowercase()
        val bare = stem in BookParser.IMPORT_EXT || stem == "book" || stem == "download" || stem.all { it.isDigit() }
        return if (title.isBlank() || !bare) name else title.replace('/', ' ') + "." + BookParser.extension(name).ifEmpty { "txt" }
    }

    suspend fun picture(url: String, to: File) = http.get(url, to, 6L * 1024 * 1024)

    suspend fun searchTemplate(url: String): String? {
        val temp = library.files.temp()
        return try {
            val d = http.get(url, temp, 256L * 1024)
            FeedParser.searchTemplate(TextDecoder.decode(temp.readBytes()), d.url)
        } finally { temp.delete() }
    }

    /** Короткий обрыв связи — не повод показывать ошибку: раздел запрашивается ещё раз. Просьбу сайта подождать несколько секунд выполняем. */
    suspend fun feed(url: String): Feed {
        repeat(2) { attempt ->
            try { return read(url) } catch (e: IOException) {
                val pause = if (e is HttpError) (e.wait ?: 5).takeIf { e.code == 429 && it <= 20 } ?: throw e else 1
                if (e !is HttpError && attempt > 0 || e is NetworkDisabled || e is BadAddress || e is Insecure || e is UnknownHostException) throw e
                delay(maxOf(1, pause) * 1_000L)
            }
        }
        return read(url)
    }

    private suspend fun read(url: String): Feed {
        Wikisource.local(url)?.let { return it }
        val temp = library.files.temp()
        return try {
            val d = http.get(url, temp, 8L * 1024 * 1024)
            withContext(Dispatchers.Default) { TextDecoder.decode(temp.readBytes()).let { if (Wikisource.owns(url)) Wikisource.parse(it, url) else if (BookSites.of(url)?.let { it.toc != null && it.work(url) != null } == true) BookSites.chapters(it, url) ?: throw NotABook() else FreeLibraries.complete(url, FeedParser.parse(it, d.url)) } }
        } finally { temp.delete() }
    }

    suspend fun addFeed(url: String): Feed {
        val clean = UrlPolicy.normalize(url)?.let { u -> BookSites.of(u)?.takeIf { it.toc != null }?.work(u) ?: u } ?: throw BadAddress()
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
            if (BookSites.isClosed(book.sourceUrl)) throw SiteForbids()
            val site = BookSites.of(book.sourceUrl)
            val work = site?.takeIf { it.toc != null }?.work(book.sourceUrl)
            val r = if (work != null) checkSite(book, site, work) else {
                var d: Http.Download? = http.get(FicLinks.direct(book.sourceUrl, if (book.format == "EPUB") "epub" else "html"), temp, Limits.FILE)
                // Собранную с сайта книгу целиком скачиваем заново, только когда глав стало больше.
                if (isPage(d!!)) d = if (site == BookSite.AO3) { if (book.format == "EPUB") throw NotABook() else ao3(d, temp) } else assemble(d, temp, false, book.chapters)
                if (d == null) UpdateResult.Same else library.offerUpdate(book.id, temp, d.name)
            }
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
                if (BookSites.of(b.sourceUrl) != null) delay(pause)
                val r = checkBook(b)
                if (r != UpdateResult.Same) books += b to r
            } catch (e: CancellationException) { throw e } catch (e: Exception) { errors++ }
        }
        val items = ArrayList<FeedItem>()
        for (f in dao.allFeeds().filter { it.subscribed }) {
            try {
                if (BookSites.of(f.url) != null) delay(pause)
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
        is UpdateResult.OnSite -> "+${r.count}"
        is UpdateResult.NeedsReview -> "+${r.diff.added.size} ~${r.diff.changed.size} −${r.diff.removed.size}"
    }
    private fun describe(e: Exception) = when (e) {
        is HttpError -> "HTTP ${e.code}"
        is BookException -> e.error.name
        else -> e.message ?: e.javaClass.simpleName
    }

    private companion object { const val MAX_CHAPTERS = 3_000 }
}
