package app.anre.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.AtomicFile
import androidx.datastore.core.DataStore
import app.anre.core.Anchor
import app.anre.core.BookError
import app.anre.core.BookException
import app.anre.core.copyLimited
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Место, пришедшее с другого устройства, пока книга открыта здесь. */
data class Arrived(val bookId: String, val place: Anchor, val title: String)

/**
 * Обмен между своими устройствами через один файл в облаке читателя. Файл открывает приложение самого облака,
 * AnRe в сеть не ходит. Книги не пересылаются: только места, статусы, оценки, заметки, слова и время чтения.
 */
class Sync(private val context: Context, private val library: Library, private val settings: DataStore<AppSettings>, dir: File = context.filesDir) {
    private val dao = library.dao
    private val memory = AtomicFile(File(dir, "sync.json"))
    private val lock = Mutex()
    private val events = MutableSharedFlow<Arrived>(extraBufferCapacity = 16)
    val arrived = events.asSharedFlow()

    /** Книги, открытые на экране: их место двигает только читатель. */
    private val open = ConcurrentHashMap<String, Int>()
    fun opened(ids: List<String>) = ids.forEach { open.merge(it, 1, Int::plus) }
    fun closed(ids: List<String>) = ids.forEach { id -> open.computeIfPresent(id) { _, n -> if (n > 1) n - 1 else null } }

