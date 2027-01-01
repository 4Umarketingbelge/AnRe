package app.anre.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.core.Anchor
import app.anre.core.ReadingStats
import app.anre.core.SessionInfo
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.data.HomeBlock
import app.anre.data.ImportResult
import app.anre.data.Session
import app.anre.reader.Sheet
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.produceState
import app.anre.core.Suggestion
import app.anre.core.Taste
import app.anre.core.TasteField
import app.anre.core.Traits
import app.anre.reader.RECENT_PLACES
import app.anre.reader.ReadingPlace
import app.anre.reader.SeriesOrder
import app.anre.reader.readingNow
import app.anre.reader.recentBooks
import app.anre.data.Shelf
import app.anre.data.ShelfBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun List<Session>.stats() = ReadingStats(map { SessionInfo(it.bookId, it.start, it.durationMs, it.words) })

fun importMessage(context: Context, r: List<ImportResult>): String {
    val (papers, books) = r.filterIsInstance<ImportResult.Added>().partition { it.book.isDocument }
    val added = books.size
    val same = r.count { it is ImportResult.Duplicate }
    val failed = r.filterIsInstance<ImportResult.Failed>()
    return listOfNotNull(
        if (added > 0) context.resources.getQuantityString(R.plurals.books_added, added, added) else null,
        if (papers.isNotEmpty()) context.getString(R.string.documents_added, papers.size) else null,
        if (same > 0) context.getString(R.string.already_have, same) else null,
        failed.singleOrNull()?.let { "${it.name}: ${context.getString(errorLabel(it.error))}" } ?: if (failed.isNotEmpty()) context.getString(R.string.not_imported, failed.size) else null,
    ).joinToString(". ").ifEmpty { context.getString(R.string.nothing_found) }
}

/** Выбор файлов через системное окно: доступ ко всей памяти приложению не нужен. */
@Composable
fun rememberImporter(): () -> Unit {
    val context = LocalContext.current
    val app = context.app
    val snackbar = LocalSnackbar.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) app.scope.launch {
            val r = uris.flatMap { app.library.import(it) }
            snackbar.showSnackbar(importMessage(context, r))
        }
    }
    return { launcher.launch(arrayOf("*/*")) }
}

fun date(ms: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))

