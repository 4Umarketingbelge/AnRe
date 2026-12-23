package app.anrune.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import app.anrune.core.Anchor
import app.anrune.core.BookDiff
import app.anrune.core.BookError
import app.anrune.core.BookException
import app.anrune.core.BookFormat
import app.anrune.core.BookParser
import app.anrune.core.BookUpdater
import app.anrune.core.Limits
import app.anrune.core.Query
import app.anrune.core.copyLimited
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID

sealed interface ImportResult {
    data class Added(val book: Book) : ImportResult
    data class Duplicate(val book: Book) : ImportResult
    data class Failed(val name: String, val error: BookError) : ImportResult
}

sealed interface UpdateResult {
    data object Same : UpdateResult
    data class Appended(val count: Int) : UpdateResult
    data class NeedsReview(val diff: BookDiff) : UpdateResult
}

data class ContentHit(val book: Book, val anchor: Anchor, val snippet: String, val match: IntRange)

class Library(private val context: Context, val dao: LibraryDao, val files: BookFiles) {
    /** Импорт и замена редакций идут по одному: так проверка дублей не гонится сама с собой. */
    private val writing = Mutex()

    // --- Импорт ---

    suspend fun import(uri: Uri): List<ImportResult> = withContext(Dispatchers.IO) {
        val name = nameOf(uri)
        val temp = files.temp()
        try {
            copy(uri, temp)
            import(temp, name)
        } catch (e: BookException) {
            listOf(ImportResult.Failed(name, e.error))
        } catch (e: java.io.IOException) {
            listOf(ImportResult.Failed(name, BookError.DAMAGED))
        } catch (e: SecurityException) {
            listOf(ImportResult.Failed(name, BookError.DAMAGED))
        } finally {
            temp.delete()
        }
    }

    private fun copy(uri: Uri, to: File) {
        val input = context.contentResolver.openInputStream(uri) ?: throw BookException(BookError.DAMAGED)
        input.use { s -> to.outputStream().use { s.copyLimited(it, Limits.FILE) } }
    }

