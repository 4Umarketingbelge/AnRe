package app.anre.core

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class LanRequest(val method: String, /** Путь без кода доступа: «/», «/upload». */ val path: String, val query: Map<String, String>, val length: Long, val body: InputStream)
class LanReply(val code: Int, val type: String, val length: Long, val headers: Map<String, String> = emptyMap(), val write: (OutputStream) -> Unit) {
    companion object {
        fun text(s: String, type: String = "text/plain", code: Int = 200) = s.encodeToByteArray().let { b -> LanReply(code, "$type; charset=utf-8", b.size.toLong()) { it.write(b) } }
    }
}

/**
 * Крошечный сервер для домашней сети: работает, только пока открыт его экран. Адрес содержит случайный код,
 * без него не видно даже, что здесь приложение для чтения. После [MAX_WRONG] неверных попыток сервер замолкает.
 */
class LanServer(port: Int = PORT, private val handle: (LanRequest) -> LanReply) : AutoCloseable {
    private val socket: ServerSocket = try { ServerSocket(port) } catch (e: IOException) { ServerSocket(0) }
    val port: Int get() = socket.localPort
    val code: String = SecureRandom().let { r -> String(CharArray(6) { ALPHABET[r.nextInt(ALPHABET.length)] }) }
    private val wrong = AtomicInteger()
    private val gate = Semaphore(8)
    private val open = java.util.Collections.synchronizedSet(HashSet<Socket>())
    @Volatile var closed = false; private set

    init { thread(isDaemon = true, name = "lan") { listen() } }

    private fun listen() {
        while (!closed) {
            val s = try { socket.accept() } catch (e: IOException) { if (closed || e is SocketException && socket.isClosed) return else continue }
            // Чужие из интернета сюда попасть не должны, даже если роутер пробросил порт.
            if (!local(s.inetAddress) || !gate.tryAcquire()) { runCatching { s.close() }; continue }
            open += s
            thread(isDaemon = true, name = "lan-client") {
                try { s.use(::serve) } catch (e: IOException) { /* Клиент ушёл. */ } finally { open -= s; gate.release() }
            }
        }
    }

    private fun serve(s: Socket) {
        s.soTimeout = 30_000
        val input = BufferedInputStream(s.getInputStream(), 64 * 1024)
        val out = s.getOutputStream().buffered()
        val first = line(input)?.split(' ') ?: return
        if (first.size < 3) return
        val headers = HashMap<String, String>()
        while (true) { val l = line(input) ?: return; if (l.isEmpty()) break; if (headers.size > 100) return; headers[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim() }
        val raw = first[1]
        val path = raw.substringBefore('?')
        // Страница другого сайта, открытая в том же браузере, не должна обращаться сюда от имени читателя.
        val origin = headers["origin"]
        val foreign = origin != null && origin.substringAfter("://") != headers["host"]
        val good = wrong.get() < MAX_WRONG && !foreign && (path == "/$code" || path.startsWith("/$code/"))
        val reply = if (!good) {
            if (path != "/favicon.ico" && !foreign) wrong.incrementAndGet()
            LanReply.text("Not found", code = 404)
        } else {
            val query = raw.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
            val length = headers["content-length"]?.toLongOrNull() ?: 0
            if (headers["expect"].equals("100-continue", true)) { out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); out.flush() }
            val body = Limited(input, length)
            val r = try { handle(LanRequest(first[0], path.removePrefix("/$code").ifEmpty { "/" }, query, length, body)) } catch (e: BookException) { LanReply.text(e.error.name, code = 400) } catch (e: IllegalArgumentException) { LanReply.text("Bad request", code = 400) }
            // Недочитанное тело мешает браузеру увидеть ответ.
            if (body.left in 1..1024 * 1024) body.skipAll()
            r
        }
        val h = StringBuilder("HTTP/1.1 ${reply.code} ${if (reply.code == 200) "OK" else "Error"}\r\nContent-Type: ${reply.type}\r\nContent-Length: ${reply.length}\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\n")
        reply.headers.forEach { (k, v) -> h.append(k).append(": ").append(v.filter { it >= ' ' }).append("\r\n") }
        out.write(h.append("\r\n").toString().encodeToByteArray())
        if (first[0] != "HEAD") reply.write(out)
        out.flush()
    }

    private fun line(s: InputStream): String? {
        val b = java.io.ByteArrayOutputStream()
        while (true) { val c = s.read(); if (c < 0) return null; if (c == '\n'.code) break; if (c != '\r'.code) b.write(c); if (b.size() > 16 * 1024) return null }
        return b.toByteArray().decodeToString()
    }

    private class Limited(private val s: InputStream, var left: Long) : InputStream() {
        override fun read(): Int { if (left <= 0) return -1; val c = s.read(); if (c < 0) throw IOException("connection lost"); left--; return c }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left <= 0) return -1
            val n = s.read(b, off, minOf(len.toLong(), left).toInt())
            // Файл, оборванный на середине, книгой не считается.
            if (n < 0) throw IOException("connection lost")
            left -= n
            return n
        }
        fun skipAll() { val b = ByteArray(8192); while (left > 0 && read(b, 0, b.size) > 0) { /* дочитываем */ } }
    }

    override fun close() {
        closed = true
        runCatching { socket.close() }
        synchronized(open) { open.toList() }.forEach { runCatching { it.close() } }
    }

    companion object {
        const val PORT = 8321
        const val MAX_WRONG = 30
        /** Без похожих знаков: код набирают вручную. */
        private const val ALPHABET = "23456789abcdefghjkmnpqrstuvwxyz"

        fun local(a: InetAddress) = a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.address.let { it.size == 16 && it[0].toInt() and 0xFE == 0xFC }

        /** Адрес, который читатель набрал на другом устройстве; null — это не похоже на адрес AnRe в домашней сети. */
        fun address(typed: String): String? {
            val t = typed.trim().lowercase().removePrefix("http://").trimEnd('/')
            val m = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3}):(\d{2,5})/([a-z0-9]{6})""").matchEntire(t) ?: return null
            val ip = m.groupValues.subList(1, 5).map { it.toInt() }
            if (ip.any { it > 255 } || m.groupValues[5].toInt() !in 1..65535) return null
            val a = InetAddress.getByAddress(ByteArray(4) { ip[it].toByte() })
            return if (local(a)) "http://$t" else null
        }
    }
}
