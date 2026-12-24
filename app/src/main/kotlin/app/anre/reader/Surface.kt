package app.anre.reader

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.anre.core.Mark
import app.anre.data.BookFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import androidx.compose.ui.geometry.CornerRadius

/** Выделение внутри одного абзаца; границы — по показанному тексту. */
data class Selection(val block: DisplayBlock, val start: Int, val end: Int) {
    val text: String get() = block.shown.substring(start.coerceIn(0, block.shown.length), end.coerceIn(0, block.shown.length))
    val rawStart: Int get() = block.text.toRaw(start)
    val rawEnd: Int get() = block.text.toRaw(end)
}

data class Tint(val start: Int, val end: Int, val color: Color, val underline: Boolean = false)

/** Знает, какие куски текста где стоят на экране: переводит касание в место книги. */
class Hits {
    class Hit(val slice: Slice, val offset: Int, val bounds: Rect) {
        val block get() = slice.item.block
        fun mark(kinds: (Mark) -> Boolean): Mark? {
            if (slice.item.layout == null) return null
            return block.text.marks(block.raw.marks).firstOrNull { offset in it.start - 1..it.end && kinds(it) }
        }
    }

    private val placed = LinkedHashMap<Slice, LayoutCoordinates>()
    var root: LayoutCoordinates? = null

    fun put(s: Slice, c: LayoutCoordinates) { placed[s] = c }
    fun remove(s: Slice) { placed.remove(s) }

    fun find(p: Offset): Hit? {
        val r = root?.takeIf { it.isAttached } ?: return null
        for ((s, c) in placed) {
            if (!c.isAttached) continue
            // При смене экрана узел ещё числится на месте, но уже вынут из дерева: Compose отвечает исключением.
            val b = try { r.localBoundingBoxOf(c, clipBounds = true) } catch (e: IllegalArgumentException) { continue } catch (e: IllegalStateException) { continue }
            if (p.y < b.top || p.y >= b.bottom || p.x < b.left - 40 || p.x > b.right + 40) continue
            val local = c.localPositionOf(r, p)
            val layout = s.item.layout
            val offset = if (layout == null) 0 else s.item.offsetAt(local.x, local.y + s.top).coerceIn(s.startOffset, s.endOffset)
            return Hit(s, offset, b)
        }
        return null
    }
}

@Composable
fun SliceView(slice: Slice, set: Typesetter, hits: Hits, tints: List<Tint>, focus: Boolean, modifier: Modifier = Modifier) {
    val item = slice.item
    val density = LocalDensity.current
    DisposableEffect(slice) { onDispose { hits.remove(slice) } }
    val inset = set.inset(item.block.raw.type)
    val base = modifier.offset { IntOffset(inset, 0) }
        .size(with(density) { item.width.toDp() }, with(density) { slice.height.toDp() })
        .onGloballyPositioned { hits.put(slice, it) }
    val file = item.image
    val layout = item.layout
    when {
        file != null -> {
            val bmp by produceState<Bitmap?>(null, file, item.width) { value = withContext(Dispatchers.IO) { BookFiles.decode(file, item.width) } }
            Box(base) { bmp?.let { Image(it.asImageBitmap(), null, Modifier.size(with(density) { item.width.toDp() }, with(density) { item.height.toDp() }), contentScale = ContentScale.Fit) } }
        }
        layout != null -> {
            val shown = AnnotatedString(item.block.shown.substring(slice.startOffset, slice.endOffset))
            val accent = Color(set.theme.accent)
            val back = set.back(item.block)
            Canvas(base.semantics { text = shown }) {
                if (back != null) drawRoundRect(back, Offset(-8.dp.toPx(), 0f), Size(size.width + 16.dp.toPx(), size.height), CornerRadius(6.dp.toPx()))
                if (focus) drawRect(accent.copy(alpha = 0.10f), Offset(-6.dp.toPx(), 0f), Size(size.width + 12.dp.toPx(), size.height))
                clipRect(left = -size.width, right = size.width * 2) {
                    translate(top = -slice.top) {
                        for (t in tints) {
                            val a = maxOf(t.start, slice.startOffset)
                            val b = minOf(t.end, slice.endOffset)
                            if (a >= b) continue
                            for (line in layout.getLineForOffset(a)..layout.getLineForOffset(b - 1)) {
                                val from = maxOf(a, layout.getLineStart(line))
                                val to = minOf(b, layout.getLineEnd(line, visibleEnd = true))
                                if (from >= to) continue
                                val x = item.span(line, from, to)
                                val bottom = layout.getLineBottom(line)
                                if (t.underline) drawLine(t.color, Offset(x.start, bottom - 2.dp.toPx()), Offset(x.endInclusive, bottom - 2.dp.toPx()), 2.dp.toPx())
                                else drawRect(t.color, Offset(x.start, layout.getLineTop(line)), Size(x.endInclusive - x.start, bottom - layout.getLineTop(line)))
                            }
                        }
                        drawText(layout)
                    }
                }
            }
        }
        else -> Box(base)
    }
}

