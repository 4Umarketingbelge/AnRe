package app.anre.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.data.*
import app.anre.reader.ReaderModel
import app.anre.reader.Sheet
import app.anre.tts.Listening
import app.anre.tts.PlayerService
import kotlinx.coroutines.launch

fun clock(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

/** Выбор своих записей: отдельные файлы или папка с книгами. */
@Composable
fun rememberAudioPickers(): Pair<() -> Unit, () -> Unit> {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val snackbar = LocalSnackbar.current
    fun add(block: suspend () -> AudioAdded) {
        nav.open(Route.Audio)
        app.scope.launch {
            val r = block()
            snackbar.showSnackbar(
                if (r.tooMany) context.getString(R.string.audio_many)
                else listOfNotNull(
                    if (r.added > 0) context.getString(R.string.audio_added, r.added) else null, if (r.known > 0) context.getString(R.string.already_have, r.known) else null,
                    if (r.failed > 0) context.getString(R.string.audio_unread, r.failed) else null,
                ).joinToString(". ").ifEmpty { context.getString(R.string.audio_nothing) },
            )
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l: List<Uri> -> if (l.isNotEmpty()) add { app.audiobooks.addFiles(l) } }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) add { app.audiobooks.addFolder(u) } }
    return Pair({ runCatching { files.launch(arrayOf("audio/*", "application/octet-stream", "application/mp4", "video/mp4")) } }, { runCatching { folder.launch(null) } })
}

