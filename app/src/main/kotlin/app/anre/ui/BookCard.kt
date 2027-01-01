package app.anre.ui

import app.anre.core.BookSites
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.core.Anchor
import app.anre.core.BookDiff
import app.anre.core.BookError
import app.anre.core.BookException
import app.anre.core.BookUpdater
import app.anre.core.Completion
import app.anre.core.DiffKind
import app.anre.core.DiffLine
import app.anre.core.Limits
import app.anre.core.copyLimited
import app.anre.data.Book
import app.anre.data.BookKind
import app.anre.data.BookStatus
import app.anre.data.NetworkDisabled
import app.anre.data.Note
import app.anre.data.NoteKind
import app.anre.data.ShelfBook
import app.anre.data.UpdateResult
import app.anre.reader.NotesList
import app.anre.reader.REMARK_KINDS
import app.anre.reader.Sheet
import app.anre.reader.shareFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.anre.reader.seriesVolumes
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material.icons.filled.Search
import app.anre.core.Volumes

@Composable
fun BookScreen(id: String) {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var gone by remember { mutableStateOf(false) }
    val loaded by app.dao.bookFlow(id).collectAsState(null)
    val everyShelf by app.dao.shelves().collectAsState(emptyList())
    // Умная полка наполняется сама: поставить на неё книгу руками нельзя.
    val shelves = everyShelf.filter { !it.smart }
    val links by app.dao.shelfBooks().collectAsState(emptyList())
    var editing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val annotation by produceState("", id, loaded?.updatedAt, loaded?.ready) { value = withContext(Dispatchers.IO) { runCatching { app.files.index(app.files.content(id)).annotation }.getOrDefault("") } }
    val b = loaded ?: return Screen("", nav::back) {}
    // Открытую карточку готовим вне очереди: сразу появятся обложка, аннотация и объём.
    LaunchedEffect(id, b.ready) { if (!b.ready) try { app.library.prepare(id) } catch (e: java.io.IOException) { /* причина показана ниже */ } }

    fun say(t: String) { app.scope.launch { snackbar.showSnackbar(t) } }
    fun report(r: UpdateResult) = when (r) {
        UpdateResult.Same -> say(context.getString(R.string.no_changes))
        is UpdateResult.Appended -> say(context.resources.getQuantityString(R.plurals.new_chapters, r.count, r.count))
        is UpdateResult.NeedsReview -> nav.open(Route.Diff(id))
        is UpdateResult.OnSite -> say(context.getString(R.string.site_news, r.count))
    }
    fun check(block: suspend () -> UpdateResult) {
        if (busy) return
        busy = true
        scope.launch {
            try { report(block()) } catch (e: NetworkDisabled) { say(context.getString(R.string.network_off_hint)) }
            catch (e: BookException) { say(context.getString(errorLabel(e.error))) } catch (e: java.io.IOException) { say(context.getString(R.string.network_failed)) } finally { busy = false }
        }
    }
    val replaceFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) check { withTemp(context, uri) { f, name -> app.library.offerUpdate(id, f, name) } }
    }
    val pickCover = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) app.scope.launch { runCatching { app.library.setCover(id, uri) }.onFailure { say(context.getString(R.string.error_damaged)) } }
    }

    Screen("", nav::back, actions = {
        IconAction(if (b.favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder, R.string.favorites) { app.scope.launch { app.library.edit(id) { it.copy(favorite = !it.favorite) } } }
        IconAction(Icons.Default.Edit, R.string.edit) { editing = true }
        Box {
            IconAction(Icons.Default.MoreVert, R.string.more) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(stringResource(R.string.change_cover)) }, { menu = false; pickCover.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
                if (b.cover > 0) DropdownMenuItem({ Text(stringResource(R.string.remove_cover)) }, { menu = false; app.scope.launch { app.library.setCover(id, null) } })
                if (!b.bookFormat.isPaged) DropdownMenuItem({ Text(stringResource(R.string.update_from_file)) }, { menu = false; replaceFile.launch(arrayOf("*/*")) })
                app.files.source(id)?.let { f ->
                    DropdownMenuItem({ Text(stringResource(R.string.share_file)) }, {
                        menu = false
                        shareFile(context, safeName(b.title) + "." + f.extension, "application/octet-stream") { f.copyTo(it, overwrite = true) }
                    })
                }
                DropdownMenuItem({ Text(stringResource(R.string.delete)) }, { menu = false; removing = true })
            }
        }
    }) { m ->
        val tint = rememberCoverColors(b)
        val dark = isDark(LocalSettings.current)
        val glow = tint?.let { Color(if (dark) it.mid else it.accent).copy(alpha = if (dark) 0.75f else 0.55f) } ?: Color.Transparent
        Column(m.verticalScroll(rememberScrollState()).background(Brush.verticalGradient(0f to glow, 1f to Color.Transparent, endY = with(LocalDensity.current) { 260.dp.toPx() })).padding(top = 8.dp, bottom = 32.dp)) {
            Row(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(18.dp)) {
                Cover(b, Modifier.width(120.dp).opens(b.id))
                Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                    Text(b.title, style = MaterialTheme.typography.headlineSmall)
                    if (b.author.isNotBlank()) Text(b.author, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (b.series.isNotBlank()) Text(b.series + (b.seriesIndex?.let { " #" + number(it) } ?: ""), Modifier.clickable { nav.open(Route.Series(b.series)) }, color = MaterialTheme.colorScheme.secondary, textDecoration = TextDecoration.Underline)
                    LibraryFilter.parts(b.fandom).forEach { f -> Text(f, Modifier.clickable { nav.library(LibraryFilter(fandom = f)) }, color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline) }
                    Row { (1..5).forEach { n -> IconAction(if (n <= b.rating) Icons.Default.Star else Icons.Default.StarBorder, R.string.rating, Modifier.width(32.dp), tint = MaterialTheme.colorScheme.primary) { app.scope.launch { app.library.edit(id) { it.copy(rating = if (it.rating == n) 0 else n) } } } } }
                }
            }
            if (b.progress > 0) LinearProgressIndicator({ b.progress }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp))
            Button({ nav.read(id) }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text(if (b.openedAt == null) stringResource(R.string.read) else stringResource(R.string.continue_reading) + " · " + percent(b.progress))
            }
            val record by produceState<app.anre.data.AudioItem?>(null, id) { value = app.dao.audioOf(id) }
            record?.let { a -> OutlinedButton({ nav.open(Route.Listen(a.id)) }, Modifier.fillMaxWidth().padding(horizontal = 20.dp)) { Text(stringResource(R.string.listen_record)) } }
            if (b.problem.isNotEmpty()) Text(stringResource(errorLabel(runCatching { BookError.valueOf(b.problem) }.getOrDefault(BookError.DAMAGED))), Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error)
            if (b.pending || b.newChapters > 0) UpdateRow(b)
            Section(stringResource(R.string.status))
            Choice(BookStatus.entries, { it == b.status }, { stringResource(statusLabel(it)) }) { app.scope.launch { app.library.setStatus(id, it) } }
            SwitchRow(stringResource(R.string.document), b.isDocument, stringResource(R.string.document_hint)) { on -> app.scope.launch { app.library.edit(id) { it.copy(kind = if (on) BookKind.DOCUMENT else BookKind.BOOK) } } }
            if (shelves.isNotEmpty()) {
                Section(stringResource(R.string.shelves))
                Choice(shelves, { s -> links.any { it.shelfId == s.id && it.bookId == id } }, { it.name }) { s ->
                    app.scope.launch { if (links.any { it.shelfId == s.id && it.bookId == id }) app.dao.unlink(s.id, id) else app.dao.link(ShelfBook(s.id, id)) }
                }
            }
            if (annotation.isNotBlank()) { Section(stringResource(R.string.annotation)); Text(annotation, Modifier.padding(horizontal = 20.dp)) }

            Section(stringResource(R.string.about_book))
            val rows = listOfNotNull(
                R.string.fandom to b.fandom, R.string.characters to b.characters, R.string.pairing to b.pairing, R.string.genre to b.genre, R.string.age_rating to b.ageRating,
                R.string.fic_status to (Completion.entries.firstOrNull { it.name == b.completion }?.let { stringResource(completionLabel(it)) } ?: ""),
                R.string.translator to b.translator, R.string.language to b.language, R.string.tags to b.tags, R.string.folder to b.folder,
                (if (b.bookFormat.isPaged) R.string.pages else R.string.chapters_label) to (if (b.ready) b.chapters.toString() else ""),
                (R.string.words to "%,d".format(b.words)).takeIf { b.words > 0 }, (R.string.author_sheets to "%.1f".format(b.chars / 40_000.0)).takeIf { b.chars > 0 },
                R.string.format to b.bookFormat.label + " · " + android.text.format.Formatter.formatShortFileSize(context, b.sizeBytes),
                R.string.added to date(b.addedAt), (R.string.updated to date(b.updatedAt ?: 0)).takeIf { b.updatedAt != null },
                (R.string.status_finished to date(b.finishedAt ?: 0) + if (b.timesRead > 1) " ×${b.timesRead}" else "").takeIf { b.finishedAt != null },
            ).filter { it.second.isNotBlank() }
            rows.forEach { (k, v) -> Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) { Hint(stringResource(k), Modifier.width(130.dp)); Text(v, Modifier.weight(1f)) } }

            if (!b.bookFormat.isPaged) {
                Section(stringResource(R.string.source))
                if (b.sourceUrl.isBlank()) Hint(stringResource(R.string.no_source), Modifier.padding(horizontal = 20.dp))
                else {
                    Hint(b.sourceUrl, Modifier.padding(horizontal = 20.dp))
                    if (BookSites.of(b.sourceUrl) != null) TextButton({ app.scope.launch { app.sources.seenOnSite(b) }; nav.open(Route.Site(b.sourceUrl)) }, Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.site_open)) }
                    SwitchRow(stringResource(R.string.watch_updates), b.subscribed, b.checkedAt?.let { stringResource(R.string.checked_on, date(it)) }) { on -> app.scope.launch { app.library.edit(id) { it.copy(subscribed = on) } } }
                    OutlinedButton({ check { app.sources.checkBook(b) } }, Modifier.padding(horizontal = 20.dp), enabled = !busy) { Text(stringResource(if (busy) R.string.checking else R.string.check_now)) }
                }
            }
        }
    }
    if (editing) EditSheet(b) { editing = false }
    if (removing) ConfirmDialog(stringResource(R.string.delete_book, b.title), stringResource(R.string.delete_hint), stringResource(R.string.delete), { removing = false }) {
        if (!gone) { gone = true; nav.back(); app.scope.launch { app.library.delete(id) } }
    }
}