class GestureActions(
    /** true — у касания есть смысл и в двойном варианте, поэтому одиночное ждёт. */
    val waitsForDouble: (Offset) -> Boolean,
    val onTap: (Offset) -> Unit,
    val onDoubleTap: (Offset) -> Unit,
    val onLongPress: (Offset) -> Unit,
    val onSelect: (Offset) -> Unit,
    val onEdge: ((left: Boolean, delta: Float) -> Unit)?,
    val edgeEnabled: (left: Boolean) -> Boolean,
    val onZoom: (Float) -> Unit,
    val onZoomEnd: () -> Unit,
    /** null — горизонтальный жест листания выключен (режим прокрутки). */
    val onDrag: ((Float) -> Unit)?,
    val onDragEnd: (Float) -> Unit,
)

/**
 * Все жесты страницы в одном месте. Смотрим события раньше вложенного списка и забираем только свои,
 * поэтому обычная прокрутка продолжает работать.
 */
@Composable
fun Modifier.readerGestures(actions: GestureActions): Modifier {
    val a by rememberUpdatedState(actions)
    return pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val start = down.position
            val edge = 32.dp.toPx()
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, start)

            // 1. Чем станет касание: тап, удержание, щипок или движение.
            var kind = 0 // 0 — ждём, 1 — тап, 2 — щипок, 3 — край, 4 — листание, 5 — чужой жест
            var last = start
            val finished = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (kind == 0) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    if (e.changes.count { it.pressed } > 1) { kind = 2; break }
                    val c = e.changes.firstOrNull { it.id == down.id } ?: break
                    tracker.addPosition(c.uptimeMillis, c.position)
                    last = c.position
                    if (!c.pressed) { kind = 1; c.consume(); break }
                    val d = c.position - start
                    if (d.getDistance() > slop) {
                        val vertical = abs(d.y) > abs(d.x)
                        val left = start.x < edge
                        val onEdge = left || start.x > size.width - edge
                        kind = when {
                            vertical && onEdge && a.onEdge != null && a.edgeEnabled(left) -> 3
                            !vertical && a.onDrag != null -> 4
                            else -> 5
                        }
                        if (kind != 5) c.consume()
                    }
                }
                true
            }
            if (finished == null) {
                a.onLongPress(start)
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val c = e.changes.firstOrNull { it.id == down.id }
                    e.changes.forEach { it.consume() }
                    if (c == null || !c.pressed) break
                    if ((c.position - start).getDistance() > slop) a.onSelect(c.position)
                }
                return@awaitEachGesture
            }
            when (kind) {
                1 -> if (!a.waitsForDouble(last)) a.onTap(last) else {
                    val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial) }
                    if (second == null) a.onTap(last) else {
                        second.consume()
                        a.onDoubleTap(second.position)
                        while (true) { val e = awaitPointerEvent(PointerEventPass.Initial); e.changes.forEach { it.consume() }; if (e.changes.none { it.pressed }) break }
                    }
                }
                2 -> {
                    var zoom = 1f
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        if (e.changes.count { it.pressed } > 1) { zoom *= e.calculateZoom(); a.onZoom(zoom) }
                        e.changes.forEach { it.consume() }
                        if (e.changes.none { it.pressed }) break
                    }
                    a.onZoomEnd()
                }
                3, 4 -> while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val c = e.changes.firstOrNull { it.id == down.id }
                    if (c == null || !c.pressed) { c?.consume(); if (kind == 4) a.onDragEnd(tracker.calculateVelocity().x); break }
                    tracker.addPosition(c.uptimeMillis, c.position)
                    if (kind == 3) a.onEdge?.invoke(start.x < edge, -c.positionChange().y / size.height) else a.onDrag?.invoke(c.position.x - start.x)
                    c.consume()
                }
            }
        }
    }
}
