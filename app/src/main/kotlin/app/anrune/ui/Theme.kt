package app.anrune.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.anrune.R
import app.anrune.app
import app.anrune.core.BookError
import app.anrune.data.AppSettings
import app.anrune.data.Book
import app.anrune.data.BookFiles
import app.anrune.data.BookStatus
import app.anrune.data.ThemeMode
import app.anrune.reader.Fonts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val Graphite = Color(0xFF1A1A22)
val Gold = Color(0xFFE3BE78)
val Amethyst = Color(0xFFA796D0)
private val Paper = Color(0xFFFAF8F1)

private val Dark = darkColorScheme(
    primary = Gold, onPrimary = Color(0xFF33240A), primaryContainer = Color(0xFF4A3A1C), onPrimaryContainer = Color(0xFFF6DFB4),
    secondary = Amethyst, onSecondary = Color(0xFF2A2144), secondaryContainer = Color(0xFF3B3354), onSecondaryContainer = Color(0xFFE2D9F7),
    tertiary = Amethyst, background = Graphite, onBackground = Color(0xFFE7E4EA), surface = Graphite, onSurface = Color(0xFFE7E4EA),
    surfaceVariant = Color(0xFF2C2B36), onSurfaceVariant = Color(0xFFB9B5C3), outline = Color(0xFF6B6777), outlineVariant = Color(0xFF383744),
    surfaceContainerLowest = Color(0xFF14141A), surfaceContainerLow = Color(0xFF202029), surfaceContainer = Color(0xFF24242E),
    surfaceContainerHigh = Color(0xFF2B2A36), surfaceContainerHighest = Color(0xFF343341), surfaceTint = Color.Transparent,
)
private val Light = lightColorScheme(
    primary = Color(0xFF7A5120), onPrimary = Color.White, primaryContainer = Color(0xFFF3DDB3), onPrimaryContainer = Color(0xFF3A2607),
    secondary = Color(0xFF4B3F7A), onSecondary = Color.White, secondaryContainer = Color(0xFFE5DEF6), onSecondaryContainer = Color(0xFF231A45),
    tertiary = Color(0xFF4B3F7A), background = Paper, onBackground = Color(0xFF24232A), surface = Paper, onSurface = Color(0xFF24232A),
    surfaceVariant = Color(0xFFECE8DE), onSurfaceVariant = Color(0xFF625D6B), outline = Color(0xFF8A8592), outlineVariant = Color(0xFFDAD5CA),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF5F2E9), surfaceContainer = Color(0xFFF0ECE2),
    surfaceContainerHigh = Color(0xFFEAE6DB), surfaceContainerHighest = Color(0xFFE4DFD3), surfaceTint = Color.Transparent,
)
/** Для электронных чернил: без оттенков, которые превращаются в растр. */
private val Ink = lightColorScheme(
    primary = Color.Black, onPrimary = Color.White, primaryContainer = Color.White, onPrimaryContainer = Color.Black,
    secondary = Color.Black, onSecondary = Color.White, secondaryContainer = Color(0xFFDDDDDD), onSecondaryContainer = Color.Black,
    background = Color.White, onBackground = Color.Black, surface = Color.White, onSurface = Color.Black, surfaceVariant = Color.White,
    onSurfaceVariant = Color.Black, outline = Color.Black, outlineVariant = Color.Black, surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White, surfaceContainer = Color.White, surfaceContainerHigh = Color.White, surfaceContainerHighest = Color.White,
    surfaceTint = Color.Transparent,
)

val LocalSettings = staticCompositionLocalOf { AppSettings() }
val LocalSnackbar = staticCompositionLocalOf { SnackbarHostState() }

@Composable
fun isDark(s: AppSettings) = !s.eink && when (s.themeMode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
}

@Composable
fun AnRuneTheme(s: AppSettings, content: @Composable () -> Unit) {
    val base = Typography()
    val serif = Fonts.PtSerif
    MaterialTheme(
        colorScheme = if (s.eink) Ink else if (isDark(s)) Dark else Light,
        typography = base.copy(
            headlineLarge = base.headlineLarge.copy(fontFamily = serif), headlineMedium = base.headlineMedium.copy(fontFamily = serif),
            headlineSmall = base.headlineSmall.copy(fontFamily = serif), titleLarge = base.titleLarge.copy(fontFamily = serif),
            titleMedium = base.titleMedium.copy(fontFamily = serif, fontWeight = FontWeight.Bold),
        ),
        content = content,
    )
}