fun safeName(s: String) = s.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").trim().take(80).ifEmpty { "book" }

private suspend fun <T> withTemp(context: Context, uri: Uri, block: suspend (java.io.File, String) -> T): T = withContext(Dispatchers.IO) {
    val f = context.app.files.temp()
    try {
        context.contentResolver.openInputStream(uri)?.use { s -> f.outputStream().use { s.copyLimited(it, Limits.FILE) } }
        val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        block(f, name ?: "book")
    } finally { f.delete() }
}

@Composable
private fun EditSheet(b: Book, onClose: () -> Unit) {
    val app = LocalContext.current.app
    val labels = listOf(
        R.string.title, R.string.author, R.string.series, R.string.volume_number, R.string.genre, R.string.language, R.string.translator, R.string.fandom,
        R.string.characters, R.string.pairing, R.string.age_rating, R.string.tags, R.string.source,
    )
    val v = remember {
        mutableStateListOf(b.title, b.author, b.series, b.seriesIndex?.let(::number).orEmpty(), b.genre, b.language, b.translator, b.fandom, b.characters, b.pairing, b.ageRating, b.tags, b.sourceUrl)
    }
    Sheet(onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), Arrangement.spacedBy(6.dp)) {
            labels.forEachIndexed { i, l ->
                OutlinedTextField(v[i], { v[i] = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(l)) }, singleLine = true, keyboardOptions = if (i == 3) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default)
            }
            Button({
                val t = v.map { it.trim() }
                app.scope.launch {
                    app.library.edit(b.id) {
                        it.copy(
                            title = t[0].ifEmpty { it.title }, author = t[1], series = t[2], seriesIndex = t[3].replace(',', '.').toDoubleOrNull(), genre = t[4], language = t[5], translator = t[6],
                            fandom = t[7], characters = t[8], pairing = t[9], ageRating = t[10], tags = t[11], sourceUrl = t[12],
                        )
                    }
                }
                onClose()
            }, Modifier.fillMaxWidth().padding(vertical = 16.dp)) { Text(stringResource(R.string.save)) }
        }
    }
}

