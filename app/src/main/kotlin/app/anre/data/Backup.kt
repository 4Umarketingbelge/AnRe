package app.anre.data

import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import app.anre.core.BookError
import app.anre.core.BookException
import app.anre.core.BookParser
import app.anre.core.copyLimited
import app.anre.core.Limits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import android.provider.DocumentsContract
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.anre.core.WordIndex
import app.anre.core.HabitBook
import app.anre.app

@Serializable
data class BackupData(
    val version: Int,
    val createdAt: Long,
    val withFiles: Boolean = true,
    val books: List<Book>,
    val notes: List<Note>,
    val sessions: List<Session>,
    val shelves: List<Shelf>,
    val shelfBooks: List<ShelfBook>,
    val rules: List<Rule>,
    val feeds: List<FeedSource>,
    val settings: AppSettings,
    val audio: List<AudioItem> = emptyList(),
    val habits: HabitBook? = null,
)

data class RestoreReport(val books: Int, val updated: Int, val notes: Int, val skipped: Int)

/** Резервная копия — обычный незашифрованный ZIP: library.json, books/<id>/…, fonts/… */
class Backup(private val context: Context, private val library: Library, private val settings: DataStore<AppSettings>) {
    private val dao = library.dao
    private val files = library.files

    suspend fun export(uri: Uri, withFiles: Boolean) = withContext(Dispatchers.IO) {
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw BookException(BookError.DAMAGED)
        out.use { export(it, withFiles) }
    }

