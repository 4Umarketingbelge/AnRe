package app.anre.reader

import android.content.Context
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.anre.AnreApp
import app.anre.app
import app.anre.core.Anchor
import app.anre.core.Block
import app.anre.core.BlockType
import app.anre.core.Chapter
import app.anre.core.Cleaner
import app.anre.core.DisplayText
import app.anre.core.Query
import app.anre.core.ReplaceRule
import app.anre.core.Replacer
import app.anre.data.Book
import app.anre.data.BookIndex
import app.anre.data.BookPrefs
import app.anre.data.BookStatus
import app.anre.data.ContentHit
import app.anre.data.Library
import app.anre.data.Note
import app.anre.data.NoteKind
import app.anre.data.Rule
import app.anre.data.RuleKind
import app.anre.data.Session
import app.anre.work.ContinueWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import app.anre.tts.Speech
import app.anre.tts.TtsService
import java.io.IOException
import kotlinx.coroutines.flow.first
import app.anre.core.Dialogue
import app.anre.core.KindSpan
import app.anre.core.TextKind
import app.anre.data.AppSettings

fun Rule.appliesTo(b: Book) = fandom.isBlank() || b.fandom.contains(fandom.trim(), true)

/** Что из особого текста читатель попросил выделять. */
fun AppSettings.wanted() = looks.keys to phrases.map { it.text }

/** Блок, готовый к показу: замены применены, лишние абзацы уже отброшены. */
class DisplayBlock(val chapter: Int, val index: Int, val raw: Block, val text: DisplayText, /** Реплики, мысли, письма — по показанному тексту. */ val kinds: List<KindSpan> = emptyList()) {
    val key: String get() = "$chapter:$index"
    val shown: String get() = text.text
}

class DisplayChapter(val index: Int, val title: String, val blocks: List<DisplayBlock>)

suspend fun Context.savePosition(book: Book, chapter: Int, block: Int, offset: Int, content: Chapter?) {
    val index = withContext(Dispatchers.IO) { runCatching { app.files.index(app.files.content(book.id)) }.getOrNull() } ?: return
    val before = index.chapters.take(chapter).sumOf { it.chars }
    val inside = content?.blocks?.take(block)?.sumOf { it.text.length } ?: 0
    val total = index.chapters.sumOf { it.chars }
    app.dao.setPosition(
        book.id, chapter, block, offset, excerpt(content, block, offset), content?.title.orEmpty(),
        if (total == 0) 0f else ((before + inside + offset).toFloat() / total).coerceIn(0f, 1f), System.currentTimeMillis(),
    )
}

private fun excerpt(c: Chapter?, block: Int, offset: Int) = c?.blocks?.getOrNull(block)?.text.orEmpty().drop(offset).take(80)

/** Том открытой книги. [first] — номер его первой главы в общем оглавлении: у одиночной книги том один и начинается с нуля. */
class Volume(val book: Book, val index: BookIndex, val notes: Map<String, String>, val content: File, val first: Int)

/** Состояние открытой книги или цикла, который читают подряд. Живёт, пока открыт экран чтения. */
class ReaderModel(val app: AnreApp, val volumes: List<Volume>, opened: Book, rules: List<Rule>) {
    val index: BookIndex = volumes.singleOrNull()?.index ?: BookIndex(chapters = volumes.flatMap { it.index.chapters })
    val joined get() = volumes.size > 1
    fun volume(chapter: Int): Volume = volumes.last { it.first <= chapter || it.first == 0 }
    fun volumeOf(bookId: String): Volume? = volumes.firstOrNull { it.book.id == bookId }

    var prefs by mutableStateOf(BookPrefs.decode(opened.prefs)); private set
    var rules by mutableStateOf(rules)
    /** Какие виды текста искать и свои слова читателя. */
    var wanted by mutableStateOf<Pair<Set<TextKind>, List<String>>>(emptySet<TextKind>() to emptyList())
    var position by mutableStateOf(clamp(global(opened.id, opened.anchor))); private set
    /** Том, который читают сейчас. */
    val book: Book get() = volume(position.chapter).book
    /** Растёт при каждом переходе: экран прокручивается к [position]. */
    var jump by mutableStateOf(0); private set
    val history = mutableStateListOf<Anchor>()
    var search by mutableStateOf<Query?>(null)