/** Цикл как единый сборник: общий прогресс и общее оглавление по томам. */
@Composable
fun SeriesScreen(name: String) {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val all by app.books.collectAsState(emptyList())
    val volumes = remember(all) { seriesVolumes(all, name) }
    var open by remember { mutableStateOf<String?>(null) }
    val toc by produceState<List<String>>(emptyList(), open) { value = open?.let { id -> withContext(Dispatchers.IO) { runCatching { app.files.index(app.files.content(id)).chapters.map { it.title } }.getOrDefault(emptyList()) } }.orEmpty() }
    Screen(name, nav::back) { m ->
        LazyColumn(m) {
            item {
                val words = volumes.sumOf { it.words }
                val read = volumes.sumOf { (if (it.status == BookStatus.FINISHED) 1f else it.progress).toDouble() * it.words }
                val p = if (words == 0) 0f else (read / words).toFloat()
                Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.series_progress, percent(p), "%,d".format(words)))
                    LinearProgressIndicator({ p }, Modifier.fillMaxWidth())
                    volumes.firstOrNull { it.status != BookStatus.FINISHED }?.let { n -> Button({ nav.read(n.id) }) { Text(stringResource(R.string.continue_reading) + ": " + n.title, maxLines = 1) } }
                }
                val s = LocalSettings.current
                val texts = volumes.filter { !it.bookFormat.isPaged }
                if (texts.size > 1) SwitchRow(stringResource(R.string.join_series), s.joins(texts[0]), stringResource(R.string.join_series_hint)) { on ->
                    app.update { it.join(name, on) }
                    // Тома из папки готовим сразу, чтобы цепочка не обрывалась на первом из них.
                    if (on) app.scope.launch { texts.filter { !it.ready }.forEach { try { app.library.prepare(it.id) } catch (e: java.io.IOException) { /* причина видна в карточке */ } } }
                }
            }
            val gaps = Volumes.missing(volumes.map { it.seriesIndex })
            val last = volumes.mapNotNull { it.seriesIndex }.maxOrNull()?.toInt() ?: 0
            if (gaps.isNotEmpty()) item { Text(stringResource(R.string.volumes_missing, gaps.joinToString(", ")), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.secondary) }
            fun gap(n: Int) = item(key = "gap$n") {
                ActionRow(stringResource(R.string.volume_missing, n), stringResource(R.string.volume_find), Icons.Default.Search) { nav.open(Route.FindVolume(name, n)) }
            }
            val left = gaps.toMutableList()
            volumes.forEach { b ->
                while (left.isNotEmpty() && (b.seriesIndex ?: Double.MAX_VALUE) > left.first()) gap(left.removeAt(0))
                item(key = b.id) { BookRow(b, Modifier.clickable { open = if (open == b.id) null else b.id }) }
                if (open == b.id) {
                    item { TextButton({ nav.open(Route.Card(b.id)) }, Modifier.padding(start = 72.dp)) { Text(stringResource(R.string.open_card)) } }
                    itemsIndexed(toc) { i, t -> Text(t.ifBlank { stringResource(R.string.chapter_n, i + 1) }, Modifier.fillMaxWidth().clickable { nav.read(b.id, Anchor(i)) }.padding(start = 84.dp, end = 20.dp, top = 8.dp, bottom = 8.dp)) }
                }
            }
            if (last in 1..99) item(key = "after") { ActionRow(stringResource(R.string.volume_next, last + 1), stringResource(R.string.volume_next_hint), Icons.Default.Search) { nav.open(Route.FindVolume(name, last + 1)) } }
        }
    }
}

