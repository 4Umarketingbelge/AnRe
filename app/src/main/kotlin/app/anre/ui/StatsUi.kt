package app.anre.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.core.ReadingStats
import app.anre.core.SessionInfo
import app.anre.core.Summary
import app.anre.data.Book
import app.anre.data.Session
import app.anre.reader.shareFile
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

private fun year(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).year

/** Любимые авторы, жанры, фандомы — по времени за книгами. */
private fun favorites(sessions: List<Session>, books: Map<String, Book>, field: (Book) -> String): List<Pair<String, Long>> =
    sessions.flatMap { s -> books[s.bookId]?.let { b -> LibraryFilter.parts(field(b)).map { it to s.durationMs } }.orEmpty() }
        .groupBy({ it.first }, { it.second }).map { it.key to it.value.sum() }.sortedByDescending { it.second }.take(3)

@Composable
fun StatsScreen() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val s = LocalSettings.current
    val sessions by app.sessions.collectAsState(emptyList())
    val list by app.books.collectAsState(emptyList())
    val habits by app.habits.book.collectAsState(null)
    val notes by app.dao.noteCount().collectAsState(0)
    val words by app.dao.wordCount().collectAsState(0)
    val heard by app.dao.heardCount().collectAsState(0)
    val books = remember(list) { list.associateBy { it.id } }
    val stats = remember(sessions) { sessions.stats() }
    var period by rememberSaveable { mutableIntStateOf(1) }
    val today = LocalDate.now()
    val from = when (period) {
        0 -> today
        1 -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        2 -> today.withDayOfMonth(1)
        else -> today.withDayOfYear(1)
    }
    TabScreen(stringResource(R.string.stats_title)) { m ->
        if (!s.stats) { Empty(stringResource(R.string.stats_off), stringResource(R.string.stats_off_hint), m) { Button({ app.update { it.copy(stats = true) } }) { Text(stringResource(R.string.turn_on)) } }; return@TabScreen }
        val sum = remember(stats, from, today) { stats.summary(from, today) }
        val inPeriod = remember(sessions, from) { val at = from.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(); sessions.filter { it.start >= at } }
        LazyColumn(m) {
            item { Choice(listOf(0, 1, 2, 3), { it == period }, { stringResource(listOf(R.string.day, R.string.week, R.string.month, R.string.year)[it]) }) { period = it } }
            item {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(10.dp)) {
                    Text(duration((sum.timeMs / 60_000).toInt()), style = MaterialTheme.typography.headlineLarge)
                    SummaryRows(sum)
                }
            }
            item {
                Section(stringResource(R.string.goals))
                Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(6.dp)) {
                    val minutes = ((stats.byDay[today] ?: 0) / 60_000).toInt()
                    Text(stringResource(R.string.today_of_goal, duration(minutes), duration(s.goalMinutes)))
                    LinearProgressIndicator({ (minutes.toFloat() / s.goalMinutes.coerceAtLeast(1)).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                    val done = list.count { b -> !b.isDocument && b.finishedAt?.let(::year) == today.year }
                    Text(stringResource(R.string.books_of_goal, done, s.goalBooks))
                    LinearProgressIndicator({ (done.toFloat() / s.goalBooks.coerceAtLeast(1)).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                    val streak = stats.streak(today)
                    if (streak > 0) Hint(pluralStringResource(R.plurals.streak, streak, streak))
                }
            }
            if (habits?.on == true) item { ActionRow(stringResource(R.string.habits), stringResource(R.string.habits_stats_hint), Icons.Default.TaskAlt) { nav.open(Route.Habits) } }
            item { Section(stringResource(R.string.calendar)); ActivityCalendar(stats.byDay, today, s.goalMinutes) }
            item { RuneCollection(list, sessions, RuneCounts(notes, words, heard, s.people.size)) }
            item {
                @Composable fun Top(label: Int, field: (Book) -> String) {
                    val top = remember(inPeriod, books) { favorites(inPeriod, books, field) }
                    if (top.isNotEmpty()) { Section(stringResource(label)); top.forEach { (n, t) -> Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) { Text(n, Modifier.weight(1f)); Hint(duration((t / 60_000).toInt())) } } }
                }
                Top(R.string.favorite_authors) { it.author }
                Top(R.string.favorite_genres) { it.genre }
                Top(R.string.favorite_fandoms) { it.fandom }
            }
            item {
                OutlinedButton({ nav.open(Route.Year) }, Modifier.padding(20.dp)) { Text(stringResource(R.string.year_review, today.year)) }
                Section(stringResource(R.string.reading_history))
            }
            items(sessions.take(50), key = { it.id }) { x ->
                Row(Modifier.fillMaxWidth().clickable(enabled = x.bookId in books) { nav.open(Route.Card(x.bookId)) }.padding(horizontal = 20.dp, vertical = 6.dp)) {
                    Column(Modifier.weight(1f)) { Text(books[x.bookId]?.title ?: stringResource(R.string.deleted_book), maxLines = 1, overflow = TextOverflow.Ellipsis); Hint(date(x.start)) }
                    Text(duration((x.durationMs / 60_000).toInt()))
                }
            }
        }
    }
}

@Composable
private fun SummaryRows(s: Summary) {
    @Composable fun R2(label: Int, v: String) = Row { Hint(stringResource(label), Modifier.weight(1f)); Text(v) }
    R2(R.string.books, s.books.toString())
    R2(R.string.words, "%,d".format(s.words))
    if (s.wordsPerMinute > 0) R2(R.string.reading_speed, stringResource(R.string.wpm, s.wordsPerMinute))
    R2(R.string.average_session, duration((s.averageSessionMs / 60_000).toInt()))
}