    private val cache = object : LruCache<Int, DisplayChapter>(5) {}
    private val rawCache = LruCache<Int, Chapter>(5)
    private var saveJob: Job? = null
    /** Тома, отмеченные прочитанными при переходе в следующий, какими они были до этого. */
    private val unfinished = ConcurrentHashMap<String, Book>()
    private var finishing: Job? = null

    private val charsBefore: IntArray = IntArray(index.chapters.size + 1).also { a -> index.chapters.forEachIndexed { i, c -> a[i + 1] = a[i] + c.chars } }
    private val totalChars get() = charsBefore.last()
    private val totalWords = index.chapters.sumOf { it.words }

    private fun clamp(a: Anchor) = if (a.chapter in index.chapters.indices) a else Anchor()

    /** Позиции и заметки хранятся у каждого тома свои, а на экране главы нумеруются подряд. */
    fun global(bookId: String, a: Anchor): Anchor = volumeOf(bookId)?.takeIf { a.chapter in it.index.chapters.indices }?.let { a.copy(chapter = it.first + a.chapter) } ?: Anchor(volumeOf(bookId)?.first ?: 0)
    fun local(a: Anchor): Anchor = a.copy(chapter = a.chapter - volume(a.chapter).first)
    fun shown(notes: List<Note>): List<Note> = if (!joined) notes
    else notes.mapNotNull { n -> volumeOf(n.bookId)?.let { n.copy(chapter = n.chapter + it.first) } }.sortedWith(compareBy({ it.chapter }, { it.block }, { it.start }))
    fun stored(n: Note): Note = n.copy(chapter = n.chapter - (volumeOf(n.bookId)?.first ?: 0))
    fun shown(s: Speech): Speech? = volumeOf(s.bookId)?.let { s.copy(chapter = s.chapter + it.first) }
    fun speak(at: Anchor) = TtsService.play(app, volume(at.chapter).book.id, local(at))

    private fun replacer(book: Book) = Replacer(
        if (!prefs.replacements) emptyList()
        else rules.filter { it.kind == RuleKind.DISPLAY && it.enabled && it.appliesTo(book) }.map { ReplaceRule(it.from, it.to, it.caseSensitive, it.inflect) },
    )

    /** Меняется всё, от чего зависит разбиение текста на блоки. */
    val textVersion: Any get() = listOf(prefs.clean, prefs.replacements, rules, wanted)
    private var cachedVersion: Any? = null

    /** Глава с диска, мимо памяти: для проходов по всей книге. */
    fun read(i: Int): Chapter = volume(i).let { app.files.chapter(it.content, i - it.first) }

    suspend fun raw(i: Int): Chapter = rawCache.get(i) ?: withContext(Dispatchers.IO) { read(i) }.also { rawCache.put(i, it) }

    suspend fun chapter(i: Int): DisplayChapter {
        val version = textVersion
        if (cachedVersion != version) { cache.evictAll(); cachedVersion = version }
        cache.get(i)?.let { return it }
        val c = raw(i)
        val clean = prefs.clean
        val look = wanted
        val r = replacer(volume(i).book)
        return withContext(Dispatchers.Default) {
            val hidden = Cleaner.hidden(c, clean)
            val (kinds, phrases) = look
            val found = if (kinds.isEmpty() && phrases.isEmpty()) null else Dialogue.kinds(c.blocks, kinds, phrases)
            DisplayChapter(i, c.title, c.blocks.mapIndexedNotNull { b, block ->
                if (b in hidden) return@mapIndexedNotNull null
                val text = r.apply(block.text)
                DisplayBlock(i, b, block, text, found?.get(b).orEmpty().map { it.copy(start = text.toDisplay(it.start), end = text.toDisplay(it.end)) })
            })
        }.also { if (textVersion == version) cache.put(i, it) }
    }

    fun image(b: DisplayBlock): File? = b.raw.ref?.let { ref -> volume(b.chapter).let { app.files.image(it.content, it.index, ref) } }
    fun footnote(chapter: Int, ref: String?): String? = volume(chapter).notes[ref]

    // --- Позиция ---

    fun progressAt(a: Anchor): Float {
        if (totalChars == 0) return 0f
        val c = rawCache.get(a.chapter)
        val inside = c?.blocks?.take(a.block)?.sumOf { it.text.length } ?: 0
        return ((charsBefore[a.chapter.coerceIn(index.chapters.indices)] + inside + a.offset).toFloat() / totalChars).coerceIn(0f, 1f)
    }
    val progress get() = progressAt(position)

