package app.anre.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import app.anre.core.Anchor
import app.anre.core.BookDiff
import app.anre.core.BookError
import app.anre.core.BookException
import app.anre.core.BookFormat
import app.anre.core.BookMeta
import app.anre.core.BookParser
import app.anre.core.BookPeek
import app.anre.core.BookUpdater
import app.anre.core.FanDetector
import app.anre.core.FanInfo
import app.anre.core.Limits
import app.anre.core.Peek
import app.anre.core.Query
import app.anre.core.RandomZip
import app.anre.core.copyLimited
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.anre.core.WordIndex

sealed interface ImportResult {
    data class Added(val book: Book) : ImportResult
    data class Duplicate(val book: Book) : ImportResult
    data class Failed(val name: String, val error: BookError) : ImportResult
}

sealed interface UpdateResult {
    data object Same : UpdateResult
    data class Appended(val count: Int) : UpdateResult
    data class NeedsReview(val diff: BookDiff) : UpdateResult
    /** Главы вышли на сайте, но файл с ними читатель берёт там сам. */
    data class OnSite(val count: Int) : UpdateResult
}

data class ContentHit(val book: Book, val anchor: Anchor, val snippet: String, val match: IntRange)

class Library(private val context: Context, val dao: LibraryDao, val files: BookFiles, private val autoFandom: suspend () -> Boolean = { true }) {
    /** Импорт и замена редакций идут по одному: так проверка дублей не гонится сама с собой. */
    private val writing = Mutex()

    /**
     * Файлы и запись о них меняются вместе. Работу могут прервать в любой миг — ушли с экрана, система остановила загрузку, —
     * поэтому начатое изменение доводится до конца.
     */
    private suspend fun <T> whole(block: suspend CoroutineScope.() -> T): T = withContext(NonCancellable, block)

    // --- Импорт ---