    suspend fun export(out: OutputStream, withFiles: Boolean) = withContext(Dispatchers.IO) {
        val data = BackupData(
            version = 1,
            createdAt = System.currentTimeMillis(), withFiles = withFiles, books = dao.allBooks(), notes = dao.allNotes(),
            sessions = dao.allSessions(), shelves = dao.allShelves(), shelfBooks = dao.allShelfBooks(), rules = dao.allRules(),
            feeds = dao.allFeeds(), settings = settings.data.first(), audio = dao.allAudio(),
            habits = context.app.habits.book.first().takeIf { it.habits.isNotEmpty() }?.portable(),
        )
        ZipOutputStream(out.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(AppJson.encodeToString(BackupData.serializer(), data).encodeToByteArray())
            zip.closeEntry()
            fun add(root: File, prefix: String) = root.walkTopDown().filter { it.isFile && it.name != WordIndex.FILE }.forEach { f ->
                zip.putNextEntry(ZipEntry("$prefix/" + f.relativeTo(root).invariantSeparatorsPath))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            add(files.fonts, "fonts")
            if (withFiles) data.books.forEach { b ->
                add(files.dir(b.id), "books/${b.id}")
                // Книга ещё не перенесена в библиотеку: кладём в копию её исходный файл.
                if (!b.ready && files.source(b.id) == null) library.original(b)?.let { f ->
                    try {
                        zip.putNextEntry(ZipEntry("books/${b.id}/source." + BookParser.extension(b.fileName).ifEmpty { "bin" }))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    } finally { f.delete() }
                }
            }
        }
    }

    private val writing = Mutex()

    /**
     * Очередная копия в выбранную папку. Старые удаляются только после того, как новая записана целиком:
     * неудача никогда не оставляет читателя без прежних копий.
     */
    suspend fun auto(): Boolean = writing.withLock {
        withContext(Dispatchers.IO) {
            val s = settings.data.first()
            if (s.backupFolder.isEmpty()) return@withContext true
            val resolver = context.contentResolver
            try {
                val tree = Uri.parse(s.backupFolder)
                val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                // Хвост прошлой попытки, которую оборвала система.
                if (s.backupDraft.isNotEmpty()) runCatching { DocumentsContract.deleteDocument(resolver, Uri.parse(s.backupDraft)) }
                val name = PREFIX + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")) + ".zip"
                val file = DocumentsContract.createDocument(resolver, dir, "application/zip", name) ?: throw BookException(BookError.MISSING)
                settings.updateData { it.copy(backupDraft = file.toString()) }
                try {
                    export(file, s.backupBooks)
                } catch (e: Throwable) {
                    withContext(NonCancellable) { runCatching { DocumentsContract.deleteDocument(resolver, file) }; settings.updateData { it.copy(backupDraft = "") } }
                    throw e
                }
                settings.updateData { it.copy(backupDraft = "", backupAt = System.currentTimeMillis(), backupFailed = false) }
                runCatching { copies(tree).drop(s.backupKeep.coerceAtLeast(1)).forEach { DocumentsContract.deleteDocument(resolver, it) } }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // У каждого облака и файлового менеджера свои исключения; читателю важно одно — копии нет.
                settings.updateData { it.copy(backupFailed = true) }
                false
            }
        }
    }

    /** Наши автоматические копии, новые впереди. Чужие файлы в папке не трогаем. */
    private fun copies(tree: Uri): List<Uri> {
        val id = DocumentsContract.getTreeDocumentId(tree)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val out = ArrayList<Pair<String, Uri>>()
        context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (AUTO.matches(name)) out += name to DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
            }
        }
        return out.sortedByDescending { it.first }.map { it.second }
    }

    suspend fun restore(uri: Uri, withSettings: Boolean): RestoreReport = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri) ?: throw BookException(BookError.DAMAGED)
        input.use { restore(it, withSettings) }
    }

    /**
     * Недостающие книги добавляются. У имеющихся берётся более поздняя позиция, заметки объединяются;
     * локальный текст не перезаписывается.
     */
    suspend fun restore(input: InputStream, withSettings: Boolean): RestoreReport = withContext(Dispatchers.IO) {
        val staging = files.staging()
        try {
            var data: BackupData? = null
            var left = 64 * Limits.FILE
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory) continue
                    if (e.name == MANIFEST) {
                        val json = java.io.ByteArrayOutputStream().also { zip.copyLimited(it, 256L * 1024 * 1024) }
                        data = AppJson.decodeFromString(BackupData.serializer(), json.toByteArray().decodeToString())
                        continue
                    }
                    if (!e.name.startsWith("books/") && !e.name.startsWith("fonts/")) continue
                    val f = File(staging, e.name)
                    // Запись вида ../../ не должна выйти за пределы временной папки.
                    if (!f.canonicalPath.startsWith(staging.canonicalPath + File.separator)) throw BookException(BookError.DAMAGED, "unsafe path")
                    f.parentFile?.mkdirs()
                    left -= f.outputStream().use { zip.copyLimited(it, left) }
                }
            }
            val d = data ?: throw BookException(BookError.DAMAGED, "no manifest")
            // Файлы книги и запись о ней появляются вместе, даже если восстановление прервали.
            withContext(NonCancellable) { merge(d, staging, withSettings) }
        } catch (e: kotlinx.serialization.SerializationException) {
            throw BookException(BookError.DAMAGED, "manifest", e)
        } catch (e: java.util.zip.ZipException) {
            throw BookException(BookError.DAMAGED, "zip", e)
        } finally {
            staging.deleteRecursively()
        }
    }

    private suspend fun merge(d: BackupData, staging: File, withSettings: Boolean): RestoreReport {
        if (d.version > 1) throw BookException(BookError.UNSUPPORTED, "newer backup")
        var added = 0
        var updated = 0
        var skipped = 0
        // Одна и та же книга на двух устройствах имеет разные id, но одинаковый отпечаток файла.
        val ids = HashMap<String, String>()
        for (b in d.books) {
            // id становится именем папки.
            if (runCatching { java.util.UUID.fromString(b.id) }.isFailure) { skipped++; continue }
            val local = dao.book(b.id) ?: dao.byHash(b.hash) ?: dao.byMark(b.mark).firstOrNull()
            if (local != null) {
                ids[b.id] = local.id
                if ((local.hash == b.hash || local.mark == b.mark) && (b.openedAt ?: 0) > (local.openedAt ?: 0)) {
                    library.edit(local.id) {
                        it.copy(
                            chapter = b.chapter, block = b.block, offset = b.offset, excerpt = b.excerpt, chapterTitle = b.chapterTitle, progress = b.progress,
                            openedAt = b.openedAt, status = b.status, finishedAt = b.finishedAt ?: it.finishedAt, timesRead = maxOf(it.timesRead, b.timesRead),
                            kind = if (b.kind == BookKind.AUTO) it.kind else b.kind,
                        )
                    }
                    updated++
                }
                continue
            }
            val from = File(staging, "books/${b.id}")
            val paged = b.bookFormat.isPaged
            val source = from.listFiles().orEmpty().any { it.name.startsWith("source.") }
            if (if (b.ready) !File(from, "content/index.json").exists() || paged && !source else !source) { skipped++; continue }
            files.delete(b.id)
            if (!from.renameTo(files.dir(b.id))) { skipped++; continue }
            dao.insert(b.copy(uri = "", entry = "", problem = ""))
            ids[b.id] = b.id
            added++
        }
        val known = dao.allNotes().map { it.id }.toSet()
        val notes = d.notes.filter { it.id !in known }.mapNotNull { n -> ids[n.bookId]?.let { n.copy(bookId = it) } }
        dao.saveNotes(notes)
        dao.insertSessions(d.sessions.map { it.copy(bookId = ids[it.bookId] ?: it.bookId) })
        d.shelves.forEach { dao.save(it) }
        d.shelfBooks.forEach { l -> ids[l.bookId]?.let { dao.link(l.copy(bookId = it)) } }
        d.rules.forEach { dao.save(it) }
        val heard = dao.allAudio()
        for (a in d.audio) {
            val text = ids[a.bookId].orEmpty()
            val local = heard.firstOrNull { it.id == a.id || it.mark.isNotEmpty() && it.mark == a.mark }
            if (local == null) dao.save(a.copy(bookId = text, points = if (text.isEmpty()) "" else a.points, cover = 0))
            else if ((a.openedAt ?: 0) > (local.openedAt ?: 0)) dao.setHeard(local.id, a.part, a.positionMs, a.openedAt ?: 0, a.finished)
        }
        d.habits?.let { h -> context.app.habits.update { it.merge(h) } }
        val feeds = dao.allFeeds().map { it.url }.toSet()
        d.feeds.filter { it.url !in feeds }.forEach { dao.save(it) }
        File(staging, "fonts").listFiles()?.forEach { f -> File(files.fonts, f.name).takeIf { !it.exists() }?.let { f.renameTo(it) } }
        // Открытые герои — история чтения, а не настройка: возвращаются всегда.
        if (d.settings.people.isNotEmpty()) settings.updateData { it.copy(people = it.people + d.settings.people) }
        if (withSettings) settings.updateData { now ->
            // Доступ в сеть, блокировка и разрешения на папки принадлежат устройству, а не копии.
            d.settings.copy(network = now.network, backgroundChecks = now.backgroundChecks, lock = now.lock, people = now.people, folders = now.folders, giftsAdded = now.giftsAdded,
                audioFolder = now.audioFolder, backupFolder = now.backupFolder, backupAsked = now.backupAsked, backupAt = now.backupAt, backupFailed = now.backupFailed, backupDraft = now.backupDraft,
                syncFile = now.syncFile, syncAt = now.syncAt, syncProblem = now.syncProblem,
                clouds = now.clouds + d.settings.clouds.filter { c -> now.clouds.none { it.link == c.link } })
        }
        return RestoreReport(added, updated, notes.size, skipped)
    }

    companion object {
        private const val MANIFEST = "library.json"
        private const val PREFIX = "AnRe-auto-"
        private val AUTO = Regex("""AnRe-auto-\d{4}-\d{2}-\d{2}-\d{6}\.zip""")
    }
}
