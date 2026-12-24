package app.anre.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.core.FeedEntry
import app.anre.core.FeedLink
import app.anre.core.FeedParser
import app.anre.data.Book
import app.anre.data.ImportResult
import app.anre.data.Insecure
import app.anre.reader.Sheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import app.anre.data.FeedSource

/** Раздел каталога: сплошной список с обложками. Следующие страницы сайта подгружаются раньше, чем список кончится. */
@Composable
fun FeedScreen(url: String, title: String) {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val pages = remember(url) { app.catalog.pages(url) }
    val list = rememberLazyListState()
    val books by app.books.collectAsState(emptyList())
    val feeds by app.dao.feeds().collectAsState(null)
    val shelf = remember(books) { books.filter { it.sourceUrl.isNotEmpty() }.associateBy { it.sourceUrl } }
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by remember { mutableStateOf<FeedEntry?>(null) }
    LaunchedEffect(pages) {
        snapshotFlow {
            val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            (pages.next != null && !pages.loading && pages.error == null && last + AHEAD >= pages.entries.size) to pages.entries.size
        }.collect { (wanted, _) -> if (wanted) pages.load() }
    }
    fun find() {
        val q = query.trim()
        if (q.isEmpty()) return
        scope.launch {
            try {
                val t = pages.search ?: pages.searchInfo?.let { app.sources.searchTemplate(it) }
                if (t != null) nav.open(Route.Feed(FeedParser.searchUrl(t, q), q)) else snackbar.showSnackbar(context.getString(R.string.nothing_found))
            } catch (e: CancellationException) { throw e } catch (e: Exception) { snackbar.showSnackbar(networkMessage(context, e)) }
        }
    }

    Screen(title.ifBlank { pages.title }, nav::back, actions = {
        // Нужный раздел большого каталога открывается с вкладки «Сеть» одним касанием.
        val pinned = feeds?.any { it.url == url }
        if (pinned != null && pages.entries.isNotEmpty()) IconAction(if (pinned) Icons.Default.Bookmark else Icons.Default.BookmarkBorder, if (pinned) R.string.cat_unpin else R.string.cat_pin) {
            app.scope.launch {
                if (pinned) app.sources.removeFeed(url) else app.dao.save(FeedSource(url, title.ifBlank { pages.title }.ifBlank { url }, opds = true))
                snackbar.showSnackbar(context.getString(if (pinned) R.string.cat_unpinned else R.string.cat_pinned))
            }
        }
        IconAction(Icons.Default.Refresh, R.string.refresh, enabled = !pages.loading) { pages.refresh() }
    }) { m ->
        LazyColumn(m, list) {
            if (pages.search != null || pages.searchInfo != null) item(key = "search") {
                Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    OutlinedTextField(
                        query, { query = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text(stringResource(R.string.search)) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { find() }),
                    )
                    Button(::find, enabled = query.isNotBlank()) { Text(stringResource(R.string.find)) }
                }
            }
            items(pages.entries) { e ->
                val go = e.navigation
                if (go != null) SectionRow(e) { nav.open(Route.Feed(go.url, e.title)) }
                else {
                    val own = e.downloads.firstNotNullOfOrNull { shelf[it.url] }
                    CatalogBook(e, own, onOpen = { chosen = e }) {
                        val best = e.downloads.first()
                        app.catalog.download(best, e.title) { r -> if (r == null) chosen = e else snackbar.showSnackbar(importMessage(context, r)) }
                    }
                }
            }
            if (pages.loading) item(key = "loading") { Box(Modifier.fillMaxWidth().padding(28.dp), Alignment.Center) { CircularProgressIndicator() } }
            pages.error?.let { e -> item(key = "error") { Empty(stringResource(R.string.network_failed), networkDetails(context, e)) { Button(pages::load) { Text(stringResource(R.string.retry)) } } } }
            if (pages.entries.isEmpty() && pages.next == null) item(key = "empty") { Empty(stringResource(R.string.nothing_found), "") }
        }
    }
    chosen?.let { e -> CatalogSheet(e, books, onClose = { chosen = null }) }
}

/** За сколько строк до конца просить следующую страницу. */
private const val AHEAD = 15

