package app.anre.data

import app.anre.core.BookError
import app.anre.core.BookException
import app.anre.core.BookParser
import app.anre.core.CloudLink
import app.anre.core.DriveFolder
import app.anre.core.Limits
import app.anre.core.TextDecoder
import app.anre.core.copyLimited
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** Папка не открыта по ссылке или её больше нет. */
class CloudClosed : IOException("folder is closed")
class NoSpace : IOException("no space left")

/**
 * Книги из папок Google Диска и Dropbox вместе с вложенными. Что уже скачано, запоминается:
 * повторная проверка берёт только новое, а прерванная продолжается с того же места.
 */
class Cloud(private val library: Library, private val http: Http, private val titled: suspend (link: String, title: String) -> Unit) {
    private val dao = library.dao

    suspend fun sync(links: List<String>) = library.intake { into ->
        var trouble: IOException? = null
        for (link in links) try {
            when (val c = CloudLink.parse(link)) {
                is CloudLink.Drive -> drive(link, c, into)
                is CloudLink.Dropbox -> dropbox(link, c, into)
                null -> throw BadAddress()
            }
        } catch (e: IOException) {
            // Закрытая папка не мешает проверить остальные; о ней скажем в конце.
            if (e is NetworkDisabled || e is NoSpace) throw e
            trouble = e
        }
        trouble?.let { throw it }
    }

    suspend fun forget(link: String) { CloudLink.parse(link)?.let { dao.deleteFeedItems(it.key) } }

    private suspend fun done(c: CloudLink, id: String, name: String) =
        dao.insertItems(listOf(FeedItem(c.key, id, name, "", System.currentTimeMillis(), unread = false)))

    private fun wanted(name: String) = BookParser.extension(name) in BookParser.IMPORT_EXT

    private class Remote(val id: String, val name: String, val folder: String)

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun drive(link: String, c: CloudLink.Drive, into: Library.Intake) {
        val known = dao.knownItems(c.key).toHashSet()
        val misses = AtomicInteger()
        remote(link, c, into).flatMapMerge(3) { r ->
            flow<Unit> {
                if (r.id in known) { into.known(); return@flow }
                if (!library.enoughSpace()) throw NoSpace()
                val temp = library.files.temp()
                try {
                    fetch(r, temp)
                    misses.set(0)
                    into.add(temp, r.name, r.folder)
                    done(c, r.id, r.name)
                } catch (e: IOException) {
                    if (e is NetworkDisabled) throw e
                    // Один файл мог просто не отдаться. Если подряд не отдаётся ничего, дальше спрашивать бессмысленно.
                    if (e !is BookException && misses.incrementAndGet() >= 5) throw e
                    into.failed(r.name, if (e is BookException) e.error else BookError.NETWORK)
                } finally { temp.delete() }
            }
        }.collect()
    }

    private suspend fun fetch(r: Remote, to: File) {
        suspend fun once() {
            val d = http.get(DriveFolder.fileUrl(r.id), to, Limits.FILE)
            // Когда файл запрещено скачивать или исчерпан дневной лимит, Google присылает страницу с объяснением.
            if ("text/html" in d.type.lowercase() && BookParser.extension(r.name) !in WEB) throw NotABook()
        }
        try { once() } catch (e: IOException) {
            if (e is NetworkDisabled || e is NotABook || e is BookException || e is HttpError && e.code in 400..404) throw e
            delay(2_000)
            once()
        }
    }

    private fun remote(link: String, c: CloudLink.Drive, into: Library.Intake): Flow<Remote> = flow {
        val queue = ArrayDeque(listOf(c.id to ""))
        val seen = hashSetOf(c.id)
        while (queue.isNotEmpty()) {
            val (id, path) = queue.removeFirst()
            val top = id == c.id
            val list = try { listing(id) } catch (e: IOException) { if (top || e is NetworkDisabled) throw e; into.lost(); continue }
            if (top) titled(link, list.title)
            val here = if (top) list.title else path
            for (f in list.files) {
                if (!seen.add(f.id)) continue
                if (f.folder) queue += f.id to "$here/${f.name.replace('/', ' ')}".trim('/') else if (wanted(f.name)) emit(Remote(f.id, f.name, here))
            }
        }
    }

    private suspend fun listing(id: String): DriveFolder.Listing {
        val page = library.files.temp()
        try {
            val d = try { http.get(DriveFolder.listUrl(id), page, 32L * 1024 * 1024) } catch (e: HttpError) { throw if (e.code in 400..404) CloudClosed() else e }
            if ("accounts.google.com" in d.url) throw CloudClosed()
            return withContext(Dispatchers.Default) { DriveFolder.list(TextDecoder.decode(page.readBytes())) }
        } finally { page.delete() }
    }

    /** Dropbox отдаёт папку целиком одним архивом. */
    private suspend fun dropbox(link: String, c: CloudLink.Dropbox, into: Library.Intake) {
        val temp = library.files.temp()
        try {
            val room = library.files.root.usableSpace - RESERVE
            if (room <= 0) throw NoSpace()
            val d = try { http.get(c.url, temp, if (c.folder) room else minOf(room, Limits.FILE), patience = 120_000) } catch (e: HttpError) { throw if (e.code in 400..404 || e.code == 410) CloudClosed() else e }
            if ("text/html" in d.type.lowercase() && (c.folder || BookParser.extension(c.url.substringBefore('?')) !in WEB)) throw CloudClosed()
            val title = if (c.folder) d.name.removeSuffix(".zip") else d.name
            titled(link, title)
            if (c.folder) unpack(c, temp, title, into)
            else if (c.key !in dao.knownItems(c.key)) { into.add(temp, d.name, ""); done(c, c.key, d.name) } else into.known()
        } finally { temp.delete() }
    }

    private suspend fun unpack(c: CloudLink, archive: File, title: String, into: Library.Intake) = withContext(Dispatchers.IO) {
        val known = dao.knownItems(c.key).toHashSet()
        val zip = try { ZipFile(archive) } catch (e: ZipException) { throw BookException(BookError.DAMAGED, "zip", e) }
        zip.use {
            for (e in it.entries()) {
                currentCoroutineContext().ensureActive()
                val path = e.name.trim('/')
                val name = path.substringAfterLast('/')
                if (e.isDirectory || name.startsWith(".") || !wanted(name)) continue
                val id = "$path|${e.crc}|${e.size}"
                if (id in known) { into.known(); continue }
                if (!library.enoughSpace()) throw NoSpace()
                val book = library.files.temp()
                try {
                    zip.getInputStream(e).use { s -> book.outputStream().use { s.copyLimited(it, Limits.FILE) } }
                    into.add(book, name, (title + "/" + path.substringBeforeLast('/', "")).trim('/'))
                    done(c, id, name)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    into.failed(name, Library.reason(e))
                } finally { book.delete() }
            }
        }
    }

    private companion object {
        const val RESERVE = 500L * 1024 * 1024
        val WEB = setOf("html", "htm", "xhtml")
    }
}
