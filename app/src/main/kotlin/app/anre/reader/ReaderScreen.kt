package app.anre.reader

import android.content.Intent
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwipeUp
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.anre.MainActivity
import app.anre.R
import app.anre.app
import app.anre.core.Anchor
import app.anre.core.BlockType
import app.anre.core.BookError
import app.anre.core.BookException
import app.anre.core.MarkKind
import app.anre.core.ReadingStats
import app.anre.core.SessionInfo
import app.anre.core.words
import app.anre.data.AppSettings
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.data.Note
import app.anre.data.NoteKind
import app.anre.data.PageTheme
import app.anre.data.ReadMode
import app.anre.data.ScreenOrientation
import app.anre.data.StatusItem
import app.anre.data.TapAction
import app.anre.data.TurnStyle
import app.anre.tts.TtsService
import app.anre.ui.Cover
import app.anre.ui.Empty
import app.anre.ui.IconAction
import app.anre.ui.LocalSettings
import app.anre.ui.duration
import app.anre.ui.errorLabel
import app.anre.ui.percent
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import app.anre.tts.PlayerService

val MARK_COLORS = listOf(0xFFE3BE78, 0xFFA796D0, 0xFF7DB88F, 0xFF76A9D8, 0xFFDC7F78).map(::Color)

enum class Panel { NONE, RECAP, CAST, CONTENTS, STYLE, SEARCH, SPEECH, AUTO, AUTHOR, CLEAN, BEFORE, LISTEN, PAIR, SOUND }

@Composable
fun ReaderScreen(bookId: String, start: Anchor?, onClose: () -> Unit, onOpenBook: (String) -> Unit) {
    val app = LocalContext.current.app
    var model by remember(bookId) { mutableStateOf<ReaderModel?>(null) }
    // В сплошном цикле книга меняется на ходу: после перезапуска возвращаемся в тот том, до которого дочитали.
    var id by rememberSaveable(bookId) { mutableStateOf(bookId) }
    val joined = LocalSettings.current.joined
    var paged by remember(bookId) { mutableStateOf<Book?>(null) }
    var failed by remember(bookId) { mutableStateOf(false) }
    var why by remember(bookId) { mutableStateOf<BookError?>(null) }
    LaunchedEffect(bookId, joined) {
        val before = model?.also { m -> id = m.book.id; m.save() }
        if (before != null && before.joined == before.app.settings.data.first().joins(before.book)) return@LaunchedEffect
        runCatching {
            // Книга из папки попадает в библиотеку при первом открытии, если фоновая подготовка до неё ещё не дошла.
            val b = app.dao.book(id)?.let { if (it.ready) it else app.library.prepare(id) }
            when {
                b == null -> failed = true
                b.bookFormat.isPaged -> paged = b
                else -> ReaderModel.open(app, id).let { m ->
                    if (m == null) failed = true else {
                        if (start != null && before == null && id == bookId) m.global(bookId, start).let { m.raw(it.chapter); m.go(it) }
                        m.raw(m.position.chapter); model = m
                    }
                }
            }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; why = (it as? BookException)?.error; failed = true }
    }
    val m = model
    val p = paged
    LaunchedEffect(m) { if (m != null) snapshotFlow { m.book.id }.collect { id = it } }
    when {
        failed -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), Alignment.Center) {
            Empty(stringResource(R.string.open_failed), stringResource(why?.let(::errorLabel) ?: R.string.open_failed_hint)) { Button(onClose) { Text(stringResource(R.string.back)) } }
        }
        p != null -> PagesReader(p, start?.chapter, onClose, onOpenBook)
        m != null -> TextReader(m, onClose, onOpenBook)
        else -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
    }
}

