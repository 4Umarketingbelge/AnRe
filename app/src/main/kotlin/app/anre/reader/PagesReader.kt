package app.anre.reader

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.InvertColors
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.anre.MainActivity
import app.anre.R
import app.anre.app
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.data.Note
import app.anre.data.NoteKind
import app.anre.data.PageSource
import app.anre.data.ReadMode
import app.anre.data.TapAction
import app.anre.data.openPages
import app.anre.ui.Empty
import app.anre.ui.IconAction
import app.anre.ui.LocalSettings
import app.anre.work.ContinueWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.CancellationException

private val INVERT = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(-0.85f, 0f, 0f, 0f, 225f, 0f, -0.85f, 0f, 0f, 225f, 0f, 0f, -0.85f, 0f, 225f, 0f, 0f, 0f, 1f, 0f)))

/** PDF и комиксы: страницы сохраняют исходную геометрию. */
@Composable
fun PagesReader(book: Book, startPage: Int?, onClose: () -> Unit, onOpenBook: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val s = LocalSettings.current
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf<PageSource?>(null) }
    var failed by remember { mutableStateOf(false) }
    DisposableEffect(book.id) {
        val job = scope.launch {
            source = withContext(Dispatchers.IO) { runCatching { openPages(app.files.source(book.id)!!, book.bookFormat, context.cacheDir) }.getOrNull() }
            failed = source == null
        }
        onDispose { job.cancel(); source?.close() }
    }
    BackHandler(onBack = onClose)
    val src = source
    if (src == null) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            if (failed) Empty(stringResource(R.string.open_failed), stringResource(R.string.open_failed_hint)) { Button(onClose) { Text(stringResource(R.string.back)) } }
            else CircularProgressIndicator()
        }
        return
    }

    var page by rememberSaveable(book.id) { mutableIntStateOf((startPage ?: book.chapter).coerceIn(0, src.count - 1)) }
    var jump by remember { mutableIntStateOf(0) }
    var chrome by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var switching by remember { mutableStateOf(false) }
    var contents by remember { mutableStateOf(false) }
    var invert by rememberSaveable { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val notes by app.dao.notesOf(book.id).collectAsState(emptyList())
    val marked = notes.firstOrNull { it.kind == NoteKind.BOOKMARK && it.chapter == page }
    fun go(p: Int) { if (p >= src.count) finished = true else if (p >= 0) { page = p; jump++; zoom = 1f; pan = Offset.Zero } }

    val began = remember { page }
    DisposableEffect(book.id) { app.sync.opened(listOf(book.id)); onDispose { app.sync.closed(listOf(book.id)) } }
    LaunchedEffect(book.id) { app.sync.arrived.collect { if (it.bookId == book.id && page == began) go(it.place.chapter.coerceAtMost(src.count - 1)) } }

    val session = remember { SessionTracker(app) }
    suspend fun save() = app.dao.setPosition(book.id, page, 0, 0, "", "${page + 1} / ${src.count}", (page + 1f) / src.count, System.currentTimeMillis())
    LaunchedEffect(page) { session.jumped(); delay(500); save() }
    LifecycleResumeEffect(book.id) {
        session.start(book.id)
        onPauseOrDispose { app.scope.launch { save(); ContinueWidget.refresh(app) }; session.finish() }
    }
    LaunchedEffect(book.id) { if (book.status in setOf(BookStatus.NEW, BookStatus.PLANNED, BookStatus.PAUSED)) app.library.setStatus(book.id, BookStatus.READING) }

    val paper = if (invert) Color(0xFF1E1E1E) else MaterialTheme.colorScheme.surfaceContainer
    ReadingWindow(s, paper, chrome)
    val volume by rememberUpdatedState { up: Boolean -> if (!s.volumeKeys) false else { go(page + if (up) -1 else 1); true } }
    DisposableEffect(Unit) {
        (context as? MainActivity)?.onVolume = { volume(it) }
        onDispose { (context as? MainActivity)?.onVolume = null }
    }

    Box(
        Modifier.fillMaxSize().evening(s.eveningAt(rememberClock()) * s.eveningStrength).background(paper).pointerInput(Unit) {
            detectTapGestures(
                onDoubleTap = { if (zoom > 1f) { zoom = 1f; pan = Offset.Zero } else zoom = 2.2f },
                onTap = { p ->
                    val zone = (p.x * 3 / size.width).toInt().coerceIn(0, 2) + 3 * (p.y * 3 / size.height).toInt().coerceIn(0, 2)
                    when (s.zones.getOrElse(zone) { TapAction.MENU }) {
                        TapAction.NEXT -> go(page + 1)
                        TapAction.PREVIOUS -> go(page - 1)
                        else -> chrome = !chrome
                    }
                },
            )
        }.pointerInput(Unit) {
            // Щипок и сдвиг увеличенной страницы; при масштабе 1 жесты достаются прокрутке.
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                do {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val many = e.changes.count { it.pressed } > 1
                    if (many || zoom > 1f) {
                        val move = e.calculatePan()
                        if (many || move.getDistance() > 0.5f) {
                            zoom = (zoom * e.calculateZoom()).coerceIn(1f, 5f)
                            val mx = size.width * (zoom - 1) / 2
                            val my = size.height * (zoom - 1) / 2
                            pan = Offset((pan.x + move.x).coerceIn(-mx, mx), (pan.y + move.y).coerceIn(-my, my))
                            e.changes.forEach { it.consume() }
                        }
                    }
                } while (e.changes.any { it.pressed })
            }
        },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }) {
            val width = constraints.maxWidth
            val sharp = if (zoom > 1.3f) minOf(width * 2, 3000) else width
            val filter = if (invert) INVERT else null
            if (s.mode == ReadMode.PAGES) {
                val pager = rememberPagerState(page) { src.count }
                LaunchedEffect(jump) { if (jump > 0) pager.scrollToPage(page) }
                LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.collect { page = it } }
                HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { i ->
                    PageImage(src, i, if (i == page) sharp else width, filter, Modifier.fillMaxSize(), ContentScale.Fit)
                }
            } else {
                val list = rememberLazyListState(page)
                // Высота страницы становится известна после отрисовки; до этого берём последнюю известную.
                val ratios = remember { mutableStateMapOf<Int, Float>() }
                LaunchedEffect(jump) { if (jump > 0) list.scrollToItem(page) }
                LaunchedEffect(list) { snapshotFlow { list.firstVisibleItemIndex }.collect { page = it } }
                LazyColumn(Modifier.fillMaxSize(), list) {
                    items(src.count) { i ->
                        val r = ratios[i] ?: ratios.values.firstOrNull() ?: 0.707f
                        PageImage(src, i, if (i == page) sharp else width, filter, Modifier.fillMaxWidth().aspectRatio(r).padding(bottom = 4.dp), ContentScale.FillWidth) { ratios[i] = it }
                    }
                }
            }
        }
        if (s.dim > 0) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = s.dim.coerceIn(0f, 0.8f))))

        if (chrome) {
            Surface(Modifier.align(Alignment.TopCenter), shadowElevation = 4.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Icons.AutoMirrored.Filled.ArrowBack, R.string.back, onClick = onClose)
                    BookSwitch(book, Modifier.weight(1f)) { chrome = false; switching = true }
                    IconAction(Icons.AutoMirrored.Filled.List, R.string.notes) { contents = true }
                    IconAction(Icons.Default.InvertColors, R.string.invert) { invert = !invert }
                    IconAction(if (marked != null) Icons.Default.Bookmark else Icons.Default.BookmarkBorder, R.string.bookmark) {
                        val at = page
                        val label = context.getString(R.string.page_n, at + 1)
                        app.scope.launch {
                            if (marked != null) app.dao.deleteNote(marked.id)
                            else app.dao.save(Note(ReaderModel.newId(), book.id, NoteKind.BOOKMARK, 0, at, 0, quote = label, createdAt = System.currentTimeMillis()))
                        }
                    }
                }
            }
            Surface(Modifier.align(Alignment.BottomCenter), shadowElevation = 4.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp)) {
                    var drag by remember { mutableStateOf<Float?>(null) }
                    Text("${(drag?.toInt() ?: page) + 1} / ${src.count}", Modifier.align(Alignment.CenterHorizontally))
                    Slider(drag ?: page.toFloat(), { drag = it }, valueRange = 0f..maxOf(1, src.count - 1).toFloat(), onValueChangeFinished = { drag?.let { go(it.toInt().coerceIn(0, src.count - 1)) }; drag = null })
                }
            }
        }
    }
    if (contents) Sheet({ contents = false }) { NotesList(notes, book = { null }, export = { notes.map { book to it } }) { go(it.chapter); contents = false } }
    if (switching) SwitchPanel(remember { setOf(book.id) }, { switching = false }, onOpenBook)
    if (finished) FinishDialog(book, { finished = false }, onClose, onOpenBook)
}

@Composable
private fun PageImage(src: PageSource, page: Int, width: Int, filter: ColorFilter?, modifier: Modifier, scale: ContentScale, onRatio: (Float) -> Unit = {}) {
    var broken by remember(src, page) { mutableStateOf(false) }
    // Одна испорченная страница не повод закрывать книгу.
    val bmp by produceState<Bitmap?>(null, src, page, width) {
        val got = try { src.render(page, width) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
        broken = got == null
        if (got != null) { onRatio(got.width.toFloat() / got.height); value = got }
    }
    Box(modifier, Alignment.Center) {
        val b = bmp
        if (b == null && broken) Text(stringResource(R.string.page_broken, page + 1), Modifier.padding(24.dp), textAlign = TextAlign.Center)
        else if (b == null) CircularProgressIndicator() else Image(b.asImageBitmap(), stringResource(R.string.page_n, page + 1), Modifier.fillMaxSize(), contentScale = scale, colorFilter = filter)
    }
}
