package app.anre.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import app.anre.R
import app.anre.core.BlockType
import app.anre.core.CastBuilder
import app.anre.core.CastEntry
import app.anre.core.Query
import app.anre.core.Stemmer
import app.anre.data.ContentHit
import app.anre.data.Library
import app.anre.data.Note
import app.anre.ui.Hint
import app.anre.ui.Section
import app.anre.ui.ShelfTitle
import app.anre.ui.percent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import androidx.compose.ui.platform.LocalContext
import app.anre.app
import app.anre.core.Chapter
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.data.NoteKind

/** Имена из прочитанной части книги. */
internal suspend fun cast(model: ReaderModel): List<CastEntry> = withContext(Dispatchers.IO) {
    val here = model.position
    val b = CastBuilder()
    for (c in 0..here.chapter) { ensureActive(); b.add(c, model.read(c).blocks, if (c == here.chapter) here.block else Int.MAX_VALUE) }
    b.result()
}

/** Где имя встречалось до места чтения: первые появления и самые свежие. */
private suspend fun mentions(model: ReaderModel, name: String): List<ContentHit> = withContext(Dispatchers.IO) {
    val here = model.position
    val q = Query(name, true)
    val first = ArrayList<ContentHit>()
    val last = ArrayDeque<ContentHit>()
    for (c in 0..here.chapter) {
        ensureActive()
        val chapter = model.read(c)
        for ((i, b) in chapter.blocks.withIndex()) {
            if (c == here.chapter && i > here.block) break
            val r = q.find(b.text).firstOrNull() ?: continue
            val hit = Library.hit(model.volume(c).book, c, i, b.text, r)
            if (first.size < 3) first += hit else { last += hit; if (last.size > 5) last.removeFirst() }
        }
    }
    first + last
}

/** Герой, о котором спросил читатель: выделить могли и форму имени, и обычное слово. */
private suspend fun known(model: ReaderModel, text: String): String? = cast(model).firstOrNull { Query(it.name, true).find(text).isNotEmpty() }?.name

