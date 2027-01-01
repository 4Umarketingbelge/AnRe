package app.anre.reader

import app.anre.ui.ActionRow
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Forest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import app.anre.R
import app.anre.app
import app.anre.core.Anchor
import app.anre.core.AuthorTools
import app.anre.core.CleanRule
import app.anre.core.Cleaner
import app.anre.core.Query
import app.anre.core.Repeat
import app.anre.core.TextVolume
import app.anre.core.sentences
import app.anre.data.Book
import app.anre.data.BookFiles
import app.anre.data.ContentHit
import app.anre.data.Note
import app.anre.data.NoteKind
import app.anre.data.PageTheme
import app.anre.data.Rule
import app.anre.data.RuleKind
import app.anre.tts.Speech
import app.anre.tts.TtsService
import app.anre.ui.Choice
import app.anre.ui.Hint
import app.anre.ui.IconAction
import app.anre.ui.LocalSettings
import app.anre.ui.RuleDialog
import app.anre.ui.Section
import app.anre.ui.SliderRow
import app.anre.ui.StyleEditor
import app.anre.ui.SwitchRow
import app.anre.ui.TtsSettings
import app.anre.ui.exportNotes
import app.anre.ui.percent
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.Color
import app.anre.core.ReadingStats
import app.anre.core.SessionInfo
import app.anre.ui.SaveAudio
import app.anre.ui.DictionaryPanel
import app.anre.ui.brief
import app.anre.ui.ListenPanel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { Column(Modifier.navigationBarsPadding()) { content() } }
}

