package app.anrune.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.anrune.LocalNav
import app.anrune.R
import app.anrune.Route
import app.anrune.app
import app.anrune.core.Anchor
import app.anrune.core.ReadingStats
import app.anrune.core.SessionInfo
import app.anrune.data.Book
import app.anrune.data.BookStatus
import app.anrune.data.HomeBlock
import app.anrune.data.ImportResult
import app.anrune.data.Session
import app.anrune.reader.Sheet
import app.anrune.reader.nextInSeries
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date

fun List<Session>.stats() = ReadingStats(map { SessionInfo(it.bookId, it.start, it.durationMs, it.words) })

fun importMessage(context: Context, r: List<ImportResult>): String {
    val added = r.count { it is ImportResult.Added }
    val same = r.count { it is ImportResult.Duplicate }
    val failed = r.filterIsInstance<ImportResult.Failed>()
    return listOfNotNull(
        if (added > 0) context.resources.getQuantityString(R.plurals.books_added, added, added) else null,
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
    val all by app.dao.books().collectAsState(null)
    val sessions by app.dao.sessions().collectAsState(emptyList())
    val add = rememberImporter()
    var arrange by remember { mutableStateOf(false) }
    val books = all ?: return
    val stats = remember(sessions) { sessions.stats() }
    val wpm = remember(sessions) { ReadingStats.wordsPerMinute(sessions.map { SessionInfo(it.bookId, it.start, it.durationMs, it.words) }) }

    Screen(stringResource(R.string.app_name), actions = {
        IconAction(Icons.Default.Dashboard, R.string.arrange_home) { arrange = true }
        IconAction(Icons.Default.Add, R.string.add_books, onClick = add)
    }) { m ->
        if (books.isEmpty()) {
            Box(m, Alignment.Center) { Empty(stringResource(R.string.empty_library), stringResource(R.string.empty_library_hint)) { Button(add) { Text(stringResource(R.string.add_books)) } } }
            return@Screen
        }
        LazyColumn(m, contentPadding = PaddingValues(bottom = 24.dp)) {
            books.firstOrNull { it.openedAt != null && it.status !in setOf(BookStatus.FINISHED, BookStatus.DROPPED) }?.let { b ->
                item { Current(b, wpm) }
            }
            for (block in s.home.filter { it !in s.hiddenHome }) when (block) {
                HomeBlock.RECENT -> shelf(R.string.home_recent, books.filter { it.openedAt != null }.drop(1).take(12)) { nav.read(it.id) }
                HomeBlock.ADDED -> shelf(R.string.home_added, books.filter { it.openedAt == null }.sortedByDescending { it.addedAt }.take(12)) { nav.open(Route.Card(it.id)) }
                HomeBlock.PLANNED -> shelf(R.string.home_planned, books.filter { it.status == BookStatus.PLANNED }.take(12)) { nav.open(Route.Card(it.id)) }
                HomeBlock.SERIES -> shelf(R.string.home_series, books.filter { it.status == BookStatus.FINISHED }.mapNotNull { nextInSeries(books, it) }.filter { it.openedAt == null }.distinctBy { it.id }.take(12)) { nav.open(Route.Card(it.id)) }
                HomeBlock.UPDATES -> {
                    val fresh = books.filter { it.pending || it.newChapters > 0 }
                    if (fresh.isNotEmpty()) {
                        item { Section(stringResource(R.string.home_updates)) }
                        items(fresh, key = { "u" + it.id }) { UpdateRow(it) }
                    }
                }
                HomeBlock.STATS -> if (s.stats) item {
                    val today = LocalDate.now()
                    val minutes = ((stats.byDay[today] ?: 0) / 60_000).toInt()
                    Section(stringResource(R.string.tab_stats))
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
        }
    }
    if (arrange) Sheet({ arrange = false }) {
        Section(stringResource(R.string.arrange_home))
        s.home.forEachIndexed { i, b ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    SwitchRow(stringResource(homeLabel(b)), b !in s.hiddenHome) { on -> app.update { it.copy(hiddenHome = if (on) it.hiddenHome - b else it.hiddenHome + b) } }
                }
                fun move(d: Int) = app.update { st -> st.copy(home = st.home.toMutableList().apply { val from = indexOf(b); add((from + d).coerceIn(0, lastIndex), removeAt(from)) }) }
                IconAction(Icons.Default.ArrowUpward, R.string.move_up, enabled = i > 0) { move(-1) }
                IconAction(Icons.Default.ArrowDownward, R.string.move_down, enabled = i < s.home.lastIndex) { move(1) }
            }
        }
    }
}

private fun homeLabel(b: HomeBlock) = when (b) {
    HomeBlock.RECENT -> R.string.home_recent
    HomeBlock.UPDATES -> R.string.home_updates
    HomeBlock.SERIES -> R.string.home_series
    HomeBlock.PLANNED -> R.string.home_planned
    HomeBlock.ADDED -> R.string.home_added
    HomeBlock.STATS -> R.string.tab_stats
}

private fun androidx.compose.foundation.lazy.LazyListScope.shelf(title: Int, books: List<Book>, onOpen: (Book) -> Unit) {
    if (books.isEmpty()) return
    item { Section(stringResource(title)) }
    item {
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(books, key = { it.id }) { b ->
                Column(Modifier.width(92.dp).clickable { onOpen(b) }) {
                    Cover(b)
                    Text(b.title, Modifier.padding(top = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** Главная карточка: одно касание — и книга открыта на том же месте. */
@Composable
private fun Current(b: Book, wpm: Int) {
    val nav = LocalNav.current
    val app = LocalContext.current.app
    var left by remember(b.id) { mutableStateOf<Int?>(null) }
    androidx.compose.runtime.LaunchedEffect(b.id, b.progress) {
        left = if (b.bookFormat.isPaged) null else runCatching {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val chapters = app.files.index(app.files.content(b.id)).chapters
                val total = chapters.sumOf { it.chars }
                val end = chapters.take(b.chapter + 1).sumOf { it.chars }
                val c = chapters[b.chapter]
                if (c.chars == 0) 0 else (((end - b.progress * total) / c.chars).coerceIn(0f, 1f) * c.words).toInt()
            }
        }.getOrNull()
    }
    Card({ nav.read(b.id) }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Cover(b, Modifier.width(104.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(b.title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (b.author.isNotBlank()) Text(b.author, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (b.chapterTitle.isNotBlank()) Text(b.chapterTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.secondary)
                LinearProgressIndicator({ b.progress }, Modifier.fillMaxWidth().padding(vertical = 6.dp))
                Text(percent(b.progress), style = MaterialTheme.typography.labelLarge)
                left?.let { Hint(stringResource(R.string.time_left, duration(ReadingStats.minutesLeft(it, wpm)), duration(ReadingStats.minutesLeft(b.wordsLeft, wpm)))) }
                b.openedAt?.let { Hint(stringResource(R.string.opened_on, date(it))) }
            }
        }
        Button({ nav.read(b.id) }, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) { Text(stringResource(R.string.continue_reading)) }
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
            Hint(if (b.pending) stringResource(R.string.text_changed) else pluralStringResource(R.plurals.new_chapters, b.newChapters, b.newChapters))
        }
        if (b.pending) androidx.compose.material3.TextButton({ nav.open(Route.Diff(b.id)) }) { Text(stringResource(R.string.compare)) }
        else b.firstNewChapter?.let { c ->
            androidx.compose.material3.TextButton({ app.scope.launch { app.dao.clearNew(b.id) }; nav.read(b.id, Anchor(c)) }) { Text(stringResource(R.string.read)) }
        }
    }
}