/** Яркость, поворот, полный экран и запрет гашения — на время чтения. */
@Composable
fun ReadingWindow(s: AppSettings, paper: Color, bars: Boolean) {
    val activity = LocalActivity.current ?: return
    val view = LocalView.current
    DisposableEffect(s.keepScreenOn, s.brightness, s.orientation) {
        val w = activity.window
        if (s.keepScreenOn) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        w.attributes = w.attributes.apply { screenBrightness = if (s.brightness < 0) -1f else s.brightness.coerceIn(0.01f, 1f) }
        activity.requestedOrientation = when (s.orientation) {
            ScreenOrientation.AUTO -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            ScreenOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            ScreenOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            ScreenOrientation.REVERSE -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
        }
        onDispose {
            w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            w.attributes = w.attributes.apply { screenBrightness = -1f }
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    DisposableEffect(bars, paper) {
        val c = WindowCompat.getInsetsController(activity.window, view)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (bars) c.show(WindowInsetsCompat.Type.systemBars()) else c.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { c.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

/** Тёплый и более тёмный экран. Цвет умножается на страницу, поэтому чёрное остаётся чёрным. */
fun Modifier.evening(x: Float): Modifier = if (x <= 0f) this else drawWithContent {
    drawContent()
    val k = x.coerceIn(0f, 1f)
    drawRect(Color(1f - 0.18f * k, 1f - 0.44f * k, 1f - 0.74f * k), blendMode = BlendMode.Multiply)
}

@Composable
fun rememberClock(): LocalTime {
    var now by remember { mutableStateOf(LocalTime.now()) }
    LaunchedEffect(Unit) { while (true) { delay(20_000); now = LocalTime.now() } }
    return now
}

@Composable
private fun TextReader(model: ReaderModel, onClose: () -> Unit, onOpenBook: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val s = LocalSettings.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val now = rememberClock()
    val theme = s.pageTheme(model.prefs.theme ?: s.themeAt(now))
    val type = model.prefs.type ?: s.type

    val notes by remember(model) { app.dao.notesOf(model.volumes.map { it.book.id }).map(model::shown) }.collectAsState(emptyList())
    val speech by TtsService.state.collectAsState()
    val speaking = speech?.let(model::shown)
    var chrome by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf(if (s.recap && needsRecap(model.book.openedAt, model.book.progress, System.currentTimeMillis())) Panel.RECAP else Panel.NONE) }
    // Предыдущий том цикла, если его читали: перед новым напоминаем, чем он кончился.
    val previous by produceState<Book?>(null, model) {
        value = previousInSeries(app.dao.allBooks(), model.volumes.first().book)?.takeIf { it.ready && !it.bookFormat.isPaged && (it.status == BookStatus.FINISHED || it.progress > 0.5f) }
        if (s.recap && value != null && panel == Panel.NONE && model.book.openedAt == null && model.position == Anchor()) panel = Panel.BEFORE
    }
    val recorded by produceState(false, model.book.id) { value = app.dao.audioOf(model.book.id) != null }
    var who by remember { mutableStateOf<String?>(null) }
    var selection by remember { mutableStateOf<Selection?>(null) }
    var footnote by remember { mutableStateOf<String?>(null) }
    var table by remember { mutableStateOf<List<List<String>>?>(null) }
    var picture by remember { mutableStateOf<java.io.File?>(null) }
    var editing by remember { mutableStateOf<Note?>(null) }
    var finished by remember { mutableStateOf(false) }
    var auto by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }
    var hintAt by remember { mutableLongStateOf(0L) }
    var hintFor by remember { mutableLongStateOf(900L) }
    fun flash(t: String, millis: Long = 900) { hint = t; hintFor = millis; hintAt = System.nanoTime() }
    LaunchedEffect(hintAt) { delay(hintFor); hint = null }
    // На другом устройстве ушли дальше. Если здесь ещё не листали — переходим сами, иначе спрашиваем.
    var offer by remember { mutableStateOf<Pair<Anchor, String>?>(null) }
    val began = remember { model.position }
    DisposableEffect(Unit) {
        val ids = model.volumes.map { it.book.id }
        app.sync.opened(ids)
        onDispose { app.sync.closed(ids) }
    }
    LaunchedEffect(Unit) {
        app.sync.arrived.collect { a ->
            if (a.bookId != model.book.id) return@collect
            val to = model.global(a.bookId, a.place)
            if (to == model.position) return@collect
            if (model.position == began && speaking?.playing != true) { model.go(to); flash(context.getString(R.string.moved_from_other), 3_000) } else offer = to to a.title
        }
    }
    offer?.let { (to, title) ->
        AlertDialog(
            { offer = null }, title = { Text(stringResource(R.string.other_place)) }, text = { Text(stringResource(R.string.other_place_hint, title.ifBlank { stringResource(R.string.chapter_n, to.chapter + 1) })) },
            confirmButton = { TextButton({ model.go(to); offer = null }) { Text(stringResource(R.string.go_there)) } }, dismissButton = { TextButton({ offer = null }) { Text(stringResource(R.string.stay_here)) } },
        )
    }

    // Начался другой том: говорим об этом, ведь переход незаметен.
    var tome by remember(model) { mutableStateOf(model.book.id) }
    LaunchedEffect(model.book.id) { if (tome != model.book.id) { tome = model.book.id; flash(model.book.title) } }

    ReadingWindow(s, Color(theme.paper), chrome)
    LifecycleResumeEffect(model) { model.begin(); onPauseOrDispose { model.flush() } }
    val rules by app.dao.rules().collectAsState(null)
    LaunchedEffect(s.looks.keys, s.phrases) { s.wanted().let { if (it != model.wanted) model.wanted = it } }
    LaunchedEffect(rules) { rules?.let { if (it != model.rules) model.rules = it } }

    // Скорость чтения этого читателя — для прогноза времени.
    var wpm by remember { mutableStateOf(0) }
    LaunchedEffect(model) { wpm = ReadingStats.wordsPerMinute(app.dao.allSessions().map { SessionInfo(it.bookId, it.start, it.durationMs, it.words) }) }

    val hits = remember { Hits() }
    val paged = s.mode == ReadMode.PAGES
    val view: ReadingView = remember(model, paged) { if (paged) PagedView(model, scope) else ScrollView(model, scope) }
    if (view is PagedView) view.onEnd = { finished = true }
    if (view is ScrollView) view.animated = !s.eink && s.turn != TurnStyle.NONE

    fun act(a: TapAction) {
        when (a) {
            TapAction.NONE -> {}
            TapAction.NEXT -> view.turn(1)
            TapAction.PREVIOUS -> view.turn(-1)
            TapAction.MENU -> if (panel == Panel.STYLE) panel = Panel.NONE else chrome = !chrome
            TapAction.BOOKMARK -> model.bookmark(notes)
            TapAction.CONTENTS -> panel = Panel.CONTENTS
            TapAction.SPEAK -> if (speaking != null) TtsService.toggle(context) else model.speak(model.position)
            TapAction.NEXT_CHAPTER -> if (model.position.chapter < model.index.chapters.lastIndex) model.go(Anchor(model.position.chapter + 1))
            TapAction.PREVIOUS_CHAPTER -> if (model.position.chapter > 0) model.go(Anchor(model.position.chapter - 1))
            TapAction.THEME -> {
                // Переключение между дневной и ночной темой. Ручной выбор отключает расписание.
                val target = if (theme.id == s.nightTheme) s.theme.takeIf { it != s.nightTheme } ?: "paper" else s.nightTheme
                if (model.prefs.theme != null) model.changePrefs(model.prefs.copy(theme = target))
                else app.update { it.copy(schedule = false, night = target == it.nightTheme) }
            }
        }
    }

    // Кнопки громкости листают, пока книга не звучит вслух.
    val volume by rememberUpdatedState { up: Boolean ->
        if (!s.volumeKeys || speaking?.playing == true || PlayerService.state.value?.playing == true || panel != Panel.NONE || locked) false else { view.turn(if (up) -1 else 1); true }
    }
    DisposableEffect(Unit) {
        val a = context as? MainActivity
        a?.onVolume = { volume(it) }
        onDispose { a?.onVolume = null }
    }
    BackHandler {
        when {
            panel == Panel.STYLE -> panel = Panel.NONE
            selection != null -> selection = null
            locked -> locked = false
            chrome -> chrome = false
            auto -> { auto = false; flash(context.getString(R.string.auto_scroll_off)) }
            else -> onClose()
        }
    }

    // Озвучка ведёт страницу за собой.
    LaunchedEffect(speaking) {
        val sp = speaking ?: return@LaunchedEffect
        if (sp.playing && !view.shows(sp.chapter, sp.block, sp.start)) model.go(Anchor(sp.chapter, sp.block, sp.start), remember = false)
    }
    val auto2 by rememberUpdatedState(s)
    val measured by rememberUpdatedState(wpm)
    val pace = remember {
        object : Pace {
            override val rhythm get() = auto2.rhythm
            override val dpPerSecond get() = auto2.autoScroll
            override val wpm get() = (if (measured > 0) measured else ReadingStats.DEFAULT_WPM) * auto2.pace
            override fun turned(planned: Long, spent: Long, forward: Boolean) { if (auto2.rhythm) app.update { it.copy(pace = Pace.adjust(it.pace, planned, spent, forward)) } }
        }
    }
    // Пока открыто меню или выделен текст, страница стоит на месте.
    val moving = auto && panel == Panel.NONE && !chrome && selection == null && editing == null && footnote == null && speaking?.playing != true
    LaunchedEffect(moving, view) { if (moving) { view.autoScroll(pace, density.density); auto = false } }

    // Вечером конец главы — хорошее место, чтобы остановиться.
    val evening = s.eveningAt(now)
    var chapterSeen by remember(model) { mutableIntStateOf(model.position.chapter) }
    LaunchedEffect(model.position.chapter) {
        val c = model.position.chapter
        if (c == chapterSeen + 1 && evening >= 0.5f) {
            model.raw(c)
            val minutes = ReadingStats.minutesLeft(model.wordsLeftInChapter(), wpm)
            if (minutes >= 2) flash(context.getString(R.string.good_place_to_stop, context.getString(R.string.minutes, minutes)), 3_500)
        }
        chapterSeen = c
    }

    val accent = Color(theme.accent)
    val query = model.search
    val byBlock = remember(notes) { notes.filter { !it.detached && it.kind != NoteKind.BOOKMARK }.groupBy { it.chapter to it.block } }
    fun tints(b: DisplayBlock): List<Tint> = buildList {
        byBlock[b.chapter to b.index]?.forEach { n ->
            add(Tint(b.text.toDisplay(n.start), b.text.toDisplay(n.end), MARK_COLORS[n.color % MARK_COLORS.size].copy(alpha = if (n.kind == NoteKind.ERROR) 1f else if (n.kind == NoteKind.WORD) 0.7f else 0.38f), n.kind == NoteKind.ERROR || n.kind == NoteKind.WORD))
        }
        query?.find(b.shown)?.forEach { add(Tint(it.first, it.last + 1, accent.copy(alpha = 0.35f))) }
        speaking?.takeIf { it.chapter == b.chapter && it.block == b.index }?.let { add(Tint(b.text.toDisplay(it.start), b.text.toDisplay(it.end), accent.copy(alpha = 0.25f))) }
        selection?.takeIf { it.block.key == b.key }?.let { add(Tint(it.start, it.end, Color(0xFF6E8FD6).copy(alpha = 0.45f))) }
    }
    val focusKey by remember(model) { derivedStateOf { "${model.position.chapter}:${model.position.block}" } }

    var size by remember { mutableStateOf(IntSize.Zero) }
    fun zone(p: Offset): TapAction {
        if (size.width == 0 || size.height == 0) return TapAction.MENU
        val x = (p.x * 3 / size.width).toInt().coerceIn(0, 2)
        val y = (p.y * 3 / size.height).toInt().coerceIn(0, 2)
        return s.zones.getOrElse(y * 3 + x) { TapAction.MENU }
    }

    var zoom by remember { mutableFloatStateOf(1f) }
    fun setType(t: app.anre.data.Typography) {
        if (model.prefs.type != null) model.changePrefs(model.prefs.copy(type = t)) else app.update { it.copy(type = t) }
    }
    var brightnessDrag by remember { mutableStateOf<Float?>(null) }
    var fontDrag by remember { mutableFloatStateOf(0f) }
    val gestures = GestureActions(
        waitsForDouble = { s.doubleTap != TapAction.NONE && zone(it) in setOf(TapAction.MENU, TapAction.NONE) },
        onTap = { p ->
            val hit = hits.find(p)
            val mark = hit?.mark { it.kind == MarkKind.NOTE || it.kind == MarkKind.LINK }
            val note = hit?.let { h ->
                val raw = h.block.text.toRaw(h.offset)
                if (h.slice.item.layout == null) null else byBlock[h.block.chapter to h.block.index]?.firstOrNull { raw in it.start until it.end }
            }
            when {
                selection != null -> selection = null
                locked -> flash(context.getString(R.string.touch_locked))
                chrome -> chrome = false
                mark?.kind == MarkKind.NOTE -> footnote = model.footnote(hit.block.chapter, mark.ref) ?: context.getString(R.string.note_missing)
                mark?.kind == MarkKind.LINK -> footnote = mark.ref
                note != null -> editing = note
                hit?.slice?.item?.image != null && zone(p) == TapAction.MENU -> picture = hit.slice.item.image
                hit?.block?.raw?.type == BlockType.TABLE && zone(p) == TapAction.MENU -> table = hit.block.raw.rows
                else -> act(zone(p))
            }
        },
        onDoubleTap = { if (!locked) act(s.doubleTap) },
        onLongPress = { p ->
            if (locked) { locked = false; flash(context.getString(R.string.touch_unlocked)) }
            else hits.find(p)?.let { h ->
                if (h.slice.item.layout != null && h.block.shown.isNotEmpty()) {
                    val w = words(h.block.shown).firstOrNull { h.offset in it.start..it.end }
                    selection = if (w != null) Selection(h.block, w.start, w.end) else Selection(h.block, 0, h.block.shown.length)
                    chrome = false
                }
            }
        },
        onSelect = { p ->
            val sel = selection
            val h = hits.find(p)
            if (sel != null && h != null && h.block.key == sel.block.key) {
                val w = words(sel.block.shown).firstOrNull { h.offset in it.start..it.end }
                selection = if (h.offset < sel.start) sel.copy(start = w?.start ?: h.offset) else sel.copy(end = maxOf(w?.end ?: h.offset, sel.start + 1))
            }
        },
        onEdge = { left, d ->
            if (left) {
                val b = ((brightnessDrag ?: s.brightness.takeIf { it >= 0 } ?: 0.5f) + d).coerceIn(0.01f, 1f)
                brightnessDrag = b
                app.update { it.copy(brightness = b) }
                flash(context.getString(R.string.brightness) + " " + (b * 100).toInt() + "%")
            } else {
                fontDrag += d * 16
                val step = (fontDrag * 2).toInt() / 2f
                if (step != 0f) { fontDrag -= step; val t = (type.size + step).coerceIn(10f, 48f); setType(type.copy(size = t)); flash("%.1f".format(t)) }
            }
        },
        edgeEnabled = { left -> !locked && if (left) s.swipeBrightness else s.swipeFont },
        onZoom = { z -> if (!locked) { zoom = z; flash("%.1f".format((type.size * z).coerceIn(10f, 48f))) } },
        onZoomEnd = { if (!locked) { val t = Math.round((type.size * zoom).coerceIn(10f, 48f) * 2) / 2f; if (t != type.size) setType(type.copy(size = t)) }; zoom = 1f },
        onDrag = if (paged) { dx -> if (!locked && selection == null) view.drag(dx) } else null,
        onDragEnd = { v -> if (!locked && selection == null) view.dragEnd(v) },
    )

    Box(Modifier.fillMaxSize().evening(evening * s.eveningStrength).paper(theme)) {
        val cutout = WindowInsets.displayCutout.asPaddingValues()
        val dir = LocalLayoutDirection.current
        val statusHeight = if (s.statusLine.isEmpty()) 0.dp else 26.dp
        BoxWithConstraints(Modifier.fillMaxSize().onSizeChanged { size = it }.onGloballyPositioned { hits.root = it }.readerGestures(gestures)) {
            val columns = if (paged && s.twoPages && maxWidth >= 720.dp && maxWidth > maxHeight) 2 else 1
            val gutter = 40.dp
            // Слишком длинная строка на планшете утомляет: держим не шире ~75 знаков.
            val limit = with(density) { (type.size * 40).sp.toDp() }
            val left = type.left.dp + cutout.calculateStartPadding(dir)
            val right = type.right.dp + cutout.calculateEndPadding(dir)
            val free = maxWidth - left - right - gutter * (columns - 1)
            val extra = ((free - limit * columns) / 2).coerceAtLeast(0.dp)
            val top = type.top.dp + cutout.calculateTopPadding()
            val bottom = type.bottom.dp + statusHeight
            val textWidth = with(density) { ((free - extra * 2) / columns).toPx() }.toInt().coerceAtLeast(50)
            val textHeight = with(density) { (maxHeight - top - bottom).toPx() }.toInt().coerceAtLeast(50)
            val frame = remember(left, top, right, bottom, extra, textWidth, textHeight, columns) { Frame(left + extra, top, right + extra, bottom, textWidth, textHeight, columns, gutter) }
            val resolver = LocalFontFamilyResolver.current
            val set = remember(type, theme, textWidth, textHeight, density, s.looks, s.phrases) {
                Typesetter(TextMeasurer(resolver, density, dir, cacheSize = 0), density, app.files.fonts, type, theme, model.book.language, textWidth, textHeight, s.looks, s.phrases, model::image)
            }
            val focus: (DisplayBlock) -> Boolean = { s.focusParagraph && it.key == focusKey }
            when (view) {
                is PagedView -> PagedReading(view, model, set, frame, if (s.eink) TurnStyle.NONE else s.turn, theme, hits, ::tints, focus)
                is ScrollView -> ScrollReading(view, model, set, frame, theme, hits, ::tints, focus) { EndOfBook(model.book, onOpenBook, Color(theme.ink)) }
            }
        }

        if (s.statusLine.isNotEmpty()) StatusLine(model, s, theme, evening >= 0.5f, now, wpm, notes, (view as? PagedView)?.let { v -> v.pages[v.chapter]?.let { l -> v.index + 1 to l.size } }, Modifier.align(Alignment.BottomCenter).height(statusHeight).then(if (paged) Modifier else Modifier.background(Color(theme.paper))))
        if (s.dim > 0) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = s.dim.coerceIn(0f, 0.8f))))

        hint?.let {
            Surface(Modifier.align(Alignment.Center), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.85f)) {
                Text(it, Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.inverseOnSurface)
            }
        }

        AnimatedVisibility(chrome, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
            Surface(shadowElevation = 4.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.onlyTop()).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Icons.AutoMirrored.Filled.ArrowBack, R.string.back, onClick = onClose)
                    Column(Modifier.weight(1f)) {
                        Text(model.book.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        if (model.book.author.isNotBlank()) Text(model.book.author, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                    val marked = notes.any { it.kind == NoteKind.BOOKMARK && it.chapter == model.position.chapter && it.block == model.position.block }
                    IconAction(if (marked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder, R.string.bookmark) { model.bookmark(notes) }
                    IconAction(Icons.Default.Search, R.string.search) { chrome = false; panel = Panel.SEARCH }
                    var more by remember { mutableStateOf(false) }
                    Box {
                        IconAction(Icons.Default.MoreVert, R.string.more) { more = true }
                        DropdownMenu(more, { more = false }) {
                            @Composable fun Go(label: Int, to: Panel) = DropdownMenuItem({ Text(stringResource(label)) }, { more = false; chrome = false; panel = to })
                            Go(R.string.recap_title, Panel.RECAP)
                            if (previous != null) Go(R.string.before_title, Panel.BEFORE)
                            if (recorded) Go(R.string.listen_record, Panel.LISTEN)
                            Go(R.string.pair_title, Panel.PAIR)
                            Go(R.string.sounds, Panel.SOUND)
                        }
                    }
                    IconAction(Icons.Default.Lock, R.string.lock_touch) { chrome = false; locked = true; flash(context.getString(R.string.touch_locked)) }
                }
            }
        }
        AnimatedVisibility(chrome, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Surface(shadowElevation = 4.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.onlyBottom()).padding(horizontal = 12.dp, vertical = 4.dp)) {
                    var drag by remember { mutableStateOf<Float?>(null) }
                    val shown = drag ?: model.progress
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(model.titleAt(shown), Modifier.weight(1f).padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        Text(percent(shown), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelLarge)
                        if (model.history.isNotEmpty()) IconAction(Icons.AutoMirrored.Filled.Undo, R.string.go_back) { model.back() }
                    }
                    Slider(shown, { drag = it }, onValueChangeFinished = { drag?.let { f -> scope.launch { model.go(model.at(f)); drag = null } } })
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        IconAction(Icons.AutoMirrored.Filled.List, R.string.contents) { panel = Panel.CONTENTS }
                        IconAction(Icons.Default.TextFields, R.string.appearance) { chrome = false; panel = Panel.STYLE }
                        IconAction(Icons.Default.Headphones, R.string.read_aloud) { chrome = false; panel = Panel.SPEECH }
                        IconAction(Icons.Default.SwipeUp, R.string.auto_scroll) { chrome = false; auto = !auto; if (auto) panel = Panel.AUTO }
                        IconAction(Icons.Default.Groups, R.string.who_is_who) { chrome = false; who = null; panel = Panel.CAST }
                        IconAction(Icons.Default.EditNote, R.string.author_mode) { chrome = false; panel = Panel.AUTHOR }
                    }
                }
            }
        }

        selection?.let { sel ->
            SelectionBar(
                sel, model, Modifier.align(Alignment.BottomCenter), onChange = { selection = it }, onClose = { selection = null },
                onWho = { who = it; selection = null; panel = Panel.CAST }, onEdit = { editing = it }, onSpeak = { model.speak(Anchor(sel.block.chapter, sel.block.index, sel.rawStart)); selection = null },
            )
        }
        if (speaking != null && !chrome && selection == null && panel != Panel.STYLE) SpeechBar(speaking, Modifier.align(Alignment.BottomCenter))
    }

    Panels(panel, model, notes, theme, who, previous, onClose = { panel = Panel.NONE }, onPanel = { panel = it })
    footnote?.let { text ->
        FootnoteDialog(text, onClose = { footnote = null }) { url ->
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
        }
    }
    table?.let { TableDialog(it) { table = null } }
    picture?.let { PictureDialog(it) { picture = null } }
    editing?.let { NoteDialog(it, model::stored) { editing = null } }
    if (finished) FinishDialog(model.book, onClose = { finished = false }, onExit = onClose, onOpenBook = onOpenBook)
}

