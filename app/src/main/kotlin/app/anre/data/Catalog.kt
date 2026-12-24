package app.anre.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.anre.core.FeedEntry
import app.anre.core.FeedLink
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Один раздел каталога. Сайт отдаёт его страницами по нескольку книг, здесь они складываются в сплошной список. */
class FeedPages(private val url: String, private val sources: Sources, private val scope: CoroutineScope) {
    val entries = mutableStateListOf<FeedEntry>()
    var title by mutableStateOf("")
        private set
    var search by mutableStateOf<String?>(null)
        private set
    var searchInfo by mutableStateOf<String?>(null)
        private set
    var next by mutableStateOf<String?>(url)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<Exception?>(null)
        private set
    private val seen = HashSet<String>()
    private val visited = HashSet<String>()
    private var blank = 0

    fun load() {
        val from = next ?: return
        if (loading) return
        loading = true
        error = null
        scope.launch {
            try {
                val f = sources.feed(from)
                if (visited.isEmpty()) { title = f.title; search = f.search; searchInfo = f.searchInfo }
                visited += from
                val fresh = f.entries.filter { seen.add(it.id + "\n" + it.title) }
                entries.addAll(fresh)
                // Страница, которая ведёт по кругу или повторяет прежнюю, — это конец списка. Пустых страниц подряд терпим немного.
                blank = if (f.entries.isEmpty()) blank + 1 else 0
                next = f.next?.takeIf { it !in visited && (fresh.isNotEmpty() || blank in 1..3) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e
            } finally {
                loading = false
            }
        }
    }

    fun refresh() {
        if (loading) return
        entries.clear(); seen.clear(); visited.clear(); blank = 0
        next = url
        load()
    }
}

/** Каталоги, которые читатель сейчас смотрит. Живёт дольше экрана: возврат из книги не начинает список заново. */
class Catalog(private val sources: Sources, private val scope: CoroutineScope, cacheDir: File) {
    private val open = object : LinkedHashMap<String, FeedPages>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, FeedPages>) = size > 20
    }

    fun pages(url: String): FeedPages = open.getOrPut(url) { FeedPages(url, sources, scope) }

    private val hunts = object : LinkedHashMap<String, VolumeHunt>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, VolumeHunt>) = size > 10
    }
    fun hunt(series: String, author: String, volume: Int, have: Set<String>): VolumeHunt =
        hunts.getOrPut("$series\n$volume") { VolumeHunt(series, author, volume, have, sources::feed, sources::searchTemplate) }
    fun hunt(volumeOf: VolumeHunt, feeds: List<FeedSource>) = volumeOf.start(scope, feeds)

    /** Адреса файлов, которые качаются сейчас, и причины неудач. */
    val busy = mutableStateMapOf<String, Boolean>()
    val failed = mutableStateMapOf<String, Exception>()

    fun download(link: FeedLink, title: String, insecure: Boolean = false, onDone: suspend (List<ImportResult>?) -> Unit = {}) {
        if (busy.containsKey(link.url)) return
        busy[link.url] = true
        failed.remove(link.url)
        scope.launch {
            val result = try {
                sources.importUrl(link.url, title, link.type, insecure)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed[link.url] = e
                null
            } finally {
                busy.remove(link.url)
            }
            onDone(result)
        }
    }

    private val covers = File(cacheDir, "covers")
    private val gate = Semaphore(2)
    private val missing = ConcurrentHashMap.newKeySet<String>()

    init {
        scope.launch(Dispatchers.IO) { trim() }
    }

    /** Обложка из каталога или null. Неудачная загрузка до перезапуска приложения не повторяется. */
    suspend fun cover(url: String): File? = withContext(Dispatchers.IO) {
        val file = File(covers, sha256(url))
        if (file.exists()) return@withContext file
        if (url in missing) return@withContext null
        gate.withPermit {
            if (file.exists()) return@withPermit file
            val part = File(covers.apply { mkdirs() }, file.name + "." + System.nanoTime())
            try {
                sources.picture(url, part)
                if (BookFiles.size(part) == null) throw NotABook()
                if (part.renameTo(file)) file else null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                missing += url
                null
            } finally {
                part.delete()
            }
        }
    }

    private fun sha256(s: String) = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun trim() {
        val files = covers.listFiles().orEmpty().sortedByDescending { it.lastModified() }
        var total = 0L
        for (f in files) { total += f.length(); if (total > 40L * 1024 * 1024) f.delete() }
    }
}
