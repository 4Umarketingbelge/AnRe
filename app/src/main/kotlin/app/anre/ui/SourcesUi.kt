package app.anre.ui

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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.core.net.toUri
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.core.BookException
import app.anre.data.BadAddress
import app.anre.data.CloudClosed
import app.anre.data.NoSpace
import app.anre.data.HttpError
import app.anre.data.Insecure
import app.anre.data.NetworkDisabled
import app.anre.data.NotABook
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import app.anre.work.WebWorker
import androidx.compose.material.icons.filled.Add
import app.anre.core.BookSite
import app.anre.core.BookSites
import app.anre.core.FreeLibraries
import app.anre.data.SiteForbids
import app.anre.data.SiteOnly
import app.anre.core.Wikisource
import app.anre.data.FeedSource

fun networkMessage(c: Context, e: Exception): String = when (e) {
    is NetworkDisabled -> c.getString(R.string.network_off_hint)
    is Insecure -> c.getString(R.string.cat_insecure)
    is NotABook -> c.getString(R.string.not_a_book)
    is SiteOnly -> c.getString(R.string.site_only)
    is SiteForbids -> c.getString(R.string.site_forbids)
    is BadAddress -> c.getString(R.string.bad_address)
    is HttpError -> c.getString(R.string.http_error, e.code)
    is BookException -> c.getString(errorLabel(e.error))
    is CloudClosed -> c.getString(R.string.cloud_closed)
    is NoSpace -> c.getString(R.string.no_space)
    is UnknownHostException -> c.getString(R.string.net_no_host)
    is SocketTimeoutException -> c.getString(R.string.net_timeout)
    is SSLException -> c.getString(R.string.net_ssl)
    is IOException -> c.getString(R.string.net_broken)
    // Сеть тут ни при чём: ошибка в самом приложении, и называть её надо своим именем.
    else -> c.getString(R.string.net_bug)
}

/** То же сообщение и техническая причина под ним: по ней видно, что именно сломалось. */
fun networkDetails(c: Context, e: Exception): String =
    networkMessage(c, e) + if (e is NetworkDisabled || e is BadAddress || e is HttpError || e is BookException || e is Insecure || e is NotABook || e is SiteOnly || e is SiteForbids || e is CloudClosed || e is NoSpace) "" else "\n\n" + e.toString().take(300)

@Composable
fun SourcesScreen() {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val s = LocalSettings.current
    val snackbar = LocalSnackbar.current
    val feeds by app.dao.feeds().collectAsState(emptyList())
    val items by app.dao.newItems().collectAsState(emptyList())
    val books by app.books.collectAsState(emptyList())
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

    TabScreen(stringResource(R.string.sources_title), actions = {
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
            item { WebBar() }
            val fresh = books.filter { it.pending || it.newChapters > 0 }
            if (fresh.isNotEmpty()) { item { Section(stringResource(R.string.home_updates)) }; items(fresh, key = { "b" + it.id }) { UpdateRow(it) } }
            if (items.isNotEmpty()) {
                item { Section(stringResource(R.string.feed_news)) }
                items(items, key = { it.feedUrl + "\n" + it.itemId }) { i ->
                    Row(Modifier.fillMaxWidth().clickable { if (BookSites.of(i.url) != null) nav.open(Route.Site(i.url)) else runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, i.url.toUri())) }; app.scope.launch { app.dao.markRead(i.feedUrl, i.itemId) } }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(i.title, maxLines = 2, overflow = TextOverflow.Ellipsis); Hint(feeds.firstOrNull { it.url == i.feedUrl }?.title.orEmpty() + " · " + date(i.seenAt)) }
                        if (BookSites.of(i.url)?.direct != false) TextButton({ run { importMessage(context, app.sources.importUrl(i.url)).also { app.dao.markRead(i.feedUrl, i.itemId) } } }, enabled = !busy && s.network) { Text(stringResource(R.string.download)) }
                    }
                }
            }
            item { Section(stringResource(R.string.sites)) }
            item { Hint(stringResource(R.string.sites_hint), Modifier.padding(start = 20.dp, end = 20.dp, bottom = 6.dp)) }
            items(BookSite.entries, key = { "site" + it.name }) { b ->
                Column(Modifier.fillMaxWidth().clickable(enabled = s.network) { nav.open(Route.Site(b.home)) }.padding(horizontal = 20.dp, vertical = 8.dp)) { Text(b.title); Hint(b.home.toUri().host.orEmpty()) }
            }
            item { Section(stringResource(R.string.catalogs)) }
            if (feeds.isEmpty()) item { Hint(stringResource(R.string.no_catalogs), Modifier.padding(horizontal = 20.dp)) }
            items(feeds, key = { it.url }) { f ->
                Row(Modifier.fillMaxWidth().clickable { nav.open(if (BookSites.of(f.url) != null) Route.Site(f.url) else Route.Feed(f.url, f.title)) }.padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(f.title); Hint((BookSites.of(f.url)?.title ?: if (f.opds) "OPDS" else "RSS") + " · " + f.url, Modifier) }
                    if (!f.opds) TextButton({ app.scope.launch { app.dao.save(f.copy(subscribed = !f.subscribed)) } }) { Text(stringResource(if (f.subscribed) R.string.subscribed else R.string.subscribe)) }
                    IconAction(Icons.Default.Delete, R.string.delete) { app.scope.launch { app.sources.removeFeed(f.url) } }
                }
            }
            val free = FreeLibraries.all.filter { l -> feeds.none { it.url == l.url } }
            if (free.isNotEmpty()) {
                item { Section(stringResource(R.string.free_libraries)) }
                item { Hint(stringResource(R.string.free_libraries_hint), Modifier.padding(start = 20.dp, end = 20.dp, bottom = 6.dp)) }
                items(free, key = { "free" + it.url }) { l ->
                    val name = l.title
                    Row(Modifier.fillMaxWidth().clickable(enabled = s.network) { nav.open(Route.Feed(l.url, name)) }.padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(name); Hint(stringResource(when (l.url) { Wikisource.ROOT -> R.string.lib_wikisource; FreeLibraries.GUTENBERG -> R.string.lib_gutenberg; else -> R.string.lib_wikisource_en }), Modifier) }
                        IconAction(Icons.Default.Add, R.string.cat_pin, enabled = s.network) { app.scope.launch { app.dao.save(FeedSource(l.url, name, opds = true)) } }
                    }
                }
            }
            val watched = books.filter { it.subscribed }
            if (watched.isNotEmpty()) {
                item { Section(stringResource(R.string.watched_books)) }
                items(watched, key = { "w" + it.id }) { b -> BookRow(b, Modifier.clickable { nav.open(Route.Card(b.id)) }) }
            }
        }
    }
    if (byLink) InputDialog(stringResource(R.string.import_link), label = "https://", confirm = stringResource(R.string.download), onDismiss = { byLink = false }) { u -> if (BookSites.of(u)?.direct == false) nav.open(Route.Site(u.trim())) else if (u.isNotBlank()) WebWorker.start(context, u.trim()) }
    if (addFeed) InputDialog(stringResource(R.string.add_catalog), label = stringResource(R.string.catalog_address), confirm = stringResource(R.string.add), onDismiss = { addFeed = false }) { u -> if (u.isNotBlank()) run { app.sources.addFeed(u); null } }
}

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