@Composable
private fun SectionRow(e: FeedEntry, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(e.title, style = MaterialTheme.typography.titleMedium)
            if (e.summary.isNotBlank()) Hint(e.summary.lineSequence().take(2).joinToString(" · "))
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CatalogBook(e: FeedEntry, own: Book?, onOpen: () -> Unit, onDownload: () -> Unit) {
    val app = LocalContext.current.app
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        if (e.isBook || e.cover != null) NetCover(e.cover?.url, e.title, Modifier.width(58.dp))
        Column(Modifier.weight(1f)) {
            Text(e.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            if (e.author.isNotBlank()) Text(e.author, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val line = if (own != null) stringResource(R.string.cat_on_shelf) else e.genres.take(2).joinToString(", ").ifEmpty { e.summary.lineSequence().firstOrNull().orEmpty() }
            if (line.isNotBlank()) Text(line, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        when {
            own != null -> Icon(Icons.Default.CheckCircle, null, Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.primary)
            e.offers.any { app.catalog.busy.containsKey(it.url) } -> CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
            e.downloads.isNotEmpty() -> IconAction(Icons.Default.Download, R.string.download, onClick = onDownload)
        }
    }
}

/** Карточка книги из каталога: описание, форматы и соседние полки. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatalogSheet(e: FeedEntry, books: List<Book>, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val catalog = app.catalog
    // Книга могла уже быть на полке под другим именем файла: тогда её адрес — не из этого каталога.
    var found by remember(e) { mutableStateOf<String?>(null) }
    var message by remember(e) { mutableStateOf<String?>(null) }
    val page = e.page?.let { if (it.type.isEmpty()) it.copy(type = "text/html") else it }
    val files = e.downloads.distinctBy { typeName(it.type) }.ifEmpty { listOfNotNull(page) }
    val own = books.firstOrNull { b -> b.id == found || b.sourceUrl.isNotEmpty() && e.links.any { it.url == b.sourceUrl } }
    val busy = files.any { catalog.busy.containsKey(it.url) }
    fun get(link: FeedLink, insecure: Boolean = false) {
        message = null
        catalog.download(link, e.title, insecure) { r ->
            found = r?.firstNotNullOfOrNull { (it as? ImportResult.Added)?.book?.id ?: (it as? ImportResult.Duplicate)?.book?.id }
            message = r?.let { importMessage(context, it) }
        }
    }
    Sheet(onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), Arrangement.spacedBy(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                NetCover(e.cover?.url, e.title, Modifier.width(110.dp))
                Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                    Text(e.title, style = MaterialTheme.typography.headlineSmall)
                    if (e.author.isNotBlank()) Text(e.author, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (e.genres.isNotEmpty()) Text(e.genres.take(5).joinToString(", "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (own != null) Button({ onClose(); nav.read(own.id) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.read)) }
            else files.firstOrNull()?.let { best ->
                Button({ get(best) }, Modifier.fillMaxWidth(), enabled = !busy) {
                    if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.download) + " " + typeName(best.type))
                }
            }
            if (own == null && files.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                files.drop(1).forEach { f -> OutlinedButton({ get(f) }, enabled = !busy) { Text(typeName(f.type)) } }
            }
            if (e.isBook && e.downloads.isEmpty()) Hint(stringResource(R.string.cat_formats_unknown, e.offers.map { typeName(it.type) }.distinct().joinToString(", ")))
            val trouble = files.firstNotNullOfOrNull { f -> catalog.failed[f.url]?.let { f to it } }
            if (trouble != null && !busy) {
                Text(networkDetails(context, trouble.second), color = MaterialTheme.colorScheme.error)
                if (trouble.second is Insecure) OutlinedButton({ get(trouble.first, insecure = true) }) { Text(stringResource(R.string.cat_insecure_go)) }
            }
            message?.let { Hint(it) }
            if (e.summary.isNotBlank()) Text(e.summary, style = MaterialTheme.typography.bodyMedium)
            e.related.forEach { r -> SectionRow(e.copy(title = r.title, summary = "")) { onClose(); nav.open(Route.Feed(r.url, r.title)) } }
            page?.let { p -> TextButton({ runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, p.url.toUri())) } }) { Text(stringResource(R.string.cat_on_site)) } }
        }
    }
}

private fun typeName(t: String) = when {
    "fb2" in t || "fictionbook" in t -> "FB2"
    "epub" in t -> "EPUB"
    "mobipocket" in t || "mobi" in t -> "MOBI"
    "amazon" in t || "azw" in t -> "AZW3"
    "djvu" in t -> "DJVU"
    "pdf" in t -> "PDF"
    "html" in t -> "HTML"
    "rtf" in t -> "RTF"
    "plain" in t || "txt" in t -> "TXT"
    "cbr" in t || "comicbook" in t && "rar" in t -> "CBR"
    "cbz" in t || "comicbook" in t -> "CBZ"
    "docx" in t || "officedocument" in t -> "DOCX"
    "msword" in t || t.substringBefore('+').endsWith("/doc") -> "DOC"
    else -> t.substringAfter('/').substringBefore(';').uppercase()
}