@Composable
fun Panels(panel: Panel, model: ReaderModel, notes: List<Note>, theme: PageTheme, who: String?, previous: Book?, recorded: Boolean, onClose: () -> Unit, onPanel: (Panel) -> Unit) {
    val app = LocalContext.current.app
    val s = LocalSettings.current
    when (panel) {
        Panel.NONE, Panel.SWITCH -> {}
        Panel.RECAP -> Sheet(onClose) { RecapPanel(model, notes, onClose) }
        Panel.BEFORE -> if (previous != null) Sheet(onClose) { BeforePanel(previous, onClose) }
        Panel.LISTEN -> Sheet(onClose) { ListenPanel(model, onClose) }
        Panel.PAIR -> PairPanel(model, onClose)
        Panel.SOUND -> Sheet(onClose) { Column(Modifier.verticalScroll(rememberScrollState())) { SoundPanel() } }
        Panel.MORE -> Sheet(onClose) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                ActionRow(stringResource(R.string.pair_title), stringResource(R.string.more_pair), Icons.Default.Translate) { onPanel(Panel.PAIR) }
                ActionRow(stringResource(R.string.sounds), stringResource(R.string.more_sounds), Icons.Default.Forest) { onPanel(Panel.SOUND) }
                if (recorded) ActionRow(stringResource(R.string.listen_record), stringResource(R.string.more_listen), Icons.Default.Headphones) { onPanel(Panel.LISTEN) }
                ActionRow(stringResource(R.string.recap_title), stringResource(R.string.more_recap), Icons.Default.History) { onPanel(Panel.RECAP) }
                if (previous != null) ActionRow(stringResource(R.string.before_title), stringResource(R.string.more_before), Icons.Default.SkipPrevious) { onPanel(Panel.BEFORE) }
                ActionRow(stringResource(R.string.author_mode), stringResource(R.string.more_author), Icons.Default.EditNote) { onPanel(Panel.AUTHOR) }
            }
        }
        Panel.CAST -> Sheet(onClose) { CastPanel(model, who, onClose) }
        Panel.CONTENTS -> Sheet(onClose) { Contents(model, notes, onClose) }
        Panel.STYLE -> StylePanel(model, theme, onClose, onPanel)
        Panel.SEARCH -> Sheet(onClose) { SearchPanel(model, onClose) }
        Panel.SPEECH -> Sheet(onClose) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                Button({ model.speak(model.position); onClose() }, Modifier.padding(20.dp)) { Text(stringResource(R.string.read_from_here)) }
                val tome = model.volume(model.position.chapter)
                SaveAudio(tome.book, model.local(model.position).chapter)
                TtsSettings()
            }
        }
        Panel.AUTO -> Sheet(onClose) {
            val own by produceState(0) { value = ReadingStats.wordsPerMinute(app.sessions.first().map { SessionInfo(it.bookId, it.start, it.durationMs, it.words) }) }
            SwitchRow(stringResource(R.string.rhythm), s.rhythm, stringResource(R.string.rhythm_hint)) { on -> app.update { it.copy(rhythm = on) } }
            if (s.rhythm) SliderRow(stringResource(R.string.speed), s.pace, 0.4f..3f, stringResource(R.string.wpm, ((if (own > 0) own else ReadingStats.DEFAULT_WPM) * s.pace).toInt())) { v -> app.update { it.copy(pace = v) } }
            else SliderRow(stringResource(R.string.speed), s.autoScroll, 5f..150f, s.autoScroll.toInt().toString()) { v -> app.update { it.copy(autoScroll = v) } }
            Hint(stringResource(R.string.auto_scroll_hint), Modifier.padding(horizontal = 20.dp))
            Button(onClose, Modifier.padding(20.dp)) { Text(stringResource(R.string.start)) }
        }
        Panel.AUTHOR -> Sheet(onClose) { AuthorPanel(model, notes, onClose) }
        Panel.CLEAN -> Sheet(onClose) { CleanPanel(model, onClose) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Contents(model: ReaderModel, notes: List<Note>, onClose: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    TabRow(tab, containerColor = Color.Transparent) {
        Tab(tab == 0, { tab = 0 }, text = { Text(stringResource(R.string.contents)) })
        Tab(tab == 1, { tab = 1 }, text = { Text(stringResource(R.string.notes)) })
        Tab(tab == 2, { tab = 2 }, text = { Text(stringResource(R.string.map)) })
    }
    if (tab == 0) {
        val here = model.position.chapter
        LazyColumn(Modifier.fillMaxHeight(0.85f), rememberLazyListState((here - 3).coerceAtLeast(0))) {
            itemsIndexed(model.index.chapters) { i, c ->
                if (model.joined) model.volumes.firstOrNull { it.first == i }?.let { VolumeTitle(it, Modifier.padding(horizontal = 20.dp)) }
                Row(
                    Modifier.fillMaxWidth().clickable { model.go(Anchor(i)); onClose() }.padding(start = (20 + 16 * c.level.coerceAtMost(4)).dp, end = 20.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        c.title.ifBlank { stringResource(R.string.chapter_n, i + 1) }, Modifier.weight(1f),
                        fontWeight = if (i == here) FontWeight.Bold else null, color = if (i == here) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    if (model.volume(i).let { v -> v.book.firstNewChapter?.let { i - v.first >= it } } == true) Text("●", color = MaterialTheme.colorScheme.secondary)
                }
            }
        }
    } else if (tab == 2) MapPanel(model, notes, Modifier.fillMaxHeight(0.85f), onClose)
    else NotesList(notes, Modifier.fillMaxHeight(0.85f), book = { null }, export = { notes.mapNotNull { n -> model.volumeOf(n.bookId)?.let { it.book to model.stored(n) } } }, stored = model::stored) { n ->
        if (!n.detached) { model.go(Anchor(n.chapter, n.block, n.start)); onClose() }
    }
}

/** Список заметок: общий для книги и для всей библиотеки. */
@Composable
fun NotesList(notes: List<Note>, modifier: Modifier = Modifier, book: (Note) -> Book?, export: () -> List<Pair<Book, Note>>, stored: (Note) -> Note = { it }, onOpen: (Note) -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf<NoteKind?>(null) }
    var editing by remember { mutableStateOf<Note?>(null) }
    val shown = notes.filter { (kind == null || it.kind == kind) && (query.isBlank() || it.quote.contains(query, true) || it.comment.contains(query, true)) }
    LazyColumn(modifier.fillMaxWidth()) {
        item {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(query, { query = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text(stringResource(R.string.search_notes)) })
                IconAction(Icons.Default.Share, R.string.export, enabled = shown.isNotEmpty()) {
                    val ids = shown.map { it.id }.toSet()
                    exportNotes(context, export().filter { it.second.id in ids })
                }
            }
            Choice(listOf(null) + NoteKind.entries, { it == kind }, { stringResource(kindLabel(it)) }) { kind = it }
        }
        if (shown.isEmpty()) item { Hint(stringResource(R.string.no_notes), Modifier.padding(20.dp)) }
        items(shown, key = { it.id }) { n ->
            Row(Modifier.fillMaxWidth().clickable { onOpen(n) }.padding(horizontal = 20.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.padding(top = 6.dp).size(10.dp).background(MARK_COLORS[n.color % MARK_COLORS.size], CircleShape))
                Column(Modifier.weight(1f)) {
                    book(n)?.let { Hint(it.title) }
                    if (n.detached) Text(stringResource(R.string.note_detached), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                    Text(n.quote.ifBlank { stringResource(kindLabel(n.kind)) }, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    if (n.comment.isNotBlank()) Text(n.comment, color = MaterialTheme.colorScheme.secondary)
                }
                IconAction(Icons.Default.EditNote, R.string.edit) { editing = n }
            }
        }
    }
    editing?.let { NoteDialog(it, stored) { editing = null } }
}

fun kindLabel(k: NoteKind?) = when (k) {
    null -> R.string.all
    NoteKind.BOOKMARK -> R.string.bookmarks
    NoteKind.HIGHLIGHT -> R.string.highlights
    NoteKind.ERROR -> R.string.remarks
    NoteKind.WORD -> R.string.words_saved
}

@Composable
private fun SearchPanel(model: ReaderModel, onClose: () -> Unit) {
    val app = LocalContext.current.app
    val s = LocalSettings.current
    var text by remember { mutableStateOf("") }
    val found = remember { mutableStateListOf<ContentHit>() }
    var running by remember { mutableStateOf(false) }
    LaunchedEffect(text, s.wordForms) {
        found.clear()
        if (text.trim().length < 2) return@LaunchedEffect
        running = true
        try { delay(350); model.find(Query(text, s.wordForms)).collect { if (found.size < 2000) found += it } } finally { running = false }
    }
    Column(Modifier.fillMaxHeight(0.9f)) {
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp), singleLine = true, label = { Text(stringResource(R.string.search_in_book)) })
        SwitchRow(stringResource(R.string.word_forms), s.wordForms, stringResource(R.string.word_forms_hint)) { on -> app.update { it.copy(wordForms = on) } }
        if (text.trim().length >= 2) Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Hint(stringResource(R.string.found, found.size) + if (running) " …" else "", Modifier.weight(1f))
            TextButton({ model.search = null; onClose() }) { Text(stringResource(R.string.clear_marks)) }
        }
        LazyColumn {
            items(found) { h ->
                Column(Modifier.fillMaxWidth().clickable { model.search = Query(text, s.wordForms); model.go(h.anchor); onClose() }.padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Hint(model.index.chapters[h.anchor.chapter].title + " · " + percent(model.progressAt(h.anchor.copy(block = 0, offset = 0))))
                    Snippet(h)
                }
            }
        }
    }
}

