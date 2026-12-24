package app.anre.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.anre.AnreApp
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.core.Aligner
import app.anre.core.Anchor
import app.anre.core.Block
import app.anre.core.BlockType
import app.anre.core.Pairing
import app.anre.data.Book
import app.anre.data.BookIndex
import app.anre.data.BookPrefs
import app.anre.ui.BookPicker
import app.anre.ui.Hint
import app.anre.ui.IconAction
import app.anre.ui.LocalSettings
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Абзацы оригинала и то же самое в переводе. [at] — место в оригинале; null — такого места там нет. */
class PairRow(val key: String, val at: Anchor?, val left: List<Block>, val right: List<Block>, /** Знаков оригинала до этого места. */ val chars: Int)

/** Книга и её перевод, разложенные абзац к абзацу. Читаются по главе, поэтому длинные книги открываются так же быстро. */
class PairModel(private val app: AnreApp, val book: Book, val other: Book, prefs: BookPrefs) {
    private val contents = listOf(app.files.content(book.id), app.files.content(other.id))
    val index: BookIndex = app.files.index(contents[0])
    val otherIndex: BookIndex = app.files.index(contents[1])
    val segments: List<Pairing> = Aligner.chapters(index.chapters.map { it.title to it.chars }, otherIndex.chapters.map { it.title to it.chars }, prefs.pairPoints.toList())
    val total = index.chapters.sumOf { it.chars }.coerceAtLeast(1)
    val words = index.chapters.sumOf { it.words }

    fun segmentOf(chapter: Int) = segments.indexOfFirst { chapter in it.left }.coerceAtLeast(0)

    private class Item(val chapter: Int, val block: Int, val b: Block, val chars: Int)

    /** Абзацы глав [range] одной из книг: рисунки и отбивки пары не имеют. */
    private fun load(range: IntRange, side: Int): List<Item> = range.flatMap { c ->
        var n = (if (side == 0) index else otherIndex).chapters.take(c).sumOf { it.chars }
        app.files.chapter(contents[side], c).blocks.mapIndexedNotNull { i, b -> Item(c, i, b, n).also { n += b.text.length }.takeIf { b.text.isNotBlank() && b.type != BlockType.IMAGE && b.type != BlockType.BREAK } }
    }

    private fun align(a: List<Item>, b: List<Item>) = Aligner.align(IntArray(a.size) { a[it].b.text.length }, IntArray(b.size) { b[it].b.text.length })

    suspend fun rows(segment: Int): List<PairRow> = withContext(Dispatchers.IO) {
        val a = load(segments[segment].left, 0)
        val b = load(segments[segment].right, 1)
        align(a, b).mapIndexed { i, p ->
            val l = a.slice(p.left)
            PairRow("$segment:$i", l.firstOrNull()?.let { Anchor(it.chapter, it.block) }, l.map { it.b }, b.slice(p.right).map { it.b }, l.firstOrNull()?.chars ?: -1)
        }
    }

    /** То же место в другой книге: когда языки меняют местами. */
    suspend fun mirrored(at: Anchor): Anchor = withContext(Dispatchers.IO) {
        val s = segments[segmentOf(at.chapter)]
        val a = load(s.left, 0)
        val b = load(s.right, 1)
        if (b.isEmpty()) return@withContext Anchor(s.right.first.coerceIn(otherIndex.chapters.indices))
        val n = a.indexOfLast { it.chapter < at.chapter || it.chapter == at.chapter && it.block <= at.block }.coerceAtLeast(0)
        b[(align(a, b).firstOrNull { n in it.left }?.right?.first ?: 0).coerceIn(b.indices)].let { Anchor(it.chapter, it.block) }
    }
}

@Composable
fun PairScreen(id: String, start: Anchor) {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    var version by remember { mutableIntStateOf(0) }
    var from by remember { mutableStateOf(start) }
    val opened by produceState<Result<PairModel>?>(null, id, version) {
        value = null
        value = try {
            val a = app.dao.book(id) ?: throw IOException("no book")
            val prefs = BookPrefs.decode(a.prefs)
            suspend fun ready(b: Book) = if (b.ready) b else app.library.prepare(b.id)
            val b = app.dao.book(prefs.pair) ?: throw IOException("no pair")
            val (x, y) = ready(a) to ready(b)
            Result.success(withContext(Dispatchers.IO) { PairModel(app, x, y, prefs) })
        } catch (e: CancellationException) { throw e } catch (e: IOException) { Result.failure(e) }
    }
    val m = opened
    when {
        m == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        m.isFailure -> Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Text(stringResource(R.string.pair_failed)); Button(nav::back) { Text(stringResource(R.string.back)) }
        }
        else -> key(m) { PairReading(m.getOrThrow(), from) { at -> from = at; version++ } }
    }
}