/** Экран с заголовком и, если нужно, стрелкой назад. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Screen(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}, content: @Composable (Modifier) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { if (onBack != null) IconAction(Icons.AutoMirrored.Filled.ArrowBack, R.string.back, onClick = onBack) },
                actions = actions,
            )
        },
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0),
        snackbarHost = { SnackbarHost(LocalSnackbar.current) },
    ) { content(Modifier.padding(it).fillMaxSize()) }
}

@Composable
fun IconAction(icon: ImageVector, label: Int, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = Color.Unspecified, onClick: () -> Unit) {
    IconButton(onClick, modifier, enabled = enabled) {
        if (tint == Color.Unspecified) Icon(icon, stringResource(label)) else Icon(icon, stringResource(label), tint = tint)
    }
}

@Composable
fun Section(title: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 24.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        action()
    }
}

@Composable
fun SwitchRow(title: String, checked: Boolean, hint: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (hint != null) Hint(hint)
        }
        Switch(checked, { onChange(it) }, enabled = enabled)
    }
}

@Composable
fun ActionRow(title: String, hint: String? = null, icon: ImageVector? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(title)
            if (hint != null) Hint(hint)
        }
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, steps: Int = 0, onChange: (Float) -> Unit) {
    // Пока палец на ползунке, показываем промежуточное значение, а сохраняем итоговое.
    var drag by remember { mutableStateOf<Float?>(null) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp)) {
        Row {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(shown, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        androidx.compose.material3.Slider(
            (drag ?: value).coerceIn(range), { drag = it }, valueRange = range, steps = steps,
            onValueChangeFinished = { drag?.let(onChange); drag = null },
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun <T> Choice(options: List<T>, selected: (T) -> Boolean, label: @Composable (T) -> String, modifier: Modifier = Modifier, onClick: (T) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o -> FilterChip(selected(o), { onClick(o) }, { Text(label(o)) }) }
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton({ onDismiss(); onConfirm() }) { Text(confirm) } },
    dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
)

@Composable
fun InputDialog(title: String, initial: String = "", label: String = "", confirm: String = stringResource(R.string.save), lines: Int = 1, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { if (label.isNotEmpty()) Text(label) }, minLines = lines, maxLines = maxOf(lines, 6), singleLine = lines == 1) },
        confirmButton = { TextButton({ onDismiss(); onConfirm(text.trim()) }) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun Empty(title: String, hint: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Rune(Modifier.size(72.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(hint, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action()
    }
}

/** Знак AnRune: руна в форме раскрытой книги. */
@Composable
fun Rune(modifier: Modifier = Modifier, stem: Color = MaterialTheme.colorScheme.primary, pages: Color = MaterialTheme.colorScheme.secondary) {
    Canvas(modifier) {
        val u = size.minDimension / 24f
        val p = Path().apply {
            moveTo(12 * u, 8 * u); lineTo(4 * u, 4 * u); lineTo(4 * u, 16 * u); lineTo(12 * u, 20 * u)
            lineTo(20 * u, 16 * u); lineTo(20 * u, 4 * u); lineTo(12 * u, 8 * u)
            moveTo(7.5f * u, 11.5f * u); lineTo(12 * u, 14 * u); lineTo(16.5f * u, 11.5f * u)
        }
        drawPath(p, pages, style = Stroke(1.4f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(stem, Offset(12 * u, 3 * u), Offset(12 * u, 21 * u), 1.7f * u, StrokeCap.Round)
    }
}

private val covers = LruCache<String, Bitmap>(80)
private val coverTones = listOf(0xFF3B3354, 0xFF4A3A1C, 0xFF24413A, 0xFF4C2B33, 0xFF25384F, 0xFF3D3D48).map(::Color)

@Composable
fun Cover(book: Book, modifier: Modifier = Modifier) {
    val app = LocalContext.current.app
    val key = "${book.id}:${book.cover}"
    val bitmap by produceState(covers.get(key), key) {
        value = covers.get(key) ?: if (book.cover == 0L) null
        else withContext(Dispatchers.IO) { BookFiles.decode(app.files.cover(book.id), 360) }?.also { covers.put(key, it) }
    }
    val shape = RoundedCornerShape(6.dp)
    BoxWithConstraints(modifier.aspectRatio(0.68f).clip(shape).background(coverTones[(book.title.hashCode() and 0xFFFF) % coverTones.size])) {
        val b = bitmap
        // На маленькой обложке название рассыпалось бы по слогам, а рядом оно и так написано.
        if (b == null && maxWidth < 64.dp) Rune(Modifier.size(24.dp).align(Alignment.Center), Gold, Amethyst)
        else if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Column(
            Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x66000000)))).padding(8.dp),
            verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(book.title, color = Color(0xFFF4F0E6), fontFamily = Fonts.PtSerif, fontSize = 11.sp, lineHeight = 13.sp, maxLines = 5, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Rune(Modifier.size(20.dp), Gold, Amethyst)
        }
    }
}

@Composable
fun Badge(text: String) = Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primaryContainer) {
    Text(text, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
}

@Composable
fun percent(p: Float) = "${(p * 100).toInt()}%"

@Composable
fun duration(minutes: Int): String =
    if (minutes < 60) stringResource(R.string.minutes, minutes) else stringResource(R.string.hours_minutes, minutes / 60, minutes % 60)

@Composable
fun chaptersCount(n: Int) = pluralStringResource(R.plurals.chapters, n, n)

fun statusLabel(s: BookStatus) = when (s) {
    BookStatus.NEW -> R.string.status_new
    BookStatus.PLANNED -> R.string.status_planned
    BookStatus.READING -> R.string.status_reading
    BookStatus.FINISHED -> R.string.status_finished
    BookStatus.REREADING -> R.string.status_rereading
    BookStatus.PAUSED -> R.string.status_paused
    BookStatus.DROPPED -> R.string.status_dropped
    BookStatus.WAITING -> R.string.status_waiting
}

fun errorLabel(e: BookError) = when (e) {
    BookError.UNSUPPORTED -> R.string.error_unsupported
    BookError.DRM -> R.string.error_drm
    BookError.DAMAGED -> R.string.error_damaged
    BookError.TOO_LARGE -> R.string.error_too_large
    BookError.EMPTY -> R.string.error_empty
}
