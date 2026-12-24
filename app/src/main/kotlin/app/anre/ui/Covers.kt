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
fun Modifier.nightLandscape(): Modifier = drawWithCache {
    val w = size.width
    val h = size.height
    val sky = Brush.linearGradient(listOf(Color(0xFF1C2036), Color(0xFF2B2643), Color(0xFF59444F)), Offset(0f, h * 0.5f), Offset(w, h * 0.25f))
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
        drawPath(far, Color(0xFF262441))
        drawPath(near, Color(0xFF1D1D36))
        drawPath(forest, Color(0xFF141628))
    }
}
