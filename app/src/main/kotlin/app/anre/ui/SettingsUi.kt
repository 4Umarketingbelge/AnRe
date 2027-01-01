package app.anre.ui

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import app.anre.BuildConfig
import app.anre.CrashLog
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.core.BookException
import app.anre.core.ReplaceRule
import app.anre.core.Replacer
import app.anre.core.copyLimited
import app.anre.data.AppSettings
import app.anre.data.Book
import app.anre.data.PageTheme
import app.anre.data.QuickProfile
import app.anre.data.ReadMode
import app.anre.data.Rule
import app.anre.data.RuleKind
import app.anre.data.ScreenOrientation
import app.anre.data.StatusItem
import app.anre.data.TapAction
import app.anre.data.ThemeMode
import app.anre.data.TurnStyle
import app.anre.data.Typography
import app.anre.reader.Fonts
import app.anre.reader.Sheet
import app.anre.reader.StyleSample
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun themeName(t: PageTheme): Int? = when (t.id) {
    "paper" -> R.string.theme_paper; "sepia" -> R.string.theme_sepia; "day" -> R.string.theme_day; "evening" -> R.string.theme_evening
    "graphite" -> R.string.theme_graphite; "amoled" -> R.string.theme_amoled; "amber" -> R.string.theme_amber; "forest" -> R.string.theme_forest
    "sky" -> R.string.theme_sky; "scroll" -> R.string.theme_scroll
    else -> null
}

@Composable private fun themeLabel(t: PageTheme) = themeName(t)?.let { stringResource(it) } ?: t.name

