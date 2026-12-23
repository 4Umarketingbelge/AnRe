package app.anrune.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.anrune.LocalNav
import app.anrune.R
import app.anrune.Route
import app.anrune.app
import app.anrune.core.BookException
import app.anrune.core.Feed
import app.anrune.core.FeedEntry
import app.anrune.core.FeedParser
import app.anrune.data.BadAddress
import app.anrune.data.HttpError
import app.anrune.data.NetworkDisabled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

fun networkMessage(c: Context, e: Exception): String = when (e) {
    is NetworkDisabled -> c.getString(R.string.network_off_hint)
    is BadAddress -> c.getString(R.string.bad_address)
    is HttpError -> c.getString(R.string.http_error, e.code)
    is BookException -> c.getString(errorLabel(e.error))
    else -> c.getString(R.string.network_failed)
}

@Composable
fun SourcesScreen() {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val s = LocalSettings.current
    val snackbar = LocalSnackbar.current
    val feeds by app.dao.feeds().collectAsState(emptyList())
    val items by app.dao.newItems().collectAsState(emptyList())
    val books by app.dao.books().collectAsState(emptyList())
    var busy by remember { mutableStateOf(false) }
    var byLink by remember { mutableStateOf(false) }
    var addFeed by remember { mutableStateOf(false) }
    fun run(block: suspend () -> String?) {
        if (busy) return
        busy = true
        app.scope.launch {
            val text = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { networkMessage(context, e) } finally { busy = false }
            text?.let { snackbar.showSnackbar(it) }
        }
    }

    Screen(stringResource(R.string.tab_sources), actions = {
        if (s.network) IconAction(Icons.Default.Refresh, R.string.check_now, enabled = !busy) {
            run { app.sources.checkAll().let { r -> context.getString(R.string.check_result, r.books.size, r.items.size, r.errors) } }
        }
        IconAction(Icons.Default.History, R.string.check_history) { nav.open(Route.Checks) }
    }) { m ->
        LazyColumn(m) {
            if (!s.network) {
                item {
                    Empty(stringResource(R.string.network_off), stringResource(R.string.network_off_text)) { Button({ app.update { it.copy(network = true) } }) { Text(stringResource(R.string.allow_network)) } }
                }
            } else item {
                Row(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Button({ byLink = true }, enabled = !busy) { Text(stringResource(R.string.import_link)) }
                    OutlinedButton({ addFeed = true }, enabled = !busy) { Text(stringResource(R.string.add_catalog)) }
                    if (busy) CircularProgressIndicator()
                }
            }
            val fresh = books.filter { it.pending || it.newChapters > 0 }
            if (fresh.isNotEmpty()) { item { Section(stringResource(R.string.home_updates)) }; items(fresh, key = { "b" + it.id }) { UpdateRow(it) } }
            if (items.isNotEmpty()) {
                item { Section(stringResource(R.string.feed_news)) }
                items(items, key = { it.feedUrl + "\n" + it.itemId }) { i ->
                    Row(Modifier.fillMaxWidth().clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, i.url.toUri())) }; app.scope.launch { app.dao.markRead(i.feedUrl, i.itemId) } }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(i.title, maxLines = 2, overflow = TextOverflow.Ellipsis); Hint(feeds.firstOrNull { it.url == i.feedUrl }?.title.orEmpty() + " · " + date(i.seenAt)) }
                        TextButton({ run { importMessage(context, app.sources.importUrl(i.url)).also { app.dao.markRead(i.feedUrl, i.itemId) } } }, enabled = !busy && s.network) { Text(stringResource(R.string.download)) }
                    }
                }
            }
            item { Section(stringResource(R.string.catalogs)) }
            if (feeds.isEmpty()) item { Hint(stringResource(R.string.no_catalogs), Modifier.padding(horizontal = 20.dp)) }
            items(feeds, key = { it.url }) { f ->
                Row(Modifier.fillMaxWidth().clickable { nav.open(Route.Feed(f.url, f.title)) }.padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(f.title); Hint((if (f.opds) "OPDS" else "RSS") + " · " + f.url, Modifier) }
                    if (!f.opds) TextButton({ app.scope.launch { app.dao.save(f.copy(subscribed = !f.subscribed)) } }) { Text(stringResource(if (f.subscribed) R.string.subscribed else R.string.subscribe)) }
                    IconAction(Icons.Default.Delete, R.string.delete) { app.scope.launch { app.sources.removeFeed(f.url) } }
                }
            }
            val watched = books.filter { it.subscribed }
            if (watched.isNotEmpty()) {
                item { Section(stringResource(R.string.watched_books)) }
                items(watched, key = { "w" + it.id }) { b -> BookRow(b, Modifier.clickable { nav.open(Route.Card(b.id)) }) }
            }
        }
    }
    if (byLink) InputDialog(stringResource(R.string.import_link), label = "https://", confirm = stringResource(R.string.download), onDismiss = { byLink = false }) { u -> if (u.isNotBlank()) run { importMessage(context, app.sources.importUrl(u)) } }
    if (addFeed) InputDialog(stringResource(R.string.add_catalog), label = stringResource(R.string.catalog_address), confirm = stringResource(R.string.add), onDismiss = { addFeed = false }) { u -> if (u.isNotBlank()) run { app.sources.addFeed(u); null } }
}

