package app.anre.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.core.Anchor
import app.anre.core.DayQuote
import app.anre.core.Training
import app.anre.data.Book
import app.anre.data.Note
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Сегодняшняя цитата из выделенного читателем. */
fun quoteOfDay(list: List<Note>, turn: Int = 0): Note? =
    DayQuote.pick(list.filter { it.quote.length <= 600 }.ifEmpty { list }, LocalDate.now().toEpochDay(), turn, System.currentTimeMillis(), { it.id }, { it.createdAt })

@Composable
fun QuoteOfDay() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val quotes by app.dao.highlights().collectAsState(emptyList())
    var turn by rememberSaveable { mutableIntStateOf(0) }
    val n = remember(quotes, turn) { quoteOfDay(quotes, turn) } ?: return
    val book by produceState<Book?>(null, n.bookId) { value = app.dao.book(n.bookId) }
    ShelfTitle(stringResource(R.string.quote_day))
    Card({ nav.read(n.bookId, Anchor(n.chapter, n.block, n.start)) }, Modifier.fillMaxWidth().padding(horizontal = 20.dp), enabled = book != null, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(start = 16.dp, top = 16.dp, end = 4.dp, bottom = 4.dp)) {
            Text("«${n.quote.trim()}»", Modifier.padding(end = 12.dp), fontStyle = FontStyle.Italic, maxLines = 8, overflow = TextOverflow.Ellipsis)
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Hint(book?.let { b -> listOf(b.author, b.title).filter { it.isNotBlank() }.joinToString(" · ") }.orEmpty(), Modifier.weight(1f))
                if (quotes.size > 1) IconAction(Icons.Default.Refresh, R.string.quote_other) { turn++ }
            }
        }
    }
}

/** Сколько слов пора повторить. Нечего повторять — на главной ничего нет. */
@Composable
fun WordsDue() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val words by app.dao.words().collectAsState(emptyList())
    val now = System.currentTimeMillis()
    val n = words.count { Training.due(it.step, it.due, it.createdAt, now) }
    if (n > 0) ActionRow(stringResource(R.string.words_training), stringResource(R.string.words_due, n), Icons.Default.School) { nav.open(Route.Training) }
}

/** Карточки со словами из книг: через день, через три дня и через неделю. */
@Composable
fun TrainingScreen() {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val off = LocalSettings.current.dictionariesOff
    val words by app.dao.words().collectAsState(null)
    var queue by remember { mutableStateOf<List<Note>?>(null) }
    /** Слова, которые в этот раз уже забыли: их показываем ещё, но ступень второй раз не меняем. */
    val again = remember { mutableStateListOf<String>() }
    var open by remember { mutableStateOf(false) }
    var total by remember { mutableIntStateOf(0) }
    var known by remember { mutableIntStateOf(0) }
    fun start(l: List<Note>) { queue = l.shuffled().sortedBy { it.step }.take(30); total = queue!!.size; known = 0; again.clear(); open = false }
    LaunchedEffect(Unit) { val now = System.currentTimeMillis(); start(app.dao.words().first().filter { Training.due(it.step, it.due, it.createdAt, now) }) }

    Screen(stringResource(R.string.words_training), nav::back) { m ->
        val list = words ?: return@Screen
        val left = queue ?: return@Screen
        val n = left.firstOrNull()
        if (n == null) {
            val rest = list.filter { it.step < Training.DONE }
            val next = rest.minOfOrNull { if (it.step == 0) it.createdAt + 43_200_000L else it.due }
            Empty(
                stringResource(if (total > 0) R.string.words_done else if (list.isEmpty()) R.string.words_none else R.string.words_later),
                when {
                    list.isEmpty() -> stringResource(R.string.words_none_hint)
                    total > 0 -> stringResource(R.string.words_result, known, total)
                    next != null -> stringResource(R.string.words_next, date(next))
                    else -> stringResource(R.string.words_all_known, list.size)
                },
                m,
            ) { if (rest.isNotEmpty()) TextButton({ start(rest) }) { Text(stringResource(R.string.words_anyway)) } }
            return@Screen
        }
        val book by produceState<Book?>(null, n.bookId) { value = app.dao.book(n.bookId) }
        val phrase by produceState<Pair<String, IntRange>?>(null, n.id) {
            value = null
            if (!n.detached) value = withContext(Dispatchers.IO) {
                // Книгу могли удалить или заменить: карточка обойдётся и без фразы.
                val text = try { app.files.chapter(app.files.content(n.bookId), n.chapter).blocks.getOrNull(n.block)?.text } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                text?.takeIf { it.regionMatches(n.start, n.quote, 0, n.quote.length) }?.let { Training.context(it, n.start, n.start + n.quote.length) }
            }
        }
        val meaning by produceState(n.comment, n.id) {
            value = n.comment
            if (n.comment.isBlank()) value = app.dictionaries.find(n.quote, off).firstOrNull()?.second?.firstOrNull()?.let(::brief).orEmpty()
        }
        fun answer(knew: Boolean) {
            if (n.id !in again) {
                val (step, due) = Training.answer(n.step, knew, System.currentTimeMillis())
                app.scope.launch { app.dao.setTraining(n.id, step, due) }
                if (knew) known++
            }
            if (!knew && n.id !in again) again += n.id
            queue = left.drop(1) + if (knew) emptyList() else listOf(n)
            open = false
        }
        Column(m.padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
            LinearProgressIndicator({ 1f - left.size.toFloat() / total.coerceAtLeast(1) }, Modifier.fillMaxWidth())
            Hint(stringResource(R.string.words_left, left.size), Modifier.padding(vertical = 8.dp))
            Card({ open = true }, Modifier.fillMaxWidth().weight(1f), enabled = !open, shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, disabledContentColor = MaterialTheme.colorScheme.onSurface)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    Text(n.quote.trim(), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                    phrase?.let { (text, at) ->
                        Text(buildAnnotatedString {
                            append(text.substring(0, at.first)); withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)) { append(text.substring(at.first, at.last + 1)) }; append(text.substring(at.last + 1))
                        }, fontStyle = FontStyle.Italic, textAlign = TextAlign.Center)
                    }
                    book?.let { Hint(it.title) }
                    if (open) { HorizontalDivider(); Text(meaning.ifBlank { stringResource(R.string.words_no_meaning) }, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge) }
                    else Hint(stringResource(R.string.words_tap))
                }
            }
            Spacer(Modifier.height(16.dp))
            if (!open) Button({ open = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.words_show)) }
            else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton({ answer(false) }, Modifier.weight(1f)) { Text(stringResource(R.string.words_forgot)) }
                Button({ answer(true) }, Modifier.weight(1f)) { Text(stringResource(R.string.words_knew)) }
            }
        }
    }
}
