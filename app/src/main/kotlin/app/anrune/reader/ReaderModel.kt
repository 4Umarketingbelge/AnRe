package app.anrune.reader

import android.content.Context
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.anrune.AnRuneApp
import app.anrune.app
import app.anrune.core.Anchor
import app.anrune.core.Block
import app.anrune.core.BlockType
import app.anrune.core.Chapter
import app.anrune.core.Cleaner
import app.anrune.core.DisplayText
import app.anrune.core.Query
import app.anrune.core.ReplaceRule
import app.anrune.core.Replacer
import app.anrune.data.Book
import app.anrune.data.BookIndex
import app.anrune.data.BookPrefs
import app.anrune.data.BookStatus
import app.anrune.data.ContentHit
import app.anrune.data.Library
import app.anrune.data.Note
import app.anrune.data.NoteKind
import app.anrune.data.Rule
import app.anrune.data.RuleKind
import app.anrune.data.Session
import app.anrune.work.ContinueWidget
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

fun Rule.appliesTo(b: Book) = fandom.isBlank() || b.fandom.contains(fandom.trim(), true)

/** Блок, готовый к показу: замены применены, лишние абзацы уже отброшены. */
class DisplayBlock(val chapter: Int, val index: Int, val raw: Block, val text: DisplayText) {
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

/** Состояние открытой книги. Живёт, пока открыт экран чтения. */
class ReaderModel(val app: AnRuneApp, var book: Book, val index: BookIndex, val notesText: Map<String, String>, rules: List<Rule>) {
    val content: File = app.files.content(book.id)
    var prefs by mutableStateOf(BookPrefs.decode(book.prefs)); private set
    var rules by mutableStateOf(rules)
    var position by mutableStateOf(clamp(book.anchor)); private set
    /** Растёт при каждом переходе: экран прокручивается к [position]. */
    var jump by mutableStateOf(0); private set
    val history = mutableStateListOf<Anchor>()
    var search by mutableStateOf<Query?>(null)

    private val cache = object : LruCache<Int, DisplayChapter>(5) {}
    private val rawCache = LruCache<Int, Chapter>(5)
    private var saveJob: Job? = null

    private val charsBefore: IntArray = IntArray(index.chapters.size + 1).also { a -> index.chapters.forEachIndexed { i, c -> a[i + 1] = a[i] + c.chars } }
    private val totalChars get() = charsBefore.last()
    private val totalWords = index.chapters.sumOf { it.words }

    private fun clamp(a: Anchor) = if (a.chapter in index.chapters.indices) a else Anchor()

    private fun replacer() = Replacer(
        if (!prefs.replacements) emptyList()
        else rules.filter { it.kind == RuleKind.DISPLAY && it.enabled && it.appliesTo(book) }.map { ReplaceRule(it.from, it.to, it.caseSensitive, it.inflect) },
    )

    /** Меняется всё, от чего зависит разбиение текста на блоки. */
    val textVersion: Any get() = Triple(prefs.clean, prefs.replacements, rules)
    private var cachedVersion: Any? = null

    suspend fun raw(i: Int): Chapter = rawCache.get(i) ?: withContext(Dispatchers.IO) { app.files.chapter(content, i) }.also { rawCache.put(i, it) }

    suspend fun chapter(i: Int): DisplayChapter {
        val version = textVersion
        if (cachedVersion != version) { cache.evictAll(); cachedVersion = version }
        cache.get(i)?.let { return it }
        val c = raw(i)
        val clean = prefs.clean
        val r = replacer()
        return withContext(Dispatchers.Default) {
            val hidden = Cleaner.hidden(c, clean)
            DisplayChapter(i, c.title, c.blocks.mapIndexedNotNull { b, block -> if (b in hidden) null else DisplayBlock(i, b, block, r.apply(block.text)) })
        }.also { if (textVersion == version) cache.put(i, it) }
    }

    fun image(ref: String?): File? = ref?.let { app.files.image(content, index, it) }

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

    fun titleAt(fraction: Float): String {
        val target = (fraction * totalChars).toInt()
        return index.chapters.getOrNull(charsBefore.indexOfLast { it <= target }.coerceIn(index.chapters.indices))?.title.orEmpty()
    }

    /** Экран показал новое место. */
    fun moved(a: Anchor) {
        if (a.chapter == position.chapter && a.block == position.block && a.offset == position.offset) return
        session.moved(wordIndex(position), wordIndex(a))
        position = a
        saveSoon()
    }

    private fun wordIndex(a: Anchor) = (progressAt(a) * totalWords).toInt()

    fun go(a: Anchor, remember: Boolean = true) {
        if (remember) { history += position; if (history.size > 50) history.removeAt(0) }
        session.jumped()
        position = clamp(a)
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
        app.savePosition(book, a.chapter, a.block, a.offset, c)
    }

    fun flush() {
        saveJob?.cancel()
        app.scope.launch { runCatching { save() }; ContinueWidget.refresh(app) }
        session.finish()
    }

    fun changePrefs(p: BookPrefs) {
        prefs = p
        app.scope.launch { app.dao.setPrefs(book.id, p.encode()) }
    }

    // --- Заметки ---

    fun bookmark(notes: List<Note>) {
        val a = position
        val here = notes.firstOrNull { it.kind == NoteKind.BOOKMARK && it.chapter == a.chapter && it.block == a.block && !it.detached }
        app.scope.launch {
            if (here != null) app.dao.deleteNote(here.id)
            else app.dao.save(
                Note(newId(), book.id, NoteKind.BOOKMARK, 0, a.chapter, a.block, a.offset, a.offset, excerpt(raw(a.chapter), a.block, a.offset), createdAt = System.currentTimeMillis()),
            )
        }
    }

    // --- Поиск ---

    fun find(q: Query): Flow<ContentHit> = flow {
        for (c in index.chapters.indices) {
            val blocks = app.files.chapter(content, c).blocks
            blocks.forEachIndexed { i, b -> q.find(b.text).forEach { emit(Library.hit(book, c, i, b.text, it)) } }
        }
    }.flowOn(Dispatchers.IO)

    val session = SessionTracker(app, book.id)

    companion object {
        fun newId() = UUID.randomUUID().toString()

        suspend fun open(app: AnRuneApp, id: String): ReaderModel? {
            val book = app.dao.book(id) ?: return null
            if (book.status in setOf(BookStatus.NEW, BookStatus.PLANNED, BookStatus.PAUSED)) app.library.setStatus(id, BookStatus.READING)
            return withContext(Dispatchers.IO) {
                val content = app.files.content(id)
                ReaderModel(app, book, app.files.index(content), app.files.notes(content), app.dao.allRules())
            }
        }

        val TEXT_TYPES = setOf(BlockType.TEXT, BlockType.QUOTE, BlockType.LIST, BlockType.POEM)
    }
}

/** Считает время и прочитанные слова. Скачки по оглавлению и забытый экран не учитываются. */
class SessionTracker(private val app: AnRuneApp, private val bookId: String) {
    private var startedAt = 0L
    private var lastAction = 0L
    private var active = 0L
    private var words = 0

    fun start() { startedAt = System.currentTimeMillis(); lastAction = startedAt; active = 0; words = 0 }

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