@Composable
fun ThemePicker(selected: String, onEdit: ((PageTheme) -> Unit)? = null, onPick: (String) -> Unit) {
    val s = LocalSettings.current
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 4.dp), Arrangement.spacedBy(10.dp)) {
        s.themes.forEach { t ->
            Column(Modifier.width(68.dp).clickable { if (t.id == selected && themeName(t) == null && onEdit != null) onEdit(t) else onPick(t.id) }, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(60.dp, 52.dp).background(Color(t.paper), RoundedCornerShape(8.dp))
                        .border(if (t.id == selected) 3.dp else 1.dp, if (t.id == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
                    Alignment.Center,
                ) { Text("Аа", color = Color(t.ink), fontFamily = Fonts.PtSerif, fontSize = 20.sp) }
                Text(themeLabel(t), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Порядок тем: любимые можно поставить первыми. Каждая строка окрашена в свою тему. */
@Composable
private fun ThemeOrder(onClose: () -> Unit) = Sheet(onClose) {
    val app = LocalContext.current.app
    val themes = LocalSettings.current.themes
    Section(stringResource(R.string.theme_order)) {
        TextButton({ app.update { it.copy(themeOrder = emptyList()) } }, enabled = LocalSettings.current.themeOrder.isNotEmpty()) { Text(stringResource(R.string.theme_order_reset)) }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 8.dp, bottom = 16.dp), Arrangement.spacedBy(6.dp)) {
        themes.forEachIndexed { i, t ->
            key(t.id) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        themeLabel(t), Modifier.weight(1f).background(Color(t.paper), RoundedCornerShape(8.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)).padding(horizontal = 14.dp, vertical = 11.dp),
                        color = Color(t.ink), fontFamily = Fonts.PtSerif, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    fun move(d: Int) = app.update { s -> s.moveTheme(t.id, s.themes.indexOfFirst { it.id == t.id } + d) }
                    IconAction(Icons.Default.VerticalAlignTop, R.string.move_first, enabled = i > 0) { app.update { it.moveTheme(t.id, 0) } }
                    IconAction(Icons.Default.ArrowUpward, R.string.move_up, enabled = i > 0) { move(-1) }
                    IconAction(Icons.Default.ArrowDownward, R.string.move_down, enabled = i < themes.lastIndex) { move(1) }
                }
            }
        }
    }
}

/** Оформление страницы: тема и вся типографика. Используется в настройках и прямо в книге. */
@Composable
fun StyleEditor(themeId: String, type: Typography, onTheme: (String) -> Unit, onType: (Typography) -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val s = LocalSettings.current
    val snackbar = LocalSnackbar.current
    var theme by remember { mutableStateOf<PageTheme?>(null) }
    var naming by remember { mutableStateOf(false) }
    var ordering by remember { mutableStateOf(false) }
    var fontsVersion by remember { mutableIntStateOf(0) }
    val fonts by produceState(Fonts.BUILT_IN, fontsVersion) { value = Fonts.BUILT_IN + withContext(Dispatchers.IO) { app.files.fonts.list()?.sorted().orEmpty() } }
    val pickFont = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) app.scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching {
                val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "font.ttf"
                val f = File(app.files.fonts, safeName(name))
                context.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyLimited(it, 32L * 1024 * 1024) } }
                Fonts.isFont(f).also { if (!it) f.delete() }
            }.getOrDefault(false) }
            fontsVersion++
            if (!ok) snackbar.showSnackbar(context.getString(R.string.bad_font))
        }
    }

    Section(stringResource(R.string.quick_profiles)) { TextButton({ naming = true }) { Text(stringResource(R.string.save_as_profile)) } }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        s.profiles.forEach { p ->
            val label = when (p.id) { "street" -> stringResource(R.string.profile_street); "trip" -> stringResource(R.string.profile_trip); "sleep" -> stringResource(R.string.profile_sleep); else -> p.name }
            OutlinedButton({ onTheme(p.theme); onType(p.type); app.update { it.copy(brightness = p.brightness, dim = p.dim) } }) { Text(label) }
            if (p.name.isNotEmpty()) IconAction(Icons.Default.Delete, R.string.delete) { app.update { it.copy(profiles = it.profiles.filter { x -> x.id != p.id }) } }
        }
    }
    Section(stringResource(R.string.colors)) {
        TextButton({ ordering = true }) { Text(stringResource(R.string.theme_order_button)) }
        TextButton({ val b = s.pageTheme(themeId); theme = b.copy(id = UUID.randomUUID().toString(), name = context.getString(R.string.my_theme)) }) { Text(stringResource(R.string.new_theme)) }
    }
    ThemePicker(themeId, { theme = it }, onTheme)
    Section(stringResource(R.string.font)) { IconAction(Icons.Default.Add, R.string.add_font) { pickFont.launch(arrayOf("font/*", "application/x-font-ttf", "application/x-font-otf", "application/vnd.ms-opentype", "application/octet-stream")) } }
    Choice(fonts, { it == type.font }, { when (it) { "literata" -> "Literata"; "ptserif" -> "PT Serif"; "sans" -> stringResource(R.string.font_sans); "mono" -> stringResource(R.string.font_mono); else -> it.substringBeforeLast('.') } }) { onType(type.copy(font = it)) }
    if (type.font !in Fonts.BUILT_IN) TextButton({ File(app.files.fonts, type.font).delete(); fontsVersion++; onType(type.copy(font = "literata")) }, Modifier.padding(horizontal = 12.dp)) { Text(stringResource(R.string.remove_font)) }
    fun r(v: Float, step: Float) = Math.round(v / step) * step
    SliderRow(stringResource(R.string.font_size), type.size, 10f..48f, "%.1f".format(type.size), live = true) { onType(type.copy(size = r(it, 0.5f))) }
    SliderRow(stringResource(R.string.font_weight), type.weight.toFloat(), 200f..900f, type.weight.toString(), live = true) { onType(type.copy(weight = r(it, 25f).toInt())) }
    SliderRow(stringResource(R.string.line_height), type.lineHeight, 1f..2.5f, "%.2f".format(type.lineHeight), live = true) { onType(type.copy(lineHeight = r(it, 0.05f))) }
    SliderRow(stringResource(R.string.letter_spacing), type.letterSpacing, -0.05f..0.2f, "%.2f".format(type.letterSpacing), live = true) { onType(type.copy(letterSpacing = r(it, 0.01f))) }
    SliderRow(stringResource(R.string.word_spacing), type.wordSpacing, 0f..0.6f, "%.2f".format(type.wordSpacing), live = true) { onType(type.copy(wordSpacing = r(it, 0.05f))) }
    SliderRow(stringResource(R.string.paragraph_spacing), type.paragraphSpacing, 0f..2f, "%.1f".format(type.paragraphSpacing), live = true) { onType(type.copy(paragraphSpacing = r(it, 0.1f))) }
    SliderRow(stringResource(R.string.first_line), type.indent, 0f..4f, "%.1f".format(type.indent), live = true) { onType(type.copy(indent = r(it, 0.1f))) }
    SliderRow(stringResource(R.string.heading_scale), type.headingScale, 1f..2.2f, "%.2f".format(type.headingScale), live = true) { onType(type.copy(headingScale = r(it, 0.05f))) }
    Section(stringResource(R.string.margins))
    SliderRow(stringResource(R.string.margin_left), type.left.toFloat(), 0f..96f, type.left.toString(), live = true) { onType(type.copy(left = it.toInt())) }
    SliderRow(stringResource(R.string.margin_right), type.right.toFloat(), 0f..96f, type.right.toString(), live = true) { onType(type.copy(right = it.toInt())) }
    SliderRow(stringResource(R.string.margin_top), type.top.toFloat(), 0f..96f, type.top.toString(), live = true) { onType(type.copy(top = it.toInt())) }
    SliderRow(stringResource(R.string.margin_bottom), type.bottom.toFloat(), 0f..96f, type.bottom.toString(), live = true) { onType(type.copy(bottom = it.toInt())) }
    SwitchRow(stringResource(R.string.justify), type.justify) { onType(type.copy(justify = it)) }
    SwitchRow(stringResource(R.string.hyphens), type.hyphens) { onType(type.copy(hyphens = it)) }
    SwitchRow(stringResource(R.string.publisher_styles), type.publisherStyles, stringResource(R.string.publisher_styles_hint)) { onType(type.copy(publisherStyles = it)) }
    LooksEditor()

    theme?.let { t ->
        ThemeDialog(t, exists = s.customThemes.any { it.id == t.id }, onClose = { theme = null }, onDelete = {
            app.update { it.copy(customThemes = it.customThemes.filter { x -> x.id != t.id }) }; onTheme("paper")
        }) { n -> app.update { it.copy(customThemes = it.customThemes.filter { x -> x.id != n.id } + n) }; onTheme(n.id) }
    }
    if (ordering) ThemeOrder { ordering = false }
    if (naming) InputDialog(stringResource(R.string.save_as_profile), label = stringResource(R.string.title), onDismiss = { naming = false }) { n ->
        if (n.isNotBlank()) app.update { it.copy(profiles = it.profiles + QuickProfile(UUID.randomUUID().toString(), themeId, type, it.brightness, it.dim, n)) }
    }
}

