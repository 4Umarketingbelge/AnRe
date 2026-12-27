package app.anre.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.anre.core.Anchor
import app.anre.data.PageTheme
import app.anre.data.TurnStyle
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.anre.core.Rhythm
import kotlin.math.pow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Общие действия двух режимов чтения. */
interface ReadingView {
    fun turn(step: Int)
    fun drag(dx: Float) {}
    fun dragEnd(velocity: Float) {}
    /** Стоит ли место на экране: озвучка листает, только когда предложение ушло за край. */
    fun shows(chapter: Int, block: Int, rawOffset: Int): Boolean
    /** Двигает текст сам. Возвращается, когда книга кончилась. */
    suspend fun autoScroll(pace: Pace, density: Float)
}

/** Скорость автопрокрутки: ровная или в ритме чтения. */
interface Pace {
    val rhythm: Boolean
    val dpPerSecond: Float
    val wpm: Float
    /** Читатель перелистнул сам: через [spent] мс вместо [planned]. */
    fun turned(planned: Long, spent: Long, forward: Boolean)

    companion object {
        /** Поправка к скорости после ручного перелистывания. Осторожная: одно нетерпеливое касание ничего не решает. */
        fun adjust(pace: Float, planned: Long, spent: Long, forward: Boolean): Float = when {
            !forward -> pace * 0.92f
            spent < 1_000 || planned <= spent -> pace
            else -> pace * (planned.toFloat() / spent).pow(0.25f).coerceAtMost(1.25f)
        }.coerceIn(0.4f, 3f)
    }
}

class Frame(val left: Dp, val top: Dp, val right: Dp, val bottom: Dp, val width: Int, val height: Int, val columns: Int, val gutter: Dp)

fun Modifier.paper(theme: PageTheme): Modifier = background(Color(theme.paper)).then(
    if (!theme.texture) Modifier else Modifier.drawWithCache {
        // Редкие волокна: псевдослучайные, но одинаковые на каждой странице.
        val r = Random(7)
        val n = (size.width * size.height / 900 / density).toInt().coerceAtMost(4000)
        val dots = List(n) { Offset(r.nextFloat() * size.width, r.nextFloat() * size.height) }
        val ink = Color(theme.ink)
        onDrawBehind {
            drawPoints(dots.subList(0, n / 2), androidx.compose.ui.graphics.PointMode.Points, ink.copy(alpha = 0.035f), 1.6f * density)
            drawPoints(dots.subList(n / 2, n), androidx.compose.ui.graphics.PointMode.Points, Color.White.copy(alpha = 0.35f), 1.6f * density)
        }
    },
)

// --- Постраничный режим ---

class PagedView(private val model: ReaderModel, private val scope: CoroutineScope) : ReadingView {
    val pages = mutableStateMapOf<Int, List<Page>>()
    var chapter by mutableIntStateOf(model.position.chapter)
    var index by mutableIntStateOf(0)
    val shift = Animatable(0f)
    var width = 1f
    var style = TurnStyle.SLIDE
    var step = 1
    var onEnd: () -> Unit = {}
    private var set: Typesetter? = null
    private var height = 0
    private var version: Any? = null
    private var turning: Job? = null
    private var target = 0

    suspend fun layout(set: Typesetter, height: Int) {
        val v = model.textVersion
        if (this.set !== set || this.height != height || version != v) {
            this.set = set
            this.height = height
            // Прежняя страница остаётся на экране, пока не готова новая: настройка оформления не мигает.
            val c = model.position.chapter
            val content = if (c in model.index.chapters.indices) model.chapter(c) else null
            val fresh = content?.let { withContext(Dispatchers.Default) { Paginator.paginate(it, set, height) } }
            version = v
            pages.clear()
            if (fresh != null) pages[c] = fresh
        }
        turning?.cancel()
        shift.snapTo(0f)
        val a = model.position
        ensure(a.chapter)
        val list = pages[a.chapter] ?: return
        index = align(list.indexOfLast { it.startsAtOrBefore(a.block, a.offset) }.coerceAtLeast(0))
        chapter = a.chapter
        preload()
    }

    private fun align(i: Int) = i - i % step

