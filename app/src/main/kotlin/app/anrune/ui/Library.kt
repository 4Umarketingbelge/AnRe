package app.anrune.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.anrune.LocalNav
import app.anrune.R
import app.anrune.Route
import app.anrune.app
import app.anrune.core.Query
import app.anrune.data.AppJson
import app.anrune.data.Book
import app.anrune.data.BookStatus
import app.anrune.data.ContentHit
import app.anrune.data.Shelf
import app.anrune.data.ShelfBook
import app.anrune.reader.Sheet
import app.anrune.reader.Snippet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.util.UUID

enum class SortBy { RECENT, TITLE, AUTHOR, ADDED, SIZE, RATING, PROGRESS }
enum class LengthClass(val words: IntRange) { SHORT(0..20_000), MEDIUM(20_001..80_000), LONG(80_001..Int.MAX_VALUE) }
enum class Age(val days: Int) { WEEK(7), MONTH(31), YEAR(366) }

@Serializable
data class LibraryFilter(
    val status: BookStatus? = null, val favorite: Boolean = false, val shelf: String? = null, val series: String? = null, val genre: String? = null,
    val language: String? = null, val folder: String? = null, val tag: String? = null, val fandom: String? = null, val length: LengthClass? = null,
    val added: Age? = null, val rating: Int = 0, val sort: SortBy = SortBy.RECENT,
) {
    val active get() = copy(sort = SortBy.RECENT) != LibraryFilter()

    fun matches(b: Book, text: String, links: Set<Pair<String, String>>, now: Long) =
        (status == null || b.status == status) && (!favorite || b.favorite) && (shelf == null || shelf to b.id in links) &&
            (series == null || b.series == series) && (genre == null || genre in parts(b.genre)) && (language == null || b.language == language) &&
            (folder == null || b.folder == folder) && (tag == null || tag in parts(b.tags)) && (fandom == null || fandom in parts(b.fandom)) &&
            (length == null || b.words in length.words && b.words > 0) && (added == null || now - b.addedAt < added.days * 86_400_000L) && b.rating >= rating &&
            (text.isBlank() || text.trim().split(' ').all { w -> listOf(b.title, b.author, b.series, b.fandom, b.tags).any { it.contains(w, true) } })

    companion object { fun parts(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() } }
}