@Composable
fun Snippet(h: ContentHit) = Text(buildAnnotatedString {
    append(h.snippet)
    addStyle(SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary), h.match.first, h.match.last + 1)
}, maxLines = 3, overflow = TextOverflow.Ellipsis)

@Composable
private fun CleanPanel(model: ReaderModel, onClose: () -> Unit) {
    var rules by remember { mutableStateOf(model.prefs.clean) }
    // Предпросмотр: что именно исчезнет со всех страниц книги.
    val preview by produceState<List<Pair<CleanRule, String>>?>(null, rules) {
        value = null
        value = withContext(Dispatchers.IO) {
            model.index.chapters.indices.asSequence().flatMap { i ->
                val c = runCatching { model.read(i) }.getOrNull() ?: return@flatMap emptyList()
                Cleaner.hidden(c, rules).map { (b, r) -> r to c.blocks[b].text }
            }.toList()
        }
    }
    LazyColumn(Modifier.fillMaxHeight(0.9f)) {
        item { Section(stringResource(R.string.cleaning)); Hint(stringResource(R.string.cleaning_hint), Modifier.padding(horizontal = 20.dp)) }
        items(CleanRule.entries) { r -> SwitchRow(stringResource(cleanLabel(r)), r in rules) { on -> rules = if (on) rules + r else rules - r } }
        item {
            Button({ model.changePrefs(model.prefs.copy(clean = rules)); onClose() }, Modifier.padding(20.dp)) { Text(stringResource(R.string.apply)) }
            Section(stringResource(R.string.will_hide, preview?.size ?: 0))
        }
        items(preview.orEmpty().take(300)) { (r, t) ->
            Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { Hint(stringResource(cleanLabel(r))); Text(t.ifBlank { "—" }, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
    }
}

private fun cleanLabel(r: CleanRule) = when (r) {
    CleanRule.EMPTY_LINES -> R.string.clean_empty
    CleanRule.REPEATED_HEADINGS -> R.string.clean_headings
    CleanRule.LINKS -> R.string.clean_links
    CleanRule.ADS -> R.string.clean_ads
    CleanRule.TECHNICAL -> R.string.clean_technical
    CleanRule.TRANSLATOR_NOTES -> R.string.clean_translator
    CleanRule.READER_ADDRESS -> R.string.clean_reader
}

@Composable
private fun AuthorPanel(model: ReaderModel, notes: List<Note>, onClose: () -> Unit) {
    val context = LocalContext.current
    val c = model.position.chapter
    val data by produceState<Triple<TextVolume, TextVolume, List<Repeat>>?>(null) {
        value = withContext(Dispatchers.IO) {
            var all = TextVolume(0, 0, 0)
            model.index.chapters.indices.forEach { i -> runCatching { model.read(i) }.onSuccess { all += AuthorTools.volume(it) } }
            val here = try { model.raw(c) } catch (e: java.io.IOException) { return@withContext null }
            Triple(AuthorTools.volume(here), all, AuthorTools.repeats(here))
        }
    }
    val texts by produceState<List<String>>(emptyList()) { value = try { model.raw(c).blocks.map { it.text } } catch (e: java.io.IOException) { emptyList() } }
    LazyColumn(Modifier.fillMaxHeight(0.9f)) {
        val d = data ?: return@LazyColumn
        item {
            Section(stringResource(R.string.this_chapter)); VolumeRows(d.first)
            Section(stringResource(R.string.whole_book)); VolumeRows(d.second)
            val remarks = notes.filter { it.kind == NoteKind.ERROR }
            Section(stringResource(R.string.remarks) + ": ${remarks.size}")
            Hint(stringResource(R.string.remarks_hint), Modifier.padding(horizontal = 20.dp))
            OutlinedButton({ exportNotes(context, remarks.mapNotNull { n -> model.volumeOf(n.bookId)?.let { it.book to model.stored(n) } }) }, Modifier.padding(20.dp), enabled = remarks.isNotEmpty()) { Text(stringResource(R.string.export_remarks)) }
            Section(stringResource(R.string.repeats) + ": ${d.third.size}")
        }
        items(d.third) { r ->
            val t = texts.getOrNull(r.block) ?: return@items
            val from = maxOf(0, r.first.first - 30)
            val to = minOf(t.length, r.second.last + 30)
            Text(
                buildAnnotatedString {
                    append(t.substring(from, to))
                    for (x in listOf(r.first, r.second)) addStyle(SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error), x.first - from, x.last + 1 - from)
                },
                Modifier.fillMaxWidth().clickable { model.go(Anchor(c, r.block, r.first.first)); onClose() }.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun VolumeRows(v: TextVolume) = Column(Modifier.padding(horizontal = 20.dp)) {
    @Composable fun R2(label: Int, value: String) = Row { Text(stringResource(label), Modifier.weight(1f)); Text(value) }
    R2(R.string.words, "%,d".format(v.words))
    R2(R.string.chars, "%,d".format(v.chars))
    R2(R.string.chars_no_spaces, "%,d".format(v.charsNoSpaces))
    R2(R.string.author_sheets, "%.2f".format(v.authorSheets))
}

// --- Выделение ---

@Composable
fun SelectionBar(
    sel: Selection, model: ReaderModel, modifier: Modifier, onChange: (Selection) -> Unit, onClose: () -> Unit, onWho: (String) -> Unit, onEdit: (Note) -> Unit, onSpeak: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.app
    var rule by remember { mutableStateOf<Rule?>(null) }
    fun note(kind: NoteKind, color: Int) = Note(
        ReaderModel.newId(), model.volume(sel.block.chapter).book.id, kind, color, sel.block.chapter, sel.block.index, sel.rawStart, sel.rawEnd,
        sel.block.raw.text.substring(sel.rawStart, sel.rawEnd.coerceIn(sel.rawStart, sel.block.raw.text.length)), createdAt = System.currentTimeMillis(),
    )
    // Слово выделено — толкование сразу под ним, без лишних касаний.
    val off = LocalSettings.current.dictionariesOff
    var lookup by remember { mutableStateOf(false) }
    val found by produceState<app.anre.core.DictionaryEntry?>(null, sel.text, off) {
        value = null
        if (sel.text.length <= 60 && sel.text.count { it == ' ' } <= 2) value = app.dictionaries.find(sel.text, off).firstOrNull()?.second?.firstOrNull()
    }
    fun save(text: String) { val n = note(NoteKind.WORD, 1).copy(comment = text); app.scope.launch { app.dao.save(model.stored(n)) } }
    if (lookup) Sheet({ lookup = false }) { DictionaryPanel(sel.text) { _, text -> save(text); lookup = false; onClose() } }
    Surface(modifier.fillMaxWidth(), shadowElevation = 8.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.navigationBarsPadding().padding(8.dp)) {
            Text("«${sel.text}»", Modifier.padding(horizontal = 12.dp, vertical = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            found?.let { e ->
                Row(Modifier.fillMaxWidth().clickable { lookup = true }.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(brief(e), Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    TextButton({ save(brief(e)); onClose() }) { Text(stringResource(R.string.save_word)) }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                val label = stringResource(R.string.highlight)
                MARK_COLORS.forEachIndexed { i, c ->
                    Box(Modifier.size(48.dp).clip(CircleShape).clickable { app.scope.launch { app.dao.save(model.stored(note(NoteKind.HIGHLIGHT, i))) }; onClose() }.semantics { contentDescription = "$label ${i + 1}" }, Alignment.Center) {
                        Box(Modifier.size(26.dp).background(c, CircleShape))
                    }
                }
                IconAction(Icons.Default.UnfoldMore, R.string.expand) { onChange(expand(sel)) }
                IconAction(Icons.Default.Close, R.string.cancel, onClick = onClose)
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (sel.text.length <= 40) IconAction(Icons.Default.PersonSearch, R.string.who_is_this) { onWho(sel.text) }
                IconAction(Icons.Default.EditNote, R.string.comment) { onEdit(note(NoteKind.HIGHLIGHT, 0)); onClose() }
                IconAction(Icons.Default.Report, R.string.remark) { onEdit(note(NoteKind.ERROR, 4)); onClose() }
                IconAction(Icons.Default.ContentCopy, R.string.copy) {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("AnRe", sel.text)); onClose()
                }
                IconAction(Icons.Default.Share, R.string.share) { shareText(context, "«${sel.text}»\n${credit(model.volume(sel.block.chapter).book)}"); onClose() }
                IconAction(Icons.Default.FormatQuote, R.string.quote_card) { shareQuoteCard(context, model.volume(sel.block.chapter).book, sel.text); onClose() }
                IconAction(Icons.Default.FindReplace, R.string.replace_word) { rule = Rule(ReaderModel.newId(), RuleKind.DISPLAY, sel.block.raw.text.substring(sel.rawStart, sel.rawEnd), "", model.book.fandom) }
                IconAction(Icons.Default.Translate, R.string.dictionary) { lookup = true }
                IconAction(Icons.Default.Headphones, R.string.read_from_here, onClick = onSpeak)
            }
        }
    }
    rule?.let { r -> RuleDialog(r, { rule = null; onClose() }) { app.scope.launch { app.dao.save(it) } } }
}

/** Слово → предложение → абзац. */
private fun expand(s: Selection): Selection {
    val t = s.block.shown
    val inside = sentences(t).filter { it.last >= s.start && it.first < s.end }
    val a = inside.firstOrNull()?.first ?: 0
    val b = (inside.lastOrNull()?.last ?: t.lastIndex) + 1
    return if (a < s.start || b > s.end) s.copy(start = minOf(a, s.start), end = maxOf(b, s.end)) else s.copy(start = 0, end = t.length)
}

private fun credit(b: Book) = listOf(b.author, b.title).filter { it.isNotBlank() }.joinToString(", ")

fun shareText(context: Context, text: String) =
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

fun shareFile(context: Context, name: String, type: String, write: (File) -> Unit) {
    val f = File(File(context.cacheDir, "shared").apply { mkdirs() }, name)
    write(f)
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
    context.startActivity(
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = ClipData.newRawUri(null, uri) }, null,
        ),
    )
}

fun quoteCard(context: Context, book: Book, quote: String): Bitmap {
    val w = 1080
    val pad = 110f
    val serif = ResourcesCompat.getFont(context, R.font.ptserif_regular) ?: Typeface.SERIF
    val size = when { quote.length < 120 -> 64f; quote.length < 300 -> 50f; else -> 40f }
    fun layout(t: String, s: Float, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).run {
        typeface = serif; textSize = s; this.color = color
        StaticLayout.Builder.obtain(t, 0, t.length, this, (w - pad * 2).toInt()).setLineSpacing(0f, 1.3f).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
    }
    val q = layout("«${quote.take(1200)}»", size, 0xFFF4F0E6.toInt())
    val a = layout(credit(book), 34f, 0xFFE3BE78.toInt())
    val h = maxOf(w, (pad * 2 + q.height + 70 + a.height).toInt())
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        Canvas(b).apply {
            drawColor(0xFF1A1A22.toInt())
            drawRect(0f, 0f, 14f, h.toFloat(), Paint().apply { color = 0xFFA796D0.toInt() })
            translate(pad, (h - q.height - 70f - a.height) / 2)
            q.draw(this)
            translate(0f, q.height + 70f)
            a.draw(this)
        }
    }
}

private fun shareQuoteCard(context: Context, book: Book, quote: String) = shareFile(context, "quote.png", "image/png") { f ->
    f.outputStream().use { quoteCard(context, book, quote).compress(Bitmap.CompressFormat.PNG, 100, it) }
}

// --- Диалоги ---

@Composable
fun NoteDialog(note: Note, stored: (Note) -> Note = { it }, onClose: () -> Unit) {
    val app = LocalContext.current.app
    var text by remember { mutableStateOf(note.comment) }
    var color by remember { mutableIntStateOf(note.color) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(if (note.kind == NoteKind.ERROR) R.string.remark else R.string.comment)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (note.quote.isNotBlank()) Text("«${note.quote}»", maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                if (note.kind == NoteKind.ERROR) Choice(MARK_COLORS.indices.toList(), { it == color }, { stringResource(REMARK_KINDS[it]) }, Modifier) { color = it }
                else Row {
                    MARK_COLORS.forEachIndexed { i, c ->
                        Box(
                            Modifier.size(44.dp).clip(CircleShape).clickable { color = i }.then(if (i == color) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier),
                            Alignment.Center,
                        ) { Box(Modifier.size(26.dp).background(c, CircleShape)) }
                    }
                }
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 8, placeholder = { Text(stringResource(R.string.comment)) })
            }
        },
        confirmButton = { TextButton({ app.scope.launch { app.dao.save(stored(note).copy(comment = text.trim(), color = color)) }; onClose() }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton({ app.scope.launch { app.dao.deleteNote(note.id) }; onClose() }) { Text(stringResource(R.string.delete)) } },
    )
}

/** Категории замечаний соответствуют цветам [MARK_COLORS]. */
val REMARK_KINDS = listOf(R.string.remark_style, R.string.remark_logic, R.string.remark_fact, R.string.remark_other, R.string.remark_typo)

@Composable
fun FootnoteDialog(text: String, onClose: () -> Unit, onUrl: (String) -> Unit) {
    val url = text.startsWith("http://") || text.startsWith("https://")
    AlertDialog(
        onDismissRequest = onClose, title = { Text(stringResource(if (url) R.string.open_link else R.string.footnote)) },
        text = { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { Text(text) } },
        confirmButton = { TextButton({ if (url) onUrl(text); onClose() }) { Text(stringResource(if (url) R.string.open else R.string.close)) } },
        dismissButton = if (url) ({ TextButton(onClose) { Text(stringResource(R.string.cancel)) } }) else null,
    )
}

@Composable
fun TableDialog(rows: List<List<String>>, onClose: () -> Unit) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
    Surface(Modifier.fillMaxWidth().padding(12.dp), shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(12.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                rows.forEachIndexed { i, r ->
                    Row { r.forEach { Text(it, Modifier.width(150.dp).padding(8.dp), fontWeight = if (i == 0) FontWeight.Bold else null) } }
                    HorizontalDivider(Modifier.width((150 * rows.maxOf { it.size }).dp))
                }
            }
            TextButton(onClose, Modifier.align(Alignment.End)) { Text(stringResource(R.string.close)) }
        }
    }
}

@Composable
fun PictureDialog(file: File, onClose: () -> Unit) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
    val bmp by produceState<Bitmap?>(null, file) { value = withContext(Dispatchers.IO) { BookFiles.decode(file, 2000) } }
    var scale by remember { mutableStateOf(1f) }
    var shift by remember { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.fillMaxSize().clickable(onClick = onClose).pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ -> scale = (scale * zoom).coerceIn(1f, 6f); shift = if (scale == 1f) Offset.Zero else shift + pan }
        }, Alignment.Center,
    ) { bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = shift.x; translationY = shift.y }) } }
}