@Composable
private fun WindowInsets.onlyTop() = androidx.compose.foundation.layout.WindowInsets(top = getTop(LocalDensity.current))
@Composable
private fun WindowInsets.onlyBottom() = androidx.compose.foundation.layout.WindowInsets(bottom = getBottom(LocalDensity.current))

@Composable
private fun StatusLine(model: ReaderModel, s: AppSettings, theme: PageTheme, late: Boolean, now: LocalTime, wpm: Int, notes: List<Note>, page: Pair<Int, Int>?, modifier: Modifier) {
    val ink = Color(theme.ink).copy(alpha = 0.6f)
    val context = LocalContext.current
    val battery = remember(now) { context.getSystemService(android.os.BatteryManager::class.java)?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 0 }
    val a = model.position
    Row(modifier.fillMaxWidth().padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        @Composable fun T(t: String, m: Modifier = Modifier) = Text(t, m, color = ink, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (StatusItem.CLOCK in s.statusLine) T(now.format(DateTimeFormatter.ofPattern("HH:mm")))
        if (StatusItem.BATTERY in s.statusLine && battery in 1..100) T("$battery%", Modifier)
        T(if (StatusItem.CHAPTER in s.statusLine) model.index.chapters[a.chapter].title else "", Modifier.weight(1f))
        page?.let { (n, of) -> T("$n/$of") }
        if (notes.any { it.kind == NoteKind.BOOKMARK && it.chapter == a.chapter && it.block == a.block }) T("◆")
        if (late || StatusItem.TIME_LEFT in s.statusLine) T(stringResource(R.string.left_in_chapter, duration(ReadingStats.minutesLeft(model.wordsLeftInChapter(), wpm))))
        if (StatusItem.PERCENT in s.statusLine) T("%.1f%%".format(model.progress * 100))
    }
}

/** Последняя страница: отметить прочитанной и перейти к следующему тому. */
@Composable
fun EndOfBook(book: Book, onOpenBook: (String) -> Unit, ink: Color = Color.Unspecified, onDone: () -> Unit = {}) {
    val app = LocalContext.current.app
    var next by remember { mutableStateOf<Book?>(null) }
    LaunchedEffect(book.id) { next = nextInSeries(app.dao.allBooks(), book) }
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.book_finished), color = ink, style = MaterialTheme.typography.titleLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ app.scope.launch { app.library.setStatus(book.id, BookStatus.FINISHED) }; onDone() }) { Text(stringResource(R.string.mark_finished)) }
            OutlinedButton({ app.scope.launch { app.library.setStatus(book.id, BookStatus.WAITING) }; onDone() }) { Text(stringResource(R.string.status_waiting)) }
        }
        next?.let { n ->
            Text(stringResource(R.string.next_volume), color = ink)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(n, Modifier.height(80.dp))
                Column {
                    Text(n.title, color = ink, style = MaterialTheme.typography.titleMedium)
                    Button({ app.scope.launch { app.library.setStatus(book.id, BookStatus.FINISHED); onOpenBook(n.id) } }) { Text(stringResource(R.string.read)) }
                }
            }
        }
    }
}