/** Новая редакция рядом со старой. Пока читатель не решил, книга остаётся прежней. */
@Composable
fun DiffScreen(id: String) {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    var diff by remember { mutableStateOf<BookDiff?>(null) }
    var titles by remember { mutableStateOf<Pair<List<String>, List<String>>>(emptyList<String>() to emptyList()) }
    var chapter by remember { mutableStateOf<Int?>(null) }
    var lines by remember { mutableStateOf<List<DiffLine>>(emptyList()) }
    LaunchedEffect(id) {
        runCatching {
            diff = app.library.pendingDiff(id)
            titles = withContext(Dispatchers.IO) { app.files.index(app.files.content(id)).chapters.map { it.title } to app.files.index(app.files.pending(id)).chapters.map { it.title } }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; nav.back() }
    }
    LaunchedEffect(chapter) {
        val c = chapter ?: return@LaunchedEffect
        val to = diff?.mapping?.get(c) ?: return@LaunchedEffect
        lines = try { withContext(Dispatchers.IO) { BookUpdater.diff(app.files.chapter(app.files.content(id), c), app.files.chapter(app.files.pending(id), to)) } } catch (e: java.io.IOException) { emptyList() }
    }
    Screen(stringResource(R.string.new_edition), nav::back) { m ->
        val d = diff ?: return@Screen
        Column(m) {
            LazyColumn(Modifier.weight(1f)) {
                item { Text(stringResource(R.string.diff_summary, d.changed.size, d.added.size, d.removed.size), Modifier.padding(20.dp)) }
                items(d.changed) { c -> ActionRow(titles.first.getOrNull(c).orEmpty().ifBlank { stringResource(R.string.chapter_n, c + 1) }, stringResource(R.string.changed)) { chapter = c } }
                items(d.added) { c -> ActionRow(titles.second.getOrNull(c).orEmpty().ifBlank { stringResource(R.string.chapter_n, c + 1) }, stringResource(R.string.new_chapter)) {} }
                items(d.removed) { c -> ActionRow(titles.first.getOrNull(c).orEmpty().ifBlank { stringResource(R.string.chapter_n, c + 1) }, stringResource(R.string.removed)) {} }
            }
            Hint(stringResource(R.string.diff_hint), Modifier.padding(horizontal = 20.dp))
            Row(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
                Button({ app.scope.launch { app.library.acceptPending(id) }; nav.back() }, Modifier.weight(1f)) { Text(stringResource(R.string.accept_edition)) }
                OutlinedButton({ app.scope.launch { app.library.rejectPending(id) }; nav.back() }, Modifier.weight(1f)) { Text(stringResource(R.string.keep_old)) }
            }
        }
    }
    if (chapter != null) Sheet({ chapter = null; lines = emptyList() }) {
        LazyColumn(Modifier.fillMaxHeight(0.9f)) {
            // Неизменённые абзацы показываем только рядом с правками.
            val near = lines.indices.filter { i -> (maxOf(0, i - 1)..minOf(lines.lastIndex, i + 1)).any { lines[it].kind != DiffKind.SAME } }
            items(near) { i ->
                val l = lines[i]
                val tone = when (l.kind) { DiffKind.ADDED -> Color(0x337DB88F); DiffKind.REMOVED -> Color(0x33DC7F78); DiffKind.SAME -> Color.Transparent }
                Text((when (l.kind) { DiffKind.ADDED -> "+ "; DiffKind.REMOVED -> "− "; DiffKind.SAME -> "" }) + l.text, Modifier.fillMaxWidth().background(tone).padding(horizontal = 20.dp, vertical = 8.dp), textDecoration = if (l.kind == DiffKind.REMOVED) TextDecoration.LineThrough else null)
            }
        }
    }
}