    private suspend fun ensure(c: Int) {
        if (c !in model.index.chapters.indices || pages.containsKey(c)) return
        val s = set ?: return
        val h = height
        val content = model.chapter(c)
        val p = withContext(Dispatchers.Default) { Paginator.paginate(content, s, h) }
        if (set === s && height == h) pages[c] = p
    }

    private fun preload() {
        scope.launch {
            val c = chapter
            ensure(c + 1)
            ensure(c - 1)
            // Пока соседи верстались, читатель мог уйти в другую главу: убираем лишнее вокруг неё, а не вокруг прежней.
            pages.keys.filter { it !in chapter - 1..chapter + 1 }.forEach { pages.remove(it) }
        }
    }

    fun spread(c: Int, i: Int): List<Page> = pages[c]?.let { l -> (i until i + step).mapNotNull(l::getOrNull) }.orEmpty()

    /** Соседний разворот: глава и номер страницы. */
    fun neighbour(dir: Int): Pair<Int, Int>? {
        val here = pages[chapter] ?: return null
        val i = index + dir * step
        if (i in here.indices) return chapter to i
        val next = pages[chapter + dir] ?: return null
        return (chapter + dir) to if (dir > 0) 0 else align(next.lastIndex)
    }

    private fun commit(dir: Int) {
        val n = neighbour(dir) ?: return
        val changed = n.first != chapter
        chapter = n.first
        index = n.second
        pages[chapter]?.getOrNull(index)?.let { p ->
            val s = p.first
            model.moved(if (s == null) Anchor(p.chapter) else Anchor(p.chapter, s.item.block.index, s.item.block.text.toRaw(s.startOffset)))
        }
        if (changed) preload()
    }

    override fun turn(step: Int) {
        val pending = target
        target = 0
        turning?.cancel()
        // Быстрые касания не теряются: незаконченное перелистывание завершается сразу.
        if (pending != 0) commit(pending)
        turning = scope.launch {
            if (neighbour(step) == null) {
                val c = chapter + step
                if (c !in model.index.chapters.indices) { shift.snapTo(0f); if (step > 0) onEnd(); return@launch }
                ensure(c)
            }
            if (style == TurnStyle.NONE) { shift.snapTo(0f); commit(step); return@launch }
            if (pending != 0) shift.snapTo(0f)
            finish(step)
        }
    }

    private suspend fun finish(dir: Int) {
        target = dir
        shift.animateTo(-dir * width, tween(if (style == TurnStyle.PAPER) 380 else 220))
        target = 0
        commit(dir)
        shift.snapTo(0f)
    }

    override fun drag(dx: Float) {
        if (target != 0 || style == TurnStyle.NONE) return
        val dir = if (dx < 0) 1 else -1
        val free = neighbour(dir) != null
        turning?.cancel()
        turning = scope.launch { shift.snapTo((if (free) dx else dx / 5).coerceIn(-width, width)) }
        dragged = dx
    }

    private var dragged = 0f

    override fun dragEnd(velocity: Float) {
        val dx = dragged
        dragged = 0f
        if (style == TurnStyle.NONE) { if (kotlin.math.abs(velocity) > 200) turn(if (velocity < 0) 1 else -1); return }
        if (target != 0) return
        val dir = if (dx < 0) 1 else -1
        val go = kotlin.math.abs(dx) > width / 4 && velocity * dir <= 200 || velocity * dir < -500
        turning?.cancel()
        if (go) turn(dir) else turning = scope.launch { shift.animateTo(0f, tween(160)) }
    }

    override fun shows(chapter: Int, block: Int, rawOffset: Int): Boolean {
        if (chapter != this.chapter) return false
        return spread(chapter, index).any { p ->
            p.slices.any { s -> s.item.block.index == block && s.item.block.text.toDisplay(rawOffset) in s.startOffset until maxOf(s.endOffset, s.startOffset + 1) }
        }
    }

    /** Сколько времени нужно на текст, который сейчас на экране. */
    private fun reading(wpm: Float): Long = spread(chapter, index).sumOf { p ->
        p.slices.sumOf { s -> if (s.item.layout == null) (if (s.item.image != null) 5_000L else 400L) else Rhythm.millis(s.item.block.shown.substring(s.startOffset, s.endOffset), wpm) }
    }