@Composable
fun HomeScreen() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val s = LocalSettings.current
    val all by app.books.collectAsState(null)
    val sessions by app.sessions.collectAsState(emptyList())
    val habits by app.habits.book.collectAsState(null)
    val add = rememberImporter()
    val folder = rememberFolderPicker()
    var picking by remember { mutableStateOf(false) }
    var arrange by remember { mutableStateOf(false) }
    val shelves by app.dao.shelves().collectAsState(emptyList())
    val links by app.dao.shelfBooks().collectAsState(emptyList())
    val stats = remember(sessions) { sessions.stats() }
    val wpm = remember(sessions) { ReadingStats.wordsPerMinute(sessions.map { SessionInfo(it.bookId, it.start, it.durationMs, it.words) }) }

    val books = all
    // Документы видны в «Сейчас читаю» и «Недавних», а в счёт книг и советы не идут.
    val own = remember(books) { books.orEmpty().filter { !it.isDocument } }
    // Большая библиотека читается не мгновенно, а открыть начатую книгу хочется сразу.
    val last by produceState<ReadingPlace?>(null) {
        val b = app.dao.lastOpened() ?: return@produceState
        val set = app.settings.data.first()
        value = readingNow(if (set.joins(b)) app.dao.allBooks().sortedByDescending { it.openedAt ?: 0 } else listOf(b), set, 1).firstOrNull()
    }
    val reading = remember(books, s.joined) { books?.let { readingNow(it, s, RECENT_PLACES) }.orEmpty() }
    val recent = remember(books, s.joined) { books?.let { recentBooks(it, s, 12) }.orEmpty() }
    val rows by produceState(HomeRows(), books, shelves, links) { value = if (books == null) HomeRows() else withContext(Dispatchers.Default) { HomeRows.of(books, shelves, links) } }
    val forYou = rows.forYou

    // Экран один и тот же до и после загрузки: иначе открытое меню закрылось бы само.
    TabScreen(stringResource(R.string.app_name), actions = { AddButton() }) { m ->
        if (books == null) { Column(m) { last?.let { ReadingCards(listOf(it), wpm) } }; return@TabScreen }
        if (books.isEmpty()) {
            Column(m) { ScanBar(); Box(Modifier.fillMaxSize(), Alignment.Center) { EmptyLibrary(add, folder) } }
            return@TabScreen
        }
        LazyColumn(m, contentPadding = PaddingValues(bottom = 24.dp)) {
            if (reading.isNotEmpty()) item { ReadingCards(reading, wpm) }
            if (s.backupFolder.isNotEmpty() && s.backupFailed) item {
                ActionRow(stringResource(R.string.auto_backup_failed), stringResource(R.string.auto_backup_failed_hint), Icons.Default.Warning) { nav.settings(SettingsPart.BACKUP) }
            }
            item { Counts(own) }
            item {
                FilledTonalButton({ picking = true }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), shape = RoundedCornerShape(16.dp)) {
                    Icon(Icons.Default.AutoAwesome, null, Modifier.padding(end = 8.dp)); Text(stringResource(R.string.what_to_read))
                }
            }
            if (s.backupFolder.isEmpty() && !s.backupAsked && books.size >= OFFER_BACKUP_FROM && books.any { it.openedAt != null }) item { BackupOffer() }
            item { ScanBar() }
            for (block in s.homeBlocks.filter { it !in s.hiddenHome }) when (block) {
                HomeBlock.HABITS -> if (habits?.on == true) item { HabitsHome(habits!!, sessions) }
                HomeBlock.FOR_YOU -> shelf(R.string.home_for_you, forYou.map { it.first }, null, { b -> forYou.first { it.first.id == b.id }.second.let { s -> stringResource(reasonLabel(s.field), if (s.field == TasteField.AUTHOR) s.because else s.value, s.because) } }) { nav.open(Route.Card(it.id)) }
                HomeBlock.RECENT -> shelf(R.string.home_recent, recent, { nav.library(LibraryFilter()) }) { nav.read(it.id) }
                HomeBlock.ADDED -> shelf(R.string.home_added, rows.added, { nav.library(LibraryFilter(sort = SortBy.ADDED)) }) { nav.open(Route.Card(it.id)) }
                HomeBlock.PLANNED -> shelf(R.string.home_planned, own.filter { it.status == BookStatus.PLANNED }.take(12), { nav.library(LibraryFilter(BookStatus.PLANNED)) }) { nav.open(Route.Card(it.id)) }
                HomeBlock.FANDOMS -> item { FandomStrip(rows.fandoms) }
                HomeBlock.SMART -> rows.smart.forEach { (sh, list) -> shelf({ "✦ " + sh.name }, list, { sh.filter?.let(nav::library) }) { nav.open(Route.Card(it.id)) } }
                HomeBlock.SERIES -> shelf(R.string.home_series, rows.next, null) { nav.open(Route.Card(it.id)) }
                HomeBlock.QUOTE -> item { QuoteOfDay() }
                HomeBlock.AUDIO -> item { AudioShelfRow() }
                HomeBlock.WORDS -> item { WordsDue() }
                HomeBlock.UPDATES -> {
                    val fresh = books.filter { it.pending || it.newChapters > 0 }
                    if (fresh.isNotEmpty()) {
                        item { ShelfTitle(stringResource(R.string.home_updates)) }
                        items(fresh, key = { "u" + it.id }) { UpdateRow(it) }
                    }
                }
                HomeBlock.STATS -> if (s.stats) item {
                    val today = LocalDate.now()
                    val minutes = ((stats.byDay[today] ?: 0) / 60_000).toInt()
                    ShelfTitle(stringResource(R.string.reading_today)) { nav.tab(3) }
                    Card({ nav.tab(3) }, Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.today_of_goal, duration(minutes), duration(s.goalMinutes)))
                            LinearProgressIndicator({ (minutes.toFloat() / s.goalMinutes.coerceAtLeast(1)).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                            val streak = stats.streak(today)
                            if (streak > 0) Hint(pluralStringResource(R.plurals.streak, streak, streak))
                        }
                    }
                }
            }
            item { TextButton({ arrange = true }, Modifier.padding(start = 8.dp, top = 16.dp)) { Icon(Icons.Default.Dashboard, null, Modifier.padding(end = 8.dp)); Text(stringResource(R.string.arrange_home)) } }
        }
    }
    if (picking) PickSheet(own, wpm) { picking = false }
    if (arrange) Sheet({ arrange = false }) {
        Section(stringResource(R.string.arrange_home))
        s.homeBlocks.forEachIndexed { i, b ->
            if (b == HomeBlock.HABITS && habits?.on != true) return@forEachIndexed
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    SwitchRow(stringResource(homeLabel(b)), b !in s.hiddenHome) { on -> app.update { it.copy(hiddenHome = if (on) it.hiddenHome - b else it.hiddenHome + b) } }
                }
                fun move(d: Int) = app.update { st -> st.copy(home = st.homeBlocks.toMutableList().apply { val from = indexOf(b); add((from + d).coerceIn(0, lastIndex), removeAt(from)) }) }
                IconAction(Icons.Default.ArrowUpward, R.string.move_up, enabled = i > 0) { move(-1) }
                IconAction(Icons.Default.ArrowDownward, R.string.move_down, enabled = i < s.homeBlocks.lastIndex) { move(1) }
            }
        }
    }
}

