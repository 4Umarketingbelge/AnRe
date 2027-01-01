package app.anre.data

import android.content.Context
import android.os.Build
import app.anre.R
import app.anre.core.BookError
import app.anre.core.BookException
import app.anre.core.LanReply
import app.anre.core.LanRequest
import app.anre.core.LanServer
import app.anre.core.Limits
import app.anre.core.copyLimited
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** Что пришло с компьютера или ушло на другое устройство. [ok] null — книга уже была. */
data class LanEvent(val name: String, val ok: Boolean?, val sent: Boolean = false)

/** Состояние раздачи. [address] null — телефон не в домашней сети. */
data class LanState(val address: String? = null, val events: List<LanEvent> = emptyList(), val added: Int = 0)

/** Полка другого устройства. */
@Serializable data class LanShelf(val device: String, val books: List<Book>, val notes: List<Note> = emptyList())
@Serializable private data class LanAnswer(val state: String, val count: Int = 0, val title: String = "")

/** Итог переноса с другого устройства. */
data class LanCopied(val added: Int, val updated: Int, val failed: List<String>, val broken: Boolean = false)

/** Книги по домашней сети: с компьютера через браузер и между своими устройствами. Интернет не участвует. */
class LanShare(private val context: Context, private val library: Library, private val scope: CoroutineScope) {
    private val dao = library.dao
    private val state = MutableStateFlow<LanState?>(null)
    /** null — раздача выключена. */
    val now: StateFlow<LanState?> = state.asStateFlow()
    private var server: LanServer? = null
    private var watch: Job? = null
    private var closing: Job? = null

    /** Адрес для самого телефона: по нему раздачу проверяют тесты. */
    internal val loopback get() = server?.let { "http://127.0.0.1:${it.port}/${it.code}" }

    /** Экран открыт: включаем. Поворот экрана адрес не меняет. */
    fun open() {
        closing?.cancel()
        if (server != null) return
        scope.launch {
            val s = withContext(Dispatchers.IO) { runCatching { LanServer(handle = ::answer) }.getOrNull() } ?: return@launch
            if (server != null) { s.close(); return@launch }
            server = s
            state.value = LanState()
            watch = scope.launch {
                // Wi-Fi могут включить, пока экран открыт.
                while (true) {
                    val ip = withContext(Dispatchers.IO) { ip() }
                    state.update { it?.copy(address = ip?.let { a -> "http://$a:${s.port}/${s.code}" }) }
                    delay(2000)
                }
            }
        }
    }

    fun close() {
        closing?.cancel()
        closing = scope.launch { delay(3000); stop() }
    }

    fun stop() {
        watch?.cancel()
        val s = server
        server = null
        state.value = null
        if (s != null) scope.launch(Dispatchers.IO) { s.close() }
    }

    private fun event(e: LanEvent, added: Int = 0) = state.update { it?.copy(events = (listOf(e) + it.events).take(100), added = it.added + added) }

    private fun answer(r: LanRequest): LanReply = when {
        r.path == "/" -> LanReply.text(page(), "text/html")
        r.path == "/upload" && r.method == "POST" -> LanReply.text(AppJson.encodeToString(LanAnswer.serializer(), receive(r)), "application/json")
        r.path == "/shelf" -> runBlocking {
            LanReply.text(AppJson.encodeToString(LanShelf.serializer(), LanShelf(Build.MODEL.orEmpty(), dao.allBooks().map { it.copy(uri = "", entry = "") }, dao.allNotes())), "application/json")
        }
        r.path.startsWith("/book/") -> runBlocking { send(r.path.removePrefix("/book/")) }
        else -> LanReply.text("Not found", code = 404)
    }

    private fun receive(r: LanRequest): LanAnswer {
        val name = r.query["name"].orEmpty().substringAfterLast('/').substringAfterLast('\\').take(200).ifBlank { "book" }
        // Место нужно и для самого файла, и для разобранной книги.
        if (r.length > Limits.FILE) return LanAnswer("large").also { event(LanEvent(name, false)) }
        if (r.length * 3 > library.files.root.usableSpace) return LanAnswer("space").also { event(LanEvent(name, false)) }
        val temp = library.files.temp()
        try {
            temp.outputStream().use { r.body.copyLimited(it, Limits.FILE) }
            val got = runBlocking { library.import(temp, name) }
            val added = got.filterIsInstance<ImportResult.Added>()
            val known = got.filterIsInstance<ImportResult.Duplicate>()
            val title = (added.firstOrNull()?.book ?: known.firstOrNull()?.book)?.title.orEmpty()
            event(LanEvent(if (got.size == 1 && title.isNotEmpty()) title else name, if (added.isNotEmpty()) true else if (known.isNotEmpty()) null else false), added.size)
            return LanAnswer(if (added.isNotEmpty()) "added" else if (known.isNotEmpty()) "known" else "failed", added.size, title)
        } finally { temp.delete() }
    }