    fun chapterProgress(): Float {
        val n = index.chapters[position.chapter].chars
        return if (n == 0) 1f else ((progress * totalChars - charsBefore[position.chapter]) / n).coerceIn(0f, 1f)
    }
    fun wordsLeftInChapter() = ((1 - chapterProgress()) * index.chapters[position.chapter].words).toInt()
    fun wordsLeft() = ((1 - progress) * totalWords).toInt()

    /** Доля книги → место: для ползунка. */
    suspend fun at(fraction: Float): Anchor {
        val target = (fraction.coerceIn(0f, 1f) * totalChars).toInt()
        val c = (charsBefore.indexOfLast { it <= target }).coerceIn(index.chapters.indices)
        var left = target - charsBefore[c]
        val blocks = raw(c).blocks
        for ((i, b) in blocks.withIndex()) { if (left < b.text.length) return Anchor(c, i, left.coerceAtLeast(0)); left -= b.text.length }
        return Anchor(c, maxOf(0, blocks.lastIndex))
    }

    /** Место внутри главы по доле её текста: для карты книги. */
    suspend fun inside(chapter: Int, fraction: Float): Anchor {
        val blocks = raw(chapter).blocks
        var left = (fraction.coerceIn(0f, 1f) * blocks.sumOf { it.text.length }).toInt()
        for ((i, b) in blocks.withIndex()) { if (left < b.text.length) return Anchor(chapter, i); left -= b.text.length }
        return Anchor(chapter, maxOf(0, blocks.lastIndex))
    }

    fun titleAt(fraction: Float): String {
        val target = (fraction * totalChars).toInt()
        return index.chapters.getOrNull(charsBefore.indexOfLast { it <= target }.coerceIn(index.chapters.indices))?.title.orEmpty()
    }

    /** Экран показал новое место. */
    fun moved(a: Anchor) {
        if (a.chapter == position.chapter && a.block == position.block && a.offset == position.offset) return
        val from = position
        session.moved(wordIndex(from), wordIndex(a))
        position = a
        // Перевернули последнюю страницу тома: он прочитан, начался следующий.
        if (a.chapter == from.chapter + 1) crossed(from, a) else { if (a.chapter == from.chapter - 1) returned(from, a); entered(from, a) }
        saveSoon()
    }

    private fun crossed(from: Anchor, to: Anchor) {
        val left = volume(from.chapter)
        if (left === volume(to.chapter)) return
        val before = finishing
        finishing = app.scope.launch {
            before?.join()
            app.savePosition(left.book, from.chapter - left.first, from.block, from.offset, runCatching { raw(from.chapter) }.getOrNull())
            val b = app.dao.book(left.book.id)
            if (b != null && b.status != BookStatus.FINISHED) { unfinished[b.id] = b; app.library.setStatus(b.id, BookStatus.FINISHED) }
        }
        entered(from, to)
    }

    /** Перелистнули назад, в том, который только что сам отметился прочитанным: он снова читается. */
    private fun returned(from: Anchor, to: Anchor) {
        val now = volume(to.chapter).book.id
        if (now == volume(from.chapter).book.id) return
        val before = finishing
        finishing = app.scope.launch {
            before?.join()
            val was = unfinished.remove(now) ?: return@launch
            app.library.edit(now) { if (it.status == BookStatus.FINISHED) it.copy(status = was.status, finishedAt = was.finishedAt, timesRead = was.timesRead) else it }
        }
    }

    private fun entered(from: Anchor, to: Anchor) {
        val now = volume(to.chapter)
        if (now === volume(from.chapter)) return
        session.finish()
        session.start(now.book.id)
        app.scope.launch { if (app.dao.book(now.book.id)?.status in WAITS) app.library.setStatus(now.book.id, BookStatus.READING) }
    }

    /** Экран чтения виден: пошло время. */
    fun begin() = session.start(book.id)

    private fun wordIndex(a: Anchor) = (progressAt(a) * totalWords).toInt()

    fun go(a: Anchor, remember: Boolean = true) {
        if (remember) { history += position; if (history.size > 50) history.removeAt(0) }
        session.jumped()
        val from = position
        position = clamp(a)
        entered(from, position)
        jump++
        saveSoon()
    }

    fun back(): Boolean {
        val a = history.lastOrNull() ?: return false
        history.removeAt(history.lastIndex)
        go(a, remember = false)
        return true
    }

    fun reload() { jump++ }

    private fun saveSoon() {
        saveJob?.cancel()
        saveJob = app.scope.launch { delay(600); save() }
    }

