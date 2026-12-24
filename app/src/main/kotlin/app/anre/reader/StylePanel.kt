package app.anre.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.dp
import app.anre.R
import app.anre.app
import app.anre.core.Block
import app.anre.core.BlockType
import app.anre.core.DisplayText
import app.anre.data.PageTheme
import app.anre.data.Typography
import app.anre.ui.IconAction
import app.anre.ui.LocalSettings
import app.anre.ui.StyleEditor
import app.anre.ui.SwitchRow

/**
 * Оформление поверх открытой книги. Это не всплывающее окно: страница над панелью не затемнена, сразу меняется
 * и по-прежнему листается. Панель тянется за верхний край; на лежащем боком экране она стоит справа.
 */
@Composable
fun StylePanel(model: ReaderModel, theme: PageTheme, onClose: () -> Unit, onPanel: (Panel) -> Unit) {
    val app = LocalContext.current.app
    val s = LocalSettings.current
    val density = LocalDensity.current
    var part by rememberSaveable { mutableFloatStateOf(0.5f) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val full = maxHeight
        val side = maxWidth > maxHeight
        val pull = rememberDraggableState { dy -> part = (part - dy / with(density) { full.toPx() }).coerceIn(0.2f, 0.85f) }
        Surface(
            if (side) Modifier.align(Alignment.CenterEnd).fillMaxHeight().width((maxWidth * 0.45f).coerceAtMost(420.dp))
            else Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(full * part),
            shape = if (side) RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp) else RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 12.dp,
        ) {
            Column(Modifier.navigationBarsPadding()) {
                Column(if (side) Modifier else Modifier.draggable(pull, Orientation.Vertical), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (!side) Box(Modifier.padding(top = 10.dp).size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.outline))
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Text(stringResource(R.string.appearance), style = MaterialTheme.typography.titleLarge)
                        IconAction(Icons.Default.Close, R.string.close, onClick = onClose)
                    }
                }
                HorizontalDivider()
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    val own = model.prefs.theme != null || model.prefs.type != null
                    SwitchRow(stringResource(R.string.only_this_book), own, stringResource(R.string.only_this_book_hint)) { on ->
                        model.changePrefs(model.prefs.copy(theme = if (on) theme.id else null, type = if (on) s.type else null))
                    }
                    StyleEditor(
                        themeId = theme.id, type = model.prefs.type ?: s.type,
                        onTheme = { id -> if (own) model.changePrefs(model.prefs.copy(theme = id)) else app.update { it.copy(theme = id, night = false, schedule = false) } },
                        onType = { t -> if (own) model.changePrefs(model.prefs.copy(type = t)) else app.update { it.copy(type = t) } },
                    )
                    SwitchRow(stringResource(R.string.apply_replacements), model.prefs.replacements) { model.changePrefs(model.prefs.copy(replacements = it)) }
                    OutlinedButton({ onPanel(Panel.CLEAN) }, Modifier.padding(20.dp)) { Text(stringResource(R.string.cleaning)) }
                }
            }
        }
    }
}

/** Образец страницы для настроек, открытых вне книги. Свёрстан тем же кодом, что и сама книга. */
@Composable
fun StyleSample(theme: PageTheme, type: Typography) {
    val app = LocalContext.current.app
    val density = LocalDensity.current
    val dir = LocalLayoutDirection.current
    val resolver = LocalFontFamilyResolver.current
    val texts = listOf(stringResource(R.string.sample_title), stringResource(R.string.style_sample), stringResource(R.string.style_sample_2))
    val language = LocalConfiguration.current.locales[0].language
    val blocks = remember(texts) { texts.mapIndexed { i, t -> DisplayBlock(0, i, Block(if (i == 0) BlockType.HEADING else BlockType.TEXT, t), DisplayText(t, emptyList())) } }
    val hits = remember { Hits() }
    BoxWithConstraints(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(230.dp).clip(RoundedCornerShape(16.dp)).paper(theme)) {
        val width = with(density) { (maxWidth - type.left.dp - type.right.dp).toPx() }.toInt().coerceAtLeast(50)
        val set = remember(type, theme, width, density) {
            Typesetter(TextMeasurer(resolver, density, dir, cacheSize = 0), density, app.files.fonts, type, theme, language, width, 10_000) { null }
        }
        val slices = remember(set, blocks) { blocks.map { set.measure(it).let { m -> Slice(m, 0, 0, maxOf(0, (m.layout?.lineCount ?: 1) - 1)) } } }
        Column(Modifier.fillMaxSize().clipToBounds().verticalScroll(rememberScrollState(), enabled = false).padding(type.left.dp, type.top.dp, type.right.dp, type.bottom.dp)) {
            slices.forEachIndexed { i, slice ->
                val m = slice.item
                Column(Modifier.padding(top = with(density) { (if (i == 0) 0 else m.before).toDp() }, bottom = with(density) { m.after.toDp() })) { SliceView(slice, set, hits, emptyList(), false) }
            }
        }
    }
}