@Composable
fun SpeechBar(sp: Speech, modifier: Modifier) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Surface(modifier.navigationBarsPadding().padding(bottom = 30.dp), shape = CircleShape, shadowElevation = 6.dp, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.Default.SkipPrevious, R.string.previous) { TtsService.previous(context) }
            IconAction(if (sp.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (sp.playing) R.string.pause else R.string.play) { TtsService.toggle(context) }
            IconAction(Icons.Default.SkipNext, R.string.next) { TtsService.next(context) }
            Box {
                IconAction(Icons.Default.Bedtime, R.string.sleep_timer, tint = if (sp.sleepAt != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    listOf(0, 10, 20, 30, 45, 60).forEach { m ->
                        DropdownMenuItem({ Text(if (m == 0) stringResource(R.string.off) else stringResource(R.string.minutes, m)) }, { menu = false; TtsService.sleep(context, m) })
                    }
                }
            }
            IconAction(Icons.Default.Close, R.string.stop) { TtsService.stop(context) }
            Spacer(Modifier.width(4.dp))
        }
    }
}

@Composable
fun FinishDialog(book: Book, onClose: () -> Unit, onExit: () -> Unit, onOpenBook: (String) -> Unit) = Dialog(onClose) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            EndOfBook(book, onOpenBook, onDone = onExit)
            TextButton(onClose, Modifier.padding(bottom = 12.dp)) { Text(stringResource(R.string.keep_reading)) }
        }
    }
}