/** Полгода по дням; насыщенность — доля дневной цели. */
@Composable
private fun ActivityCalendar(byDay: Map<LocalDate, Long>, today: LocalDate, goal: Int) {
    val start = today.minusWeeks(25).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val scroll = rememberScrollState()
    LaunchedEffect(scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    val format = remember { DateTimeFormatter.ofPattern("d MMM") }
    Row(Modifier.horizontalScroll(scroll).padding(horizontal = 20.dp), Arrangement.spacedBy(3.dp)) {
        repeat(26) { w ->
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                val first = start.plusWeeks(w.toLong())
                Text(if (first.dayOfMonth <= 7) first.month.getDisplayName(TextStyle.SHORT_STANDALONE, Locale.getDefault()).take(3) else "", Modifier.size(14.dp, 16.dp), style = MaterialTheme.typography.labelSmall, softWrap = false, overflow = TextOverflow.Visible)
                repeat(7) { d ->
                    val day = first.plusDays(d.toLong())
                    val minutes = ((byDay[day] ?: 0) / 60_000).toInt()
                    val fill = when {
                        day > today -> androidx.compose.ui.graphics.Color.Transparent
                        minutes == 0 -> MaterialTheme.colorScheme.surfaceVariant
                        else -> MaterialTheme.colorScheme.primary.copy(alpha = (0.3f + 0.7f * minutes / goal.coerceAtLeast(1)).coerceAtMost(1f))
                    }
                    val label = "${day.format(format)}: $minutes"
                    Box(Modifier.size(14.dp).background(fill, RoundedCornerShape(3.dp)).semantics { if (day <= today) contentDescription = label })
                }
            }
        }
    }
}

/** Годовой обзор: читатель сам выбирает, какие показатели попадут на карточку. */
@Composable
fun YearScreen() {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val sessions by app.sessions.collectAsState(emptyList())
    val list by app.books.collectAsState(emptyList())
    val books = remember(list) { list.associateBy { it.id } }
    val now = LocalDate.now().year
    var y by rememberSaveable { mutableIntStateOf(now) }
    var hidden by remember { mutableStateOf(emptySet<Int>()) }
    val years = remember(sessions) { (sessions.map { year(it.start) } + now).distinct().sortedDescending() }
    val own = remember(sessions, y) { sessions.filter { year(it.start) == y } }
    val sum = remember(own, y) { ReadingStats(own.map { SessionInfo(it.bookId, it.start, it.durationMs, it.words) }).summary(LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31)) }
    val done = list.filter { b -> !b.isDocument && b.finishedAt?.let(::year) == y }
    val rows = listOfNotNull(
        R.string.time_reading to duration((sum.timeMs / 60_000).toInt()),
        R.string.books_finished to done.size.toString(),
        R.string.words to "%,d".format(sum.words),
        sum.bestMonth?.let { R.string.best_month to it.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault()) },
        done.maxByOrNull { it.words }?.let { R.string.longest_book to it.title },
        done.filter { it.rating > 0 }.maxByOrNull { it.rating }?.let { R.string.best_book to it.title },
        favorites(own, books) { it.author }.firstOrNull()?.let { R.string.favorite_author to it.first },
        favorites(own, books) { it.fandom }.firstOrNull()?.let { R.string.favorite_fandom to it.first },
        done.count { it.timesRead > 1 }.takeIf { it > 0 }?.let { R.string.reread to it.toString() },
    )
    Screen(stringResource(R.string.year_review, y), nav::back) { m ->
        LazyColumn(m) {
            item { Choice(years, { it == y }, { it.toString() }) { y = it }; Hint(stringResource(R.string.year_hint), Modifier.padding(20.dp)) }
            items(rows) { (k, v) -> SwitchRow(stringResource(k), k !in hidden, v) { on -> hidden = if (on) hidden - k else hidden + k } }
            item {
                val shown = rows.filter { it.first !in hidden }
                Button({ shareYear(context, y, shown) }, Modifier.padding(20.dp), enabled = shown.isNotEmpty()) { Text(stringResource(R.string.share_card)) }
            }
        }
    }
}

private fun shareYear(context: Context, year: Int, rows: List<Pair<Int, String>>) = shareFile(context, "anre-$year.png", "image/png") { f ->
    val b = Bitmap.createBitmap(1080, 380 + rows.size * 150, Bitmap.Config.ARGB_8888)
    val serif = ResourcesCompat.getFont(context, R.font.ptserif_regular) ?: Typeface.SERIF
    val c = Canvas(b)
    c.drawColor(0xFF1A1A22.toInt())
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun text(t: String, y: Float, size: Float, color: Int) {
        p.typeface = serif; p.textSize = size; p.color = color
        c.drawText(android.text.TextUtils.ellipsize(t, android.text.TextPaint(p), 880f, android.text.TextUtils.TruncateAt.END).toString(), 100f, y, p)
    }
    text("AnRe", 110f, 40f, 0xFFA796D0.toInt())
    text(context.getString(R.string.year_review, year), 210f, 76f, 0xFFF4F0E6.toInt())
    rows.forEachIndexed { i, (k, v) ->
        text(context.getString(k), 330f + i * 150, 34f, 0xFFB9B5C3.toInt())
        text(v, 390f + i * 150, 54f, 0xFFE3BE78.toInt())
    }
    f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