    /** Подключает файл. Чужой файл не трогаем: читатель мог промахнуться. */
    suspend fun connect(uri: Uri) = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        try { read(uri) } catch (e: Damaged) { /* наш файл, но записан не целиком: соберём заново */ }
        settings.updateData { it.copy(syncFile = uri.toString(), syncProblem = "") }
        run()
    }

    /** Один обмен. false — не вышло, причина в настройках. */
    suspend fun run(now: () -> Long = System::currentTimeMillis): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            val file = settings.data.first().syncFile
            if (file.isEmpty()) return@withContext true
            try {
                exchange(Uri.parse(file), now)
                settings.updateData { it.copy(syncAt = System.currentTimeMillis(), syncProblem = "") }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // У каждого облака свои исключения. Всё, что изменил читатель, уже запомнено и уйдёт в следующий раз.
                val why = when { e is BookException && e.error == BookError.UNSUPPORTED -> "FOREIGN"; e is SecurityException || e is java.io.FileNotFoundException -> "ACCESS"; else -> "FAILED" }
                settings.updateData { it.copy(syncProblem = why) }
                false
            }
        }
    }

    private suspend fun exchange(uri: Uri, now: () -> Long) {
        val books = dao.allBooks()
        val notes = dao.allNotes()
        // Сначала запоминаем свои изменения: даже без связи у них останется верное время.
        val mine = SyncMerge.capture(load(), books, notes, dao.allSessions(), now())
        store(mine)
        val remote = try { read(uri) } catch (e: Damaged) { null }
        val (merged, moved) = if (remote == null) mine.data to emptyMap() else SyncMerge.join(mine.data, remote)
        val here = mine.here.mapValues { (_, h) -> h.copy(entry = moved[h.entry] ?: h.entry) }
        withContext(NonCancellable) {
            // Состояние пишется после базы: иначе прерванный обмен принял бы не дошедшие заметки за удалённые.
            store(SyncState(merged, apply(merged, here, books, notes), mine.sessions || merged.sessions.isNotEmpty()))
        }
        if (merged != remote) write(uri, merged)
    }

    private suspend fun apply(data: SyncData, before: Map<String, SyncHere>, books: List<Book>, notes: List<Note>): Map<String, SyncHere> {
        val entries = data.books.associateBy { it.id }
        val pairs = HashMap<Book, SyncBook>()
        for (b in books) before[b.id]?.let { h -> entries[h.entry]?.let { pairs[b] = it } }
        pairs += SyncMerge.match(books.filter { it !in pairs }, data, pairs.values.mapTo(HashSet()) { it.id }, books)
        val out = HashMap<String, SyncHere>()
        val toLocal = HashMap<String, String>()
        for ((b, e) in pairs) {
            toLocal[e.id] = b.id
            var h = SyncHere(e.id, b.chapter, b.block, b.offset, b.status, b.finishedAt, b.timesRead, b.rating, b.favorite, before[b.id]?.known ?: 0, b.kind)
            val p = e.place
            if (p != null) {
                h = h.copy(known = p.at)
                if (p.chapter != b.chapter || p.block != b.block || p.offset != b.offset) {
                    // На этом устройстве может лежать более короткая редакция.
                    val fits = !b.ready || b.chapters == 0 || p.chapter < b.chapters
                    if (open.containsKey(b.id)) { if (fits && (before[b.id]?.known ?: 0) < p.at) events.tryEmit(Arrived(b.id, Anchor(p.chapter, p.block, p.offset, p.excerpt), p.title)) }
                    else if (fits) {
                        dao.setPosition(b.id, p.chapter, p.block, p.offset, p.excerpt, p.title, p.progress, maxOf(p.at, b.openedAt ?: 0))
                        h = h.copy(chapter = p.chapter, block = p.block, offset = p.offset)
                    }
                }
            }
            val s = e.status?.takeIf { it.status != b.status || it.finishedAt != b.finishedAt || it.timesRead != b.timesRead }
            val o = e.opinion?.takeIf { it.rating != b.rating || it.favorite != b.favorite || it.kind != BookKind.AUTO && it.kind != b.kind }
            // Прежняя версия приложения о документах не знает и присылает AUTO: решение читателя это не отменяет.
            val kind = o?.kind?.takeIf { it != BookKind.AUTO } ?: b.kind
            if (s != null || o != null) {
                library.edit(b.id) { x ->
                    x.copy(
                        status = s?.status ?: x.status, finishedAt = if (s != null) s.finishedAt else x.finishedAt, timesRead = s?.timesRead ?: x.timesRead,
                        rating = o?.rating ?: x.rating, favorite = o?.favorite ?: x.favorite, kind = if (o != null) kind else x.kind,
                    )
                }
                if (s != null) h = h.copy(status = s.status, finishedAt = s.finishedAt, timesRead = s.timesRead)
                if (o != null) h = h.copy(rating = o.rating, favorite = o.favorite, kind = kind)
            }
            out[b.id] = h
        }
        val now = notes.associateBy { it.id }
        val fresh = data.notes.mapNotNull { n -> toLocal[n.note.bookId]?.let { n.note.copy(bookId = it) } }.filter { now[it.id] != it }
        if (fresh.isNotEmpty()) dao.saveNotes(fresh)
        for (n in notes) if (n.id in data.deleted && n.bookId in out) dao.deleteNote(n.id)
        val known = dao.allSessions().associateBy { it.id }
        val sessions = data.sessions.filter { it.id !in known }.map { it.copy(bookId = toLocal[it.bookId] ?: it.bookId) }
        if (sessions.isNotEmpty()) dao.insertSessions(sessions)
        if (data.clearedAt > 0) dao.clearSessionsBefore(data.clearedAt)
        return out
    }

    private fun load(): SyncState = try {
        if (!memory.baseFile.exists()) SyncState() else AppJson.decodeFromString(SyncState.serializer(), memory.readFully().decodeToString())
    } catch (e: IOException) { SyncState() } catch (e: SerializationException) { SyncState() } catch (e: IllegalArgumentException) { SyncState() }

    private fun store(s: SyncState) {
        val o = memory.startWrite()
        try { o.write(AppJson.encodeToString(SyncState.serializer(), s).encodeToByteArray()); memory.finishWrite(o) } catch (e: IOException) { memory.failWrite(o); throw e }
    }

    private class Damaged(e: Exception?) : IOException("sync file is cut", e)

    /** null — файл пустой, его только что создали. */
    private fun read(uri: Uri): SyncData? {
        val bytes = (context.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException()).use { i -> ByteArrayOutputStream().also { i.copyLimited(it, LIMIT) }.toByteArray() }
        if (bytes.isEmpty()) return null
        val head = MAGIC.encodeToByteArray()
        if (bytes.size < head.size && head.copyOf(bytes.size).contentEquals(bytes)) throw Damaged(null)
        if (bytes.size < head.size || !bytes.copyOf(head.size).contentEquals(head)) throw BookException(BookError.UNSUPPORTED, "not a sync file")
        return try {
            val json = ByteArrayOutputStream().also { GZIPInputStream(bytes.inputStream(head.size, bytes.size - head.size)).copyLimited(it, 4 * LIMIT) }.toByteArray()
            AppJson.decodeFromString(SyncData.serializer(), json.decodeToString())
        } catch (e: IOException) { throw Damaged(e) } catch (e: SerializationException) { throw Damaged(e) } catch (e: IllegalArgumentException) { throw Damaged(e) }
    }

    private fun write(uri: Uri, data: SyncData) {
        val bytes = ByteArrayOutputStream().also { o ->
            o.write(MAGIC.encodeToByteArray())
            GZIPOutputStream(o).use { it.write(AppJson.encodeToString(SyncData.serializer(), data).encodeToByteArray()) }
        }.toByteArray()
        (context.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.FileNotFoundException()).use { it.write(bytes) }
    }

    companion object {
        private const val MAGIC = "ANRE-SYNC-1\n"
        private const val LIMIT = 64L * 1024 * 1024
    }
}
