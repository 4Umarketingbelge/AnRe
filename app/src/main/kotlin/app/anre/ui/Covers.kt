package app.anre.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.anre.app
import app.anre.data.Book
import app.anre.data.BookFiles
import app.anre.reader.Fonts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import app.anre.core.CoverColors
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import app.anre.LocalNav
import app.anre.data.AudioItem

/** Предел — по памяти, а не по числу обложек: на слабом телефоне большая библиотека не должна её исчерпать. */
private val covers = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 10).coerceAtMost(48L * 1024 * 1024).toInt()) {
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}

private val TONES = listOf(
    0xFF4F806E to 0xFF1C3A31, 0xFF5D5488 to 0xFF282042, 0xFF965B69 to 0xFF401C36, 0xFF8E5D3D to 0xFF3A2027, 0xFF3A737C to 0xFF15323A, 0xFF46618F to 0xFF1B2543,
).map { (a, b) -> Color(a) to Color(b) }

private val CoverGold = Color(0xFFE8C988)
private val Dim = Color(0xD92A2A33)

@Composable
fun Cover(book: Book, modifier: Modifier = Modifier, badges: Boolean = false) {
    val app = LocalContext.current.app
    val key = "${book.id}:${book.cover}"
    val bitmap by produceState(covers.get(key), key) {
        value = covers.get(key) ?: if (book.cover == 0L) null
        else withContext(Dispatchers.IO) { runCatching { BookFiles.decode(app.files.cover(book.id), 360) }.getOrNull() }?.also { covers.put(key, it) }
    }
    Box(modifier.aspectRatio(0.685f).clip(RoundedCornerShape(topStart = 3.dp, bottomStart = 3.dp, topEnd = 8.dp, bottomEnd = 8.dp))) {
        val b = bitmap
        if (b == null) DrawnCover(book.title) else Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (badges) Badges(book)
    }
}

/** Обложка записи; если своей нет — рисованная, как у книг. */
@Composable
fun AudioCover(item: AudioItem, modifier: Modifier = Modifier) {
    val app = LocalContext.current.app
    val key = "audio:${item.id}:${item.cover}"
    val bitmap by produceState(covers.get(key), key) {
        value = covers.get(key) ?: if (item.cover == 0L) null
        else withContext(Dispatchers.IO) { runCatching { BookFiles.decode(app.files.audioCover(item.id), 500) }.getOrNull() }?.also { covers.put(key, it) }
    }
    val b = bitmap
    // Обложки записей чаще квадратные: обрезать их под книжную форму жалко.
    Box(modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp)), Alignment.Center) {
        if (b == null) DrawnCover(item.title) else Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

/** Цвета обложки; null — ещё не посчитаны или отключены. */
@Composable
fun rememberCoverColors(book: Book): CoverColors? {
    val app = LocalContext.current.app
    val s = LocalSettings.current
    if (!s.coverColors || s.eink) return null
    val key = "${book.id}:${book.cover}"
    val colors by produceState(palettes.get(key), key) {
        value = palettes.get(key) ?: withContext(Dispatchers.IO) {
            if (book.cover == 0L) TONES[(book.title.hashCode() and 0x7FFFFFFF) % TONES.size].let { (a, b) -> CoverColors.of(intArrayOf(a.toArgb(), a.toArgb(), b.toArgb(), CoverGold.toArgb())) }
            else runCatching {
                val b = covers.get(key) ?: BookFiles.decode(app.files.cover(book.id), 120) ?: return@runCatching null
                val small = Bitmap.createScaledBitmap(b, 24, 36, true).let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }
                CoverColors.of(IntArray(24 * 36).also { small.getPixels(it, 0, 24, 0, 0, 24, 36) })
            }.getOrNull()
        }?.also { palettes.put(key, it) }
    }
    return colors
}
private val palettes = LruCache<String, CoverColors>(300)