/** С такого числа книг библиотеку уже жалко потерять. */
private const val OFFER_BACKUP_FROM = 5

/** Копия выключена, пока не выбрана папка, а узнать о ней больше неоткуда. Отказ запоминается навсегда. */
@Composable
private fun BackupOffer() {
    val app = LocalContext.current.app
    val pick = rememberBackupFolder { app.scope.launch { app.backup.auto() } }
    Surface(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), RoundedCornerShape(18.dp), MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 6.dp), Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.backup_offer), style = MaterialTheme.typography.titleMedium)
            Hint(stringResource(R.string.backup_offer_hint))
            Row(Modifier.fillMaxWidth(), Arrangement.End) {
                TextButton({ app.update { it.copy(backupAsked = true) } }) { Text(stringResource(R.string.not_now)) }
                TextButton({ pick(null) }) { Text(stringResource(R.string.choose_folder)) }
            }
        }
    }
}

private fun reasonLabel(f: TasteField) = when (f) {
    TasteField.PAIRING -> R.string.same_pairing
    TasteField.AUTHOR -> R.string.same_author
    TasteField.FANDOM -> R.string.same_fandom
    TasteField.TAG, TasteField.GENRE -> R.string.same_tag
    TasteField.CHARACTER -> R.string.same_character
}

private fun Book.traits() = Traits(id, title, author, fandom, pairing, characters, tags, genre)

/** Ряды главной, которые требуют прохода по всей библиотеке. Считаются в стороне от экрана. */
class HomeRows(
    val forYou: List<Pair<Book, Suggestion>> = emptyList(), val next: List<Book> = emptyList(), val added: List<Book> = emptyList(),
    val fandoms: List<Pair<String, List<Book>>> = emptyList(), val smart: List<Pair<Shelf, List<Book>>> = emptyList(),
) {
    companion object {
        fun of(all: List<Book>, shelves: List<Shelf>, links: List<ShelfBook>): HomeRows {
            val books = all.filter { !it.isDocument }
            val order = SeriesOrder(books)
            val pairs = links.mapTo(HashSet()) { it.shelfId to it.bookId }
            val now = System.currentTimeMillis()
            return HomeRows(
                forYou(books, order = order),
                books.filter { it.status == BookStatus.FINISHED }.mapNotNull(order::next).filter { it.openedAt == null }.distinctBy { it.id }.take(12),
                books.sortedByDescending { it.addedAt }.take(12), byFandom(books).take(12),
                shelves.mapNotNull { sh -> sh.filter?.let { f -> sh to all.filter { f.matches(it, "", pairs, now) }.sort(f.sort).take(12) } },
            )
        }
    }
}

/** Непрочитанное с полки, похожее на то, что понравилось. */
fun forYou(books: List<Book>, limit: Int = 12, order: SeriesOrder = SeriesOrder(books)): List<Pair<Book, Suggestion>> {
    val read = books.mapNotNull { b ->
        val like = when {
            b.rating in 1..2 -> -1.0
            b.rating > 3 || b.favorite || b.timesRead > 1 -> (if (b.rating == 5) 1.5 else 1.0) + (if (b.favorite) 0.5 else 0.0)
            b.status == BookStatus.DROPPED -> -0.6
            b.status == BookStatus.FINISHED -> 0.3
            else -> return@mapNotNull null
        }
        b.traits() to like
    }
    val fresh = books.filter { it.status in setOf(BookStatus.NEW, BookStatus.PLANNED) && it.openedAt == null && it.problem.isEmpty() && it.rating == 0 }
        // Третий том раньше первого никому не нужен.
        .filter { b -> b.series.isBlank() || (b.seriesIndex ?: 1.0) <= 1.0 || order.previous(b)?.status == BookStatus.FINISHED }
    val byId = fresh.associateBy { it.id }
    return Taste.suggest(read, fresh.map { it.traits() }, limit).map { byId.getValue(it.id) to it }
}

