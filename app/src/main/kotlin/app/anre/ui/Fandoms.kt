package app.anre.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.core.Completion
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.reader.Sheet
import kotlinx.coroutines.launch
import kotlin.random.Random

/** Фандом и его книги; кроссовер входит в каждый из своих фандомов. */
fun byFandom(books: List<Book>): List<Pair<String, List<Book>>> = books.flatMap { b -> LibraryFilter.parts(b.fandom).map { it to b } }
    .groupBy({ it.first }, { it.second }).toList().sortedWith(compareByDescending<Pair<String, List<Book>>> { it.second.size }.thenBy { it.first })

/** Библиотека по вселенным. Полки складываются сами: отмечать ничего не нужно. */
@Composable
fun FandomsScreen() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val all by app.books.collectAsState(emptyList())
    val books = remember(all) { all.filter { !it.isDocument } }
    val running by app.library.recognizing.collectAsState()
    val groups = remember(books) { byFandom(books) }
    val none = remember(books) { books.count { it.fandom.isBlank() } }
    Screen(stringResource(R.string.fandoms), nav::back) { m ->
        LazyColumn(m, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Hint(stringResource(R.string.fandoms_hint))
                    val r = running
                    if (r != null) { Text(stringResource(R.string.recognizing, r.first, r.second)); LinearProgressIndicator({ r.first.toFloat() / r.second.coerceAtLeast(1) }, Modifier.fillMaxWidth()) }
                    else if (none > 0) OutlinedButton({ app.recognizeFandoms() }) { Text(stringResource(R.string.recognize)) }
                }
            }
            items(groups, key = { it.first }) { (name, list) ->
                Surface({ nav.library(LibraryFilter(fandom = name)) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.padding(12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                        Box(Modifier.width(92.dp)) { list.take(3).asReversed().forEachIndexed { i, b -> Cover(b, Modifier.offset(x = ((minOf(3, list.size) - 1 - i) * 20).dp).width(48.dp)) } }
                        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Hint(stringResource(R.string.fandom_counts, list.size, list.count { it.status == BookStatus.FINISHED }))
                            val pairs = remember(list) { list.flatMap { LibraryFilter.parts(it.pairing) }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(2).joinToString(" · ") { it.key } }
                            if (pairs.isNotEmpty()) Text(pairs, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (none > 0) item { Surface({ nav.library(LibraryFilter(fandom = "")) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) { Text(stringResource(R.string.no_fandom, none), Modifier.padding(18.dp)) } }
        }
    }
}

/** Полоса фандомов на главной. */
@Composable
fun FandomStrip(groups: List<Pair<String, List<Book>>>) {
    val nav = LocalNav.current
    if (groups.isEmpty()) return
    ShelfTitle(stringResource(R.string.fandoms)) { nav.open(Route.Fandoms) }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), Arrangement.spacedBy(10.dp)) {
        groups.forEach { (name, list) ->
            Surface({ nav.library(LibraryFilter(fandom = name)) }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.padding(start = 10.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Cover(list.first(), Modifier.width(30.dp))
                    Column { Text(name, maxLines = 1, style = MaterialTheme.typography.titleSmall); Hint(stringResource(R.string.books_n, list.size)) }
                }
            }
        }
    }
}

fun completionLabel(c: Completion) = when (c) {
    Completion.DONE -> R.string.fic_done
    Completion.WIP -> R.string.fic_wip
    Completion.FROZEN -> R.string.fic_frozen
}

enum class Mood(val minutes: IntRange) { ANY(0..Int.MAX_VALUE), EVENING(1..150), WEEKEND(151..700), LONG(701..Int.MAX_VALUE) }

/** Выбирает из непрочитанного. Любимые авторы и фандомы выпадают чаще, но не всегда. */
fun pickBook(books: List<Book>, mood: Mood, onlyDone: Boolean, wpm: Int, previous: String?, random: Random = Random.Default): Book? {
    val speed = if (wpm > 0) wpm else 200
    val pool = books.filter { b ->
        b.problem.isEmpty() && b.status in setOf(BookStatus.NEW, BookStatus.PLANNED) && (mood == Mood.ANY || b.words > 0 && b.words / speed in mood.minutes) &&
            (!onlyDone || b.completion != Completion.WIP.name && b.completion != Completion.FROZEN.name)
    }.let { l -> if (l.size > 1) l.filter { it.id != previous } else l }
    if (pool.isEmpty()) return null
    val liked = books.filter { it.favorite || it.rating >= 4 || it.status == BookStatus.FINISHED }
    val authors = liked.map { it.author }.filter { it.isNotBlank() }.toSet()
    val fandoms = liked.flatMap { LibraryFilter.parts(it.fandom) }.toSet()
    val weights = pool.map { b -> 1 + (if (b.status == BookStatus.PLANNED) 2 else 0) + (if (b.author in authors) 2 else 0) + (if (LibraryFilter.parts(b.fandom).any { it in fandoms }) 2 else 0) }
    var at = random.nextInt(weights.sum())
    return pool[weights.indexOfFirst { w -> at -= w; at < 0 }]
}

/** «Что почитать?» — книга из своей библиотеки под свободное время. */
@Composable
fun PickSheet(books: List<Book>, wpm: Int, onClose: () -> Unit) {
    val nav = LocalNav.current
    var mood by remember { mutableStateOf(Mood.ANY) }
    var done by remember { mutableStateOf(false) }
    var book by remember { mutableStateOf(pickBook(books, mood, done, wpm, null)) }
    fun roll() { book = pickBook(books, mood, done, wpm, book?.id) }
    Sheet(onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
            ShelfTitle(stringResource(R.string.what_to_read))
            Choice(Mood.entries, { it == mood }, { stringResource(when (it) { Mood.ANY -> R.string.mood_any; Mood.EVENING -> R.string.mood_evening; Mood.WEEKEND -> R.string.mood_weekend; Mood.LONG -> R.string.mood_long }) }) { mood = it; roll() }
            SwitchRow(stringResource(R.string.only_done), done) { done = it; roll() }
            val b = book
            if (b == null) Hint(stringResource(R.string.pick_empty), Modifier.padding(20.dp))
            else Row(Modifier.clickable { onClose(); nav.open(Route.Card(b.id)) }.padding(20.dp), Arrangement.spacedBy(18.dp)) {
                Cover(b, Modifier.width(112.dp))
                Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                    Text(b.title, style = MaterialTheme.typography.titleLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    if (b.author.isNotBlank()) Text(b.author, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (b.fandom.isNotBlank()) Text(b.fandom, color = MaterialTheme.colorScheme.secondary)
                    if (b.words > 0) Hint(stringResource(R.string.reading_takes, duration(b.words / (if (wpm > 0) wpm else 200))))
                }
            }
            Row(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp)) {
                Button({ b?.let { onClose(); nav.read(it.id) } }, enabled = b != null) { Text(stringResource(R.string.read)) }
                OutlinedButton(::roll) { Text(stringResource(R.string.pick_again)) }
            }
        }
    }
}