    private suspend fun send(id: String): LanReply {
        val b = dao.book(id) ?: return LanReply.text("Not found", code = 404)
        val f = library.original(b) ?: return LanReply.text("Not found", code = 404)
        return LanReply(200, "application/octet-stream", f.length()) { out ->
            try { f.inputStream().use { it.copyTo(out) }; event(LanEvent(b.title, true, sent = true)) } finally { f.delete() }
        }
    }

    // ---------- Другая сторона: забрать с устройства, на котором открыт этот же экран ----------

    private fun connect(url: String, timeout: Int = 30_000) = (URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
        connectTimeout = 8_000; readTimeout = timeout; instanceFollowRedirects = false
        if (responseCode != 200) { disconnect(); throw IOException("code $responseCode") }
    }

    suspend fun shelf(address: String): LanShelf = withContext(Dispatchers.IO) {
        val c = connect("$address/shelf", 60_000)
        try {
            val bytes = java.io.ByteArrayOutputStream().also { o -> c.inputStream.use { it.copyLimited(o, 256L * 1024 * 1024) } }.toByteArray()
            AppJson.decodeFromString(LanShelf.serializer(), bytes.decodeToString())
        } catch (e: kotlinx.serialization.SerializationException) { throw IOException(e) } catch (e: IllegalArgumentException) { throw IOException(e) } finally { c.disconnect() }
    }

    /** Переносит книги [ids], а вместе с ними, если [marks], — места, статусы и заметки, в том числе у книг, которые есть на обоих устройствах. */
    suspend fun copy(address: String, from: LanShelf, ids: Set<String>, marks: Boolean, progress: (Int, Int) -> Unit): LanCopied = withContext(Dispatchers.IO) {
        val notes = from.notes.groupBy { it.bookId }
        val wanted = from.books.filter { it.id in ids }
        var added = 0
        var updated = 0
        val failed = ArrayList<String>()
        for ((i, b) in wanted.withIndex()) {
            currentCoroutineContext().ensureActive()
            progress(i, wanted.size)
            if (!library.enoughSpace()) { failed += wanted.drop(i).map { it.title }; break }
            val temp = library.files.temp()
            try {
                val c = connect("$address/book/${b.id}", 120_000)
                try {
                    temp.outputStream().use { o -> c.inputStream.use { it.copyLimited(o, Limits.FILE) } }
                    // Оборванный файл выглядел бы повреждённой книгой.
                    if (c.contentLengthLong >= 0 && temp.length() != c.contentLengthLong) throw IOException("cut")
                } finally { c.disconnect() }
                when (val r = library.import(temp, b.fileName.ifBlank { b.title + "." + b.format.lowercase() }).firstOrNull()) {
                    is ImportResult.Added -> { added++; adopt(r.book.id, b, notes[b.id].orEmpty(), marks, fresh = true) }
                    is ImportResult.Duplicate -> if (marks && adopt(r.book.id, b, notes[b.id].orEmpty(), true, fresh = false)) updated++
                    else -> failed += b.title
                }
            } catch (e: IOException) {
                failed += b.title
                // Другое устройство ушло из сети: перебирать остальные книги по полминуты незачем.
                if (runCatching { connect("$address/").disconnect() }.isFailure) return@withContext LanCopied(added, updated, failed + wanted.drop(i + 1).map { it.title }, broken = true)
            } finally { temp.delete() }
        }
        if (marks) {
            val mine = dao.allBooks().filter { it.hash.isNotEmpty() }.associateBy { it.hash }
            for (b in from.books) if (b.id !in ids && b.hash.isNotEmpty()) mine[b.hash]?.let { if (adopt(it.id, b, notes[b.id].orEmpty(), true, fresh = false)) updated++ }
        }
        progress(wanted.size, wanted.size)
        LanCopied(added, updated, failed)
    }