    override suspend fun autoScroll(pace: Pace, density: Float) {
        while (true) {
            snapshotFlow { pages[chapter] }.first { it != null }
            val here = chapter to index
            // Ровный ход: время страницы — как если бы её высота прокручивалась с той же скоростью.
            val planned = if (pace.rhythm) reading(pace.wpm).coerceIn(1_500, 600_000) else (height / density * step / pace.dpPerSecond.coerceAtLeast(1f) * 1000).toLong().coerceIn(2_000, 600_000)
            var spent = 0L
            var changed = false
            while (spent < planned) {
                val part = minOf(200L, planned - spent)
                delay(part)
                spent += part
                if (chapter to index != here) { changed = true; break }
            }
            if (changed) { pace.turned(planned, spent, chapter > here.first || chapter == here.first && index > here.second); continue }
            turn(1)
            withTimeoutOrNull(3_000) { snapshotFlow { chapter to index }.first { it != here } } ?: return
        }
    }
}

private data class Wanted(val set: Typesetter, val height: Int, val columns: Int, val jump: Any?, val text: Any?)

@Composable
fun PagedReading(
    view: PagedView, model: ReaderModel, set: Typesetter, frame: Frame, turn: TurnStyle, theme: PageTheme, hits: Hits,
    tints: (DisplayBlock) -> List<Tint>, focus: (DisplayBlock) -> Boolean,
) {
    view.style = turn
    view.step = frame.columns
    // Начатая вёрстка доводится до конца, а промежуточные запросы пропускаются: пока тянут ползунок, страница успевает меняться.
    val wanted by rememberUpdatedState(Wanted(set, frame.height, frame.columns, model.jump, model.textVersion))
    LaunchedEffect(view) { snapshotFlow { wanted }.conflate().collect { view.layout(it.set, it.height) } }

    @Composable
    fun Sheet(at: Pair<Int, Int>?, modifier: Modifier) {
        if (at == null) return
        key(at) {
            Row(modifier.fillMaxSize().paper(theme).padding(frame.left, frame.top, frame.right, frame.bottom)) {
                val spread = view.spread(at.first, at.second)
                repeat(frame.columns) { n ->
                    Box(Modifier.weight(1f).padding(start = if (n > 0) frame.gutter / 2 else 0.dp, end = if (n < frame.columns - 1) frame.gutter / 2 else 0.dp)) {
                        spread.getOrNull(n)?.slices?.forEach { s -> PlacedSlice(s, set, frame.width, hits, tints, focus) }
                    }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().paper(theme).graphicsLayer { view.width = size.width.coerceAtLeast(1f); clip = true }) {
        if (view.pages[view.chapter] == null) { CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color(theme.accent)); return@Box }
        val dir = if (view.shift.value < 0) 1 else if (view.shift.value > 0) -1 else 0
        val here = view.chapter to view.index
        when {
            dir == 0 -> Sheet(here, Modifier)
            turn == TurnStyle.PAPER -> {
                // Лист поворачивается вокруг корешка: вперёд уходит текущий, назад возвращается предыдущий.
                val under = if (dir > 0) view.neighbour(1) else here
                val over = if (dir > 0) here else view.neighbour(-1)
                Sheet(under, Modifier)
                Sheet(over, Modifier.graphicsLayer {
                    val part = (kotlin.math.abs(view.shift.value) / size.width).coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin(0f, 0.5f)
                    cameraDistance = 24 * density
                    rotationY = -90f * if (dir > 0) part else 1 - part
                    shadowElevation = 12.dp.toPx()
                })
            }
            else -> {
                Sheet(here, Modifier.offset { IntOffset(view.shift.value.toInt(), 0) })
                Sheet(view.neighbour(dir), Modifier.offset { IntOffset((view.shift.value + dir * view.width).toInt(), 0) }.shadow(6.dp))
            }
        }
    }
}

@Composable
private fun PlacedSlice(s: Slice, set: Typesetter, width: Int, hits: Hits, tints: (DisplayBlock) -> List<Tint>, focus: (DisplayBlock) -> Boolean) {
    val x = if (s.item.image != null) (width - s.item.width) / 2 else 0
    SliceView(s, set, hits, tints(s.item.block), focus(s.item.block), Modifier.offset { IntOffset(x, s.y) })
}

// --- Непрерывная прокрутка ---

class ScrollView(private val model: ReaderModel, private val scope: CoroutineScope) : ReadingView {
    val chapters = mutableStateListOf<DisplayChapter>()
    val blocks: List<DisplayBlock> get() = flat
    private var flat by mutableStateOf<List<DisplayBlock>>(emptyList())
    val list = LazyListState()
    var animated = true
    /** Пока место восстанавливается, прокрутка не считается движением читателя. */
    var settling by mutableStateOf(true)
    var set: Typesetter? = null

    private fun rebuild() { flat = chapters.flatMap { it.blocks } }

    suspend fun layout(set: Typesetter) {
        settling = true
        this.set = set
        val a = model.position
        val loaded = ArrayList<DisplayChapter>()
        loaded += model.chapter(a.chapter)
        if (a.chapter < model.index.chapters.lastIndex) loaded += model.chapter(a.chapter + 1)
        chapters.clear()
        chapters.addAll(loaded)
        rebuild()
        val i = flat.indexOfFirst { it.chapter == a.chapter && it.index >= a.block }.coerceAtLeast(0)
        val m = flat.getOrNull(i)?.let(set::measure)
        val line = m?.layout?.let { l -> l.getLineTop(l.getLineForOffset(m.block.text.toDisplay(a.offset).coerceIn(0, m.block.shown.length))).toInt() } ?: 0
        // Список перестраивается не мгновенно: прокрутка по старому содержимому привела бы в другое место книги.
        // Поэтому повторяем, пока на экране не окажется нужный абзац.
        val key = flat.getOrNull(i)?.key
        for (attempt in 0 until 60) {
            withFrameNanos { }
            list.scrollToItem(i, if (line > 0) line + (m?.before ?: 0) else 0)
            if (key == null || list.layoutInfo.visibleItemsInfo.any { it.key == key }) break
        }
        settling = false
    }

    suspend fun extend() {
        if (settling || flat.isEmpty()) return
        val info = list.layoutInfo.visibleItemsInfo
        val last = info.lastOrNull()?.index ?: return
        val first = info.first().index
        val tail = chapters.last().index
        val head = chapters.first().index
        if (last > flat.size - 12 && tail < model.index.chapters.lastIndex) {
            val c = model.chapter(tail + 1)
            if (settling || chapters.lastOrNull()?.index != tail) return
            chapters += c
            // Далёкие главы выгружаем только сверху от экрана и сразу поправляем номер строки.
            // Экран мог ещё не перерисоваться после прошлой правки, поэтому место берём у самого списка, а не с экрана.
            val drop = chapters.first().takeIf { chapters.size > 4 && list.firstVisibleItemIndex > it.blocks.size + 5 }
            if (drop != null) {
                val at = list.firstVisibleItemIndex - drop.blocks.size
                val px = list.firstVisibleItemScrollOffset
                chapters.removeAt(0)
                rebuild()
                list.requestScrollToItem(at, px)
            } else rebuild()
        } else if (first < 6 && head > 0) {
            val c = model.chapter(head - 1)
            if (settling || chapters.firstOrNull()?.index != head) return
            val at = list.firstVisibleItemIndex + c.blocks.size
            val px = list.firstVisibleItemScrollOffset
            chapters.add(0, c)
            // Короткие главы помещаются на экран по нескольку: ту, что ещё видна, не выгружаем.
            if (chapters.size > 4 && at + info.size + 5 < chapters.sumOf { it.blocks.size } - chapters.last().blocks.size) chapters.removeAt(chapters.lastIndex)
            rebuild()
            list.requestScrollToItem(at, px)
        }
    }

    private var measured: Measured? = null
    private var measuredBy: Typesetter? = null

    fun report() {
        if (settling) return
        val b = flat.getOrNull(list.firstVisibleItemIndex) ?: return
        if (measured?.block !== b || measuredBy !== set) { measured = set?.measure(b); measuredBy = set }
        val m = measured
        val y = list.firstVisibleItemScrollOffset - (m?.before ?: 0)
        val offset = m?.layout?.let { l -> if (y <= 0) 0 else l.getLineStart(l.getLineForVerticalPosition(y + 1f)) } ?: 0
        model.moved(Anchor(b.chapter, b.index, b.text.toRaw(offset)))
    }

    override fun turn(step: Int) {
        scope.launch {
            val dy = step * (list.layoutInfo.viewportSize.height * 0.88f)
            if (animated) list.animateScrollBy(dy, tween(260)) else list.scrollBy(dy)
        }
    }

    override fun shows(chapter: Int, block: Int, rawOffset: Int): Boolean {
        val i = flat.indexOfFirst { it.chapter == chapter && it.index == block }
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == i } ?: return false
        val m = set?.measure(flat[i])
        val y = m?.layout?.let { l -> l.getLineBottom(l.getLineForOffset(flat[i].text.toDisplay(rawOffset).coerceIn(0, flat[i].shown.length))) } ?: 0f
        return item.offset + y > 0 && item.offset + y < list.layoutInfo.viewportEndOffset * 0.9f
    }

    /** Скорость в точках за секунду, при которой абзац у линии взгляда пройдёт ровно за время его чтения. */
    private fun rhythm(wpm: Float): Float? {
        val info = list.layoutInfo
        val eye = info.viewportStartOffset + (info.viewportEndOffset - info.viewportStartOffset) / 3
        val item = info.visibleItemsInfo.firstOrNull { it.offset + it.size > eye } ?: return null
        val b = flat.getOrNull(item.index) ?: return null
        val ms = if (b.shown.isBlank()) 2_500L else Rhythm.millis(b.shown, wpm)
        return item.size * 1000f / ms.coerceAtLeast(200)
    }

    override suspend fun autoScroll(pace: Pace, density: Float) {
        var before = withFrameNanos { it }
        var rest = 0f
        var speed = -1f
        while (kotlin.coroutines.coroutineContext.isActive) {
            val now = withFrameNanos { it }
            val dt = ((now - before) / 1e9f).coerceIn(0f, 0.25f)
            before = now
            val target = if (pace.rhythm) rhythm(pace.wpm) ?: speed.coerceAtLeast(0f) else pace.dpPerSecond * density
            // Между абзацами скорость меняется плавно: рывок сбивает взгляд.
            speed = if (speed < 0) target else speed + (target - speed) * (dt / 0.8f).coerceAtMost(1f)
            rest += speed * dt
            if (rest >= 1f) {
                val d = rest.toInt()
                rest -= d
                if (list.scrollBy(d.toFloat()) == 0f && !list.canScrollForward && chapters.lastOrNull()?.index == model.index.chapters.lastIndex) return
            }
        }
    }
}

@Composable
fun ScrollReading(
    view: ScrollView, model: ReaderModel, set: Typesetter, frame: Frame, theme: PageTheme, hits: Hits,
    tints: (DisplayBlock) -> List<Tint>, focus: (DisplayBlock) -> Boolean, end: @Composable () -> Unit,
) {
    LaunchedEffect(set, model.jump, model.textVersion) { view.layout(set) }
    LaunchedEffect(view) {
        snapshotFlow { Triple(view.list.firstVisibleItemIndex, view.list.firstVisibleItemScrollOffset, view.settling) }.distinctUntilChanged().collect {
            view.report()
            view.extend()
        }
    }
    val density = LocalDensity.current
    Box(Modifier.fillMaxSize().paper(theme)) {
        LazyColumn(Modifier.fillMaxSize(), view.list, contentPadding = PaddingValues(frame.left, frame.top, frame.right, frame.bottom)) {
            items(view.blocks, key = { it.key }) { b ->
                val m = remember(b, set) { set.measure(b) }
                val slice = remember(m) { Slice(m, 0, 0, maxOf(0, (m.layout?.lineCount ?: 1) - 1)) }
                Column(
                    Modifier.fillMaxWidth().padding(top = with(density) { m.before.toDp() }, bottom = with(density) { m.after.toDp() }),
                    horizontalAlignment = if (m.image != null) Alignment.CenterHorizontally else Alignment.Start,
                ) { SliceView(slice, set, hits, tints(b), focus(b)) }
            }
            if (view.chapters.lastOrNull()?.index == model.index.chapters.lastIndex) item(key = "end") { end() }
        }
        if (view.blocks.isEmpty()) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color(theme.accent))
    }
}