private fun List<Book>.sort(by: SortBy) = when (by) {
    SortBy.RECENT -> this
    SortBy.TITLE -> sortedBy { it.title.lowercase() }
    SortBy.AUTHOR -> sortedWith(compareBy({ it.author.lowercase() }, { it.series }, { it.seriesIndex ?: 0.0 }, { it.title.lowercase() }))
    SortBy.ADDED -> sortedByDescending { it.addedAt }
    SortBy.SIZE -> sortedByDescending { it.words }
    SortBy.RATING -> sortedByDescending { it.rating }
    SortBy.PROGRESS -> sortedByDescending { it.progress }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val s = LocalSettings.current
    val books by app.dao.books().collectAsState(emptyList())
    val shelves by app.dao.shelves().collectAsState(emptyList())
    val links by app.dao.shelfBooks().collectAsState(emptyList())
    var text by rememberSaveable { mutableStateOf("") }
    var inside by rememberSaveable { mutableStateOf(false) }
    var saved by rememberSaveable { mutableStateOf("") }
    val filter = remember(saved) { if (saved.isEmpty()) LibraryFilter() else AppJson.decodeFromString(LibraryFilter.serializer(), saved) }
    fun set(f: LibraryFilter) { saved = AppJson.encodeToString(LibraryFilter.serializer(), f) }
    var filters by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val picked = remember { mutableStateListOf<String>() }
    var batch by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val add = rememberImporter()
    val pairs = remember(links) { links.map { it.shelfId to it.bookId }.toSet() }
    var shown by remember { mutableStateOf<List<Book>?>(null) }
    LaunchedEffect(books, text, inside, filter, pairs) {
        shown = withContext(Dispatchers.Default) { books.filter { filter.matches(it, if (inside) "" else text, pairs, System.currentTimeMillis()) }.sort(filter.sort) }
    }
    androidx.activity.compose.BackHandler(picked.isNotEmpty()) { picked.clear() }

    Screen(
        if (picked.isEmpty()) stringResource(R.string.tab_library) else stringResource(R.string.selected_count, picked.size),
        onBack = if (picked.isEmpty()) null else ({ picked.clear() }),
        actions = {
            if (picked.isNotEmpty()) {
                IconAction(Icons.Default.Edit, R.string.edit) { batch = true }
                IconAction(Icons.Default.Delete, R.string.delete) { removing = true }
            } else {
                IconAction(if (s.grid) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView, R.string.toggle_view) { app.update { it.copy(grid = !it.grid) } }
                IconAction(Icons.Default.FilterList, R.string.filters, tint = if (filter.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) { filters = true }
                IconAction(Icons.Default.Add, R.string.add_books, onClick = add)
                Box {
                    IconAction(Icons.Default.MoreVert, R.string.more) { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.all_notes)) }, { menu = false; nav.open(Route.Notes) })
                        DropdownMenuItem({ Text(stringResource(R.string.dictionaries)) }, { menu = false; nav.open(Route.Rules) })
                        DropdownMenuItem({ Text(stringResource(R.string.duplicates)) }, { menu = false; nav.open(Route.Duplicates) })
                    }
                }
            }
        },
    ) { m ->
        Column(m) {
            OutlinedTextField(
                text, { text = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp), singleLine = true,
                placeholder = { Text(stringResource(if (inside) R.string.search_inside else R.string.search_library)) },
                trailingIcon = { if (text.isNotEmpty()) IconAction(Icons.Default.Close, R.string.clear) { text = "" } },
            )
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
                FilterChip(inside, { inside = !inside }, { Text(stringResource(R.string.in_text)) })
                FilterChip(filter.favorite, { set(filter.copy(favorite = !filter.favorite)) }, { Text(stringResource(R.string.favorites)) })
                shelves.forEach { sh -> FilterChip(filter.shelf == sh.id, { set(filter.copy(shelf = if (filter.shelf == sh.id) null else sh.id)) }, { Text(sh.name) }) }
                BookStatus.entries.filter { st -> books.any { it.status == st } }.forEach { st ->
                    FilterChip(filter.status == st, { set(filter.copy(status = if (filter.status == st) null else st)) }, { Text(stringResource(statusLabel(st))) })
                }
            }
            val list = shown
            fun click(b: Book) { if (picked.isEmpty()) nav.open(Route.Card(b.id)) else if (!picked.remove(b.id)) picked += b.id }
            fun hold(b: Book) { if (b.id !in picked) picked += b.id }
            when {
                inside && text.trim().length >= 3 -> ContentResults(text, list.orEmpty())
                list == null -> {}
                books.isEmpty() -> Empty(stringResource(R.string.empty_library), stringResource(R.string.empty_library_hint)) { Button(add) { Text(stringResource(R.string.add_books)) } }
                list.isEmpty() -> Empty(stringResource(R.string.nothing_found), stringResource(R.string.nothing_found_hint)) { TextButton({ text = ""; set(LibraryFilter()) }) { Text(stringResource(R.string.reset_filters)) } }
                s.grid -> LazyVerticalGrid(GridCells.Adaptive(104.dp), contentPadding = PaddingValues(20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    item(span = { GridItemSpan(maxLineSpan) }) { Hint(stringResource(R.string.books_shown, list.size)) }
                    items(list, key = { it.id }) { b ->
                        Column(Modifier.combinedClickable(onLongClick = { hold(b) }) { click(b) }) {
                            Box {
                                Cover(b, Modifier.alpha(if (b.id in picked) 0.5f else 1f))
                                if (b.id in picked) Icon(Icons.Default.CheckCircle, null, Modifier.align(Alignment.Center), tint = MaterialTheme.colorScheme.primary)
                                if (b.newChapters > 0 || b.pending) Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) { Badge(if (b.newChapters > 0) "+${b.newChapters}" else "~") }
                            }
                            if (b.progress > 0) LinearProgressIndicator({ b.progress }, Modifier.fillMaxWidth().padding(top = 4.dp))
                            Text(b.title, Modifier.padding(top = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            Hint(b.author)
                        }
                    }
                }
                else -> LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
                    item { Hint(stringResource(R.string.books_shown, list.size), Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }
                    items(list, key = { it.id }) { b -> BookRow(b, Modifier.combinedClickable(onLongClick = { hold(b) }) { click(b) }, b.id in picked) }
                }
            }
        }
    }
    if (filters) Sheet({ filters = false }) { Filters(filter, books, shelves, ::set) }
    if (batch) BatchEdit(picked.toList(), shelves) { batch = false; picked.clear() }
    if (removing) ConfirmDialog(stringResource(R.string.delete_books, picked.size), stringResource(R.string.delete_hint), stringResource(R.string.delete), { removing = false }) {
        val ids = picked.toList()
        picked.clear()
        app.scope.launch { ids.forEach { app.library.delete(it) } }
    }
}