@Composable
fun DuplicatesScreen() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    var version by remember { mutableIntStateOf(0) }
    val groups by produceState<List<List<Book>>?>(null, version) { value = app.library.duplicates() }
    var keep by remember { mutableStateOf<Pair<Book, List<Book>>?>(null) }
    Screen(stringResource(R.string.duplicates), nav::back) { m ->
        val g = groups ?: return@Screen
        if (g.isEmpty()) { Empty(stringResource(R.string.no_duplicates), stringResource(R.string.no_duplicates_hint), m); return@Screen }
        LazyColumn(m) {
            item { Hint(stringResource(R.string.duplicates_hint), Modifier.padding(20.dp)) }
            g.forEach { group ->
                item { Section(group[0].title) }
                items(group, key = { it.id }) { b ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { BookRow(b, Modifier.clickable { nav.open(Route.Card(b.id)) }) }
                        TextButton({ keep = b to group.filter { it.id != b.id } }) { Text(stringResource(R.string.keep_this)) }
                    }
                }
            }
        }
    }
    keep?.let { (b, rest) ->
        ConfirmDialog(stringResource(R.string.merge_title), stringResource(R.string.merge_hint), stringResource(R.string.merge), { keep = null }) {
            app.scope.launch { rest.forEach { runCatching { app.library.merge(b, it) } }; version++ }
        }
    }
}