@Composable
fun FeedScreen(url: String, title: String) {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var feed by remember { mutableStateOf<Feed?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }
    val entries = remember { mutableStateListOf<FeedEntry>() }
    val loading = remember { mutableStateListOf<String>() }
    var query by remember { mutableStateOf("") }
    var more by remember { mutableStateOf(false) }
    LaunchedEffect(url, attempt) {
        error = null
        try { app.sources.feed(url).let { feed = it; entries.clear(); entries.addAll(it.entries) } } catch (e: CancellationException) { throw e } catch (e: Exception) { error = networkMessage(context, e) }
    }
    fun download(e: FeedEntry, link: String) {
        if (link in loading) return
        loading += link
        app.scope.launch {
            val text = try { importMessage(context, app.sources.importUrl(link)) } catch (x: CancellationException) { throw x } catch (x: Exception) { networkMessage(context, x) } finally { loading -= link }
            snackbar.showSnackbar(text)
        }
    }
    Screen(title.ifBlank { feed?.title.orEmpty() }, nav::back) { m ->
        LazyColumn(m) {
            feed?.search?.let { t ->
                item {
                    Row(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        OutlinedTextField(query, { query = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text(stringResource(R.string.search)) })
                        Button({ nav.open(Route.Feed(FeedParser.searchUrl(t, query.trim()), query.trim())) }, enabled = query.isNotBlank()) { Text(stringResource(R.string.find)) }
                    }
                }
            }
            error?.let { item { Empty(stringResource(R.string.network_failed), it) { Button({ attempt++ }) { Text(stringResource(R.string.retry)) } } } }
            if (feed == null && error == null) item { Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator() } }
            items(entries) { e ->
                val go = e.navigation
                Column(Modifier.fillMaxWidth().clickable(enabled = go != null) { go?.let { nav.open(Route.Feed(it.url, e.title)) } }.padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Text(e.title, style = MaterialTheme.typography.titleMedium)
                    if (e.author.isNotBlank()) Hint(e.author)
                    if (e.summary.isNotBlank()) Text(e.summary, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    if (go == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        e.downloads.take(3).forEach { d -> TextButton({ download(e, d.url) }, enabled = d.url !in loading) { Text(stringResource(R.string.download) + " " + typeName(d.type)) } }
                        if (e.downloads.isEmpty()) e.page?.let { p ->
                            TextButton({ runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, p.url.toUri())) } }) { Text(stringResource(R.string.open)) }
                            TextButton({ download(e, p.url) }, enabled = p.url !in loading) { Text(stringResource(R.string.download)) }
                        }
                    }
                }
            }
            feed?.next?.let { n ->
                item {
                    TextButton({
                        more = true
                        scope.launch { try { app.sources.feed(n).let { feed = it; entries.addAll(it.entries) } } catch (e: CancellationException) { throw e } catch (e: Exception) { snackbar.showSnackbar(networkMessage(context, e)) } finally { more = false } }
                    }, Modifier.fillMaxWidth(), enabled = !more) { Text(stringResource(R.string.load_more)) }
                }
            }
        }
    }
}

private fun typeName(t: String) = when { "fb2" in t || "fictionbook" in t -> "FB2"; "epub" in t -> "EPUB"; "pdf" in t -> "PDF"; "html" in t -> "HTML"; "rtf" in t -> "RTF"; "plain" in t -> "TXT"; "comicbook" in t -> "CBZ"; else -> "DOCX" }

@Composable
fun ChecksScreen() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val log by app.dao.checks().collectAsState(emptyList())
    Screen(stringResource(R.string.check_history), nav::back) { m ->
        if (log.isEmpty()) Empty(stringResource(R.string.no_checks), stringResource(R.string.no_checks_hint), m)
        else LazyColumn(m) {
            items(log, key = { it.id }) { c ->
                Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                    Column(Modifier.weight(1f)) { Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis); Hint(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(c.at))) }
                    Text(c.result, color = if (c.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}