private fun homeLabel(b: HomeBlock) = when (b) {
    HomeBlock.HABITS -> R.string.habits
    HomeBlock.FOR_YOU -> R.string.home_for_you
    HomeBlock.RECENT -> R.string.home_recent
    HomeBlock.UPDATES -> R.string.home_updates
    HomeBlock.FANDOMS -> R.string.fandoms
    HomeBlock.SERIES -> R.string.home_series
    HomeBlock.PLANNED -> R.string.home_planned
    HomeBlock.ADDED -> R.string.home_added
    HomeBlock.STATS -> R.string.reading_today
    HomeBlock.QUOTE -> R.string.quote_day
    HomeBlock.WORDS -> R.string.words_training
    HomeBlock.SMART -> R.string.smart_shelves
    HomeBlock.AUDIO -> R.string.audiobooks
}

private fun androidx.compose.foundation.lazy.LazyListScope.shelf(title: Int, books: List<Book>, onAll: (() -> Unit)?, note: (@Composable (Book) -> String)? = null, onOpen: (Book) -> Unit) =
    shelf({ stringResource(title) }, books, onAll, note, onOpen)

private fun androidx.compose.foundation.lazy.LazyListScope.shelf(title: @Composable () -> String, books: List<Book>, onAll: (() -> Unit)?, note: (@Composable (Book) -> String)? = null, onOpen: (Book) -> Unit) {
    if (books.isEmpty()) return
    item { ShelfTitle(title(), onAll) }
    item {
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            items(books, key = { it.id }) { b ->
                Column(Modifier.width(112.dp).clickable { onOpen(b) }) {
                    Cover(b, Modifier.opens(b.id), badges = true)
                    BookTitle(b)
                    if (note != null) Text(note(b), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
fun BookTitle(b: Book) {
    Text(b.title, Modifier.padding(top = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
    if (b.author.isNotBlank()) Text(b.author, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun EmptyLibrary(files: () -> Unit, folder: () -> Unit) = Empty(stringResource(R.string.empty_library), stringResource(R.string.empty_library_hint)) {
    Button(folder) { Text(stringResource(R.string.add_whole_folder)) }
    OutlinedButton(files) { Text(stringResource(R.string.pick_files)) }
}

/** Сколько книг всего, в чтении и прочитано. Касание открывает соответствующую полку. */
@Composable
private fun Counts(books: List<Book>) {
    val nav = LocalNav.current
    Surface(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), RoundedCornerShape(18.dp), MaterialTheme.colorScheme.surfaceContainer) {
        Row {
            @Composable fun Count(n: Int, label: Int, filter: LibraryFilter) = Column(
                Modifier.weight(1f).clickable { nav.library(filter) }.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(n.toString(), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Count(books.size, R.string.count_all, LibraryFilter())
            Count(books.count { it.status == BookStatus.READING }, R.string.status_reading, LibraryFilter(BookStatus.READING))
            Count(books.count { it.status == BookStatus.FINISHED }, R.string.status_finished, LibraryFilter(BookStatus.FINISHED))
        }
    }
}

/** Последние открытые книги: первой та, которую читали только что, остальные листаются вбок. */
@Composable
private fun ReadingCards(places: List<ReadingPlace>, wpm: Int) {
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { places.size }
    // Открыли другую книгу — она встала первой, и показать надо её, а не место, где остановилась прокрутка.
    val first = places.first().book.id
    var shownFirst by rememberSaveable { mutableStateOf(first) }
    LaunchedEffect(first) { if (shownFirst != first) { pager.scrollToPage(0); shownFirst = first } }
    // Карточки одной высоты: иначе при прокрутке прыгало бы всё, что ниже.
    var tallest by remember(places.map { it.book.id }, LocalConfiguration.current) { mutableIntStateOf(0) }
    Column(Modifier.padding(vertical = 6.dp)) {
        HorizontalPager(
            pager, contentPadding = PaddingValues(horizontal = 20.dp), pageSpacing = 8.dp, beyondViewportPageCount = RECENT_PLACES,
            key = { places[it].book.id }, userScrollEnabled = places.size > 1,
        ) { i ->
            val current = i == pager.currentPage
            val card = Modifier.heightIn(min = with(LocalDensity.current) { tallest.toDp() }).onSizeChanged { if (it.height > tallest) tallest = it.height }
            Current(places[i], wpm, current, card) { scope.launch { pager.animateScrollToPage(i) } }
        }
        if (places.size > 1) Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
            val on = MaterialTheme.colorScheme.primary
            val off = MaterialTheme.colorScheme.outline
            repeat(places.size) { i ->
                Box(Modifier.size(7.dp).then(if (i == pager.currentPage) Modifier.background(on, CircleShape) else Modifier.border(1.dp, off, CircleShape)))
            }
        }
    }
}

/** Главная карточка: одно касание — и книга открыта на том же месте. Касание края соседней карточки ([current] — нет) только подвигает её. */
@Composable
private fun Current(place: ReadingPlace, wpm: Int, current: Boolean, modifier: Modifier, onShow: () -> Unit) {
    val b = place.book
    val nav = LocalNav.current
    val app = LocalContext.current.app
    var left by remember(b.id) { mutableStateOf<Int?>(null) }
    LaunchedEffect(b.id, b.progress, b.ready) {
        left = if (b.bookFormat.isPaged || !b.ready) null else runCatching {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val chapters = app.files.index(app.files.content(b.id)).chapters
                val total = chapters.sumOf { it.chars }
                val end = chapters.take(b.chapter + 1).sumOf { it.chars }
                val c = chapters.getOrNull(b.chapter) ?: return@withContext 0
                if (c.chars == 0) 0 else (((end - b.progress * total) / c.chars).coerceIn(0f, 1f) * c.words).toInt()
            }
        }.getOrNull()
    }
    val plain = LocalSettings.current.eink
    // Пейзаж тёмный при любой теме, поэтому и надписи на нём всегда светлые.
    val ink = if (plain) Color.Black else Color(0xFFF4F0E8)
    val soft = if (plain) Color.Black else Color(0xFFC9C5CF)
    val tint = rememberCoverColors(b)
    val gold = if (plain) Color.Black else tint?.let { Color(it.accent) } ?: Gold
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .then(if (plain) Modifier.border(1.dp, Color.Black, RoundedCornerShape(24.dp)) else Modifier.nightLandscape(tint)).clickable { if (current) nav.read(b.id) else onShow() },
        Alignment.CenterStart,
    ) {
        Row(Modifier.padding(18.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Cover(b, Modifier.width(98.dp).then(if (current) Modifier.opens(b.id) else Modifier))
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.reading_now).uppercase(), Modifier.padding(bottom = 6.dp), color = gold, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Text(b.title, color = ink, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (b.author.isNotBlank()) Text(b.author, color = soft, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (place.joined) Text(stringResource(R.string.joined_place, b.series.trim(), place.number, place.volumes.size), color = soft, style = MaterialTheme.typography.bodySmall)
                Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    LinearProgressIndicator({ place.progress }, Modifier.weight(1f), color = gold, trackColor = soft.copy(alpha = 0.35f))
                    Text(percent(place.progress), color = ink, style = MaterialTheme.typography.labelLarge)
                }
                left?.let { Text(stringResource(R.string.time_left, duration(ReadingStats.minutesLeft(it, wpm)), duration(ReadingStats.minutesLeft(place.wordsLeft, wpm))), color = soft, style = MaterialTheme.typography.bodySmall) }
                Button({ nav.read(b.id) }, Modifier.padding(top = 8.dp), colors = ButtonDefaults.buttonColors(gold, if (plain) Color.White else Color(0xFF2B2010))) { Text(stringResource(R.string.continue_reading)) }
            }
        }
    }
}

@Composable
fun UpdateRow(b: Book) {
    val nav = LocalNav.current
    val app = LocalContext.current.app
    Row(Modifier.fillMaxWidth().clickable { nav.open(Route.Card(b.id)) }.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Cover(b, Modifier.width(44.dp))
        Column(Modifier.weight(1f)) {
            Text(b.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val onSite = b.firstNewChapter == null
            Hint(if (b.pending) stringResource(R.string.text_changed) else if (onSite) stringResource(R.string.site_news, b.newChapters) else pluralStringResource(R.plurals.new_chapters, b.newChapters, b.newChapters))
        }
        if (b.pending) TextButton({ nav.open(Route.Diff(b.id)) }) { Text(stringResource(R.string.compare)) }
        else b.firstNewChapter?.let { c ->
            TextButton({ app.scope.launch { app.dao.clearNew(b.id) }; nav.read(b.id, Anchor(c)) }) { Text(stringResource(R.string.read)) }
        } ?: TextButton({ app.scope.launch { app.sources.seenOnSite(b) }; nav.open(Route.Site(b.sourceUrl)) }) { Text(stringResource(R.string.site_open)) }
    }
}