@Composable
fun NotesScreen() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val notes by app.dao.notes().collectAsState(emptyList())
    val books by app.books.collectAsState(emptyList())
    val byId = remember(books) { books.associateBy { it.id } }
    Screen(stringResource(R.string.all_notes), nav::back) { m ->
        NotesList(notes, m, { byId[it.bookId] }, { notes.mapNotNull { n -> byId[n.bookId]?.let { it to n } } }) { n -> if (!n.detached) nav.read(n.bookId, Anchor(n.chapter, n.block, n.start)) }
    }
}

/** Выгрузка заметок в Markdown; замечания дополняются окружающим текстом. */
fun exportNotes(context: Context, notes: List<Pair<Book, Note>>) {
    val app = context.app
    app.scope.launch {
        val text = withContext(Dispatchers.IO) { notesDocument(context, notes) }
        shareFile(context, "anre-notes.md", "text/markdown") { it.writeText(text) }
    }
}

fun notesDocument(context: Context, notes: List<Pair<Book, Note>>): String = buildString {
    val app = context.app
    for ((book, list) in notes.groupBy({ it.first }, { it.second })) {
        append("# ").append(listOf(book.author, book.title).filter { it.isNotBlank() }.joinToString(" — ")).append("\n\n")
        for ((c, inChapter) in list.sortedWith(compareBy({ it.chapter }, { it.block }, { it.start })).groupBy { it.chapter }) {
            val chapter = if (book.bookFormat.isPaged) null else runCatching { app.files.chapter(app.files.content(book.id), c) }.getOrNull()
            append("## ").append(chapter?.title?.ifBlank { null } ?: context.getString(if (book.bookFormat.isPaged) R.string.page_n else R.string.chapter_n, c + 1)).append("\n\n")
            for (n in inChapter) {
                if (n.kind == NoteKind.ERROR) append("**").append(context.getString(REMARK_KINDS[n.color % REMARK_KINDS.size])).append("**\n\n")
                if (n.quote.isNotBlank()) append("> ").append(n.quote.replace("\n", "\n> ")).append("\n\n")
                if (n.comment.isNotBlank()) append(n.comment).append("\n\n")
                if (n.kind == NoteKind.ERROR && !n.detached) chapter?.blocks?.getOrNull(n.block)?.text?.takeIf { it != n.quote }?.let { t ->
                    append(context.getString(R.string.context)).append(": …").append(t.substring((n.start - 120).coerceIn(0, t.length), (n.end + 120).coerceIn(0, t.length))).append("…\n\n")
                }
            }
        }
    }
}