@Composable
private fun PairReading(m: PairModel, start: Anchor, reopen: (Anchor) -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val s = LocalSettings.current
    val scope = rememberCoroutineScope()
    val theme = s.pageTheme(BookPrefs.decode(m.book.prefs).theme ?: s.themeAt(rememberClock()))
    val rows = remember { mutableStateListOf<PairRow>() }
    var span by remember { mutableStateOf<IntRange?>(null) }
    val list = remember { LazyListState() }
    val session = remember { SessionTracker(app) }
    val shown = remember { mutableStateMapOf<String, Boolean>() }
    var menu by remember { mutableStateOf(false) }
    var fixing by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }

    /** Что вверху экрана; у перевода без оригинала берём место перед ним. */
    fun here(): PairRow? { val i = list.firstVisibleItemIndex; return (i downTo 0).firstNotNullOfOrNull { rows.getOrNull(it)?.takeIf { r -> r.at != null } } ?: rows.firstOrNull { it.at != null } }
    var moved by remember { mutableStateOf(false) }
    suspend fun save() {
        val at = here()?.at ?: return
        if (moved) app.savePosition(m.book, at.chapter, at.block, 0, withContext(Dispatchers.IO) { app.files.chapter(app.files.content(m.book.id), at.chapter) })
    }
    fun leave(then: () -> Unit) { session.finish(); app.scope.launch { save(); then() } }

    ReadingWindow(s, Color(theme.paper), true)
    BackHandler { leave(nav::back) }
    DisposableEffect(Unit) { session.start(m.book.id); onDispose { session.finish() } }
    LaunchedEffect(m) {
        val seg = m.segmentOf(start.chapter)
        rows += m.rows(seg)
        val at = rows.indexOfLast { r -> r.at != null && (r.at.chapter < start.chapter || r.at.chapter == start.chapter && r.at.block <= start.block) }
        list.requestScrollToItem(at.coerceAtLeast(0))
        span = seg..seg
        // Главы подгружаются по мере чтения с обеих сторон.
        snapshotFlow { val i = list.layoutInfo; Triple(i.visibleItemsInfo.firstOrNull()?.index ?: 0, i.visibleItemsInfo.lastOrNull()?.index ?: 0, span) }.collect { (first, last, now) ->
            val r = now ?: return@collect
            if (last > rows.size - 12 && r.last < m.segments.lastIndex) { rows += m.rows(r.last + 1); span = r.first..r.last + 1 }
            else if (first < 8 && r.first > 0) {
                val more = m.rows(r.first - 1)
                val (i, off) = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
                rows.addAll(0, more)
                list.requestScrollToItem(i + more.size, off)
                span = r.first - 1..r.last
            }
        }
    }
    LaunchedEffect(m) {
        var before: PairRow? = null
        snapshotFlow { if (span == null) null else here() }.collectLatest { r ->
            if (r?.at == null) return@collectLatest
            before?.let { b -> if (b.key != r.key) { moved = true; session.moved((b.chars.toLong() * m.words / m.total).toInt(), (r.chars.toLong() * m.words / m.total).toInt()) } }
            before = r
            delay(800)
            save()
        }
    }

    val ink = Color(theme.ink)
    val type = BookPrefs.decode(m.book.prefs).type ?: s.type
    val font = remember(type.font, type.weight) { Fonts.family(app.files.fonts, type.font, type.weight) }
    val base = TextStyle(ink, type.size.sp, FontWeight(type.weight), fontFamily = font, lineHeight = (type.size * type.lineHeight).sp, hyphens = Hyphens.Auto)
    Column(Modifier.fillMaxSize().background(Color(theme.paper)).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.AutoMirrored.Filled.ArrowBack, R.string.back, tint = ink) { leave(nav::back) }
            Column(Modifier.weight(1f)) {
                Text(m.book.title, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text(m.other.title, color = ink.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            IconAction(Icons.Default.SwapHoriz, R.string.pair_swap, tint = ink) {
                val at = here()?.at ?: start
                leave { app.scope.launch { val to = m.mirrored(at); nav.stack[nav.stack.lastIndex] = Route.Pair(m.other.id, to.chapter, to.block) } }
            }
            Box {
                IconAction(Icons.Default.MoreVert, R.string.more, tint = ink) { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(stringResource(if (s.pairHidden) R.string.pair_show else R.string.pair_hide)) }, { menu = false; shown.clear(); app.update { it.copy(pairHidden = !it.pairHidden) } })
                    DropdownMenuItem({ Text(stringResource(R.string.pair_fix)) }, { menu = false; fixing = true })
                    DropdownMenuItem({ Text(stringResource(R.string.pair_other)) }, { menu = false; choosing = true })
                    DropdownMenuItem({ Text(stringResource(R.string.pair_unlink)) }, { menu = false; leave { nav.back(); app.scope.launch { link(app, m.book.id, null) } } })
                }
            }
        }
        if (span == null) Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        else BoxWithConstraints(Modifier.weight(1f)) {
            val wide = maxWidth >= 600.dp
            SelectionContainer {
                LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
                    items(rows, key = { it.key }) { r ->
                        @Composable fun Side(l: List<Block>, second: Boolean, m: Modifier) = Column(m) {
                            for (b in l) {
                                val head = b.type == BlockType.HEADING || b.type == BlockType.SUBTITLE
                                Text(b.text, Modifier.padding(bottom = 6.dp), style = base.copy(color = if (second) ink.copy(alpha = 0.72f) else if (head) Color(theme.accent) else ink, fontSize = base.fontSize * if (second) 0.92f else 1f, lineHeight = base.lineHeight * if (second) 0.92f else 1f, fontWeight = if (head) FontWeight.Bold else base.fontWeight))
                            }
                        }
                        val open = !s.pairHidden || shown[r.key] == true || r.left.isEmpty()
                        val tap = if (s.pairHidden && r.left.isNotEmpty()) Modifier.clickable { shown[r.key] = !open } else Modifier
                        if (wide) Row(Modifier.fillMaxWidth().then(tap).padding(vertical = 4.dp), Arrangement.spacedBy(28.dp)) { Side(r.left, false, Modifier.weight(1f)); Box(Modifier.weight(1f)) { if (open) Side(r.right, true, Modifier) } }
                        else Column(Modifier.fillMaxWidth().then(tap).padding(vertical = 4.dp)) {
                            Side(r.left, false, Modifier)
                            if (open && r.right.isNotEmpty()) Row(Modifier.height(IntrinsicSize.Min)) {
                                Box(Modifier.padding(top = 4.dp, bottom = 10.dp).width(2.dp).fillMaxHeight().background(Color(theme.accent).copy(alpha = 0.5f)))
                                Side(r.right, true, Modifier.padding(start = 10.dp))
                            }
                        }
                    }
                }
            }
        }
    }
    if (fixing) {
        val chapter = here()?.at?.chapter ?: start.chapter
        val now = m.segments.getOrNull(m.segmentOf(chapter))?.right?.first ?: 0
        Sheet({ fixing = false }) {
            Text(stringResource(R.string.pair_fix_title, m.index.chapters[chapter].title.ifBlank { stringResource(R.string.chapter_n, chapter + 1) }), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleMedium)
            Hint(stringResource(R.string.pair_fix_hint), Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            LazyColumn(Modifier.fillMaxHeight(0.75f), rememberLazyListState((now - 3).coerceAtLeast(0))) {
                itemsIndexed(m.otherIndex.chapters) { i, c ->
                    Text(
                        c.title.ifBlank { stringResource(R.string.chapter_n, i + 1) },
                        Modifier.fillMaxWidth().clickable {
                            fixing = false
                            app.scope.launch {
                                val p = BookPrefs.decode(app.dao.book(m.book.id)?.prefs.orEmpty())
                                // Прежние поправки, которые противоречат новой, больше не нужны.
                                val kept = p.pairPoints.filter { (x, y) -> x < chapter && y < i || x > chapter && y > i }
                                app.dao.setPrefs(m.book.id, p.copy(pairPoints = (kept + (chapter to i)).toSortedMap()).encode())
                                reopen(Anchor(chapter))
                            }
                        }.padding(horizontal = 20.dp, vertical = 12.dp),
                        color = if (i == now) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
    if (choosing) PairPicker(m.book, { choosing = false }) { b -> val at = here()?.at ?: start; app.scope.launch { link(app, m.book.id, b.id); reopen(at) } }
}

@Composable
private fun PairPicker(book: Book, onClose: () -> Unit, onPick: (Book) -> Unit) =
    BookPicker(stringResource(R.string.pair_pick), book.title + " " + book.author, onClose, { it.id != book.id }, { b -> if (b.language.isNotBlank() && b.language.take(2) != book.language.take(2)) 3 else 0 }, onPick)

/** Связывает книгу с переводом в обе стороны; [other] null — развязывает. */
suspend fun link(app: AnreApp, id: String, other: String?) {
    suspend fun set(book: String, to: String) { val b = app.dao.book(book) ?: return; app.dao.setPrefs(book, BookPrefs.decode(b.prefs).copy(pair = to, pairPoints = emptyMap()).encode()) }
    val was = BookPrefs.decode(app.dao.book(id)?.prefs.orEmpty()).pair
    if (was.isNotEmpty() && was != other && BookPrefs.decode(app.dao.book(was)?.prefs.orEmpty()).pair == id) set(was, "")
    set(id, other.orEmpty())
    if (other != null) set(other, id)
}

/** Из книги: открыть рядом с переводом, а если он ещё не выбран — выбрать. */
@Composable
fun PairPanel(model: ReaderModel, onClose: () -> Unit) {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val at = remember { model.local(model.position) }
    val book = model.book
    var ask by remember { mutableStateOf(false) }
    LaunchedEffect(book.id) {
        val pair = BookPrefs.decode(app.dao.book(book.id)?.prefs.orEmpty()).pair
        if (pair.isNotEmpty() && app.dao.book(pair) != null) { onClose(); nav.pair(book.id, at) } else ask = true
    }
    if (ask) PairPicker(book, onClose) { b -> app.scope.launch { link(app, book.id, b.id); nav.pair(book.id, at) } }
}