@Composable
private fun ThemeDialog(t: PageTheme, exists: Boolean, onClose: () -> Unit, onDelete: () -> Unit, onSave: (PageTheme) -> Unit) {
    var name by remember { mutableStateOf(t.name) }
    var texture by remember { mutableStateOf(t.texture) }
    fun hex(v: Long) = "%06X".format(v and 0xFFFFFF)
    fun color(s: String) = s.trim().removePrefix("#").takeIf { it.length == 6 }?.toLongOrNull(16)?.let { it or 0xFF000000 }
    var paper by remember { mutableStateOf(hex(t.paper)) }
    var ink by remember { mutableStateOf(hex(t.ink)) }
    var accent by remember { mutableStateOf(hex(t.accent)) }
    val p = color(paper)
    val i = color(ink)
    val a = color(accent)
    AlertDialog(
        onDismissRequest = onClose, title = { Text(stringResource(R.string.my_theme)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Surface(color = Color(p ?: t.paper), shape = RoundedCornerShape(8.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(stringResource(R.string.sample_title), color = Color(a ?: t.accent), fontFamily = Fonts.PtSerif, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.sample_text), color = Color(i ?: t.ink), fontFamily = Fonts.PtSerif)
                    }
                }
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.title)) }, singleLine = true)
                OutlinedTextField(paper, { paper = it }, label = { Text(stringResource(R.string.color_paper)) }, prefix = { Text("#") }, isError = p == null, singleLine = true)
                OutlinedTextField(ink, { ink = it }, label = { Text(stringResource(R.string.color_ink)) }, prefix = { Text("#") }, isError = i == null, singleLine = true)
                OutlinedTextField(accent, { accent = it }, label = { Text(stringResource(R.string.color_accent)) }, prefix = { Text("#") }, isError = a == null, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.texture), Modifier.weight(1f)); Switch(texture, { texture = it }) }
            }
        },
        confirmButton = { TextButton({ onSave(PageTheme(t.id, p!!, i!!, a!!, texture, name.ifBlank { "…" })); onClose() }, enabled = p != null && i != null && a != null) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton({ if (exists) onDelete(); onClose() }) { Text(stringResource(if (exists) R.string.delete else R.string.cancel)) } },
    )
}

@Composable
fun TtsSettings() {
    val context = LocalContext.current
    val app = context.app
    val s = LocalSettings.current
    var engines by remember { mutableStateOf<List<TextToSpeech.EngineInfo>>(emptyList()) }
    var voices by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var sounding by remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(s.ttsEngine) {
        var tts: TextToSpeech? = null
        tts = TextToSpeech(context.applicationContext, { ok ->
            if (ok == TextToSpeech.SUCCESS) runCatching {
                engines = tts?.engines.orEmpty()
                val langs = setOf("ru", "en", Locale.getDefault().language)
                voices = tts?.voices.orEmpty().filter { it.locale.language in langs && "notInstalled" !in it.features.orEmpty() }
                    .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.locale.toLanguageTag() }, { it.name }))
                    .map { it.name to it.locale.displayLanguage + " · " + it.name + if (it.isNetworkConnectionRequired) " ☁" else "" }
            }
        }, s.ttsEngine.ifEmpty { null })
        sounding = tts
        onDispose { sounding = null; tts.shutdown() }
    }
    if (engines.size > 1) { Section(stringResource(R.string.tts_engine)); Choice(engines, { it.name == s.ttsEngine }, { it.label }) { e -> app.update { it.copy(ttsEngine = e.name, ttsVoice = "", ttsMale = "", ttsFemale = "") } } }
    // Названия голосов ничего не говорят, поэтому выбранный голос сразу произносит пару слов.
    val sample = stringResource(R.string.voice_sample)
    fun hear(id: String) { sounding?.let { t -> runCatching { t.voices?.firstOrNull { it.name == id } }.getOrNull()?.let { t.voice = it; t.setSpeechRate(s.ttsRate); t.speak(sample, TextToSpeech.QUEUE_FLUSH, null, "sample") } } }
    @Composable
    fun Voice(title: Int, chosen: String, empty: Int, set: (AppSettings, String) -> AppSettings) = Box {
        var menu by remember { mutableStateOf(false) }
        ActionRow(stringResource(title), voices.firstOrNull { it.first == chosen }?.second ?: stringResource(empty)) { menu = true }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text(stringResource(empty)) }, { menu = false; app.update { set(it, "") } })
            voices.forEach { (id, label) -> DropdownMenuItem({ Text(label) }, { menu = false; app.update { set(it, id) }; hear(id) }) }
        }
    }
    Voice(R.string.tts_voice, s.ttsVoice, R.string.by_default) { a, v -> a.copy(ttsVoice = v) }
    SwitchRow(stringResource(R.string.tts_roles), s.ttsRoles, stringResource(R.string.tts_roles_hint)) { v -> app.update { it.copy(ttsRoles = v) } }
    if (s.ttsRoles) {
        Voice(R.string.tts_male, s.ttsMale, R.string.voice_auto) { a, v -> a.copy(ttsMale = v) }
        Voice(R.string.tts_female, s.ttsFemale, R.string.voice_auto) { a, v -> a.copy(ttsFemale = v) }
    }
    Hint(stringResource(R.string.tts_hint), Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 16.dp))
    SliderRow(stringResource(R.string.speed), s.ttsRate, 0.5f..3f, "%.2f".format(s.ttsRate)) { v -> app.update { it.copy(ttsRate = v) } }
    SliderRow(stringResource(R.string.pitch), s.ttsPitch, 0.5f..2f, "%.2f".format(s.ttsPitch)) { v -> app.update { it.copy(ttsPitch = v) } }
    SliderRow(stringResource(R.string.pause_between), s.ttsPause.toFloat(), 0f..2000f, "%.1f".format(s.ttsPause / 1000f)) { v -> app.update { it.copy(ttsPause = v.toInt()) } }
}

fun actionLabel(a: TapAction) = when (a) {
    TapAction.NONE -> R.string.act_none; TapAction.NEXT -> R.string.act_next; TapAction.PREVIOUS -> R.string.act_previous; TapAction.MENU -> R.string.act_menu
    TapAction.BOOKMARK -> R.string.bookmark; TapAction.THEME -> R.string.act_theme; TapAction.CONTENTS -> R.string.contents; TapAction.SPEAK -> R.string.read_aloud
    TapAction.NEXT_CHAPTER -> R.string.act_next_chapter; TapAction.PREVIOUS_CHAPTER -> R.string.act_previous_chapter
}