@Composable
fun BookRow(b: Book, modifier: Modifier, picked: Boolean = false) {
    Row(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Cover(b, Modifier.width(48.dp).alpha(if (picked) 0.5f else 1f))
        Column(Modifier.weight(1f)) {
            Text(b.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Hint(listOf(b.author, b.series.takeIf { it.isNotBlank() }?.let { it + (b.seriesIndex?.let { n -> " #" + number(n) } ?: "") }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "))
            Hint(stringResource(statusLabel(b.status)) + (if (b.progress > 0) " · " + percent(b.progress) else "") + " · " + b.bookFormat.label)
        }
        if (b.newChapters > 0) Badge("+${b.newChapters}")
        if (picked) Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary) else if (b.favorite) Icon(Icons.Default.Favorite, null, tint = MaterialTheme.colorScheme.secondary)
    }
}

fun number(d: Double) = if (d % 1.0 == 0.0) d.toInt().toString() else d.toString()

@Composable
private fun ContentResults(text: String, books: List<Book>) {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val forms = LocalSettings.current.wordForms
    val hits = remember { mutableStateListOf<ContentHit>() }
    var running by remember { mutableStateOf(false) }
    val ids = remember(books) { books.map { it.id } }
    LaunchedEffect(text, ids, forms) {
        hits.clear()
        delay(500)
        running = true
        try { app.library.searchContent(Query(text, forms), books).collect { if (hits.size < 500) hits += it } } finally { running = false }
    }
    LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
        item { Hint(stringResource(R.string.found, hits.size) + if (running) " …" else "", Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }
        items(hits) { h ->
            Column(Modifier.fillMaxWidth().clickable { nav.read(h.book.id, h.anchor) }.padding(horizontal = 20.dp, vertical = 8.dp)) { Hint(h.book.title); Snippet(h) }
        }
    }
}

@Composable
private fun Filters(f: LibraryFilter, books: List<Book>, shelves: List<Shelf>, set: (LibraryFilter) -> Unit) {
    val app = LocalContext.current.app
    var naming by remember { mutableStateOf(false) }
    var dropping by remember { mutableStateOf<Shelf?>(null) }
    Column(Modifier.fillMaxHeight(0.9f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Section(stringResource(R.string.sort))
        Choice(SortBy.entries, { it == f.sort }, { stringResource(sortLabel(it)) }) { set(f.copy(sort = it)) }
        Section(stringResource(R.string.shelves)) { TextButton({ naming = true }) { Text(stringResource(R.string.new_shelf)) } }
        Choice(shelves, { it.id == f.shelf }, { it.name }) { set(f.copy(shelf = if (f.shelf == it.id) null else it.id)) }
        shelves.firstOrNull { it.id == f.shelf }?.let { sh -> TextButton({ dropping = sh }, Modifier.padding(horizontal = 12.dp)) { Text(stringResource(R.string.delete_shelf, sh.name)) } }
        Section(stringResource(R.string.length))
        Choice(LengthClass.entries, { it == f.length }, { stringResource(lengthLabel(it)) }) { set(f.copy(length = if (f.length == it) null else it)) }
        Section(stringResource(R.string.added))
        Choice(Age.entries, { it == f.added }, { stringResource(ageLabel(it)) }) { set(f.copy(added = if (f.added == it) null else it)) }
        Section(stringResource(R.string.rating_from))
        Choice((1..5).toList(), { it == f.rating }, { "★".repeat(it) }) { set(f.copy(rating = if (f.rating == it) 0 else it)) }

        @Composable
        fun Values(title: Int, values: List<String>, current: String?, pick: (String?) -> Unit) {
            val top = remember(values) { values.filter { it.isNotBlank() }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(30) }
            if (top.isEmpty()) return
            Section(stringResource(title))
            Choice(top, { it == current }, { it }) { pick(if (it == current) null else it) }
        }
        Values(R.string.series, books.map { it.series }, f.series) { set(f.copy(series = it)) }
        Values(R.string.genre, books.flatMap { LibraryFilter.parts(it.genre) }, f.genre) { set(f.copy(genre = it)) }
        Values(R.string.fandom, books.flatMap { LibraryFilter.parts(it.fandom) }, f.fandom) { set(f.copy(fandom = it)) }
        Values(R.string.tags, books.flatMap { LibraryFilter.parts(it.tags) }, f.tag) { set(f.copy(tag = it)) }
        Values(R.string.language, books.map { it.language }, f.language) { set(f.copy(language = it)) }
        Values(R.string.folder, books.map { it.folder }, f.folder) { set(f.copy(folder = it)) }
        TextButton({ set(LibraryFilter(sort = f.sort)) }, Modifier.padding(12.dp)) { Text(stringResource(R.string.reset_filters)) }
    }
    if (naming) InputDialog(stringResource(R.string.new_shelf), onDismiss = { naming = false }) { n -> if (n.isNotBlank()) app.scope.launch { app.dao.save(Shelf(UUID.randomUUID().toString(), n)) } }
    dropping?.let { sh ->
        ConfirmDialog(stringResource(R.string.delete_shelf, sh.name), stringResource(R.string.delete_shelf_hint), stringResource(R.string.delete), { dropping = null }) {
            set(f.copy(shelf = null))
            app.scope.launch { app.dao.clearShelf(sh.id); app.dao.deleteShelf(sh.id) }
        }
    }
}

private fun sortLabel(s: SortBy) = when (s) {
    SortBy.RECENT -> R.string.sort_recent; SortBy.TITLE -> R.string.title; SortBy.AUTHOR -> R.string.author; SortBy.ADDED -> R.string.added
    SortBy.SIZE -> R.string.length; SortBy.RATING -> R.string.rating; SortBy.PROGRESS -> R.string.progress
}
private fun lengthLabel(l: LengthClass) = when (l) { LengthClass.SHORT -> R.string.length_short; LengthClass.MEDIUM -> R.string.length_medium; LengthClass.LONG -> R.string.length_long }
private fun ageLabel(a: Age) = when (a) { Age.WEEK -> R.string.last_week; Age.MONTH -> R.string.last_month; Age.YEAR -> R.string.last_year }

/** Правка группы: пустое поле означает «не менять». */
@Composable
private fun BatchEdit(ids: List<String>, shelves: List<Shelf>, onClose: () -> Unit) {
    val app = LocalContext.current.app
    var status by remember { mutableStateOf<BookStatus?>(null) }
    var shelf by remember { mutableStateOf<String?>(null) }
    val names = listOf(R.string.author, R.string.series, R.string.genre, R.string.fandom, R.string.tags, R.string.language)
    val values = remember { mutableStateListOf(*Array(names.size) { "" }) }
    Sheet(onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
            Section(stringResource(R.string.selected_count, ids.size))
            Hint(stringResource(R.string.batch_hint), Modifier.padding(horizontal = 20.dp))
            names.forEachIndexed { i, n -> OutlinedTextField(values[i], { values[i] = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), label = { Text(stringResource(n)) }, singleLine = true) }
            Section(stringResource(R.string.status))
            Choice(BookStatus.entries, { it == status }, { stringResource(statusLabel(it)) }) { status = if (status == it) null else it }
            if (shelves.isNotEmpty()) { Section(stringResource(R.string.add_to_shelf)); Choice(shelves, { it.id == shelf }, { it.name }) { shelf = if (shelf == it.id) null else it.id } }
            Button({
                val v = values.map { it.trim() }
                app.scope.launch {
                    for (id in ids) {
                        app.library.edit(id) { b ->
                            fun String.or(old: String) = ifEmpty { old }
                            b.copy(author = v[0].or(b.author), series = v[1].or(b.series), genre = v[2].or(b.genre), fandom = v[3].or(b.fandom), tags = v[4].or(b.tags), language = v[5].or(b.language))
                        }
                        status?.let { app.library.setStatus(id, it) }
                        shelf?.let { app.dao.link(ShelfBook(it, id)) }
                    }
                }
                onClose()
            }, Modifier.padding(20.dp)) { Text(stringResource(R.string.apply)) }
        }
    }
}