/** «Кто есть кто»: герои и места без спойлеров — только то, что уже прочитано. */
@Composable
fun CastPanel(model: ReaderModel, start: String?, onClose: () -> Unit) {
    var name by remember { mutableStateOf(start) }
    val app = LocalContext.current.app
    LaunchedEffect(name) {
        val n = name ?: return@LaunchedEffect
        if (!app.statsEnabled()) return@LaunchedEffect
        val hero = if (start == null) n else quietly(null) { known(model, n) } ?: return@LaunchedEffect
        app.update { it.copy(people = it.people + Stemmer.stem(hero)) }
    }
    Column(Modifier.fillMaxHeight(0.85f)) {
        val n = name
        if (n == null) {
            ShelfTitle(stringResource(R.string.who_is_who))
            Hint(stringResource(R.string.who_hint), Modifier.padding(horizontal = 20.dp))
            val list by produceState<List<CastEntry>?>(null) { value = runCatching { cast(model) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; emptyList() } }
            val l = list
            if (l == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(20.dp))
            else if (l.isEmpty()) Hint(stringResource(R.string.who_empty), Modifier.padding(20.dp))
            else LazyColumn {
                items(l, key = { it.name }) { e ->
                    Row(Modifier.fillMaxWidth().clickable { name = e.name }.padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) { Text(e.name, style = MaterialTheme.typography.titleMedium); Hint(stringResource(R.string.first_seen, model.index.chapters[e.first.chapter].title.ifBlank { stringResource(R.string.chapter_n, e.first.chapter + 1) })) }
                        Text("×${e.count}", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        } else {
            ShelfTitle(n, if (start == null) ({ name = null }) else null)
            val hits by produceState<List<ContentHit>?>(null, n) { value = runCatching { mentions(model, n) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; emptyList() } }
            val h = hits
            if (h == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(20.dp))
            else if (h.isEmpty()) Hint(stringResource(R.string.who_nothing), Modifier.padding(20.dp))
            else LazyColumn {
                items(h) { x ->
                    Column(Modifier.fillMaxWidth().clickable { model.go(x.anchor); onClose() }.padding(horizontal = 20.dp, vertical = 10.dp)) {
                        Hint(model.index.chapters[x.anchor.chapter].title); Snippet(x)
                    }
                }
            }
        }
    }
}

/** Через сколько дней перерыва стоит напомнить, что происходило. */
const val RECAP_DAYS = 3L

fun needsRecap(openedAt: Long?, progress: Float, now: Long) = openedAt != null && progress in 0.01f..0.98f && now - openedAt > TimeUnit.DAYS.toMillis(RECAP_DAYS)

/** Последние абзацы перед указанным местом, всего около [limit] знаков. */
internal suspend fun tail(chapter: Int, until: Int, limit: Int, read: (Int) -> Chapter): List<String> = withContext(Dispatchers.IO) {
    runCatching {
        val out = ArrayDeque<String>()
        var c = chapter
        var end = until
        while (c >= 0 && out.sumOf { it.length } < limit) {
            val blocks = read(c).blocks
            for (i in minOf(end, blocks.size) - 1 downTo 0) {
                val b = blocks[i]
                if (b.type == BlockType.HEADING || b.text.isBlank()) continue
                out.addFirst(b.text)
                if (out.sumOf { it.length } >= limit) break
            }
            c--; end = Int.MAX_VALUE
        }
        out.toList()
    }.getOrDefault(emptyList())
}

/** «В прошлом томе»: чем он кончился, кто там был и что читатель отметил сам. */
@Composable
fun BeforePanel(book: Book, onClose: () -> Unit) {
    val app = LocalContext.current.app
    val content = remember(book.id) { app.files.content(book.id) }
    // Дочитанную до конца книгу показываем с последней страницы, брошенную раньше — с места, где её оставили.
    val done = book.status == BookStatus.FINISHED || book.progress > 0.97f
    val text by produceState(emptyList<String>()) {
        value = tail(if (done) book.chapters - 1 else book.chapter, if (done) Int.MAX_VALUE else book.block + 1, 1600) { app.files.chapter(content, it) }
    }
    val people by produceState<List<CastEntry>?>(null) {
        value = withContext(Dispatchers.IO) {
            val b = CastBuilder()
            for (c in 0..(if (done) book.chapters - 1 else book.chapter)) { ensureActive(); runCatching { b.add(c, app.files.chapter(content, c).blocks, if (done || c < book.chapter) Int.MAX_VALUE else book.block) } }
            b.result(limit = 8)
        }
    }
    val notes by produceState(emptyList<Note>()) { value = app.dao.notesList(book.id).filter { it.quote.isNotBlank() && it.kind != NoteKind.BOOKMARK }.sortedByDescending { it.createdAt }.take(4) }
    Column(Modifier.padding(bottom = 8.dp)) {
      Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        ShelfTitle(stringResource(R.string.before_title))
        Hint(book.title, Modifier.padding(horizontal = 20.dp))
        val list = people
        if (list == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(20.dp))
        else if (list.isNotEmpty()) {
            Section(stringResource(R.string.who_is_who))
            Text(list.joinToString(" · ") { it.name }, Modifier.padding(horizontal = 20.dp))
        }
        Section(stringResource(R.string.before_end))
        Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) { text.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) } }
        if (notes.isNotEmpty()) {
            Section(stringResource(R.string.recap_notes))
            notes.forEach { Text("«${it.quote.take(200)}»" + if (it.comment.isNotBlank()) " — " + it.comment else "", Modifier.padding(horizontal = 20.dp, vertical = 4.dp), fontStyle = FontStyle.Italic) }
        }
      }
      Button(onClose, Modifier.fillMaxWidth().padding(20.dp)) { Text(stringResource(R.string.start_reading)) }
    }
}

/** «Где мы остановились»: последние прочитанные абзацы и свежие пометки. */
@Composable
fun RecapPanel(model: ReaderModel, notes: List<Note>, onClose: () -> Unit) {
    val here = remember { model.position }
    val text by produceState(emptyList<String>()) { value = tail(here.chapter, here.block, 900) { model.read(it) } }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
        ShelfTitle(stringResource(R.string.recap_title))
        Hint(model.index.chapters[here.chapter].title + " · " + percent(model.progress), Modifier.padding(horizontal = 20.dp))
        Column(Modifier.padding(20.dp), Arrangement.spacedBy(8.dp)) { text.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) } }
        val mine = notes.filter { it.quote.isNotBlank() && !it.detached && it.chapter <= here.chapter }.sortedByDescending { it.createdAt }.take(3)
        if (mine.isNotEmpty()) {
            Section(stringResource(R.string.recap_notes))
            mine.forEach { Text("«${it.quote.take(200)}»" + if (it.comment.isNotBlank()) " — " + it.comment else "", Modifier.padding(horizontal = 20.dp, vertical = 4.dp), fontStyle = FontStyle.Italic) }
        }
        Button(onClose, Modifier.padding(20.dp)) { Text(stringResource(R.string.continue_reading)) }
    }
}