    suspend fun import(uri: Uri): List<ImportResult> = withContext(Dispatchers.IO) {
        val name = nameOf(uri)
        val temp = files.temp()
        try {
            copy(uri, temp)
            import(temp, name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            listOf(ImportResult.Failed(name, reason(e)))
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            listOf(ImportResult.Failed(name, reason(e)))
        }
    }

    private suspend fun importOne(file: File, name: String, known: BookFormat?, sourceUrl: String, folder: String): ImportResult = writing.withLock {
        var staging: File? = null
        try {
            val format = known ?: BookParser.detect(file, name)
            val hash = sha256(file)
            val mark = BookPeek.mark(file)
            (dao.byHash(hash) ?: sameContent(mark, hash))?.let { return@withLock ImportResult.Duplicate(it) }
            val id = UUID.randomUUID().toString()
            val made = files.staging().also { staging = it }
            val p = build(made, file, name, format, folder)
            whole {
                files.install(id, made)
                val hasCover = p.cover != null && runCatching { files.saveCover(id, p.cover) }.isSuccess
                val now = System.currentTimeMillis()
                val m = p.meta
                val book = p.fill(
                    Book(
                        id, m.title, m.author, m.series, m.seriesIndex, m.genre, m.language, m.translator, folder = folder, format = format.name, hash = hash,
                        sizeBytes = file.length(), addedAt = now, sourceUrl = sourceUrl, cover = if (hasCover) now else 0, mark = mark, fileName = name,
                    ),
                )
                try { dao.insert(book) } catch (e: Exception) { files.delete(id); throw e }
                ImportResult.Added(book)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ImportResult.Failed(name, reason(e))
        } finally {
            staging?.deleteRecursively()
        }
    }

    /** Книга с тем же содержимым среди тех, что лежат на полке, но ещё не скопированы. */
    private suspend fun sameContent(mark: String, hash: String): Book? = dao.byMark(mark).firstOrNull { b -> b.hash == hash || b.hash.isEmpty() && hashOf(b) == hash }

    /** Полный отпечаток исходного файла книги, где бы он ни лежал. */
    private fun hashOf(b: Book): String? {
        if (b.hash.isNotEmpty()) return b.hash
        val temp = files.temp()
        return try { fetch(b, temp); sha256(temp) } catch (e: IOException) { null } catch (e: SecurityException) { null } finally { temp.delete() }
    }

    private class Built(val meta: BookMeta, val index: BookIndex, val pages: Int, val cover: Bitmap?, val fan: FanInfo) {
        fun fill(b: Book) = fan.into(b).copy(chapters = if (pages > 0) pages else index.chapters.size, words = index.chapters.sumOf { it.words }, chars = index.chapters.sumOf { it.chars }, ready = true, problem = "")
    }

    /** Разбирает книгу и складывает в [staging] её текст, рисунки и нетронутую копию исходного файла. */
    private suspend fun build(staging: File, file: File, name: String, format: BookFormat, folder: String = ""): Built {
        val content = File(staging, "content").apply { mkdirs() }
        val sink = files.imageSink(content)
        val parsed = BookParser.parse(file, name, format, sink)
        currentCoroutineContext().ensureActive()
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
        val fan = if (format.isPaged || !autoFandom()) FanInfo() else FanDetector.detect(parsed.meta, parsed.chapters, folder)
        return Built(parsed.meta, index, pages, cover, fan)
    }

    // --- Быстрый обход папок ---

    data class ScanState(
        val seen: Int = 0, val added: Int = 0, val duplicates: Int = 0, val failed: List<Pair<String, BookError>> = emptyList(), val failedCount: Int = 0,
        val lostFolders: Int = 0, val running: Boolean = true, val stopped: Exception? = null,
    )

    private val scanning = Mutex()
    private val _scan = MutableStateFlow<ScanState?>(null)
    /** Ход обхода не привязан к экрану: можно уйти с вкладки и вернуться. */
    val scan: StateFlow<ScanState?> = _scan
    fun scanSeen() { if (_scan.value?.running == false) _scan.value = null }

    /** Книги, которые приходят по одной, а не лежат в папке телефона. Ход виден там же, где и обход папок. */
    inner class Intake internal constructor() {
        private fun change(f: (ScanState) -> ScanState) = _scan.update { f(it ?: ScanState()) }

        suspend fun add(file: File, name: String, folder: String) {
            val r = import(file, name, folder = folder)
            change { s ->
                val bad = r.filterIsInstance<ImportResult.Failed>()
                s.copy(
                    seen = s.seen + 1, added = s.added + r.count { it is ImportResult.Added }, duplicates = s.duplicates + r.count { it is ImportResult.Duplicate },
                    failedCount = s.failedCount + bad.size, failed = (s.failed + bad.map { it.name to it.error }).take(50),
                )
            }
        }
        /** Файл уже забирали раньше. */
        fun known() = change { it.copy(seen = it.seen + 1) }
        fun failed(name: String, why: BookError) = change { it.copy(seen = it.seen + 1, failedCount = it.failedCount + 1, failed = (it.failed + (name to why)).take(50)) }
        fun lost() = change { it.copy(lostFolders = it.lostFolders + 1) }
    }

    /** Причина остановки остаётся в [scan]: работа идёт в фоне, и показать ошибку больше негде. */
    suspend fun intake(block: suspend (Intake) -> Unit): ScanState = scanning.withLock {
        _scan.value = ScanState()
        try {
            withContext(Dispatchers.IO) { block(Intake()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _scan.update { it?.copy(stopped = e) }
        } finally {
            _scan.update { it?.copy(running = false) }
        }
        _scan.value ?: ScanState(running = false)
    }

    internal class Doc(val uri: Uri, val name: String, val size: Long, val modified: Long, val folder: String)
    private class Looked(val doc: Doc, val found: List<Peek>, val error: BookError?)

    /**
     * Ставит на полку все книги из папок вместе с вложенными. Файлы целиком не читаются и не копируются:
     * этим потом занимается [prepareNext]. Второй обход пропускает уже знакомые файлы, поэтому прерванный можно просто повторить.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun scanFolders(trees: List<Uri>): ScanState? {
        // Второй обход одновременно с первым не нужен.
        if (!scanning.tryLock()) return null
        try {
            var state = ScanState()
            _scan.value = state
            withContext(Dispatchers.IO) {
                val known = dao.allBooks().filter { it.uri.isNotEmpty() }.groupBy { it.uri }
                // Дубликаты внутри самой папки ещё не в базе, поэтому помним всё, что ждёт записи.
                val batch = ArrayList<Book>()
                val guess = autoFandom()
                val batchMarks = HashMap<String, MutableList<Book>>()
                val revived = ArrayList<String>()
                val lost = AtomicInteger()
                suspend fun flush() = whole {
                    if (batch.isNotEmpty()) writing.withLock { dao.insertAll(batch) }
                    batch.clear(); batchMarks.clear()
                    if (revived.isNotEmpty()) { dao.clearProblems(revived); revived.clear() }
                    state = state.copy(lostFolders = lost.get())
                    _scan.value = state
                }
                var lastShown = 0L
                val changed = ArrayList<Pair<Doc, Book>>()
                val looked = documents(trees) { lost.incrementAndGet() }
                    .buffer(256)
                    .flatMapMerge(READERS) { d ->
                        flow {
                            val old = known[d.uri.toString()]
                            if (old != null && old.all { it.modified == d.modified }) emit(Looked(d, emptyList(), null)) else emit(look(d))
                        }
                    }
                try {
                    looked.collect { l ->
                        val d = l.doc
                        val old = known[d.uri.toString()].orEmpty()
                        // Файл снова на месте: прошлая неудача могла быть из-за пропавшего доступа.
                        if (old.isNotEmpty()) revived += old.filter { it.problem == BookError.MISSING.name }.map { it.id }
                        state = state.copy(seen = state.seen + 1)
                        if (l.error != null) state = state.copy(failedCount = state.failedCount + 1, failed = if (state.failed.size < 50) state.failed + (d.name to l.error) else state.failed)
                        for (p in l.found) {
                            val book = Book(
                                UUID.randomUUID().toString(), p.meta.title, p.meta.author, p.meta.series, p.meta.seriesIndex, p.meta.genre, p.meta.language, p.meta.translator,
                                folder = d.folder, format = p.format.name, hash = "", sizeBytes = p.size, addedAt = System.currentTimeMillis(),
                                mark = p.mark, fileName = p.name, uri = d.uri.toString(), entry = p.entry.orEmpty(), modified = d.modified, ready = false,
                                fandom = if (guess) FanDetector.byTitle(p.meta.series, p.meta.title, p.meta.genre, d.folder.replace('/', ' ')) else "",
                            )
                            // Тот же адрес, но другое содержимое: файл обновили, это не новая книга.
                            val before = old.firstOrNull { it.entry == book.entry }
                            if (before != null) {
                                if (before.mark == book.mark) edit(before.id) { it.copy(modified = d.modified) }
                                else if (!before.ready) edit(before.id) { it.copy(modified = d.modified, mark = book.mark, sizeBytes = book.sizeBytes, problem = "") }
                                else changed += d to before
                                continue
                            }
                            val twin = (batchMarks[p.mark].orEmpty() + dao.byMark(p.mark)).firstOrNull { same(it, book) }
                            if (twin == null) {
                                batch += book
                                batchMarks.getOrPut(p.mark) { ArrayList() } += book
                                state = state.copy(added = state.added + 1)
                            } else if (!twin.ready && !readable(twin)) {
                                // Книгу перенесли в другое место папки: запоминаем новый адрес.
                                edit(twin.id) { it.copy(uri = book.uri, entry = book.entry, modified = book.modified, folder = book.folder, problem = "") }
                            } else state = state.copy(duplicates = state.duplicates + 1)
                        }
                        val now = System.currentTimeMillis()
                        if (batch.size >= 60 || now - lastShown > 400) { lastShown = now; flush() }
                    }
                } finally {
                    flush()
                }
                // Обновлённые файлы сравниваются с тем, что уже читают: дописанные главы принимаются, переписанные ждут решения.
                for ((d, b) in changed) {
                    val temp = files.temp()
                    try {
                        fetch(b.copy(id = NO_ID), temp)
                        offerUpdate(b.id, temp, b.fileName)
                        val mark = BookPeek.mark(temp)
                        edit(b.id) { it.copy(modified = d.modified, mark = mark) }
                    } catch (e: IOException) {
                        // Прежняя редакция остаётся на месте; попробуем при следующем обходе.
                    } finally { temp.delete() }
                }
            }
            return state.copy(running = false).also { _scan.value = it }
        } finally {
            if (_scan.value?.running == true) _scan.value = _scan.value?.copy(running = false)
            scanning.unlock()
        }
    }

    /** Совпавшие отпечатки начала ещё не доказывают дубликат: сверяем содержимое целиком. */
    private fun same(a: Book, b: Book): Boolean {
        // Файл до 64 КБ отпечаток описывает полностью.
        if (a.sizeBytes == b.sizeBytes && a.sizeBytes <= 64 * 1024) return true
        // Прежнего файла нет на месте: скорее всего, это он же, перенесённый в другую папку.
        val x = hashOf(a) ?: return true
        return x == hashOf(b)
    }

    internal fun documents(trees: List<Uri>, ext: Set<String> = BookParser.IMPORT_EXT, onLost: () -> Unit): Flow<Doc> = flow {
        val seen = HashSet<String>()
        for (tree in trees) {
            val queue = ArrayDeque<Pair<String, String>>()
            try { queue += DocumentsContract.getTreeDocumentId(tree) to "" } catch (e: IllegalArgumentException) { onLost(); continue }
            while (queue.isNotEmpty()) {
                val (doc, path) = queue.removeFirst()
                if (!seen.add("${tree.authority}/$doc")) continue
                val found = ArrayList<Doc>()
                try {
                    val c = context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc), COLUMNS, null, null, null)
                    if (c == null) { onLost(); continue }
                    c.use {
                        while (c.moveToNext()) {
                            val id = c.getString(0) ?: continue
                            val name = c.getString(1) ?: continue
                            if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) { if (!name.startsWith(".")) queue += id to "$path/$name".trim('/') }
                            else if (BookParser.extension(name) in ext) {
                                found += Doc(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, if (c.isNull(3)) -1 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4), path)
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Чужой поставщик файлов может ответить чем угодно; остальные папки это не останавливает.
                    onLost()
                }
                found.forEach { if (seen.add(it.uri.toString())) emit(it) }
            }
        }
    }

    private fun look(d: Doc): Looked = try {
        Looked(d, channel(d.uri) { BookPeek.peek(it, d.name) } ?: lookCopy(d), null)
    } catch (e: Throwable) {
        if (e is CancellationException) throw e
        Looked(d, emptyList(), reason(e))
    }

    /** Поставщик отдаёт поток без произвольного доступа (облачная папка): читаем через временный файл. */
    private fun lookCopy(d: Doc): List<Peek> {
        val temp = files.temp()
        return try {
            copy(d.uri, temp)
            java.io.RandomAccessFile(temp, "r").use { BookPeek.peek(it.channel, d.name) }
        } finally { temp.delete() }
    }

    // --- Подготовка ---

    /** Открывает файл из папки с произвольным доступом; null — поставщик так не умеет. */
    private fun <T : Any> channel(uri: Uri, block: (java.nio.channels.FileChannel) -> T): T? {
        val fd = try { context.contentResolver.openFileDescriptor(uri, "r") } catch (e: IOException) { null } catch (e: SecurityException) { null } catch (e: IllegalArgumentException) { null }
            ?: throw BookException(BookError.MISSING)
        return fd.use {
            try { java.io.FileInputStream(it.fileDescriptor).channel.use(block) } catch (e: BookException) { throw e } catch (e: IOException) { null }
        }
    }

    private fun readable(b: Book) = files.source(b.id) != null || b.uri.isNotEmpty() && try { channel(b.uri.toUri()) { it.position() }; true } catch (e: BookException) { false }

    private fun fetch(b: Book, to: File) {
        files.source(b.id)?.let { it.copyTo(to, overwrite = true); return }
        if (b.uri.isEmpty()) throw BookException(BookError.MISSING)
        val uri = b.uri.toUri()
        if (b.entry.isEmpty()) {
            val input = try { context.contentResolver.openInputStream(uri) } catch (e: java.io.FileNotFoundException) { null } catch (e: SecurityException) { null } catch (e: IllegalArgumentException) { null }
                ?: throw BookException(BookError.MISSING)
            input.use { s -> to.outputStream().use { s.copyLimited(it, Limits.FILE) } }
            return
        }
        fun unpack(ch: java.nio.channels.FileChannel) {
            val s = RandomZip(ch).open(b.entry, Limits.UNPACKED) ?: throw BookException(BookError.MISSING)
            s.use { from -> to.outputStream().use { from.copyTo(it) } }
        }
        if (channel(uri, ::unpack) != null) return
        val whole = files.temp()
        try { copy(uri, whole); java.io.RandomAccessFile(whole, "r").use { unpack(it.channel) } } finally { whole.delete() }
    }

    /** Одну и ту же книгу могут одновременно запросить читатель и фоновая подготовка. */
    private val preparing = Mutex()

    /** Переносит книгу в библиотеку: копирует исходный файл, достаёт обложку и текст. Возвращает готовую книгу. */
    suspend fun prepare(id: String): Book = withContext(Dispatchers.IO) {
        preparing.withLock {
            val book = dao.book(id) ?: throw BookException(BookError.MISSING)
            if (book.ready) return@withLock book
            val temp = files.temp()
            var staging: File? = null
            try {
                fetch(book, temp)
                val hash = sha256(temp)
                val name = book.fileName.ifEmpty { "book" }
                val format = BookParser.detect(temp, name)
                val made = files.staging().also { staging = it }
                val p = build(made, temp, name, format, book.folder)
                whole {
                    files.install(id, made)
                    val hasCover = book.cover == 0L && p.cover != null && runCatching { files.saveCover(id, p.cover) }.isSuccess
                    val place = if (book.progress > 0 && book.anchor == Anchor()) placeAt(id, p.index, p.pages, book.progress) else null
                    writing.withLock {
                        // Карточку могли поправить, пока книга разбиралась.
                        val now = dao.book(id) ?: run { files.delete(id); throw BookException(BookError.MISSING) }
                        p.fill(now).copy(
                            format = format.name, hash = hash, sizeBytes = temp.length(), cover = if (hasCover && now.cover == 0L) System.currentTimeMillis() else now.cover,
                            // В архиве название EPUB при обходе ещё не известно.
                            title = if (now.title == BookParser.titleFromName(name)) p.meta.title else now.title, author = now.author.ifEmpty { p.meta.author },
                            series = now.series.ifEmpty { p.meta.series }, seriesIndex = now.seriesIndex ?: p.meta.seriesIndex, genre = now.genre.ifEmpty { p.meta.genre },
                            language = now.language.ifEmpty { p.meta.language },
                            chapter = place?.chapter ?: now.chapter, block = place?.block ?: now.block,
                        ).also { dao.update(it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val why = reason(e)
                // Нехватка места — не вина книги: повторим позже.
                if (!noSpace(e)) edit(id) { it.copy(problem = why.name) }
                throw e as? BookException ?: BookException(why, e.message ?: why.name, e)
            } finally {
                temp.delete()
                staging?.deleteRecursively()
            }
        }
    }

    /** Доля книги → место в ней. Нужна для прогресса, перенесённого из другой читалки. */
    private fun placeAt(id: String, index: BookIndex, pages: Int, part: Float): Anchor {
        if (pages > 0) return Anchor((part * pages).toInt().coerceIn(0, pages - 1))
        var left = (part.coerceIn(0f, 1f) * index.chapters.sumOf { it.chars }).toInt()
        index.chapters.forEachIndexed { c, info ->
            if (left < info.chars || c == index.chapters.lastIndex) {
                files.chapter(files.content(id), c).blocks.forEachIndexed { b, block -> if (left <= block.text.length) return Anchor(c, b); left -= block.text.length }
                return Anchor(c, (info.blocks - 1).coerceAtLeast(0))
            }
            left -= info.chars
        }
        return Anchor()
    }

    /** Прогресс и отметка из другой читалки. Книгу, которую здесь уже открывали, не трогаем. */
    suspend fun transfer(id: String, progress: Float?, favorite: Boolean): Boolean = withContext(Dispatchers.IO) {
        val b = dao.book(id) ?: return@withContext false
        val moves = progress != null && progress > 0 && b.openedAt == null && b.progress == 0f
        if (!moves && (!favorite || b.favorite)) return@withContext false
        // У неподготовленной книги место в тексте найдётся при подготовке.
        val place = if (moves && b.ready) runCatching { placeAt(id, if (b.bookFormat.isPaged) BookIndex() else files.index(files.content(id)), if (b.bookFormat.isPaged) b.chapters else 0, progress!!) }.getOrNull() else null
        edit(id) {
            val done = moves && progress!! >= 0.995f
            it.copy(
                favorite = it.favorite || favorite, progress = if (moves) progress!! else it.progress, chapter = place?.chapter ?: it.chapter, block = place?.block ?: it.block,
                status = if (!moves || it.status != BookStatus.NEW) it.status else if (done) BookStatus.FINISHED else BookStatus.READING,
                timesRead = if (done) maxOf(1, it.timesRead) else it.timesRead,
            )
        }
        true
    }

    /** Временная копия исходного файла книги; null — файла больше нет. Удаляет её вызывающий. */
    fun original(b: Book): File? {
        val temp = files.temp()
        return try { fetch(b, temp); temp } catch (e: IOException) { temp.delete(); null }
    }

    fun enoughSpace() = files.root.usableSpace > 500L * 1024 * 1024

    /** Готовит следующую книгу из очереди; false — готовить больше нечего. */
    suspend fun prepareNext(): Boolean {
        val b = dao.nextToPrepare(0) ?: return false
        try { prepare(b.id) } catch (e: BookException) {
            // Причина записана в карточке. Если записать её нельзя (кончилось место), очередь стоит до следующего раза.
            if (noSpace(e) || dao.book(b.id)?.let { !it.ready && it.problem.isEmpty() } == true) return false
        }
        return true
    }

    private fun noSpace(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(6).any { it.message?.contains("ENOSPC") == true || it is android.database.sqlite.SQLiteFullException }

    /** Убирает папку. Книги, которые ещё не перенесены в библиотеку, без неё открыть нельзя, поэтому уходят и они. */
    suspend fun waitingIn(tree: String): List<Book> = dao.allBooks().filter { !it.ready && files.source(it.id) == null && it.uri.startsWith("$tree/document/") }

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
            // Без самого файла уже не узнать, что это был документ, и его время попало бы в статистику книг.
            if (dao.book(id)?.isDocument == true) dao.deleteSessionsOf(id)
            dao.deleteBook(id)
            dao.deleteNotesOf(id)
            dao.forgetText(id)
            dao.unlinkBook(id)
            files.delete(id)
        }
    }

    // --- Фандомы ---

    private val _recognizing = MutableStateFlow<Pair<Int, Int>?>(null)
    /** Сколько книг просмотрено и сколько всего; null — распознавание не идёт. */
    val recognizing: StateFlow<Pair<Int, Int>?> = _recognizing

    /** Проходит по книгам без фандома. Поля, заполненные читателем, не меняются. Возвращает число распознанных. */
    suspend fun recognizeAll(): Int = withContext(Dispatchers.IO) {
        if (_recognizing.value != null) return@withContext 0
        var found = 0
        try {
            val books = dao.withoutFandom().filter { !it.bookFormat.isPaged }
            books.forEachIndexed { i, b ->
                currentCoroutineContext().ensureActive()
                _recognizing.value = i to books.size
                val fan = runCatching {
                    val content = files.content(b.id)
                    val index = files.index(content)
                    FanDetector.detect(BookMeta(b.title, b.author, b.series, genre = b.genre, annotation = index.annotation), index.chapters.size, b.folder) { files.chapter(content, it) }
                }.getOrNull() ?: return@forEachIndexed
                if (fan != FanInfo()) { edit(b.id) { fan.into(it) }; if (fan.fandom.isNotEmpty()) found++ }
            }
        } finally { _recognizing.value = null }
        found
    }

    // --- Дубли ---

    suspend fun duplicates(): List<List<Book>> = dao.allBooks()
        .groupBy { key(it.title) to key(it.author) }.values.filter { it.size > 1 }

    private fun key(s: String) = s.lowercase().replace('ё', 'е').filter { it.isLetterOrDigit() }

    /** Оставляет [keep], перенося заметки, статистику и полки из [drop]. */
    suspend fun merge(first: Book, second: Book) = withContext(Dispatchers.IO) {
        val keep = prepare(first.id)
        // Второй экземпляр мог и не открыться: заметок у него тогда всё равно нет.
        val drop = if (dao.notesList(second.id).isEmpty()) second else prepare(second.id)
        val notes = dao.notesList(drop.id)
        val rebound = if (notes.isEmpty()) emptyList() else if (keep.bookFormat.isPaged || drop.bookFormat.isPaged) {
            notes.map { it.copy(bookId = keep.id, detached = keep.format != drop.format) }
        } else {
            val old = files.chapters(files.content(drop.id))
            val new = files.chapters(files.content(keep.id))
            val diff = BookUpdater.compare(old, new)
            notes.map { rebind(it, old, new, diff).copy(bookId = keep.id) }
        }
        dao.saveNotes(rebound)
        dao.moveSessions(drop.id, keep.id)
        // Места, совмещённые вручную, верны и для второго экземпляра того же текста.
        dao.moveAudio(drop.id, keep.id)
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
        // Сайты часто отдают FB2 в архиве: сравниваем книгу, которая внутри.
        if (BookParser.detect(file, name) == BookFormat.ARCHIVE) {
            var inner: UpdateResult? = null
            BookParser.extractArchive(file, files.temp().also { it.delete() }.parentFile!!) { n, f -> if (inner == null) inner = runBlocking { offerUpdate(id, f, n) } }
            return@withContext inner ?: throw BookException(BookError.EMPTY)
        }
        prepare(id)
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
                whole {
                    files.pending(id).deleteRecursively()
                    if (!staging.renameTo(files.pending(id))) throw BookException(BookError.DAMAGED, "rename")
                    if (diff.onlyAppended) {
                        apply(book, diff)
                        UpdateResult.Appended(diff.added.size)
                    } else {
                        dao.update(book.copy(pending = true, newChapters = diff.added.size, checkedAt = System.currentTimeMillis()))
                        UpdateResult.NeedsReview(diff)
                    }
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
            if (files.pending(id).exists()) whole { apply(book, BookUpdater.compare(files.chapters(files.content(id)), files.chapters(files.pending(id)))) }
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
        // Автор мог закончить работу: статус берём из новой редакции.
        val state = if (autoFandom()) runCatching { FanDetector.detect(BookMeta(annotation = index.annotation), new.take(3)).completion }.getOrNull() else null
        dao.update(
            fresh.copy(
                completion = state?.name ?: fresh.completion,
                hash = hash, chapters = index.chapters.size, words = index.chapters.sumOf { it.words }, chars = chars,
                chapter = pos.chapter, block = pos.block, offset = pos.offset, progress = if (chars == 0) 0f else before.toFloat() / chars,
                pending = false, newChapters = diff.added.size, firstNewChapter = diff.added.minOrNull(), updatedAt = now, checkedAt = now,
            ),
        )
    }

    private fun rebind(n: Note, old: List<app.anre.core.Chapter>, new: List<app.anre.core.Chapter>, diff: BookDiff): Note {
        if (n.detached) return n
        val a = BookUpdater.rebind(Anchor(n.chapter, n.block, n.start, n.quote), old, new, diff) ?: return n.copy(detached = true)
        return n.copy(chapter = a.chapter, block = a.block, start = a.offset, end = a.offset + (n.end - n.start))
    }

    // --- Поиск по содержимому ---

    /**
     * Сначала по указателям: книга, где слова нет, стоит двух коротких чтений, поэтому вся библиотека проходит за секунды.
     * Точная строка может стоять и внутри слова, так что без форм слов вторым проходом просматриваются и остальные главы.
     */
    fun searchContent(query: Query, books: List<Book>): Flow<ContentHit> = flow {
        if (query.isEmpty) return@flow
        val found = HashMap<String, Int>()
        val seen = HashMap<String, Set<Int>>()
        suspend fun look(b: Book, content: File, chapters: Iterable<Int>, quick: Boolean) {
            for (c in chapters) {
                if ((found[b.id] ?: 0) >= HITS_PER_BOOK) return
                currentCoroutineContext().ensureActive()
                if (quick && files.rawChapter(content, c)?.let(query::mayContain) != true) continue
                val chapter = runCatching { files.chapter(content, c) }.getOrNull() ?: continue
                for ((i, block) in chapter.blocks.withIndex()) {
                    val hit = query.find(block.text).firstOrNull() ?: continue
                    emit(hit(b, c, i, block.text, hit))
                    if (found.merge(b.id, 1, Int::plus)!! >= HITS_PER_BOOK) return
                }
            }
        }
        val texts = books.filter { !it.bookFormat.isPaged && it.ready }
        for (b in texts) {
            currentCoroutineContext().ensureActive()
            val content = files.content(b.id)
            if (query.hashes.isEmpty()) continue
            var at = WordIndex.find(files.wordIndex(content), query.hashes)
            if (at == null) {
                if (!query.indexed) continue
                // Книга от прежней версии: указатель делаем сейчас, в следующий раз он уже будет.
                try { indexWords(b.id) } catch (e: IOException) { continue }
                at = WordIndex.find(files.wordIndex(content), query.hashes)
            }
            look(b, content, at ?: (0 until b.chapters), quick = false)
            if (at != null) seen[b.id] = at.toSet()
        }
        if (!query.indexed) for (b in texts) look(b, files.content(b.id), (0 until b.chapters) - seen[b.id].orEmpty(), quick = true)
    }.flowOn(Dispatchers.IO)

    private suspend fun indexWords(id: String) = files.buildWordIndex(files.content(id)) { replace -> writing.withLock { replace() } }

    suspend fun needsIndex(): Boolean = withContext(Dispatchers.IO) { dao.textIds().any { !files.wordIndex(files.content(it)).exists() } }

    /** Делает указатели книгам, у которых их нет. */
    suspend fun indexAll() = withContext(Dispatchers.IO) {
        for (id in dao.textIds()) {
            if (files.wordIndex(files.content(id)).exists()) continue
            if (!enoughSpace()) break
            try { indexWords(id) } catch (e: IOException) { /* Повреждённую книгу поиск просмотрит как раньше. */ }
        }
    }

    companion object {
        private const val HITS_PER_BOOK = 5
        private const val READERS = 4
        private const val NO_ID = "none"
        private val COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        /** Ни один чужой файл не должен уронить приложение: любая ошибка становится причиной для карточки. */
        fun reason(e: Throwable): BookError = when (e) {
            is BookException -> e.error
            is OutOfMemoryError -> BookError.TOO_LARGE
            // PDF с паролем.
            is SecurityException -> BookError.DRM
            is java.io.FileNotFoundException -> BookError.MISSING
            else -> BookError.DAMAGED
        }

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

/** Дополняет карточку тем, что распознано. Заполненные поля остаются как есть. */
fun FanInfo.into(b: Book) = b.copy(
    fandom = b.fandom.ifEmpty { fandom }, pairing = b.pairing.ifEmpty { pairing }, characters = b.characters.ifEmpty { characters }, ageRating = b.ageRating.ifEmpty { ageRating },
    tags = b.tags.ifEmpty { tags }, completion = b.completion.ifEmpty { completion?.name.orEmpty() }, sourceUrl = b.sourceUrl.ifEmpty { source },
)