@Composable
private fun Zones(s: AppSettings) {
    val app = LocalContext.current.app
    var open by remember { mutableStateOf<Int?>(null) }
    Row(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ app.update { it.copy(zones = AppSettings.RIGHT_HAND) } }) { Text(stringResource(R.string.right_hand)) }
        OutlinedButton({ app.update { it.copy(zones = AppSettings.LEFT_HAND) } }) { Text(stringResource(R.string.left_hand)) }
    }
    Column(Modifier.padding(20.dp).fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
        repeat(3) { y ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(3) { x ->
                    val i = y * 3 + x
                    Box(Modifier.weight(1f).height(64.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp)).clickable { open = i }, Alignment.Center) {
                        Text(stringResource(actionLabel(s.zones.getOrElse(i) { TapAction.MENU })), Modifier.padding(4.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
                        DropdownMenu(open == i, { open = null }) {
                            TapAction.entries.forEach { a ->
                                DropdownMenuItem({ Text(stringResource(actionLabel(a))) }, {
                                    open = null
                                    app.update { st ->
                                        val z = st.zones.toMutableList().also { it[i] = a }
                                        // Без единой зоны меню из книги было бы не настроить управление обратно.
                                        if (TapAction.MENU !in z) z[4] = TapAction.MENU
                                        st.copy(zones = z)
                                    }
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun clock(m: Int) = "%02d:%02d".format(m / 60, m % 60)

/** Первый экран «Опций»: поиск и разделы. */
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val nav = LocalNav.current
    var query by rememberSaveable { mutableStateOf("") }
    var licenses by remember { mutableStateOf(false) }
    val found = remember(query) { findOptions(query) { context.getString(it) } }

    TabScreen(stringResource(R.string.settings_title)) { m ->
        LazyColumn(m) {
            item {
                OutlinedTextField(
                    query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), singleLine = true, shape = RoundedCornerShape(16.dp),
                    placeholder = { Text(stringResource(R.string.search_options)) }, leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconAction(Icons.Default.Close, R.string.clear) { query = "" } },
                )
            }
            if (query.isNotBlank()) {
                if (found.isEmpty()) item { Hint(stringResource(R.string.nothing_found), Modifier.padding(20.dp)) }
                items(found) { o -> ActionRow(stringResource(o.title), stringResource(o.part.title), o.part.icon) { nav.open(Route.Settings(o.part, o.target?.let(context::getString).orEmpty())) } }
                return@LazyColumn
            }
            items(SettingsPart.entries) { p -> ActionRow(stringResource(p.title), stringResource(p.hint), p.icon) { nav.open(Route.Settings(p)) } }
            item {
                val report = remember { CrashLog.file(context).takeIf { it.exists() } }
                if (report != null) ActionRow(stringResource(R.string.crash_report), stringResource(R.string.crash_report_hint)) {
                    val text = runCatching { report.readText().take(60_000) }.getOrDefault("")
                    runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }
                }
            }
            item { HorizontalDivider(Modifier.padding(top = 16.dp)); ActionRow("AnRe " + BuildConfig.VERSION_NAME, stringResource(R.string.developer, DEVELOPER) + "\n" + stringResource(R.string.about)) { licenses = true } }
            item {
                ActionRow(stringResource(R.string.donate), stringResource(R.string.donate_hint)) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, DONATE_URL.toUri())) }
                }
            }
        }
    }
    if (licenses) Sheet({ licenses = false }) {
        val text = remember { context.assets.list("licenses").orEmpty().joinToString("\n\n———\n\n") { n -> context.assets.open("licenses/$n").bufferedReader().readText() } }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
            Text(stringResource(R.string.developer, DEVELOPER), Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.licenses)); Text(text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Один раздел «Опций». [find] — название настройки, к которой надо прокрутить. */
@Composable
fun SettingsPartScreen(part: SettingsPart, find: String = "") {
    val nav = LocalNav.current
    Screen(stringResource(part.title), nav::back) { m ->
        CompositionLocalProvider(LocalFound provides find.ifEmpty { null }) {
            // Обычный столбец, а не ленивый: искомая строка должна существовать, чтобы к ней можно было прокрутить.
            Column(m.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                when (part) {
                    SettingsPart.LOOK -> LookSettings()
                    SettingsPart.READING -> ReadingSettings()
                    SettingsPart.HABITS -> HabitSettings()
                    SettingsPart.CONTROLS -> ControlSettings()
                    SettingsPart.VOICE -> {
                        TtsSettings()
                        ActionRow(stringResource(R.string.dictionaries), stringResource(R.string.dictionaries_hint)) { nav.open(Route.Rules) }
                        ActionRow(stringResource(R.string.word_dictionaries), stringResource(R.string.word_dictionaries_short)) { nav.open(Route.Dictionaries) }
                    }
                    SettingsPart.BOOKS -> { FolderSettings(); MoonSettings() }
                    SettingsPart.NETWORK -> NetworkSettings()
                    SettingsPart.BACKUP -> {
                        BackupSettings()
                        Section(stringResource(R.string.sync)); SyncRows(LocalSettings.current)
                        ActionRow(stringResource(R.string.lan_devices), stringResource(R.string.lan_devices_hint)) { nav.open(Route.Lan) }
                    }
                    SettingsPart.PRIVACY -> PrivacySettings()
                    SettingsPart.UPDATES -> UpdateSettings()
                }
            }
        }
    }
}

@Composable
private fun LookSettings() {
    val context = LocalContext.current
    val app = context.app
    val s = LocalSettings.current
    fun set(f: (AppSettings) -> AppSettings) = app.update(f)
    var style by remember { mutableStateOf(false) }
    Choice(ThemeMode.entries, { it == s.themeMode }, { stringResource(when (it) { ThemeMode.SYSTEM -> R.string.mode_system; ThemeMode.LIGHT -> R.string.mode_light; ThemeMode.DARK -> R.string.mode_dark }) }) { v -> set { it.copy(themeMode = v) } }
    SwitchRow(stringResource(R.string.eink), s.eink, stringResource(R.string.eink_hint)) { v -> set { it.copy(eink = v) } }
    SwitchRow(stringResource(R.string.cover_colors), s.coverColors, stringResource(R.string.cover_colors_hint), enabled = !s.eink) { v -> set { it.copy(coverColors = v) } }
    ActionRow(stringResource(R.string.page_style), stringResource(R.string.page_style_hint)) { style = true }
    SwitchRow(stringResource(R.string.schedule), s.schedule, stringResource(R.string.schedule_hint, clock(s.nightFrom), clock(s.dayFrom))) { v -> set { it.copy(schedule = v, night = false) } }
    SwitchRow(stringResource(R.string.evening_mode), s.evening, stringResource(R.string.evening_mode_hint, clock(s.nightFrom)), enabled = !s.eink) { v -> set { it.copy(evening = v) } }
    if (s.evening) SliderRow(stringResource(R.string.evening_strength), s.eveningStrength, 0.2f..1f, percent(s.eveningStrength)) { v -> set { it.copy(eveningStrength = v) } }
    if (s.schedule || s.evening) {
        SliderRow(stringResource(R.string.night_from), s.nightFrom.toFloat(), 0f..1425f, clock(s.nightFrom)) { v -> set { it.copy(nightFrom = Math.round(v / 15) * 15) } }
        SliderRow(stringResource(R.string.day_from), s.dayFrom.toFloat(), 0f..1425f, clock(s.dayFrom)) { v -> set { it.copy(dayFrom = Math.round(v / 15) * 15) } }
    }
    Caption(stringResource(R.string.night_theme))
    ThemePicker(s.nightTheme) { v -> set { it.copy(nightTheme = v) } }
    if (Build.VERSION.SDK_INT >= 33) ActionRow(stringResource(R.string.app_language), stringResource(R.string.app_language_hint)) {
        runCatching { context.startActivity(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, "package:${context.packageName}".toUri())) }
    }
    if (style) Sheet({ style = false }) {
        StyleSample(s.pageTheme(s.theme), s.type)
        Column(Modifier.verticalScroll(rememberScrollState())) { StyleEditor(s.theme, s.type, { v -> set { it.copy(theme = v) } }, { v -> set { it.copy(type = v) } }) }
    }
}

@Composable
private fun ReadingSettings() {
    val app = LocalContext.current.app
    val s = LocalSettings.current
    fun set(f: (AppSettings) -> AppSettings) = app.update(f)
    Choice(ReadMode.entries, { it == s.mode }, { stringResource(if (it == ReadMode.PAGES) R.string.mode_pages else R.string.mode_scroll) }) { v -> set { it.copy(mode = v) } }
    Caption(stringResource(R.string.turn_animation))
    Choice(TurnStyle.entries, { it == s.turn }, { stringResource(when (it) { TurnStyle.NONE -> R.string.turn_none; TurnStyle.SLIDE -> R.string.turn_slide; TurnStyle.PAPER -> R.string.turn_paper }) }) { v -> set { it.copy(turn = v) } }
    SwitchRow(stringResource(R.string.two_pages), s.twoPages) { v -> set { it.copy(twoPages = v) } }
    SwitchRow(stringResource(R.string.focus_paragraph), s.focusParagraph) { v -> set { it.copy(focusParagraph = v) } }
    SwitchRow(stringResource(R.string.recap_setting), s.recap, stringResource(R.string.recap_setting_hint)) { v -> set { it.copy(recap = v) } }
    SwitchRow(stringResource(R.string.keep_screen), s.keepScreenOn, stringResource(R.string.keep_screen_hint)) { v -> set { it.copy(keepScreenOn = v) } }
    Caption(stringResource(R.string.orientation))
    Choice(ScreenOrientation.entries, { it == s.orientation }, { stringResource(when (it) { ScreenOrientation.AUTO -> R.string.mode_system; ScreenOrientation.PORTRAIT -> R.string.portrait; ScreenOrientation.LANDSCAPE -> R.string.landscape; ScreenOrientation.REVERSE -> R.string.reverse }) }) { v -> set { it.copy(orientation = v) } }
    SwitchRow(stringResource(R.string.own_brightness), s.brightness >= 0) { v -> set { it.copy(brightness = if (v) 0.5f else -1f) } }
    if (s.brightness >= 0) SliderRow(stringResource(R.string.brightness), s.brightness, 0.01f..1f, percent(s.brightness)) { v -> set { it.copy(brightness = v) } }
    SliderRow(stringResource(R.string.extra_dim), s.dim, 0f..0.8f, percent(s.dim)) { v -> set { it.copy(dim = v) } }
    Caption(stringResource(R.string.status_line))
    Choice(StatusItem.entries, { it in s.statusLine }, { stringResource(when (it) { StatusItem.CLOCK -> R.string.st_clock; StatusItem.BATTERY -> R.string.st_battery; StatusItem.CHAPTER -> R.string.st_chapter; StatusItem.PERCENT -> R.string.st_percent; StatusItem.TIME_LEFT -> R.string.st_left }) }) { v -> set { it.copy(statusLine = if (v in it.statusLine) it.statusLine - v else it.statusLine + v) } }
}

@Composable
private fun ControlSettings() {
    val app = LocalContext.current.app
    val s = LocalSettings.current
    fun set(f: (AppSettings) -> AppSettings) = app.update(f)
    Zones(s)
    SwitchRow(stringResource(R.string.volume_keys), s.volumeKeys) { v -> set { it.copy(volumeKeys = v) } }
    SwitchRow(stringResource(R.string.swipe_brightness), s.swipeBrightness) { v -> set { it.copy(swipeBrightness = v) } }
    SwitchRow(stringResource(R.string.swipe_font), s.swipeFont) { v -> set { it.copy(swipeFont = v) } }
    Caption(stringResource(R.string.double_tap))
    Choice(listOf(TapAction.NONE, TapAction.THEME, TapAction.BOOKMARK, TapAction.CONTENTS, TapAction.SPEAK), { it == s.doubleTap }, { stringResource(actionLabel(it)) }) { v -> set { it.copy(doubleTap = v) } }
}

@Composable
private fun FolderSettings() {
    val context = LocalContext.current
    val app = context.app
    val s = LocalSettings.current
    fun set(f: (AppSettings) -> AppSettings) = app.update(f)
    val nav = LocalNav.current
    var addCloud by remember { mutableStateOf(false) }
    val scan by app.library.scan.collectAsState()
    val scanning = scan?.running == true
    val broken by app.broken.collectAsState(0)
    var leaving by remember { mutableStateOf<Pair<String, List<Book>>?>(null) }
    fun leave(f: String) { runCatching { context.contentResolver.releasePersistableUriPermission(f.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }; set { it.copy(folders = it.folders - f) } }
    val pickFolder = rememberFolderPicker()
    Section(stringResource(R.string.folders))
    s.folders.forEach { f ->
        Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(f.toUri().lastPathSegment.orEmpty(), Modifier.weight(1f))
            IconAction(Icons.Default.Delete, R.string.remove) { app.scope.launch { val left = app.library.waitingIn(f); if (left.isEmpty()) leave(f) else leaving = f to left } }
        }
    }
    s.clouds.forEach { c ->
        Row(Modifier.padding(start = 20.dp, end = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Icon(Icons.Default.Cloud, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(c.title.ifBlank { c.link }, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            // Скачанные книги уже в библиотеке и никуда не денутся.
            IconAction(Icons.Default.Delete, R.string.remove) { app.scope.launch { app.cloud.forget(c.link) }; set { it.copy(clouds = it.clouds - c) } }
        }
    }
    FlowRow(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
        OutlinedButton(pickFolder, enabled = !scanning) { Text(stringResource(R.string.add_whole_folder)) }
        OutlinedButton({ addCloud = true }, enabled = !scanning) { Text(stringResource(R.string.cloud_add)) }
        if (s.folders.isNotEmpty() || s.clouds.isNotEmpty()) Button({ app.scan(s.folders.map { it.toUri() }, s.clouds.map { it.link }) }, enabled = !scanning) { Text(stringResource(R.string.scan)) }
    }
    ScanBar()
    if (broken > 0) Hint(stringResource(R.string.broken_books, broken), Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
    SwitchRow(stringResource(R.string.keep_copies), s.keepCopies, stringResource(R.string.keep_copies_hint)) { v -> set { it.copy(keepCopies = v) }; if (v) app.prepare() }
    Section(stringResource(R.string.fanfiction))
    SwitchRow(stringResource(R.string.auto_fandom), s.autoFandom, stringResource(R.string.auto_fandom_hint)) { v -> set { it.copy(autoFandom = v) } }
    ActionRow(stringResource(R.string.fandoms), stringResource(R.string.fandoms_hint)) { nav.open(Route.Fandoms) }
    leaving?.let { (f, books) ->
        ConfirmDialog(stringResource(R.string.leave_folder), stringResource(R.string.leave_folder_hint, books.size), stringResource(R.string.remove), { leaving = null }) {
            app.scope.launch { books.forEach { app.library.delete(it.id) }; leave(f) }
        }
    }
    if (addCloud) CloudDialog { addCloud = false }
}

@Composable
private fun NetworkSettings() {
    val app = LocalContext.current.app
    val s = LocalSettings.current
    fun set(f: (AppSettings) -> AppSettings) = app.update(f)
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    SwitchRow(stringResource(R.string.allow_network), s.network, stringResource(R.string.network_hint)) { v -> set { it.copy(network = v) } }
    SwitchRow(stringResource(R.string.background_checks), s.backgroundChecks, stringResource(R.string.background_hint), enabled = s.network) { v ->
        set { it.copy(backgroundChecks = v) }
        if (v && Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    if (s.network && s.backgroundChecks) {
        SwitchRow(stringResource(R.string.wifi_only), s.wifiOnly) { v -> set { it.copy(wifiOnly = v) } }
        Choice(listOf(3, 6, 12, 24), { it == s.checkHours }, { stringResource(R.string.every_hours, it) }) { v -> set { it.copy(checkHours = v) } }
    }
    SwitchRow(stringResource(R.string.author_today_tab), s.authorTodayTab, stringResource(R.string.author_today_tab_hint)) { v -> set { it.copy(authorTodayTab = v) } }
    val snackbar = LocalSnackbar.current
    val done = stringResource(R.string.sites_forgotten)
    ActionRow(stringResource(R.string.sites_forget), stringResource(R.string.sites_forget_hint)) {
        app.sources.forgetSites()
        // WebView на устройстве может не быть вовсе.
        runCatching { android.webkit.CookieManager.getInstance().removeAllCookies(null); android.webkit.WebStorage.getInstance().deleteAllData() }
        app.scope.launch { snackbar.showSnackbar(done) }
    }
}

@Composable
private fun BackupSettings() {
    val context = LocalContext.current
    val app = context.app
    val s = LocalSettings.current
    val snackbar = LocalSnackbar.current
    fun say(t: String) { app.scope.launch { snackbar.showSnackbar(t) } }
    var exporting by remember { mutableStateOf(true) }
    var restoring by remember { mutableStateOf<Uri?>(null) }
    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) app.scope.launch { say(try { app.backup.export(uri, exporting); context.getString(R.string.backup_saved) } catch (e: CancellationException) { throw e } catch (e: Exception) { context.getString(R.string.backup_failed) }) }
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { restoring = it }
    Hint(stringResource(R.string.backup_hint), Modifier.padding(horizontal = 20.dp))
    fun name(kind: String) = "AnRe-$kind-${java.time.LocalDate.now()}.zip"
    ActionRow(stringResource(R.string.backup_full), stringResource(R.string.backup_full_hint)) { exporting = true; saveBackup.launch(name("full")) }
    ActionRow(stringResource(R.string.backup_marks), stringResource(R.string.backup_marks_hint)) { exporting = false; saveBackup.launch(name("notes")) }
    AutoBackup(s)
    ActionRow(stringResource(R.string.restore), stringResource(R.string.restore_hint)) { openBackup.launch(arrayOf("application/zip", "application/octet-stream")) }
    restoring?.let { uri ->
        var withSettings by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { restoring = null }, title = { Text(stringResource(R.string.restore)) },
            text = { Column { Text(stringResource(R.string.restore_text)); Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.restore_settings), Modifier.weight(1f)); Switch(withSettings, { withSettings = it }) } } },
            confirmButton = {
                TextButton({
                    restoring = null
                    app.scope.launch {
                        say(try { app.backup.restore(uri, withSettings).let { context.getString(R.string.restored, it.books, it.updated, it.notes, it.skipped) } }
                        catch (e: BookException) { context.getString(errorLabel(e.error)) } catch (e: CancellationException) { throw e } catch (e: Exception) { context.getString(R.string.error_damaged) })
                    }
                }) { Text(stringResource(R.string.restore)) }
            },
            dismissButton = { TextButton({ restoring = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun PrivacySettings() {
    val context = LocalContext.current
    val app = context.app
    val s = LocalSettings.current
    fun set(f: (AppSettings) -> AppSettings) = app.update(f)
    var clearing by remember { mutableStateOf(false) }
    val secure = remember { context.getSystemService(KeyguardManager::class.java).isDeviceSecure }
    SwitchRow(stringResource(R.string.lock_library), s.lock, stringResource(if (secure) R.string.lock_hint else R.string.lock_unavailable), enabled = secure || s.lock) { v -> set { it.copy(lock = v) } }
    SwitchRow(stringResource(R.string.keep_stats), s.stats, stringResource(R.string.keep_stats_hint)) { v -> set { it.copy(stats = v) } }
    ActionRow(stringResource(R.string.clear_stats)) { clearing = true }
    SliderRow(stringResource(R.string.goal_minutes), s.goalMinutes.toFloat(), 5f..240f, s.goalMinutes.toString()) { v -> set { it.copy(goalMinutes = Math.round(v / 5) * 5) } }
    SliderRow(stringResource(R.string.goal_books), s.goalBooks.toFloat(), 1f..200f, s.goalBooks.toString()) { v -> set { it.copy(goalBooks = v.toInt()) } }
    if (clearing) ConfirmDialog(stringResource(R.string.clear_stats), stringResource(R.string.clear_stats_hint), stringResource(R.string.delete), { clearing = false }) { app.scope.launch { app.dao.clearSessions(); app.settings.updateData { it.copy(people = emptySet()) } } }
}

/** Выбор папки для автокопии. Первая копия делается сразу, чтобы было видно, что всё работает. */
@Composable
fun rememberBackupFolder(make: () -> Unit = { }): (Uri?) -> Unit {
    val context = LocalContext.current
    val app = context.app
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) app.scope.launch {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            app.settings.updateData { it.copy(backupFolder = uri.toString(), backupFailed = false) }
            make()
        }
    }
    return { from -> runCatching { pick.launch(from) } }
}

/** Копия сама собой: читатель выбирает папку один раз. */
@Composable
private fun AutoBackup(s: AppSettings) {
    val app = LocalContext.current.app
    var busy by remember { mutableStateOf(false) }
    fun make() { busy = true; app.scope.launch { try { app.backup.auto() } finally { busy = false } } }
    val pick = rememberBackupFolder(::make)
    val on = s.backupFolder.isNotEmpty()
    SwitchRow(stringResource(R.string.auto_backup), on, stringResource(R.string.auto_backup_hint)) { v ->
        if (v) pick(null) else app.update { it.copy(backupFolder = "", backupFailed = false) }
    }
    if (!on) return
    val state = when {
        busy -> stringResource(R.string.auto_backup_busy)
        s.backupFailed -> stringResource(R.string.auto_backup_failed)
        s.backupAt > 0 -> stringResource(R.string.auto_backup_last, date(s.backupAt))
        else -> ""
    }
    Text(
        listOf(s.backupFolder.toUri().lastPathSegment.orEmpty().substringAfterLast(':'), state).filter { it.isNotBlank() }.joinToString("\n"),
        Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
        color = if (s.backupFailed && !busy) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Choice(listOf(1, 7, 30), { it == s.backupDays }, { stringResource(when (it) { 1 -> R.string.every_day; 7 -> R.string.every_week; else -> R.string.every_month }) }) { v -> app.update { it.copy(backupDays = v) } }
    SwitchRow(stringResource(R.string.auto_backup_books), s.backupBooks, stringResource(R.string.auto_backup_books_hint)) { v -> app.update { it.copy(backupBooks = v) } }
    SliderRow(stringResource(R.string.auto_backup_keep), s.backupKeep.toFloat(), 1f..20f, s.backupKeep.toString()) { v -> app.update { it.copy(backupKeep = v.toInt()) } }
    FlowRow(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp)) {
        OutlinedButton({ make() }, enabled = !busy) { Text(stringResource(R.string.auto_backup_now)) }
        TextButton({ pick(s.backupFolder.toUri()) }) { Text(stringResource(R.string.other_folder)) }
    }
}

/** Обмен между своими устройствами через файл в облаке. */
@Composable
private fun SyncRows(s: AppSettings) {
    val app = LocalContext.current.app
    var busy by remember { mutableStateOf(false) }
    var foreign by remember { mutableStateOf(false) }
    fun work(block: suspend () -> Unit) { busy = true; app.scope.launch { try { block() } finally { busy = false } } }
    fun connect(uri: Uri?) {
        if (uri != null) work { foreign = try { app.sync.connect(uri); false } catch (e: BookException) { true } catch (e: java.io.IOException) { true } catch (e: SecurityException) { true } }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { connect(it) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { connect(it) }
    Hint(stringResource(R.string.sync_hint), Modifier.padding(horizontal = 20.dp))
    val state = when {
        busy -> stringResource(R.string.sync_busy)
        foreign || s.syncProblem == "FOREIGN" -> stringResource(R.string.sync_foreign)
        s.syncProblem == "ACCESS" -> stringResource(R.string.sync_access)
        s.syncProblem.isNotEmpty() -> stringResource(R.string.sync_failed)
        s.syncFile.isNotEmpty() && s.syncAt > 0 -> stringResource(R.string.sync_last, date(s.syncAt))
        else -> ""
    }
    if (state.isNotEmpty()) Text(
        state, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
        color = if (!busy && (foreign || s.syncProblem.isNotEmpty())) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (s.syncFile.isEmpty() || s.syncProblem == "ACCESS") {
        ActionRow(stringResource(R.string.sync_create), stringResource(R.string.sync_create_hint)) { runCatching { create.launch("AnRe-sync.anre") } }
        ActionRow(stringResource(R.string.sync_open), stringResource(R.string.sync_open_hint)) { runCatching { open.launch(arrayOf("*/*")) } }
    }
    if (s.syncFile.isNotEmpty()) FlowRow(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp)) {
        OutlinedButton({ work { app.sync.run() } }, enabled = !busy) { Text(stringResource(R.string.sync_now)) }
        TextButton({ app.update { it.copy(syncFile = "", syncProblem = "", syncAt = 0) } }) { Text(stringResource(R.string.sync_off)) }
    }
}

private const val DEVELOPER = "Andrei Pilinoha"
private const val DONATE_URL = "https://boosty.to/pilangard/donate"

// --- Словари ---

@Composable
fun RulesScreen() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val rules by app.dao.rules().collectAsState(emptyList())
    var kind by remember { mutableStateOf(RuleKind.DISPLAY) }
    var editing by remember { mutableStateOf<Rule?>(null) }
    var pasting by remember { mutableStateOf(false) }
    Screen(stringResource(R.string.dictionaries), nav::back, actions = {
        TextButton({ pasting = true }) { Text(stringResource(R.string.paste_list)) }
        IconAction(Icons.Default.Add, R.string.add) { editing = Rule(UUID.randomUUID().toString(), kind, "", "") }
    }) { m ->
        LazyColumn(m) {
            item { Choice(RuleKind.entries, { it == kind }, { stringResource(if (it == RuleKind.DISPLAY) R.string.rules_display else R.string.rules_speech) }) { kind = it }; Hint(stringResource(R.string.rules_hint), Modifier.padding(20.dp)) }
            rules.filter { it.kind == kind }.groupBy { it.fandom }.toSortedMap().forEach { (fandom, list) ->
                item { Section(fandom.ifBlank { stringResource(R.string.all_books) }) { val on = list.any { it.enabled }; Switch(on, { v -> app.scope.launch { list.forEach { app.dao.save(it.copy(enabled = v)) } } }) } }
                items(list, key = { it.id }) { r ->
                    Row(Modifier.clickable { editing = r }.padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${r.from} → ${r.to}", Modifier.weight(1f))
                        Switch(r.enabled, { v -> app.scope.launch { app.dao.save(r.copy(enabled = v)) } })
                        IconAction(Icons.Default.Delete, R.string.delete) { app.scope.launch { app.dao.deleteRule(r.id) } }
                    }
                }
            }
        }
    }
    editing?.let { r -> RuleDialog(r, { editing = null }) { app.scope.launch { app.dao.save(it) } } }
    if (pasting) InputDialog(stringResource(R.string.paste_list), label = stringResource(R.string.paste_hint), lines = 6, onDismiss = { pasting = false }) { t ->
        app.scope.launch { Replacer.parseRules(t).forEach { app.dao.save(Rule(UUID.randomUUID().toString(), kind, it.from, it.to)) } }
    }
}

@Composable
fun RuleDialog(rule: Rule, onClose: () -> Unit, onSave: (Rule) -> Unit) {
    var r by remember { mutableStateOf(rule) }
    AlertDialog(
        onDismissRequest = onClose, title = { Text(stringResource(R.string.replacement)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(r.from, { r = r.copy(from = it) }, label = { Text(stringResource(R.string.replace_from)) }, singleLine = true)
                OutlinedTextField(r.to, { r = r.copy(to = it) }, label = { Text(stringResource(R.string.replace_to)) }, singleLine = true)
                OutlinedTextField(r.fandom, { r = r.copy(fandom = it) }, label = { Text(stringResource(R.string.fandom_or_all)) }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.inflect), Modifier.weight(1f)); Switch(r.inflect, { r = r.copy(inflect = it) }) }
                Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.case_sensitive), Modifier.weight(1f)); Switch(r.caseSensitive, { r = r.copy(caseSensitive = it) }) }
                if (r.from.isNotBlank() && r.inflect) {
                    val sample = listOf("", "а", "у", "ом").joinToString(", ") { r.from.trim() + it }
                    Hint("$sample → " + Replacer(listOf(ReplaceRule(r.from, r.to, r.caseSensitive, true))).apply(sample).text)
                }
            }
        },
        confirmButton = { TextButton({ onSave(r.copy(from = r.from.trim(), to = r.to.trim(), fandom = r.fandom.trim())); onClose() }, enabled = r.from.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
    )
}