    /** Что из [shelf] уже есть здесь. */
    suspend fun known(shelf: LanShelf): Set<String> { val h = dao.allBooks().mapNotNullTo(HashSet()) { it.hash.ifEmpty { null } }; return shelf.books.filter { it.hash in h }.mapTo(HashSet()) { it.id } }

    private suspend fun adopt(id: String, b: Book, notes: List<Note>, marks: Boolean, fresh: Boolean): Boolean {
        var changed = false
        val here = dao.book(id) ?: return false
        library.edit(id) { x ->
            var y = x
            // Название и цикл читатель мог поправить руками. У книги, которая здесь уже была, остаётся своё.
            if (fresh) y = y.copy(
                title = b.title, author = b.author, series = b.series, seriesIndex = b.seriesIndex, genre = b.genre, language = b.language, translator = b.translator, fandom = b.fandom,
                characters = b.characters, pairing = b.pairing, ageRating = b.ageRating, completion = b.completion, tags = b.tags, sourceUrl = b.sourceUrl, kind = b.kind,
                prefs = BookPrefs.decode(b.prefs).copy(pair = "", pairPoints = emptyMap()).let { if (it == BookPrefs()) "" else it.encode() },
            )
            // Место берём оттуда, где книгу открывали позже.
            if (marks && (b.openedAt ?: 0) > (x.openedAt ?: 0)) y = y.copy(
                openedAt = b.openedAt, status = b.status, finishedAt = b.finishedAt, timesRead = maxOf(b.timesRead, x.timesRead), rating = if (b.rating > 0) b.rating else x.rating, favorite = b.favorite || x.favorite,
            ).let { z -> if (z.chapters == 0 || b.chapter < z.chapters) z.copy(chapter = b.chapter, block = b.block, offset = b.offset, excerpt = b.excerpt, chapterTitle = b.chapterTitle, progress = b.progress) else z }
            else if (marks && fresh) y = y.copy(status = b.status, rating = b.rating, favorite = b.favorite)
            changed = y != x
            y
        }
        if (marks) {
            val known = dao.allNotes().mapTo(HashSet()) { it.id }
            val more = notes.filter { it.id !in known && (here.chapters == 0 || it.chapter < here.chapters) }.map { it.copy(bookId = id) }
            if (more.isNotEmpty()) { dao.saveNotes(more); changed = true }
        }
        return changed
    }

    private fun page(): String {
        fun s(id: Int) = context.getString(id).replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
        fun js(id: Int) = AppJson.encodeToString(kotlinx.serialization.serializer<String>(), context.getString(id)).replace("<", "\\u003c")
        return PAGE.replace("{lang}", if (context.resources.configuration.locales[0].language == "ru") "ru" else "en").replace("{title}", s(R.string.lan_page_title)).replace("{drop}", s(R.string.lan_page_drop)).replace("{pick}", s(R.string.lan_page_pick)).replace("{hint}", s(R.string.lan_page_hint))
            .replace("{added}", js(R.string.lan_added)).replace("{known}", js(R.string.lan_known)).replace("{failed}", js(R.string.lan_failed)).replace("{space}", js(R.string.lan_space)).replace("{large}", js(R.string.lan_large)).replace("{lost}", js(R.string.lan_lost)).replace("{done}", js(R.string.lan_done))
    }

    companion object {
        /** Адрес телефона в домашней сети или в сети, которую он раздаёт сам. */
        private fun ip(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isPointToPoint && MOBILE.none { m -> it.name.startsWith(m) } }
                .sortedBy { n -> WIFI.indexOfFirst { n.name.startsWith(it) }.let { if (it < 0) 99 else it } }
                .firstNotNullOfOrNull { n -> n.inetAddresses.toList().firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress }
        }.getOrNull()
        private val WIFI = listOf("wlan", "swlan", "ap", "eth", "rndis", "usb")
        /** Мобильная сеть и VPN: из дома по такому адресу не войти. */
        private val MOBILE = listOf("rmnet", "ccmni", "pdp", "tun", "ppp", "dummy")