/** Книга раскрывается из своей обложки: обложка вырастает до целого экрана и отворачивается, как крышка переплёта. */
@Composable
fun OpeningCover(id: String, from: Rect?, onDone: () -> Unit) {
    val app = LocalContext.current.app
    val book by produceState<Book?>(null, id) { value = app.dao.book(id) ?: run { onDone(); null } }
    val b = book ?: return
    val t = remember { Animatable(0f) }
    LaunchedEffect(b) { t.animateTo(1f, tween(560, easing = FastOutSlowInEasing)); onDone() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val start = from ?: Rect(Offset(w * 0.3f, h * 0.3f), Size(w * 0.4f, w * 0.58f))
        val grow = (t.value / 0.5f).coerceAtMost(1f)
        val turn = ((t.value - 0.5f) / 0.5f).coerceAtLeast(0f)
        val r = lerp(start, Rect(0f, 0f, w, h), grow)
        Box(
            Modifier.offset { IntOffset(r.left.toInt(), r.top.toInt()) }.size(with(LocalDensity.current) { DpSize(r.width.toDp(), r.height.toDp()) }).graphicsLayer {
                transformOrigin = TransformOrigin(0f, 0.5f)
                cameraDistance = 26 * density
                rotationY = -100f * turn
                alpha = 1f - (turn - 0.7f).coerceAtLeast(0f) / 0.3f
            },
        ) {
            val bitmap = covers.get("${b.id}:${b.cover}")
            if (bitmap == null) DrawnCover(b.title) else Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

/** Обложка книги, которой ещё нет на полке: загружается из каталога, а пока её нет — рисуется. */
@Composable
fun NetCover(url: String?, title: String, modifier: Modifier = Modifier) {
    val app = LocalContext.current.app
    val bitmap by produceState(url?.let(covers::get), url) {
        value = url?.let { u ->
            covers.get(u) ?: app.catalog.cover(u)?.let { f -> withContext(Dispatchers.IO) { runCatching { BookFiles.decode(f, 360) }.getOrNull() } }?.also { covers.put(u, it) }
        }
    }
    Box(modifier.aspectRatio(0.685f).clip(RoundedCornerShape(topStart = 3.dp, bottomStart = 3.dp, topEnd = 8.dp, bottomEnd = 8.dp))) {
        val b = bitmap
        if (b == null) DrawnCover(title) else Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
private fun BoxScope.Badges(book: Book) {
    if (book.favorite) Surface(Modifier.align(Alignment.TopStart).padding(6.dp).size(26.dp), CircleShape, color = Dim) {
        Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Favorite, null, Modifier.size(15.dp), tint = CoverGold) }
    }
    if (book.progress > 0) Surface(Modifier.align(Alignment.BottomEnd).padding(5.dp), RoundedCornerShape(7.dp), color = Dim) {
        Text(percent(book.progress), Modifier.padding(horizontal = 6.dp, vertical = 5.dp), color = Color.White, fontSize = 11.sp, lineHeight = 13.sp)
    }
}

/** Обложка для книги без картинки: переплёт с золотой рамкой, звездой и первой буквой названия. */
@Composable
private fun DrawnCover(title: String) {
    val measurer = rememberTextMeasurer(1)
    val letter = title.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "◆"
    val seed = title.hashCode() and 0x7FFFFFFF
    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            val (light, dark) = TONES[seed % TONES.size]
            val fill = Brush.linearGradient(listOf(light, dark), Offset.Zero, Offset(size.width, size.height))
            val w = size.width
            val line = Stroke((w * 0.008f).coerceAtLeast(1f))
            val center = Offset(w * 0.52f, size.height / 2)
            val half = w * 0.225f
            val turns = if (seed / TONES.size % 3 == 0) listOf(0f, 20f, 45f) else listOf(0f, 45f)
            // Размер буквы задаёт обложка, поэтому системный масштаб шрифта на неё не влияет.
            val text = measurer.measure(letter, TextStyle(Color(0xFFF7F1E3), (w * 0.25f / density / fontScale).sp, fontFamily = Fonts.PtSerif))
            val spine = Brush.horizontalGradient(listOf(Color(0x33FFFFFF), Color(0x11000000), Color.Transparent), 0f, w * 0.06f)
            onDrawBehind {
                drawRect(fill)
                drawRect(spine, size = Size(w * 0.06f, size.height))
                val gold = CoverGold.copy(alpha = 0.85f)
                drawRoundRect(gold.copy(alpha = 0.6f), Offset(w * 0.09f, w * 0.06f), Size(w * 0.85f, size.height - w * 0.12f), CornerRadius(w * 0.015f), line)
                turns.forEach { a -> rotate(a, center) { drawRect(gold, Offset(center.x - half, center.y - half), Size(half * 2, half * 2), style = line) } }
                drawCircle(gold, w * 0.17f, center, style = Stroke(line.width * 1.4f))
                drawCircle(gold, w * 0.021f, Offset(center.x, size.height * 0.155f))
                drawCircle(gold, w * 0.021f, Offset(center.x, size.height * 0.87f))
                drawText(text, topLeft = Offset(center.x - text.size.width / 2f, center.y - text.size.height / 2f))
            }
        },
    )
}

/** Ночной пейзаж за карточкой текущей книги: горы, лес и луна. Рисуется кодом и не занимает места в приложении. */
fun Modifier.nightLandscape(tint: CoverColors? = null): Modifier = drawWithCache {
    fun toned(plain: Long, to: Int?, part: Float) = if (to == null) Color(plain) else lerp(Color(plain), Color(to), part)
    val w = size.width
    val h = size.height
    val sky = Brush.linearGradient(listOf(toned(0xFF1C2036, tint?.deep, 0.85f), toned(0xFF2B2643, tint?.mid, 0.65f), toned(0xFF59444F, tint?.mid, 0.9f)), Offset(0f, h * 0.5f), Offset(w, h * 0.25f))
    val random = java.util.Random(11)
    val stars = List(46) { Offset(random.nextFloat() * w, random.nextFloat() * h * 0.6f) }
    val moon = Offset(w * 0.895f, h * 0.11f)
    val glow = Brush.radialGradient(listOf(Color(0x66E8C988), Color.Transparent), moon, w * 0.2f)
    fun ridge(points: List<Pair<Float, Float>>) = Path().apply {
        moveTo(0f, h)
        points.forEach { (x, y) -> lineTo(x * w, y * h) }
        lineTo(w, h); close()
    }
    val far = ridge(listOf(0f to .66f, .1f to .6f, .2f to .67f, .34f to .56f, .45f to .64f, .56f to .5f, .66f to .56f, .75f to .43f, .82f to .5f, .9f to .46f, 1f to .56f))
    val near = ridge(listOf(0f to .76f, .14f to .7f, .3f to .79f, .5f to .68f, .64f to .76f, .8f to .64f, .92f to .72f, 1f to .67f))
    val forest = Path().apply {
        moveTo(0f, h)
        var x = 0f
        while (x < w) {
            val tree = h * (0.1f + random.nextFloat() * 0.17f)
            val half = tree * 0.17f
            val foot = h * 0.95f
            moveTo(x, h); lineTo(x, foot); lineTo(x + half * .45f, foot - tree * .4f); lineTo(x + half * .25f, foot - tree * .4f); lineTo(x + half, foot - tree)
            lineTo(x + half * 1.75f, foot - tree * .4f); lineTo(x + half * 1.55f, foot - tree * .4f); lineTo(x + half * 2, foot); lineTo(x + half * 2, h); close()
            x += half * 1.5f
        }
    }
    onDrawBehind {
        drawRect(sky)
        stars.forEachIndexed { i, s -> drawCircle(Color.White.copy(alpha = 0.15f + i % 5 * 0.08f), density * (0.5f + i % 3 * 0.25f), s) }
        drawCircle(glow, w * 0.2f, moon)
        drawCircle(Color(0xFFB79C70), w * 0.035f, moon)
        drawCircle(Color(0x55E8C988), w * 0.046f, moon, style = Stroke(density))
        drawPath(far, toned(0xFF262441, tint?.deep, 0.75f))
        drawPath(near, toned(0xFF1D1D36, tint?.deep, 0.6f))
        drawPath(forest, toned(0xFF141628, tint?.deep, 0.35f))
    }
}

/** Запоминает место обложки на экране: отсюда книга раскроется. */
@Composable
fun Modifier.opens(id: String): Modifier {
    val nav = LocalNav.current
    return onGloballyPositioned { nav.coverAt[id] = it.boundsInWindow() }
}