    suspend fun save() {
        val a = position
        val c = raw(a.chapter)
        app.savePosition(volume(a.chapter).book, local(a).chapter, a.block, a.offset, c)
    }

    fun flush() {
        saveJob?.cancel()
        app.scope.launch { runCatching { save() }; ContinueWidget.refresh(app) }
        session.finish()
    }

    fun changePrefs(p: BookPrefs) {
        prefs = p
        app.scope.launch {
            // Оформление у цикла общее, а перевод у каждого тома свой.
            for (v in volumes) { val old = BookPrefs.decode(app.dao.book(v.book.id)?.prefs.orEmpty()); app.dao.setPrefs(v.book.id, p.copy(pair = old.pair, pairPoints = old.pairPoints).encode()) }
        }
    }

    // --- Заметки ---

    fun bookmark(notes: List<Note>) {
        val a = position
        val here = notes.firstOrNull { it.kind == NoteKind.BOOKMARK && it.chapter == a.chapter && it.block == a.block && !it.detached }
        app.scope.launch {
            if (here != null) app.dao.deleteNote(here.id)
            else app.dao.save(
                Note(newId(), volume(a.chapter).book.id, NoteKind.BOOKMARK, 0, local(a).chapter, a.block, a.offset, a.offset, excerpt(raw(a.chapter), a.block, a.offset), createdAt = System.currentTimeMillis()),
            )
        }
    }

    // --- Поиск ---

    fun find(q: Query): Flow<ContentHit> = flow {
        for (c in index.chapters.indices) {
            val blocks = read(c).blocks
            val book = volume(c).book
            blocks.forEachIndexed { i, b -> q.find(b.text).forEach { emit(Library.hit(book, c, i, b.text, it)) } }
        }
    }.flowOn(Dispatchers.IO)

    val session = SessionTracker(app)

    companion object {
        fun newId() = UUID.randomUUID().toString()

        suspend fun open(app: AnreApp, id: String): ReaderModel? {
            val book = app.dao.book(id)?.let { if (it.ready) it else app.library.prepare(id) } ?: return null
            if (book.status in WAITS) app.library.setStatus(id, BookStatus.READING)
            val settings = app.settings.data.first()
            val books = if (settings.joins(book)) joinedVolumes(app.dao.allBooks(), book) else listOf(book)
            return withContext(Dispatchers.IO) {
                val out = ArrayList<Volume>()
                var first = 0
                for (b in books) {
                    val v = try {
                        val ready = if (b.ready) b else app.library.prepare(b.id)
                        val content = app.files.content(b.id)
                        Volume(ready, app.files.index(content), app.files.notes(content), content, first)
                    } catch (e: IOException) {
                        // Недоступный том пропускаем: остальной цикл читать не мешает.
                        if (b.id == id) throw e else continue
                    }
                    if (v.index.chapters.isEmpty() && b.id != id) continue
                    out += v
                    first += v.index.chapters.size
                }
                ReaderModel(app, out, book, app.dao.allRules()).also { it.wanted = settings.wanted() }
            }
        }

        private val WAITS = setOf(BookStatus.NEW, BookStatus.PLANNED, BookStatus.PAUSED)

        val TEXT_TYPES = setOf(BlockType.TEXT, BlockType.QUOTE, BlockType.LIST, BlockType.POEM)
    }
}

/** Считает время и прочитанные слова. Скачки по оглавлению и забытый экран не учитываются. */
class SessionTracker(private val app: AnreApp) {
    private var bookId = ""
    private var startedAt = 0L
    private var lastAction = 0L
    private var active = 0L
    private var words = 0

    fun start(book: String) { bookId = book; startedAt = System.currentTimeMillis(); lastAction = startedAt; active = 0; words = 0 }

    private fun touch() {
        val now = System.currentTimeMillis()
        if (lastAction > 0) active += minOf(now - lastAction, IDLE)
        lastAction = now
    }

    fun moved(from: Int, to: Int) { touch(); val d = to - from; if (d in 1..MAX_STEP) words += d }
    fun jumped() = touch()

    fun finish() {
        if (startedAt == 0L) return
        touch()
        val s = Session(UUID.randomUUID().toString(), bookId, startedAt, active, words)
        startedAt = 0
        lastAction = 0
        if (s.durationMs < 5_000) return
        app.scope.launch { if (app.statsEnabled()) app.dao.insertSessions(listOf(s)) }
    }

    private companion object {
        const val IDLE = 5 * 60_000L
        const val MAX_STEP = 1500
    }
}