@Composable
fun AudiobooksScreen() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val list by app.dao.audio().collectAsState(null)
    val adding by app.audiobooks.adding.collectAsState()
    val (files, folder) = rememberAudioPickers()
    Screen(stringResource(R.string.audiobooks), nav::back, actions = {
        IconAction(Icons.Default.CreateNewFolder, R.string.audio_folder, onClick = folder)
        IconAction(Icons.Default.Add, R.string.audio_files, onClick = files)
    }) { m ->
        val items = list ?: return@Screen
        LazyColumn(m, contentPadding = PaddingValues(bottom = 24.dp)) {
            adding?.let { (n, of) -> item { Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) { Hint(stringResource(R.string.audio_reading, n, of)); LinearProgressIndicator({ n.toFloat() / of.coerceAtLeast(1) }, Modifier.fillMaxWidth()) } } }
            if (items.isEmpty() && adding == null) item {
                Empty(stringResource(R.string.audio_empty), stringResource(R.string.audio_empty_hint)) {
                    Button(folder) { Text(stringResource(R.string.audio_folder)) }
                    OutlinedButton(files) { Text(stringResource(R.string.audio_files)) }
                }
            }
            items(items, key = { it.id }) { a ->
                Row(Modifier.fillMaxWidth().clickable { nav.open(Route.Listen(a.id)) }.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    AudioCover(a, Modifier.width(64.dp))
                    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                        Text(a.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Hint(listOf(a.author, clock(a.durationMs)).filter { it.isNotBlank() }.joinToString(" · "))
                        if (a.finished) Hint(stringResource(R.string.audio_finished)) else if (a.progress > 0) LinearProgressIndicator({ a.progress }, Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

/** Ряд записей на главной. */
@Composable
fun AudioShelfRow() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val list by app.dao.audio().collectAsState(emptyList())
    if (list.isEmpty()) return
    ShelfTitle(stringResource(R.string.audiobooks)) { nav.open(Route.Audio) }
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        items(list.take(12), key = { it.id }) { a ->
            Column(Modifier.width(112.dp).clickable { nav.open(Route.Listen(a.id)) }) {
                AudioCover(a)
                Text(a.title, Modifier.padding(top = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Hint(if (a.finished) stringResource(R.string.audio_finished) else percent(a.progress))
            }
        }
    }
}

/** Полоска плеера внизу всех экранов, пока что-то звучит. */
@Composable
fun ListeningBar() {
    val context = LocalContext.current
    val nav = LocalNav.current
    val now by PlayerService.state.collectAsState()
    val p = now ?: return
    val item by context.app.dao.audioFlow(p.id).collectAsState(null)
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.clickable { nav.open(Route.Listen(p.id)) }.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            item?.let { AudioCover(it, Modifier.width(40.dp)) }
            Text(p.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            IconAction(if (p.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (p.playing) R.string.pause else R.string.play) { PlayerService.toggle(context) }
            IconAction(Icons.Default.Close, R.string.stop) { PlayerService.stop(context) }
        }
    }
}

private val SPEEDS = listOf(0.75f, 0.9f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f)

@Composable
fun ListenScreen(id: String) {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val snackbar = LocalSnackbar.current
    val item by app.dao.audioFlow(id).collectAsState(null)
    val state by PlayerService.state.collectAsState()
    var contents by remember { mutableStateOf(false) }
    var linking by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val a = item ?: return
    val now = state?.takeIf { it.id == id }
    val files = remember(a.parts) { a.files }
    val chapters = remember(files) { spots(files) }
    val part = now?.part ?: a.part
    val ms = now?.ms ?: a.positionMs
    val at = chapters.indexOfLast { it.part < part || it.part == part && it.startMs <= ms }.coerceAtLeast(0)
    val chapter = chapters.getOrNull(at)
    val book by produceState<Book?>(null, a.bookId) { value = if (a.bookId.isEmpty()) null else app.dao.book(a.bookId) }

    Screen("", nav::back, actions = {
        Box {
            IconAction(Icons.Default.MoreVert, R.string.more) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(stringResource(R.string.audio_rename)) }, { menu = false; naming = true })
                DropdownMenuItem({ Text(stringResource(if (book == null) R.string.audio_link else R.string.audio_link_other)) }, { menu = false; linking = true })
                if (a.points.isNotEmpty()) DropdownMenuItem({ Text(stringResource(R.string.audio_unalign)) }, { menu = false; app.scope.launch { app.dao.setText(id, a.bookId, "") } })
                if (book != null) DropdownMenuItem({ Text(stringResource(R.string.audio_unlink)) }, { menu = false; app.scope.launch { app.dao.setText(id, "", "") } })
                DropdownMenuItem({ Text(stringResource(R.string.audio_delete)) }, { menu = false; removing = true })
            }
        }
    }) { m ->
        Column(m.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            AudioCover(a, Modifier.widthIn(max = 260.dp).fillMaxWidth(0.7f))
            Text(a.title, Modifier.padding(top = 8.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall)
            if (a.author.isNotBlank()) Text(a.author, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (chapter != null) {
                TextButton({ contents = true }) { Text(chapter.title.ifBlank { stringResource(R.string.chapter_n, at + 1) } + "  ·  ${at + 1}/${chapters.size}", maxLines = 2, textAlign = TextAlign.Center) }
                val length = (chapter.endMs - chapter.startMs).coerceAtLeast(1)
                var drag by remember(at) { mutableStateOf<Float?>(null) }
                val inside = drag ?: ((ms - chapter.startMs).toFloat() / length).coerceIn(0f, 1f)
                Slider(inside, { drag = it }, onValueChangeFinished = { drag?.let { f -> val to = chapter.startMs + (length * f).toLong(); if (now != null) PlayerService.seek(context, part, to) else app.scope.launch { app.dao.setHeard(id, part, to, a.openedAt ?: a.addedAt, false) }; drag = null } })
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Hint(clock((length * inside).toLong())); Hint("−" + clock((length * (1 - inside)).toLong())) }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                fun go(step: Int) { if (now != null) { if (step > 0) PlayerService.next(context) else PlayerService.previous(context) } else chapters.getOrNull(at + step)?.let { c -> app.scope.launch { app.dao.setHeard(id, c.part, c.startMs, a.openedAt ?: a.addedAt, false) } } }
                IconAction(Icons.Default.SkipPrevious, R.string.previous) { go(-1) }
                IconButton({ PlayerService.back(context) }, enabled = now != null) { Icon(painterResource(R.drawable.ic_back_15), stringResource(R.string.back_15), Modifier.size(32.dp)) }
                FilledIconButton({ if (now != null) PlayerService.toggle(context) else PlayerService.play(context, id) }, Modifier.size(72.dp), shape = CircleShape) {
                    if (now?.loading == true) CircularProgressIndicator(Modifier.size(32.dp), color = MaterialTheme.colorScheme.onPrimary)
                    else Icon(if (now?.playing == true) Icons.Default.Pause else Icons.Default.PlayArrow, stringResource(if (now?.playing == true) R.string.pause else R.string.play), Modifier.size(40.dp))
                }
                IconButton({ PlayerService.forward(context) }, enabled = now != null) { Icon(painterResource(R.drawable.ic_forward_30), stringResource(R.string.forward_30), Modifier.size(32.dp)) }
                IconAction(Icons.Default.SkipNext, R.string.next) { go(1) }
            }
            Hint(stringResource(R.string.audio_left, percent(if (a.durationMs > 0) (overall(files, part, ms).toFloat() / a.durationMs).coerceIn(0f, 1f) else 0f), clock(((a.durationMs - overall(files, part, ms)) / (now?.speed ?: a.speed)).toLong())))
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Speed(now?.speed ?: a.speed) { x -> if (now != null) PlayerService.speed(context, x) else app.scope.launch { app.dao.setSpeed(id, x) } }
                Sleep(now)
                AssistChip({ contents = true }, { Text(stringResource(R.string.contents)) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.List, null, Modifier.size(18.dp)) })
            }
            val b = book
            if (b != null) {
                Button({
                    app.scope.launch {
                        val place = app.audiobooks.toText(a, part, ms)
                        if (place == null) snackbar.showSnackbar(context.getString(R.string.audio_no_place)) else nav.read(b.id, place)
                    }
                }, Modifier.fillMaxWidth()) { Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.padding(end = 8.dp)); Text(stringResource(R.string.audio_to_text)) }
                Hint(stringResource(R.string.audio_to_text_hint, b.title))
            } else OutlinedButton({ linking = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.audio_link)) }
        }
    }
    if (contents) Sheet({ contents = false }) {
        val list = rememberLazyListState((at - 2).coerceAtLeast(0))
        LazyColumn(Modifier.fillMaxHeight(0.85f), list) {
            itemsIndexed(chapters) { i, c ->
                Row(Modifier.fillMaxWidth().clickable { contents = false; PlayerService.play(context, id, c.part, c.startMs) }.padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
                    Text(c.title.ifBlank { stringResource(R.string.chapter_n, i + 1) }, Modifier.weight(1f), color = if (i == at) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    if (c.endMs > c.startMs) Hint(clock(c.endMs - c.startMs))
                }
            }
        }
    }
    if (linking) BookPicker(stringResource(R.string.audio_link), a.title, { linking = false }) { b -> app.scope.launch { app.dao.setText(id, b.id, "") } }
    if (naming) InputDialog(stringResource(R.string.audio_rename), a.title, onDismiss = { naming = false }) { n -> if (n.isNotBlank()) app.scope.launch { app.dao.setAudioTitle(id, n.trim()) } }
    if (removing) ConfirmDialog(stringResource(R.string.audio_delete), stringResource(R.string.audio_delete_hint), stringResource(R.string.delete), { removing = false }) {
        if (now != null) PlayerService.stop(context)
        nav.back()
        app.scope.launch { app.audiobooks.delete(a) }
    }
}

