package app.anre.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import app.anre.LocalNav
import app.anre.R
import app.anre.app
import app.anre.core.BookSite
import app.anre.core.BookSites
import app.anre.core.Limits
import app.anre.data.Http
import app.anre.data.HttpError
import app.anre.data.ImportResult
import app.anre.data.NotABook
import app.anre.data.SiteFile
import app.anre.data.UpdateResult
import app.anre.work.WebWorker
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

fun siteHint(s: BookSite) = when (s) {
    BookSite.AUTHOR_TODAY -> R.string.site_author_today
    BookSite.FICBOOK -> R.string.site_ficbook
    BookSite.FANFICS_ME -> R.string.site_fanfics_me
    BookSite.SAMLIB -> R.string.site_samlib
    BookSite.AO3 -> R.string.site_ao3
}

/** Ответ страницы на небольшой скрипт. null — страница не ответила: она ещё грузится или уже закрыта. */
private suspend fun WebView.ask(script: String): Any? = withTimeoutOrNull(3_000) {
    suspendCancellableCoroutine { c -> evaluateJavascript(script) { r -> if (c.isActive) c.resume(r) } }
}?.let { r -> runCatching { JSONTokener(r).nextValue() }.getOrNull() }?.takeIf { it != JSONObject.NULL }

/**
 * Тот же файл, но скачанный самой страницей. Нужен, когда сайт отвечает только браузеру, в котором читатель вошёл или прошёл проверку.
 * Мостов в приложение странице не даём: результат лежит у неё, мы забираем его частями.
 */
private suspend fun WebView.take(url: String, to: File): Http.Download {
    val key = "anre" + System.nanoTime()
    ask(PageFile.start(key, url))
    var state: JSONObject? = null
    withTimeoutOrNull(120_000) { while (state == null) { delay(250); state = ask(PageFile.state(key)) as? JSONObject } }
    try {
        val s = state ?: throw IOException("the page did not answer")
        val code = s.optInt("code")
        if (code != 200) throw if (code > 0) HttpError(code) else IOException(s.optString("error"))
        val size = s.getLong("size")
        if (size > minOf(Limits.FILE, PageFile.MAX)) throw IOException("too large")
        withContext(Dispatchers.IO) { to.outputStream() }.use { out ->
            var at = 0L
            while (at < size) {
                val part = Base64.decode(ask(PageFile.part(key, at)) as? String ?: throw IOException("connection lost"), Base64.DEFAULT)
                if (part.isEmpty()) throw IOException("connection lost")
                withContext(Dispatchers.IO) { out.write(part) }
                at += part.size
            }
        }
        return Http.Download(to, Http.fileName(s.optString("name").ifEmpty { null }, url, s.optString("type")), s.optString("type"), url)
    } finally { evaluateJavascript(PageFile.drop(key), null) }
}

internal object PageFile {
    const val MAX = 64L * 1024 * 1024
    private const val PART = 384 * 1024
    fun start(key: String, url: String) = """(function(){var k=${JSONObject.quote(key)};fetch(${JSONObject.quote(url)},{credentials:'include'}).then(function(r){return r.arrayBuffer().then(function(b){window[k]={bytes:new Uint8Array(b),code:r.status,name:r.headers.get('content-disposition')||'',type:r.headers.get('content-type')||''}})}).catch(function(e){window[k]={bytes:new Uint8Array(0),code:0,error:String(e)}});return true})()"""
    fun state(key: String) = """(function(){var s=window[${JSONObject.quote(key)}];return s?{code:s.code,size:s.bytes.length,name:s.name,type:s.type,error:s.error}:null})()"""
    fun part(key: String, at: Long) = """(function(){var b=window[${JSONObject.quote(key)}].bytes.subarray($at,$at+$PART),t='';for(var i=0;i<b.length;i+=8192)t+=String.fromCharCode.apply(null,b.subarray(i,i+8192));return btoa(t)})()"""
    fun drop(key: String) = "delete window[${JSONObject.quote(key)}]"
}

private const val LINKS = """(function(){var q='a[href*="/work/"]',l=document.querySelectorAll('.book-row '+q);if(!l.length)l=document.querySelectorAll(q);return Array.from(l).map(function(a){return a.href})})()"""
/** Берём ссылку из меню сайта: на странице автора есть и ссылка на его библиотеку, но у неё другая подпись. */
private const val OWN_LIBRARY = """(function(){var l=Array.from(document.querySelectorAll('a[href*="/library"]')).filter(function(a){return /^\/u\/[^\/]+\/library$/.test(a.pathname)&&/моя библиотека/i.test(a.textContent)});return l.length?l[0].origin+l[0].pathname:null})()"""

private class Taken(val text: String, val book: String?)

/**
 * Вкладка Author.Today: читатель входит в свой аккаунт на странице сайта и читает подписки там же, на том месте, где остановился.
 * Пароль видит только сайт. На полку ничего не попадает, пока читатель сам не нажмёт «Скачать».
 */
