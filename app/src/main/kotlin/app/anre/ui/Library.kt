package app.anre.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.core.Completion
import app.anre.core.Query
import app.anre.data.AppJson
import app.anre.data.Book
import app.anre.data.BookKind
import app.anre.data.BookStatus
import app.anre.data.ContentHit
import app.anre.data.Shelf
import app.anre.data.ShelfBook
import app.anre.reader.Sheet
import app.anre.reader.Snippet
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

enum class SortBy { RECENT, TITLE, AUTHOR, FANDOM, ADDED, SIZE, RATING, PROGRESS }
enum class LengthClass(val words: IntRange) { SHORT(0..20_000), MEDIUM(20_001..80_000), LONG(80_001..Int.MAX_VALUE) }
enum class Age(val days: Int) { WEEK(7), MONTH(31), YEAR(366) }

@Serializable
data class LibraryFilter(
    val status: BookStatus? = null, val favorite: Boolean = false, val shelf: String? = null, val series: String? = null, val genre: String? = null,
    val language: String? = null, val folder: String? = null, val tag: String? = null, val fandom: String? = null, val length: LengthClass? = null,
    val added: Age? = null, val rating: Int = 0, val pairing: String? = null, val completion: Completion? = null, val age: String? = null,
    /** Метки, которые читатель не хочет видеть. */
    val without: Set<String> = emptySet(), val sort: SortBy = SortBy.RECENT,
    /** Полка «Документы» вместо книг. */
    val documents: Boolean = false,
) {
    val active get() = copy(sort = SortBy.RECENT) != LibraryFilter()

    /** Документы показываются отдельно от книг. Исключения — поиск ([searching]) и полка, на которую документ поставил сам читатель. */
    fun matches(b: Book, text: String, links: Set<Pair<String, String>>, now: Long, searching: Boolean = text.isNotBlank()) =
        (b.isDocument == documents || !documents && (searching || shelf != null)) && (status == null || b.status == status) && (!favorite || b.favorite) && (shelf == null || shelf to b.id in links) &&
            (series == null || b.series == series) && (genre == null || genre in parts(b.genre)) && (language == null || b.language == language) &&
            (folder == null || b.folder == folder) && (tag == null || tag in parts(b.tags)) && (fandom == null || if (fandom.isEmpty()) b.fandom.isBlank() else fandom in parts(b.fandom)) &&
            (pairing == null || pairing in parts(b.pairing)) && (completion == null || b.completion == completion.name) && (age == null || b.ageRating == age) &&
            (without.isEmpty() || parts(b.tags).none { it in without }) &&
            (length == null || b.words in length.words && b.words > 0) && (added == null || now - b.addedAt < added.days * 86_400_000L) && b.rating >= rating &&
            (text.isBlank() || text.trim().split(' ').all { w -> listOf(b.title, b.author, b.series, b.fandom, b.pairing, b.tags).any { it.contains(w, true) } })

    companion object { fun parts(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() } }
}

/** Правило умной полки; null — обычная полка, книги на неё ставит читатель. */
val Shelf.filter: LibraryFilter? get() = if (rule.isEmpty()) null else runCatching { AppJson.decodeFromString(LibraryFilter.serializer(), rule) }.getOrNull()
val Shelf.smart get() = rule.isNotEmpty()