    private fun nameOf(uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: "book"

    suspend fun import(file: File, name: String, sourceUrl: String = "", folder: String = ""): List<ImportResult> = withContext(Dispatchers.IO) {
        try {
            val format = BookParser.detect(file, name)
            if (format == BookFormat.ARCHIVE) {
                val out = ArrayList<ImportResult>()
                BookParser.extractArchive(file, files.temp().also { it.delete() }.parentFile!!) { n, f ->
                    // Архив разбирается последовательно в этом же фоновом потоке.
                    runBlocking { out += importOne(f, n, null, sourceUrl, folder) }
                }
                out
            } else listOf(importOne(file, name, format, sourceUrl, folder))
        } catch (e: BookException) {
            listOf(ImportResult.Failed(name, e.error))
        }
    }

    private suspend fun importOne(file: File, name: String, known: BookFormat?, sourceUrl: String, folder: String): ImportResult = writing.withLock {
        var staging: File? = null
        try {
            val format = known ?: BookParser.detect(file, name)
            val hash = sha256(file)
            dao.byHash(hash)?.let { return@withLock ImportResult.Duplicate(it) }
            val id = UUID.randomUUID().toString()
            staging = files.staging()
            val content = File(staging, "content").apply { mkdirs() }
            val sink = files.imageSink(content)
            val parsed = BookParser.parse(file, name, format, sink)
            val index = files.write(content, parsed, sink.names)
            val ext = BookParser.extension(name).filter { it.isLetterOrDigit() }.ifEmpty { format.label.lowercase() }
            file.copyTo(File(staging, "source.$ext"))
            var pages = 0
            val cover: Bitmap? = if (format.isPaged) {
                openPages(file, format, context.cacheDir).use { p ->
                    pages = p.count
                    if (pages == 0) throw BookException(BookError.EMPTY)
                    p.render(0, 480)
                }
            } else parsed.cover?.let { files.image(content, index, it) }?.let { BookFiles.decode(it, 480) }
            if (!staging.renameTo(files.dir(id))) throw BookException(BookError.DAMAGED, "rename")
            staging = null
            val hasCover = cover != null && runCatching { files.saveCover(id, cover) }.isSuccess
            val now = System.currentTimeMillis()
            val m = parsed.meta
            val book = Book(
                id, m.title, m.author, m.series, m.seriesIndex, m.genre, m.language, m.translator, folder = folder,
                format = format.name, hash = hash, sizeBytes = file.length(),
                chapters = if (format.isPaged) pages else index.chapters.size,
                words = index.chapters.sumOf { it.words }, chars = index.chapters.sumOf { it.chars },
                addedAt = now, sourceUrl = sourceUrl, cover = if (hasCover) now else 0,
            )
            try { dao.insert(book) } catch (e: Exception) { files.delete(id); throw e }
            ImportResult.Added(book)
        } catch (e: BookException) {
            ImportResult.Failed(name, e.error)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            // PDF с паролем.
            ImportResult.Failed(name, BookError.DRM)
        } catch (e: Exception) {
            ImportResult.Failed(name, BookError.DAMAGED)
        } finally {
            staging?.deleteRecursively()
        }
    }

    /** Обходит выбранную папку через системный доступ и импортирует новые книги. */
    fun scanFolder(tree: Uri): Flow<ImportResult> = flow {
        val queue = ArrayDeque(listOf(DocumentsContract.getTreeDocumentId(tree) to ""))
        val seen = HashSet<String>()
        while (queue.isNotEmpty()) {
            val (doc, path) = queue.removeFirst()
            if (!seen.add(doc)) continue
            val found = ArrayList<Pair<Uri, String>>()
            context.contentResolver.query(
                DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc),
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE),
                null, null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) queue += c.getString(0) to "$path/$name".trim('/')
                    else if (BookParser.extension(name) in BookParser.IMPORT_EXT) found += DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)) to name
                }
            }
            for ((uri, name) in found) {
                currentCoroutineContext().ensureActive()
                val temp = files.temp()
                try {
                    copy(uri, temp)
                    import(temp, name, folder = path).forEach { emit(it) }
                } catch (e: java.io.IOException) {
                    emit(ImportResult.Failed(name, (e as? BookException)?.error ?: BookError.DAMAGED))
                } finally {
                    temp.delete()
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    // --- Карточка ---

    suspend fun edit(id: String, change: (Book) -> Book) = writing.withLock { dao.book(id)?.let { dao.update(change(it)) } }

    suspend fun setCover(id: String, uri: Uri?) = withContext(Dispatchers.IO) {
        if (uri == null) { files.cover(id).delete(); edit(id) { it.copy(cover = 0) }; return@withContext }
        val temp = files.temp()
        try {
            copy(uri, temp)
            val bmp = BookFiles.decode(temp, 480) ?: throw BookException(BookError.DAMAGED)
            files.saveCover(id, bmp)
            edit(id) { it.copy(cover = System.currentTimeMillis()) }
        } finally { temp.delete() }
    }

    /** «Читаю» ставится само при открытии, «Прочитано» — на последней странице. */
    suspend fun setStatus(id: String, status: BookStatus) = edit(id) { b ->
        val done = status == BookStatus.FINISHED && b.status != BookStatus.FINISHED
        b.copy(
            status = status,
            finishedAt = if (done) System.currentTimeMillis() else b.finishedAt,
            timesRead = if (done) b.timesRead + 1 else b.timesRead,
        )
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        writing.withLock {
            dao.deleteBook(id)
            dao.deleteNotesOf(id)
            dao.unlinkBook(id)
            files.delete(id)
        }
    }

    // --- Дубли ---

    suspend fun duplicates(): List<List<Book>> = dao.allBooks()
        .groupBy { key(it.title) to key(it.author) }.values.filter { it.size > 1 }

    private fun key(s: String) = s.lowercase().replace('ё', 'е').filter { it.isLetterOrDigit() }

    /** Оставляет [keep], перенося заметки, статистику и полки из [drop]. */
    suspend fun merge(keep: Book, drop: Book) = withContext(Dispatchers.IO) {
        val notes = dao.notesList(drop.id)
        val rebound = if (keep.bookFormat.isPaged || drop.bookFormat.isPaged) {
            notes.map { it.copy(bookId = keep.id, detached = keep.format != drop.format) }
        } else {
            val old = files.chapters(files.content(drop.id))
            val new = files.chapters(files.content(keep.id))
            val diff = BookUpdater.compare(old, new)
            notes.map { rebind(it, old, new, diff).copy(bookId = keep.id) }
        }
        dao.saveNotes(rebound)
        dao.moveSessions(drop.id, keep.id)
        dao.allShelfBooks().filter { it.bookId == drop.id }.forEach { dao.link(it.copy(bookId = keep.id)) }
        edit(keep.id) {
            it.copy(
                favorite = it.favorite || drop.favorite, rating = maxOf(it.rating, drop.rating), timesRead = it.timesRead + drop.timesRead,
                tags = (it.tags.split(',') + drop.tags.split(',')).map(String::trim).filter(String::isNotEmpty).distinct().joinToString(", "),
            )
        }
        delete(drop.id)
    }

    // --- Обновление текста ---

    /** Сравнивает новый файл с сохранённым. Дописанные главы принимает сразу, переписанные откладывает до решения. */
    suspend fun offerUpdate(id: String, file: File, name: String): UpdateResult = withContext(Dispatchers.IO) {
        writing.withLock {
            val book = dao.book(id) ?: throw BookException(BookError.DAMAGED)
            val hash = sha256(file)
            if (hash == book.hash || book.bookFormat.isPaged) return@withLock UpdateResult.Same
            val staging = files.staging()
            try {
                val sink = files.imageSink(staging)
                val format = BookParser.detect(file, name)
                if (format.isPaged) throw BookException(BookError.UNSUPPORTED)
                val parsed = BookParser.parse(file, name, format, sink)
                files.write(staging, parsed, sink.names)
                val ext = BookParser.extension(name).filter { it.isLetterOrDigit() }.ifEmpty { format.label.lowercase() }
                file.copyTo(File(staging, "source.$ext"))
                File(staging, "hash").writeText(hash)
                val diff = BookUpdater.compare(files.chapters(files.content(id)), parsed.chapters)
                if (diff.isEmpty) return@withLock UpdateResult.Same
                files.pending(id).deleteRecursively()
                if (!staging.renameTo(files.pending(id))) throw BookException(BookError.DAMAGED, "rename")
                if (diff.onlyAppended) {
                    apply(book, diff)
                    UpdateResult.Appended(diff.added.size)
                } else {
                    dao.update(book.copy(pending = true, newChapters = diff.added.size, checkedAt = System.currentTimeMillis()))
                    UpdateResult.NeedsReview(diff)
                }
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    suspend fun pendingDiff(id: String): BookDiff = withContext(Dispatchers.IO) {
        BookUpdater.compare(files.chapters(files.content(id)), files.chapters(files.pending(id)))
    }

    suspend fun acceptPending(id: String) = withContext(Dispatchers.IO) {
        writing.withLock {
            val book = dao.book(id) ?: return@withLock
            if (files.pending(id).exists()) apply(book, BookUpdater.compare(files.chapters(files.content(id)), files.chapters(files.pending(id))))
        }
    }

    suspend fun rejectPending(id: String) = withContext(Dispatchers.IO) {
        files.pending(id).deleteRecursively()
        edit(id) { it.copy(pending = false, newChapters = 0) }
    }

    private suspend fun apply(book: Book, diff: BookDiff) {
        val id = book.id
        val content = files.content(id)
        val pending = files.pending(id)
        val old = files.chapters(content)
        val new = files.chapters(pending)
        val notes = dao.notesList(id).map { rebind(it, old, new, diff) }
        // Книга читается прямо сейчас: позицию берём самую свежую.
        val fresh = dao.book(id) ?: book
        val pos = BookUpdater.rebind(fresh.anchor, old, new, diff, strict = false) ?: Anchor()
        val hash = File(pending, "hash").takeIf { it.exists() }?.readText() ?: book.hash

        files.previous(id).deleteRecursively()
        if (!content.renameTo(files.previous(id))) throw BookException(BookError.DAMAGED, "rename")
        if (!pending.renameTo(content)) {
            files.previous(id).renameTo(content)
            throw BookException(BookError.DAMAGED, "rename")
        }
        content.listFiles()?.firstOrNull { it.name.startsWith("source.") }?.let { src ->
            files.source(id)?.delete()
            src.renameTo(File(files.dir(id), src.name))
        }
        val index = files.index(content)
        val chars = index.chapters.sumOf { it.chars }
        val before = index.chapters.take(pos.chapter).sumOf { it.chars } + new.getOrNull(pos.chapter)?.blocks?.take(pos.block)?.sumOf { it.text.length }.let { it ?: 0 }
        dao.saveNotes(notes)
        val now = System.currentTimeMillis()
        dao.update(
            fresh.copy(
                hash = hash, chapters = index.chapters.size, words = index.chapters.sumOf { it.words }, chars = chars,
                chapter = pos.chapter, block = pos.block, offset = pos.offset, progress = if (chars == 0) 0f else before.toFloat() / chars,
                pending = false, newChapters = diff.added.size, firstNewChapter = diff.added.minOrNull(), updatedAt = now, checkedAt = now,
            ),
        )
    }

    private fun rebind(n: Note, old: List<app.anrune.core.Chapter>, new: List<app.anrune.core.Chapter>, diff: BookDiff): Note {
        if (n.detached) return n
        val a = BookUpdater.rebind(Anchor(n.chapter, n.block, n.start, n.quote), old, new, diff) ?: return n.copy(detached = true)
        return n.copy(chapter = a.chapter, block = a.block, start = a.offset, end = a.offset + (n.end - n.start))
    }

    // --- Поиск по содержимому ---

    fun searchContent(query: Query, books: List<Book>): Flow<ContentHit> = flow {
        for (b in books) {
            if (b.bookFormat.isPaged) continue
            currentCoroutineContext().ensureActive()
            var perBook = 0
            val content = files.content(b.id)
            for (c in 0 until b.chapters) {
                if (perBook >= HITS_PER_BOOK) break
                val chapter = runCatching { files.chapter(content, c) }.getOrNull() ?: continue
                for ((i, block) in chapter.blocks.withIndex()) {
                    val hit = query.find(block.text).firstOrNull() ?: continue
                    emit(hit(b, c, i, block.text, hit))
                    if (++perBook >= HITS_PER_BOOK) break
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        private const val HITS_PER_BOOK = 5

        fun hit(b: Book, chapter: Int, block: Int, text: String, r: IntRange): ContentHit {
            // Отрывок начинается с целого слова.
            val cut = maxOf(0, r.first - 50)
            val from = if (cut == 0) 0 else text.indexOf(' ', cut).let { if (it in 0 until r.first) it + 1 else cut }
            val to = minOf(text.length, r.last + 90)
            val lead = if (from > 0) "…" else ""
            val at = r.first - from + lead.length
            return ContentHit(b, Anchor(chapter, block, r.first, text.substring(r.first, r.last + 1)), lead + text.substring(from, to), at..at + r.last - r.first)
        }

        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { s ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