/** Тома цикла по порядку. */
fun seriesVolumes(all: List<Book>, series: String): List<Book> = if (series.isBlank()) emptyList()
else all.filter { it.series.trim().equals(series.trim(), true) }.sortedWith(compareBy({ it.seriesIndex ?: Double.MAX_VALUE }, { it.title }))

private fun neighbour(all: List<Book>, b: Book, step: Int): Book? = seriesVolumes(all, b.series).let { v -> v.getOrNull(v.indexOfFirst { it.id == b.id }.takeIf { it >= 0 }?.plus(step) ?: -1) }
fun nextInSeries(all: List<Book>, b: Book): Book? = neighbour(all, b, 1)
fun previousInSeries(all: List<Book>, b: Book): Book? = neighbour(all, b, -1)

/** Порядок томов сразу для всей полки: на тысячах книг искать соседей по одной слишком долго. */
class SeriesOrder(all: List<Book>) {
    private val series = all.filter { it.series.isNotBlank() }.groupBy { it.series.trim().lowercase() }.mapValues { (_, l) -> l.sortedWith(compareBy({ it.seriesIndex ?: Double.MAX_VALUE }, { it.title })) }
    private val place = HashMap<String, Pair<List<Book>, Int>>().apply { series.values.forEach { l -> l.forEachIndexed { i, b -> put(b.id, l to i) } } }
    fun next(b: Book): Book? = place[b.id]?.let { (l, i) -> l.getOrNull(i + 1) }
    fun previous(b: Book): Book? = place[b.id]?.let { (l, i) -> l.getOrNull(i - 1) }
}

/** Тома для чтения подряд: без страничных форматов и без вторых экземпляров того же тома. */
fun joinedVolumes(all: List<Book>, b: Book): List<Book> {
    val volumes = seriesVolumes(all, b.series).filter { !it.bookFormat.isPaged }
        .groupBy { if (it.seriesIndex == null) it.id else "${it.seriesIndex} ${it.title.lowercase()}" }.values.map { same -> same.firstOrNull { it.id == b.id } ?: same.maxBy { it.progress } }
    // Том, который ещё не перенесён в библиотеку, прерывает цепочку: пропустить его молча нельзя.
    val at = volumes.indexOfFirst { it.id == b.id }
    val from = (at downTo 0).takeWhile { it == at || volumes[it].ready }.last()
    return volumes.drop(from).withIndex().takeWhile { (i, v) -> v.ready || i == at - from }.map { it.value }
}