@Composable
private fun Speed(now: Float, set: (Float) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip({ open = true }, { Text("×" + number(Math.round(now * 100) / 100.0)) }, leadingIcon = { Icon(Icons.Default.Speed, stringResource(R.string.audio_speed), Modifier.size(18.dp)) })
        DropdownMenu(open, { open = false }) { SPEEDS.forEach { x -> DropdownMenuItem({ Text("×" + number(Math.round(x * 100) / 100.0), color = if (x == now) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) }, { open = false; set(x) }) } }
    }
}

@Composable
private fun Sleep(now: Listening?) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val label = when {
        now?.sleepAtEnd == true -> stringResource(R.string.sleep_chapter)
        now?.sleepAt != null -> clock(now.sleepAt - System.currentTimeMillis())
        else -> stringResource(R.string.sleep_timer)
    }
    Box {
        AssistChip({ open = true }, { Text(label) }, enabled = now != null, leadingIcon = { Icon(Icons.Default.Bedtime, null, Modifier.size(18.dp)) })
        DropdownMenu(open, { open = false }) {
            listOf(0, -1, 10, 20, 30, 45, 60, 90).forEach { m ->
                DropdownMenuItem({ Text(if (m == 0) stringResource(R.string.off) else if (m < 0) stringResource(R.string.sleep_chapter) else stringResource(R.string.minutes, m)) }, { open = false; PlayerService.sleep(context, m) })
            }
        }
    }
}

