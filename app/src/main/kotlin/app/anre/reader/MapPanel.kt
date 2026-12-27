package app.anre.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.anre.R
import app.anre.core.Anchor
import app.anre.core.CastEntry
import app.anre.core.Query
import app.anre.data.Note
import app.anre.ui.Hint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Метка на карте: глава и доля внутри неё. */
class Spot(val chapter: Int, val at: Float, val color: Color? = null)

internal suspend fun <T> quietly(empty: T, block: suspend () -> T): T =
    try { withContext(Dispatchers.IO) { block() } } catch (e: CancellationException) { throw e } catch (e: java.io.IOException) { empty }

/** Где встречается имя. Непрочитанную часть не трогаем: карта не должна выдавать, кто доживёт до конца. */
internal suspend fun appearances(model: ReaderModel, name: String): List<Spot> = quietly(emptyList()) {
    val here = model.position
    val q = Query(name, true)
    (0..here.chapter).flatMap { c ->
        kotlin.coroutines.coroutineContext.ensureActive()
        val blocks = model.read(c).blocks
        val total = blocks.sumOf { it.text.length }.coerceAtLeast(1)
        var before = 0
        blocks.take(if (c == here.chapter) here.block + 1 else blocks.size).flatMap { b ->
            q.find(b.text).map { Spot(c, (before + it.first).toFloat() / total) }.also { before += b.text.length }
        }
    }
}

private suspend fun noteSpots(model: ReaderModel, notes: List<Note>): List<Spot> = quietly(emptyList()) {
    notes.filter { !it.detached && it.chapter in model.index.chapters.indices }.groupBy { it.chapter }.flatMap { (c, list) ->
        val blocks = model.read(c).blocks
        val total = blocks.sumOf { it.text.length }.coerceAtLeast(1)
        list.map { n -> Spot(c, (blocks.take(n.block).sumOf { it.text.length } + n.start).toFloat() / total, MARK_COLORS[n.color % MARK_COLORS.size]) }
    }
}

/** Карта книги: главы в масштабе, пометки и места, где появляется выбранный герой. Касание переносит туда. */
@Composable
fun MapPanel(model: ReaderModel, notes: List<Note>, modifier: Modifier, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val here = remember { model.position }
    val part = remember { model.chapterProgress() }
    var name by remember { mutableStateOf<String?>(null) }
    val people by produceState<List<CastEntry>?>(null) { value = quietly(emptyList()) { cast(model).take(20) } }
    val found by produceState<List<Spot>?>(emptyList(), name) { value = if (name == null) emptyList() else null; name?.let { value = appearances(model, it) } }
    val marks by produceState<List<Spot>>(emptyList(), notes) { value = noteSpots(model, notes) }
    val chapters = model.index.chapters
    val total = remember { chapters.sumOf { it.chars }.coerceAtLeast(1) }
    val longest = remember { chapters.maxOf { it.chars }.coerceAtLeast(1) }
    val starts = remember { chapters.runningFold(0) { a, c -> a + c.chars } }
    val read = MaterialTheme.colorScheme.primary.copy(alpha = 0.32f)
    val rest = MaterialTheme.colorScheme.surfaceContainerHighest
    val mark = MaterialTheme.colorScheme.primary
    val now = MaterialTheme.colorScheme.onSurface
    fun open(c: Int, f: Float) { scope.launch { model.go(model.inside(c, f)); onClose() } }

    Column(modifier) {
        Hint(stringResource(R.string.map_hint), Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        val p = people
        if (p == null || found == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp))
        if (!p.isNullOrEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
            p.forEach { e -> FilterChip(e.name == name, { name = if (name == e.name) null else e.name }, { Text(e.name) }) }
        }
        val label = stringResource(R.string.map)
        // Вся книга одной полосой.
        Canvas(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).height(36.dp).semantics { contentDescription = label }.pointerInput(Unit) {
                detectTapGestures { o -> scope.launch { model.go(model.at(o.x / size.width)); onClose() } }
            },
        ) {
            val r = CornerRadius(4.dp.toPx())
            drawRoundRect(rest, cornerRadius = r)
            fun x(c: Int, f: Float) = (starts[c] + f * chapters[c].chars) / total * size.width
            drawRoundRect(read, size = Size(x(here.chapter, part), size.height), cornerRadius = r)
            if (chapters.size <= 80) for (i in 1 until chapters.size) x(i, 0f).let { drawLine(now.copy(alpha = 0.25f), Offset(it, 0f), Offset(it, size.height), 1f) }
            found.orEmpty().forEach { s -> x(s.chapter, s.at).let { drawLine(mark, Offset(it, size.height * 0.3f), Offset(it, size.height), 1.5.dp.toPx()) } }
            marks.forEach { s -> drawCircle(s.color ?: mark, 3.dp.toPx(), Offset(x(s.chapter, s.at), size.height * 0.16f)) }
            x(here.chapter, part).let { drawLine(now, Offset(it, 0f), Offset(it, size.height), 2.dp.toPx()) }
        }
        LazyColumn(Modifier.weight(1f), rememberLazyListState((here.chapter - 2).coerceAtLeast(0))) {
            itemsIndexed(chapters) { i, c ->
                val title = c.title.ifBlank { stringResource(R.string.chapter_n, i + 1) }
                val mine = found.orEmpty().filter { it.chapter == i }
                val own = marks.filter { it.chapter == i }
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                    model.volumes.takeIf { model.joined }?.firstOrNull { it.first == i }?.let { VolumeTitle(it) }
                    Row {
                        Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, fontWeight = if (i == here.chapter) FontWeight.Bold else null)
                        if (mine.isNotEmpty()) Text("×${mine.size}", style = MaterialTheme.typography.bodySmall, color = mark)
                    }
                    Canvas(
                        Modifier.fillMaxWidth((c.chars.toFloat() / longest).coerceIn(0.06f, 1f)).padding(top = 3.dp).height(20.dp)
                            .semantics { contentDescription = title; onClick { open(i, 0f); true } }
                            .pointerInput(i) { detectTapGestures { o -> open(i, o.x / size.width) } },
                    ) {
                        val r = CornerRadius(4.dp.toPx())
                        drawRoundRect(rest, cornerRadius = r)
                        val done = if (i < here.chapter) 1f else if (i == here.chapter) part else 0f
                        if (done > 0) drawRoundRect(read, size = Size(size.width * done, size.height), cornerRadius = r)
                        mine.forEach { s -> (s.at * size.width).let { drawLine(mark, Offset(it, size.height * 0.25f), Offset(it, size.height), 2.dp.toPx()) } }
                        own.forEach { s -> drawCircle(s.color ?: mark, 3.5.dp.toPx(), Offset((s.at * size.width).coerceIn(4.dp.toPx(), size.width), 5.dp.toPx())) }
                        if (i == here.chapter) (part * size.width).let { drawLine(now, Offset(it, 0f), Offset(it, size.height), 2.dp.toPx()) }
                    }
                }
            }
        }
    }
}

/** Название тома над его первой главой, когда цикл читают подряд. */
@Composable
fun VolumeTitle(v: Volume, modifier: Modifier = Modifier) =
    Text(v.book.title, modifier.padding(top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