internal fun List<Book>.sort(by: SortBy) = when (by) {
    SortBy.RECENT -> this
    SortBy.TITLE -> sortedBy { it.title.lowercase() }
    SortBy.AUTHOR -> sortedWith(compareBy({ it.author.lowercase() }, { it.series }, { it.seriesIndex ?: 0.0 }, { it.title.lowercase() }))
    // Книги без фандома — в конце.
    SortBy.FANDOM -> sortedWith(compareBy({ it.fandom.isBlank() }, { it.fandom.lowercase() }, { it.title.lowercase() }))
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
    val books by app.books.collectAsState(emptyList())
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
    val folder = rememberFolderPicker()
    LaunchedEffect(nav.wanted) { nav.wanted?.let { text = ""; inside = false; set(it); nav.wanted = null } }
    var sorting by remember { mutableStateOf(false) }
    val rules = remember(shelves) { shelves.mapNotNull { sh -> sh.filter?.let { sh to it } } }
    val pairs = remember(links) { links.map { it.shelfId to it.bookId }.toSet() }
    val hasPapers = remember(books) { books.any { it.isDocument } }
    var shown by remember { mutableStateOf<List<Book>?>(null) }
    LaunchedEffect(books, text, inside, filter, pairs) {
        shown = withContext(Dispatchers.Default) { books.filter { filter.matches(it, if (inside) "" else text, pairs, System.currentTimeMillis(), text.isNotBlank()) }.sort(filter.sort) }
    }
    androidx.activity.compose.BackHandler(picked.isNotEmpty()) { picked.clear() }

    val body = @Composable { m: Modifier ->
        Column(m) {
            OutlinedTextField(
                text, { text = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp), singleLine = true, shape = RoundedCornerShape(18.dp),
                placeholder = { Text(stringResource(if (inside) R.string.search_inside else R.string.search_library), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (text.isNotEmpty()) IconAction(Icons.Default.Close, R.string.clear) { text = "" } },
            )
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
                @Composable fun Chip(on: Boolean, label: String, f: () -> Unit) = FilterChip(on, f, { Text(label) }, shape = RoundedCornerShape(10.dp))
                // Поиск внутри книг нужен, только когда уже что-то ищут.
                if (inside || text.isNotEmpty()) Chip(inside, stringResource(R.string.in_text)) { inside = !inside }
                // Выбранный фандом стоит первым: сразу видно, почему список короткий.
                filter.fandom?.let { f -> Chip(true, f.ifEmpty { stringResource(R.string.without_fandom) } + "  ✕") { set(filter.copy(fandom = null)) } }
                Chip(!filter.active, stringResource(R.string.all)) { set(LibraryFilter(sort = filter.sort)) }
                if (filter.documents || hasPapers) Chip(filter.documents, stringResource(R.string.documents)) { set(LibraryFilter(sort = filter.sort, documents = !filter.documents)) }
                rules.forEach { (sh, rule) -> Chip(filter == rule, "✦ " + sh.name) { set(if (filter == rule) LibraryFilter() else rule) } }
                Chip(filter.favorite, stringResource(R.string.favorites)) { set(filter.copy(favorite = !filter.favorite)) }
                val used = remember(books) { books.map { it.status }.toSet() }
                (listOf(BookStatus.PLANNED, BookStatus.READING) + BookStatus.entries.filter { it in used && it != BookStatus.PLANNED && it != BookStatus.READING }).forEach { st ->
                    Chip(filter.status == st, stringResource(statusLabel(st))) { set(filter.copy(status = if (filter.status == st) null else st)) }
                }
                if (filter.fandom == null && books.any { it.fandom.isNotBlank() }) Chip(false, stringResource(R.string.fandoms) + " ›") { nav.open(Route.Fandoms) }
                shelves.filter { !it.smart }.forEach { sh -> Chip(filter.shelf == sh.id, sh.name) { set(filter.copy(shelf = if (filter.shelf == sh.id) null else sh.id)) } }
            }
            Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.books_shown, shown?.size ?: 0), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box {
                    TextButton({ sorting = true }) { Text(stringResource(sortLabel(filter.sort))); Icon(Icons.Default.ArrowDropDown, stringResource(R.string.sort)) }
                    DropdownMenu(sorting, { sorting = false }) { SortBy.entries.forEach { by -> DropdownMenuItem({ Text(stringResource(sortLabel(by))) }, { sorting = false; set(filter.copy(sort = by)) }) } }
                }
                IconAction(Icons.Default.FilterList, R.string.filters, tint = if (filter.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) { filters = true }
                IconAction(if (s.grid) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView, R.string.toggle_view) { app.update { it.copy(grid = !it.grid) } }
                Box {
                    IconAction(Icons.Default.MoreVert, R.string.more) { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.all_notes)) }, { menu = false; nav.open(Route.Notes) })
                        DropdownMenuItem({ Text(stringResource(R.string.words_training)) }, { menu = false; nav.open(Route.Training) })
                        DropdownMenuItem({ Text(stringResource(R.string.audiobooks)) }, { menu = false; nav.open(Route.Audio) })
                        DropdownMenuItem({ Text(stringResource(R.string.dictionaries)) }, { menu = false; nav.open(Route.Rules) })
                        DropdownMenuItem({ Text(stringResource(R.string.duplicates)) }, { menu = false; nav.open(Route.Duplicates) })
                    }
                }
            }
            ScanBar()
            val list = shown
            fun click(b: Book) { if (picked.isEmpty()) nav.open(Route.Card(b.id)) else if (!picked.remove(b.id)) picked += b.id }
            fun hold(b: Book) { if (b.id !in picked) picked += b.id }
            when {
                inside && text.trim().length >= 3 -> ContentResults(text, list.orEmpty())
                list == null -> {}
                books.isEmpty() -> EmptyLibrary(add, folder)
                // На полке одни документы: пустой список без объяснения выглядел бы пропажей.
                list.isEmpty() && hasPapers && !filter.active && text.isBlank() -> Empty(stringResource(R.string.only_documents), stringResource(R.string.only_documents_hint)) { Button({ set(LibraryFilter(documents = true)) }) { Text(stringResource(R.string.documents)) } }
                list.isEmpty() -> Empty(stringResource(R.string.nothing_found), stringResource(R.string.nothing_found_hint)) { TextButton({ text = ""; set(LibraryFilter()) }) { Text(stringResource(R.string.reset_filters)) } }
                s.grid -> LazyVerticalGrid(GridCells.Adaptive(100.dp), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    items(list, key = { it.id }) { b ->
                        Column(Modifier.combinedClickable(onLongClick = { hold(b) }) { click(b) }) {
                            Box {
                                Cover(b, Modifier.alpha(if (b.id in picked) 0.5f else 1f), badges = true)
                                if (b.id in picked) Icon(Icons.Default.CheckCircle, null, Modifier.align(Alignment.Center), tint = MaterialTheme.colorScheme.primary)
                                if (b.newChapters > 0 || b.pending) Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) { Badge(if (b.newChapters > 0) "+${b.newChapters}" else "~") }
                            }
                            BookTitle(b)
                        }
                    }
                }
                else -> LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
                    items(list, key = { it.id }) { b -> BookRow(b, Modifier.combinedClickable(onLongClick = { hold(b) }) { click(b) }, b.id in picked) }
                }
            }
        }
    }
    if (picked.isEmpty()) TabScreen(stringResource(R.string.library_title), actions = { AddButton() }, content = body)
    else Screen(stringResource(R.string.selected_count, picked.size), { picked.clear() }, actions = {
        IconAction(Icons.Default.Edit, R.string.edit) { batch = true }
        IconAction(Icons.Default.Delete, R.string.delete) { removing = true }
    }, content = body)
    if (filters) Sheet({ filters = false }) { Filters(filter, books, shelves, ::set) }
    if (batch) BatchEdit(picked.toList(), shelves.filter { !it.smart }) { batch = false; picked.clear() }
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
private fun Filters(f: LibraryFilter, books: List<Book>, all: List<Shelf>, set: (LibraryFilter) -> Unit) {
    val app = LocalContext.current.app
    var naming by remember { mutableStateOf(false) }
    var ruling by remember { mutableStateOf(false) }
    var dropping by remember { mutableStateOf<Shelf?>(null) }
    val (smart, shelves) = remember(all) { all.partition { it.smart } }
    val here = smart.firstOrNull { it.filter == f }
    Column(Modifier.fillMaxHeight(0.9f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Section(stringResource(R.string.smart_shelves))
        Hint(stringResource(if (f.active) R.string.smart_ready else R.string.smart_hint), Modifier.padding(horizontal = 20.dp))
        if (f.active && here == null) Button({ ruling = true }, Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) { Text(stringResource(R.string.smart_save)) }
        Choice(smart, { it == here }, { it.name }) { sh -> sh.filter?.let { set(if (sh == here) LibraryFilter() else it) } }
        here?.let { sh -> TextButton({ dropping = sh }, Modifier.padding(horizontal = 12.dp)) { Text(stringResource(R.string.delete_shelf, sh.name)) } }
        Section(stringResource(R.string.status))
        Choice(BookStatus.entries, { it == f.status }, { stringResource(statusLabel(it)) }) { set(f.copy(status = if (f.status == it) null else it)) }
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
        fun Values(title: Int, current: String?, of: (Book) -> List<String>, pick: (String?) -> Unit) {
            val top = remember(books) { books.flatMap(of).filter { it.isNotBlank() }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(30) }
            if (top.isEmpty()) return
            Section(stringResource(title))
            Choice(top, { it == current }, { it }) { pick(if (it == current) null else it) }
        }
        Values(R.string.series, f.series, { listOf(it.series) }) { set(f.copy(series = it)) }
        Values(R.string.genre, f.genre, { LibraryFilter.parts(it.genre) }) { set(f.copy(genre = it)) }
        Values(R.string.fandom, f.fandom, { LibraryFilter.parts(it.fandom) }) { set(f.copy(fandom = it)) }
        Values(R.string.pairing, f.pairing, { LibraryFilter.parts(it.pairing) }) { set(f.copy(pairing = it)) }
        if (books.any { it.completion.isNotEmpty() }) {
            Section(stringResource(R.string.fic_status))
            Choice(Completion.entries, { it == f.completion }, { stringResource(completionLabel(it)) }) { set(f.copy(completion = if (f.completion == it) null else it)) }
        }
        Values(R.string.age_rating, f.age, { listOf(it.ageRating) }) { set(f.copy(age = it)) }
        val tags = remember(books) { books.flatMap { LibraryFilter.parts(it.tags) }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(40) }
        if (tags.isNotEmpty()) {
            Section(stringResource(R.string.hide_tags))
            Choice((f.without + tags).toList(), { it in f.without }, { it }) { set(f.copy(without = if (it in f.without) f.without - it else f.without + it, tag = f.tag.takeIf { t -> t != it })) }
        }
        Values(R.string.tags, f.tag, { LibraryFilter.parts(it.tags) }) { set(f.copy(tag = it)) }
        Values(R.string.language, f.language, { listOf(it.language) }) { set(f.copy(language = it)) }
        Values(R.string.folder, f.folder, { listOf(it.folder) }) { set(f.copy(folder = it)) }
        TextButton({ set(LibraryFilter(sort = f.sort)) }, Modifier.padding(12.dp)) { Text(stringResource(R.string.reset_filters)) }
    }
    if (naming) InputDialog(stringResource(R.string.new_shelf), onDismiss = { naming = false }) { n -> if (n.isNotBlank()) app.scope.launch { app.dao.save(Shelf(UUID.randomUUID().toString(), n)) } }
    if (ruling) InputDialog(stringResource(R.string.smart_save), label = stringResource(R.string.title), onDismiss = { ruling = false }) { n ->
        val name = n.trim()
        // Полка с тем же названием получает новое правило: так умную полку и правят.
        val id = smart.firstOrNull { it.name.equals(name, true) }?.id ?: UUID.randomUUID().toString()
        if (name.isNotEmpty()) app.scope.launch { app.dao.save(Shelf(id, name, AppJson.encodeToString(LibraryFilter.serializer(), f))) }
    }
    dropping?.let { sh ->
        ConfirmDialog(stringResource(R.string.delete_shelf, sh.name), stringResource(R.string.delete_shelf_hint), stringResource(R.string.delete), { dropping = null }) {
            set(if (sh.smart) LibraryFilter() else f.copy(shelf = null))
            app.scope.launch { app.dao.clearShelf(sh.id); app.dao.deleteShelf(sh.id) }
        }
    }
}

private fun sortLabel(s: SortBy) = when (s) {
    SortBy.RECENT -> R.string.sort_recent; SortBy.TITLE -> R.string.title; SortBy.AUTHOR -> R.string.author; SortBy.FANDOM -> R.string.fandom; SortBy.ADDED -> R.string.added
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
    var kind by remember { mutableStateOf<BookKind?>(null) }
    val names = listOf(R.string.author, R.string.series, R.string.genre, R.string.fandom, R.string.tags, R.string.language)
    val values = remember { mutableStateListOf(*Array(names.size) { "" }) }
    Sheet(onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
            Section(stringResource(R.string.selected_count, ids.size))
            Hint(stringResource(R.string.batch_hint), Modifier.padding(horizontal = 20.dp))
            names.forEachIndexed { i, n -> OutlinedTextField(values[i], { values[i] = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), label = { Text(stringResource(n)) }, singleLine = true) }
            Section(stringResource(R.string.status))
            Choice(BookStatus.entries, { it == status }, { stringResource(statusLabel(it)) }) { status = if (status == it) null else it }
            Section(stringResource(R.string.move_to))
            Choice(listOf(BookKind.BOOK, BookKind.DOCUMENT), { it == kind }, { stringResource(if (it == BookKind.BOOK) R.string.kind_books else R.string.documents) }) { kind = if (kind == it) null else it }
            if (shelves.isNotEmpty()) { Section(stringResource(R.string.add_to_shelf)); Choice(shelves, { it.id == shelf }, { it.name }) { shelf = if (shelf == it.id) null else it.id } }
            Button({
                val v = values.map { it.trim() }
                app.scope.launch {
                    for (id in ids) {
                        app.library.edit(id) { b ->
                            fun String.or(old: String) = ifEmpty { old }
                            b.copy(author = v[0].or(b.author), series = v[1].or(b.series), genre = v[2].or(b.genre), fandom = v[3].or(b.fandom), tags = v[4].or(b.tags), language = v[5].or(b.language), kind = kind ?: b.kind)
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