/** Выбор книги с полки: для связи записи с текстом и для второго языка. */
@Composable
fun BookPicker(title: String, like: String, onClose: () -> Unit, only: (Book) -> Boolean = { true }, bonus: (Book) -> Int = { 0 }, onPick: (Book) -> Unit) {
    val app = LocalContext.current.app
    val books by app.books.collectAsState(emptyList())
    var text by remember { mutableStateOf("") }
    val list = remember(books, text) {
        val words = (if (text.isBlank()) like else text).lowercase().split(' ', '.', ',', '-').filter { it.length > 2 }
        val good = books.filter { !it.bookFormat.isPaged && only(it) }
        fun score(b: Book) = words.count { b.title.contains(it, true) } * 2 + words.count { b.author.contains(it, true) } + (if (text.isBlank()) bonus(b) else 0)
        if (text.isBlank()) good.sortedByDescending(::score) else good.filter { score(it) > 0 }.sortedByDescending(::score)
    }
    Sheet(onClose) {
        Section(title)
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp), singleLine = true, label = { Text(stringResource(R.string.search_library)) })
        LazyColumn(Modifier.fillMaxHeight(0.8f)) { items(list.take(200), key = { it.id }) { b -> BookRow(b, Modifier.clickable { onClose(); onPick(b) }) } }
    }
}

/** Панель в книге: перейти к записи с этого места или совместить их вручную. */
@Composable
fun ListenPanel(model: ReaderModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val state by PlayerService.state.collectAsState()
    val item by produceState<AudioItem?>(null, model.book.id) { value = app.dao.audioOf(model.book.id) }
    val a = item ?: return
    val now = state?.takeIf { it.id == a.id }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            AudioCover(a, Modifier.width(56.dp))
            Column { Text(a.title, style = MaterialTheme.typography.titleMedium); Hint(listOf(a.author, clock(a.durationMs)).filter { it.isNotBlank() }.joinToString(" · ")) }
        }
        Button({
            app.scope.launch { app.audiobooks.toAudio(app.dao.audioItem(a.id) ?: a, model.local(model.position))?.let { (p, ms) -> PlayerService.play(context, a.id, p, ms) } }
            onClose()
        }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.listen_from_here)) }
        Hint(stringResource(R.string.listen_hint))
        if (now != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconAction(if (now.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (now.playing) R.string.pause else R.string.play) { PlayerService.toggle(context) }
                IconButton({ PlayerService.back(context) }) { Icon(painterResource(R.drawable.ic_back_15), stringResource(R.string.back_15)) }
                IconButton({ PlayerService.forward(context) }) { Icon(painterResource(R.drawable.ic_forward_30), stringResource(R.string.forward_30)) }
                IconAction(Icons.Default.Close, R.string.stop) { PlayerService.stop(context) }
            }
            OutlinedButton({
                val (place, p, ms) = Triple(model.local(model.position), now.part, now.ms)
                app.scope.launch { app.audiobooks.align(app.dao.audioItem(a.id) ?: a, place, p, ms) }
                onClose()
            }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.listen_align)) }
            Hint(stringResource(R.string.listen_align_hint))
        }
    }
}