        private val PAGE = """<!DOCTYPE html><html lang="{lang}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>{title}</title><style>
:root{color-scheme:dark}*{box-sizing:border-box}body{margin:0;background:#121314;color:#ece6da;font:17px/1.5 Georgia,'PT Serif',serif;display:flex;flex-direction:column;align-items:center;min-height:100vh;padding:32px 20px}
h1{font-weight:400;margin:0 0 24px}main{width:100%;max-width:720px}#drop{border:2px dashed #6b5d3f;border-radius:20px;padding:56px 24px;text-align:center;background:#1a1b1d;transition:.15s}#drop.on{border-color:#e8c987;background:#26241f}
label{display:inline-block;margin-top:16px;padding:12px 26px;border-radius:24px;background:#e8c987;color:#211a0c;cursor:pointer;font:600 16px system-ui,sans-serif}label:focus-within{outline:3px solid #fff}input{position:absolute;opacity:0;width:1px;height:1px}
p{color:#a9a294;font:15px/1.5 system-ui,sans-serif}#sum{min-height:24px;margin:20px 0 8px}progress{width:100%;height:8px;accent-color:#e8c987}ul{list-style:none;margin:0;padding:0;font:15px/1.4 system-ui,sans-serif}li{display:flex;gap:16px;justify-content:space-between;padding:10px 4px;border-bottom:1px solid #2a2b2d}li span:first-child{overflow-wrap:anywhere}
li span:last-child{white-space:nowrap;color:#a9a294}li.added span:last-child{color:#9fd08c}li.bad span:last-child{color:#f0a08c}</style></head><body><main><h1>{title}</h1>
<div id="drop"><div>{drop}</div><label>{pick}<input id="pick" type="file" multiple></label></div><p>{hint}</p><div id="sum" role="status"></div><progress id="bar" max="1" value="0" hidden></progress><ul id="list"></ul></main><script>
const T={added:{added},known:{known},failed:{failed},space:{space},large:{large},lost:{lost},done:{done}};const base=location.pathname.replace(/\/*$/,'/');const queue=[];let busy=false,total=0,ready=0,added=0;
const $=i=>document.getElementById(i),drop=$('drop'),list=$('list'),bar=$('bar'),sum=$('sum');
function row(n){const l=document.createElement('li'),a=document.createElement('span'),b=document.createElement('span');a.textContent=n;l.append(a,b);list.prepend(l);while(list.children.length>300)list.lastChild.remove();return[l,a,b]}
function put(f){return new Promise(ok=>{const[l,a,b]=row(f.name),x=new XMLHttpRequest();x.open('POST',base+'upload?name='+encodeURIComponent(f.name));
x.upload.onprogress=e=>{b.textContent=Math.round(100*e.loaded/e.total)+'%';bar.value=(ready+e.loaded/e.total)/total};
const end=(s,t,n)=>{if(t)a.textContent=t;b.textContent=T[s]+(n>1?' ('+n+')':'');l.className=s==='added'?'added':s==='known'?'':'bad';if(s==='added')added+=n;ok(s)};
x.onload=()=>{let r=null;try{r=JSON.parse(x.responseText)}catch(e){}if(x.status!==200||!r||!T[r.state])end('failed');else end(r.state,r.title,r.count||0)};x.onerror=()=>end('lost');x.send(f)})}
async function run(){if(busy)return;busy=true;bar.hidden=false;while(queue.length){const f=queue.shift();sum.textContent=(ready+1)+' / '+total;await put(f);ready++;bar.value=ready/total}
busy=false;bar.hidden=true;sum.textContent=T.done.replace('%1${'$'}d',added);total=ready=added=0}
function add(fs){for(const f of fs)if(!f.name.startsWith('.')){queue.push(f);total++}if(total)run()}
async function walk(e,out){if(e.isFile)out.push(await new Promise((a,b)=>e.file(a,b)));else if(e.isDirectory){const r=e.createReader();for(;;){const l=await new Promise((a,b)=>r.readEntries(a,b));if(!l.length)break;for(const c of l)await walk(c,out)}}}
for(const n of['dragenter','dragover'])addEventListener(n,e=>{e.preventDefault();drop.classList.add('on')});addEventListener('dragleave',e=>{if(!e.relatedTarget)drop.classList.remove('on')});
addEventListener('drop',async e=>{e.preventDefault();drop.classList.remove('on');const es=[...e.dataTransfer.items].map(i=>i.webkitGetAsEntry&&i.webkitGetAsEntry()).filter(Boolean),plain=[...e.dataTransfer.files];
if(!es.length)return add(plain);const out=[];for(const x of es)try{await walk(x,out)}catch(_){}add(out)});
$('pick').onchange=e=>{add(e.target.files);e.target.value=''};addEventListener('beforeunload',e=>{if(busy)e.preventDefault()});
</script></body></html>"""
    }
}