@Composable
fun AuthorTodayScreen() {
    val marks = LocalContext.current.app.sources.marks
    SiteScreen(remember { marks.last ?: marks.library ?: BookSite.AUTHOR_TODAY.home }, tab = true)
}

/** Страница сайта прямо в приложении: читатель ищет, входит и нажимает «Скачать» как в браузере, а файл сразу встаёт на полку. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SiteScreen(start: String, tab: Boolean = false) {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val settings = LocalSettings.current
    val snackbar = LocalSnackbar.current
    val site = remember(start) { BookSites.of(start) }
    // Вкладка сама помнит последнюю страницу Author.Today: возвращаться на чужую форму входа незачем.
    var url by if (tab) remember(start) { mutableStateOf(start) } else rememberSaveable(start) { mutableStateOf(start) }
    var progress by remember { mutableStateOf(0) }
    var canBack by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var taken by remember { mutableStateOf<Taken?>(null) }
    var hint by remember(site) { mutableStateOf(site != null && app.sources.marks.hint(site)) }
    var view by remember { mutableStateOf<WebView?>(null) }
    val feeds by app.dao.feeds().collectAsState(emptyList())
    val books by app.books.collectAsState(emptyList())
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    if (!settings.network) return Screen(site?.title ?: start, if (tab) null else nav::back) { m ->
        Empty(stringResource(R.string.network_off), stringResource(if (tab) R.string.site_network_off else R.string.network_off_text), m) { Button({ app.update { it.copy(network = true) } }) { Text(stringResource(R.string.allow_network)) } }
    }

    val here = BookSites.of(url)
    val work = here?.work(url)
    val own = work?.let { w -> books.firstOrNull { it.sourceUrl.isNotEmpty() && here.work(it.sourceUrl) == w } }
    val feed = feeds.firstOrNull { it.url == work }

    fun file(link: String, agent: String) {
        if (busy) return
        if (!link.startsWith("https://")) { taken = Taken(context.getString(R.string.site_no_file), null); return }
        val page = url
        busy = true
        taken = null
        app.scope.launch {
            taken = try {
                val listed = BookSites.of(page)?.toc?.let { (view?.ask("document.querySelectorAll(${JSONObject.quote(it)}).length") as? Number)?.toInt() } ?: 0
                val got = try { app.sources.fromSite(link, page, agent, listed) } catch (e: IOException) {
                    val w = view
                    if (w == null || !(e is HttpError || e is NotABook) || link.toUri().host != page.toUri().host) throw e
                    val temp = app.files.temp()
                    try { app.sources.accept(w.take(link, temp), link, page, listed) } finally { temp.delete() }
                }
                when (got) {
                    is SiteFile.Shelf -> Taken(importMessage(context, listOf(got.result)), (got.result as? ImportResult.Added)?.book?.id ?: (got.result as? ImportResult.Duplicate)?.book?.id)
                    is SiteFile.Update -> Taken(
                        got.book.title + ". " + when (val r = got.result) {
                            is UpdateResult.Appended -> context.resources.getQuantityString(R.plurals.new_chapters, r.count, r.count)
                            is UpdateResult.NeedsReview -> context.getString(R.string.text_changed)
                            else -> context.getString(R.string.no_changes)
                        }, got.book.id,
                    )
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                Taken(if (e is NotABook || e is HttpError) context.getString(R.string.site_no_file) else networkDetails(context, e), null)
            } finally { busy = false }
        }
    }

    suspend fun followed(text: String) {
        if (settings.backgroundChecks) { snackbar.showSnackbar(text); return }
        if (snackbar.showSnackbar(text + ". " + context.getString(R.string.site_manual), context.getString(R.string.turn_on)) == SnackbarResult.ActionPerformed) {
            app.update { it.copy(backgroundChecks = true) }
            if (Build.VERSION.SDK_INT >= 33) runCatching { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    fun follow() {
        app.scope.launch {
            val on = if (own != null) !own.subscribed else feed == null
            try {
                if (own != null) app.library.edit(own.id) { it.copy(subscribed = on) }
                else if (feed != null) app.sources.removeFeed(feed.url)
                else app.sources.addFeed(work!!)
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                snackbar.showSnackbar(if (e is HttpError || e is NotABook) context.getString(R.string.site_no_follow) else networkMessage(context, e)); return@launch
            }
            if (on) followed(context.getString(R.string.site_followed)) else snackbar.showSnackbar(context.getString(R.string.site_unfollowed))
        }
    }

    val library by app.sources.siteLibrary.collectAsState()
    /** Ссылку на свою библиотеку сайт показывает только вошедшему. */
    suspend fun library(v: WebView?): Boolean { (v?.ask(OWN_LIBRARY) as? String)?.let(app.sources::rememberLibrary); return app.sources.marks.library != null }
    var many by remember { mutableStateOf<List<String>?>(null) }
    /** Все книги, которые сейчас показывает страница библиотеки. */
    fun collect() {
        app.scope.launch {
            val found = (view?.ask(LINKS) as? JSONArray)?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty().mapNotNull { BookSites.of(it)?.work(it) }.distinct()
            if (found.isEmpty()) snackbar.showSnackbar(context.getString(R.string.site_library_empty)) else many = found
        }
    }
    many?.let { list ->
        ConfirmDialog(pluralStringResource(R.plurals.site_follow_all, list.size, list.size), stringResource(R.string.site_follow_all_hint), stringResource(R.string.watch), { many = null }) {
            many = null
            busy = true
            app.scope.launch {
                val text = try { context.getString(R.string.site_follow_done, app.sources.followAll(list), list.size) } catch (e: CancellationException) { throw e } catch (e: Exception) { networkMessage(context, e) } finally { busy = false }
                followed(text)
            }
        }
    }

    fun keep(u: String) { if (BookSites.of(u) == BookSite.AUTHOR_TODAY && u.toUri().path.orEmpty().length > 1 && "/account" !in u) app.sources.marks.last = u }

    BackHandler(canBack) { view?.goBack() }
    // Читатель может вводить здесь пароль: на чужой странице вместо названия сайта стоит её адрес.
    Screen(here?.title ?: url.toUri().host.orEmpty(), if (tab) null else nav::back, actions = {
        if (work != null && here.toc != null) {
            val on = own?.subscribed ?: (feed != null)
            IconAction(if (on) Icons.Default.NotificationsActive else Icons.Default.NotificationsNone, if (on) R.string.site_unfollow else R.string.watch_updates) { follow() }
        }
        if (BookSites.isLibrary(url)) IconAction(Icons.Default.NotificationsNone, R.string.site_follow_library) { collect() }
        else if (here == BookSite.AUTHOR_TODAY) IconAction(Icons.AutoMirrored.Filled.LibraryBooks, R.string.site_library) {
            val known = library
            if (known != null) view?.loadUrl(known) else app.scope.launch {
                if (library(view)) view?.loadUrl(app.sources.marks.library!!) else snackbar.showSnackbar(context.getString(R.string.site_library_sign_in))
            }
        }
        if (work != null && here == BookSite.SAMLIB && own == null) IconAction(Icons.Default.LibraryAdd, R.string.site_add) { WebWorker.start(context, work) }
        IconAction(Icons.Default.Refresh, R.string.refresh) { view?.reload() }
        IconAction(Icons.AutoMirrored.Filled.OpenInNew, R.string.site_browser) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) } }
    }) { m ->
        Column(m) {
            if (progress in 1..99 || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            WebBar()
            taken?.let { t ->
                Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.padding(start = 20.dp, end = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        Text(t.text, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                        if (t.book != null) TextButton({ nav.read(t.book) }) { Text(stringResource(R.string.read)) }
                        IconAction(Icons.Default.Close, R.string.close) { taken = null }
                    }
                }
            }
            if (hint && taken == null && site != null) Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Hint(stringResource(siteHint(site)), Modifier.weight(1f).padding(vertical = 8.dp))
                    IconAction(Icons.Default.Close, R.string.close) { hint = false; app.sources.marks.hintSeen(site) }
                }
            }
            AndroidView(
                factory = { c ->
                    WebView(c).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        this.settings.run {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            builtInZoomControls = true
                            displayZoomControls = false
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                                if (r.url.scheme == "https") return false
                                // Старые страницы ссылаются на http; без шифрования не ходим, а чужие схемы отдаём системе только по нажатию.
                                if (r.url.scheme == "http") { if (r.isForMainFrame) v.loadUrl(r.url.buildUpon().scheme("https").build().toString()) }
                                else if (r.hasGesture() && r.url.scheme in setOf("mailto", "tel", "tg", "market")) runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, r.url)) }
                                return true
                            }
                            override fun onPageStarted(v: WebView, u: String, icon: Bitmap?) { url = u; canBack = v.canGoBack(); if (tab) keep(u) }
                            override fun onPageFinished(v: WebView, u: String) {
                                if (BookSites.of(u) != BookSite.AUTHOR_TODAY || app.sources.marks.library != null) return
                                // Читатель только что вошёл: показываем его книги, а не главную страницу сайта.
                                app.scope.launch { if (library(v) && tab && view === v && u.toUri().path.orEmpty().length <= 1) v.loadUrl(app.sources.marks.library!!) }
                            }
                            override fun doUpdateVisitedHistory(v: WebView, u: String, reload: Boolean) { url = u; canBack = v.canGoBack(); if (tab) keep(u) }
                        }
                        webChromeClient = object : WebChromeClient() { override fun onProgressChanged(v: WebView, p: Int) { progress = p } }
                        setDownloadListener { link, agent, _, _, _ -> file(link, agent) }
                        loadUrl(url)
                        view = this
                    }
                },
                modifier = Modifier.fillMaxWidth().weight(1f).testTag("site"),
                onRelease = { view = null; it.stopLoading(); it.destroy() },
            )
        }
    }
}
