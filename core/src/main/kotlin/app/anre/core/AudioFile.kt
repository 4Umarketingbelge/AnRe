package app.anre.core

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.Charset

data class AudioChapter(val title: String, val startMs: Long)

/** Что удалось узнать об аудиофайле, не проигрывая его. [durationMs] 0 — неизвестна. */
class AudioInfo(
    val title: String = "", val author: String = "", val album: String = "", val track: Int? = null, val durationMs: Long = 0,
    val chapters: List<AudioChapter> = emptyList(), val cover: ByteArray? = null,
)

/** Подписи, главы и обложка из MP3 и M4B. Файл целиком не читается. */
object AudioFile {
    val EXT = setOf("mp3", "m4b", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav")

    fun read(ch: FileChannel): AudioInfo = try {
        val head = bytes(ch, 0, 12)
        when {
            head.size >= 8 && ascii(head, 4, 4) == "ftyp" -> Mp4(ch).read()
            head.size >= 3 && ascii(head, 0, 3) == "ID3" || isFrame(head, 0) -> mp3(ch)
            else -> AudioInfo()
        }
    } catch (e: IOException) { AudioInfo() } catch (e: IndexOutOfBoundsException) { AudioInfo() } catch (e: java.nio.BufferUnderflowException) { AudioInfo() }

    /** «2» раньше «10»: файлы глав редко нумеруют с нулями. */
    val NATURAL: Comparator<String> = Comparator { a, b ->
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (a[i].isDigit() && b[j].isDigit()) {
                val x = a.substring(i).takeWhile(Char::isDigit)
                val y = b.substring(j).takeWhile(Char::isDigit)
                val c = compareValuesBy(x.trimStart('0'), y.trimStart('0'), { it.length }, { it })
                if (c != 0) return@Comparator c
                i += x.length; j += y.length
            } else {
                val c = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
                if (c != 0) return@Comparator c
                i++; j++
            }
        }
        (a.length - i) - (b.length - j)
    }

    private fun bytes(ch: FileChannel, at: Long, n: Int): ByteArray {
        val b = ByteBuffer.allocate(n)
        while (b.hasRemaining()) if (ch.read(b, at + b.position()) < 0) break
        return b.array().copyOf(b.position())
    }
    private fun ascii(b: ByteArray, at: Int, n: Int) = String(b, at, n, Charsets.ISO_8859_1)
    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u32(b: ByteArray, i: Int) = (u8(b, i).toLong() shl 24) or (u8(b, i + 1).toLong() shl 16) or (u8(b, i + 2).toLong() shl 8) or u8(b, i + 3).toLong()

    // --- MP3 ---

    private fun mp3(ch: FileChannel): AudioInfo {
        val head = bytes(ch, 0, 10)
        val tagged = head.size == 10 && ascii(head, 0, 3) == "ID3"
        val size = if (tagged) (0..3).fold(0) { n, i -> (n shl 7) or (u8(head, 6 + i) and 0x7F) } else 0
        val text = HashMap<String, String>()
        var cover: ByteArray? = null
        val chapters = ArrayList<AudioChapter>()
        if (tagged && size <= MAX_TAG) {
            val version = u8(head, 3)
            var tag = bytes(ch, 10, size)
            // В версии 2.4 разбавление записано у каждого кадра отдельно.
            if (u8(head, 5) and 0x80 != 0 && version < 4) tag = undo(tag)
            val start = if (u8(head, 5) and 0x40 != 0 && version >= 3) (if (version == 4) syncsafe(tag, 0) else u32(tag, 0).toInt() + 4) else 0
            frames(tag, start, tag.size, version) { id, b ->
                when (id) {
                    "TIT2", "TT2" -> text["title"] = string(b)
                    "TPE1", "TP1" -> text["author"] = string(b)
                    "TALB", "TAL" -> text["album"] = string(b)
                    "TRCK", "TRK" -> text["track"] = string(b)
                    "APIC", "PIC" -> if (cover == null) cover = picture(b, id == "PIC")
                    "CHAP" -> {
                        val z = b.indexOf(0)
                        if (z >= 0 && z + 17 <= b.size) {
                            var name = ""
                            frames(b, z + 17, b.size, version) { sub, x -> if (sub == "TIT2") name = string(x) }
                            chapters += AudioChapter(name, u32(b, z + 1))
                        }
                    }
                }
            }
        }
        return AudioInfo(text["title"].orEmpty(), text["author"].orEmpty(), text["album"].orEmpty(), text["track"]?.substringBefore('/')?.trim()?.toIntOrNull(), mp3Duration(ch, if (tagged) size + 10L else 0L), chapters.sortedBy { it.startMs }, cover)
    }

    private fun undo(b: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(b.size)
        var i = 0
        while (i < b.size) { out.write(b[i].toInt()); if (u8(b, i) == 0xFF && i + 1 < b.size && b[i + 1].toInt() == 0) i++; i++ }
        return out.toByteArray()
    }
    private fun syncsafe(b: ByteArray, i: Int) = (0..3).fold(0) { n, k -> (n shl 7) or (u8(b, i + k) and 0x7F) }

    private fun frames(b: ByteArray, from: Int, to: Int, version: Int, each: (String, ByteArray) -> Unit) {
        val old = version == 2
        val head = if (old) 6 else 10
        var i = from
        while (i + head <= to && b[i].toInt() != 0) {
            val id = ascii(b, i, if (old) 3 else 4)
            val n = if (old) (u8(b, i + 3) shl 16) or (u8(b, i + 4) shl 8) or u8(b, i + 5) else if (version == 4) syncsafe(b, i + 4) else u32(b, i + 4).toInt()
            if (n <= 0 || n > to - i - head) break
            var body = b.copyOfRange(i + head, i + head + n)
            if (version == 4) {
                val flags = u8(b, i + 9)
                if (flags and 0x01 != 0 && body.size > 4) body = body.copyOfRange(4, body.size)
                if (flags and 0x02 != 0) body = undo(body)
            }
            each(id, body)
            i += head + n
        }
    }

    private fun string(b: ByteArray): String = if (b.isEmpty()) "" else decode(b, 1, b.size, b[0].toInt()).substringBefore('\u0000').trim()

    private fun decode(b: ByteArray, from: Int, to: Int, encoding: Int): String = when (encoding) {
        1 -> String(b, from, to - from, Charsets.UTF_16)
        2 -> String(b, from, to - from, Charsets.UTF_16BE)
        3 -> String(b, from, to - from, Charsets.UTF_8)
        // По описанию здесь латиница, но русские программы годами писали сюда Windows-1251.
        else -> String(b, from, to - from, if ((from until to).count { u8(b, it) >= 0xC0 } * 3 > (to - from)) Charset.forName("windows-1251") else Charsets.ISO_8859_1)
    }

    private fun picture(b: ByteArray, old: Boolean): ByteArray? {
        val e = b[0].toInt()
        var i = if (old) 4 else b.drop(1).indexOf(0) + 2
        i++ // вид картинки
        if (e == 1 || e == 2) { while (i + 1 < b.size && (b[i].toInt() != 0 || b[i + 1].toInt() != 0)) i += 2; i += 2 } else { while (i < b.size && b[i].toInt() != 0) i++; i++ }
        return if (i < b.size) b.copyOfRange(i, b.size) else null
    }

    private fun isFrame(b: ByteArray, i: Int) = i + 3 < b.size && u8(b, i) == 0xFF && u8(b, i + 1) and 0xE0 == 0xE0 && u8(b, i + 1) and 0x06 != 0 && u8(b, i + 2) ushr 4 != 15 && u8(b, i + 2) ushr 4 != 0 && (u8(b, i + 2) shr 2) and 3 != 3

    private fun mp3Duration(ch: FileChannel, from: Long): Long {
        val b = bytes(ch, from, 64 * 1024)
        val i = (0 until b.size - 4).firstOrNull { isFrame(b, it) } ?: return 0
        val version = (u8(b, i + 1) shr 3) and 3
        val layer = (u8(b, i + 1) shr 1) and 3
        val rate = intArrayOf(44100, 48000, 32000)[(u8(b, i + 2) shr 2) and 3] / when (version) { 3 -> 1; 2 -> 2; else -> 4 }
        val samples = if (layer == 3) 384 else if (layer == 1 && version != 3) 576 else 1152
        val kbps = (if (version == 3) (when (layer) { 3 -> RATE_1; 2 -> RATE_2; else -> RATE_3 }) else if (layer == 3) RATE_4 else RATE_5)[u8(b, i + 2) ushr 4]
        val mono = u8(b, i + 3) ushr 6 == 3
        val xing = i + 4 + if (version == 3) (if (mono) 17 else 32) else if (mono) 9 else 17
        if (xing + 12 <= b.size && ascii(b, xing, 4).let { it == "Xing" || it == "Info" } && u32(b, xing + 4) and 1 != 0L) return u32(b, xing + 8) * samples * 1000 / rate
        if (i + 36 + 18 <= b.size && ascii(b, i + 36, 4) == "VBRI") return u32(b, i + 36 + 14) * samples * 1000 / rate
        return (ch.size() - from - i) * 8 / kbps
    }

    private val RATE_1 = intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448)
    private val RATE_2 = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384)
    private val RATE_3 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    private val RATE_4 = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256)
    private val RATE_5 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)

    // --- M4B ---

    private class Mp4(private val ch: FileChannel) {
        private class Box(val type: String, val from: Long, val to: Long)
        private class Track(val id: Long, val scale: Long, val chapters: List<Long>, val table: Box?)

        private fun boxes(from: Long, to: Long): List<Box> {
            val out = ArrayList<Box>()
            var at = from
            while (at + 8 <= to && out.size < 10_000) {
                val h = bytes(ch, at, 16)
                if (h.size < 8) break
                var n = u32(h, 0)
                var head = 8
                if (n == 1L && h.size == 16) { n = (u32(h, 8) shl 32) or u32(h, 12); head = 16 } else if (n == 0L) n = to - at
                if (n < head || at + n > to) break
                out += Box(ascii(h, 4, 4), at + head, at + n)
                at += n
            }
            return out
        }
        private fun Box.inside(skip: Int = 0) = boxes(from + skip, to)
        private fun List<Box>.get(type: String) = firstOrNull { it.type == type }
        private fun Box.data(limit: Int = MAX_TAG) = if (to - from > limit) ByteArray(0) else bytes(ch, from, (to - from).toInt())

        fun read(): AudioInfo {
            val moov = boxes(0, ch.size()).get("moov")?.inside() ?: return AudioInfo()
            val mvhd = moov.get("mvhd")?.data() ?: ByteArray(0)
            val duration = if (mvhd.size < 24) 0 else if (mvhd[0].toInt() == 1 && mvhd.size >= 32) ((u32(mvhd, 24) shl 32) or u32(mvhd, 28)) * 1000 / u32(mvhd, 20).coerceAtLeast(1) else u32(mvhd, 16) * 1000 / u32(mvhd, 12).coerceAtLeast(1)
            val udta = moov.get("udta")?.inside().orEmpty()
            val tags = (udta.get("meta") ?: moov.get("meta"))?.let { m -> (m.inside(4).get("ilst") ?: m.inside().get("ilst")) }?.inside().orEmpty()
            fun tag(id: String) = tags.get(id)?.inside()?.get("data")?.data()?.takeIf { it.size > 8 }?.let { it.copyOfRange(8, it.size) }
            fun text(id: String) = tag(id)?.decodeToString()?.trim().orEmpty()
            val tracks = moov.filter { it.type == "trak" }.mapNotNull { track(it.inside()) }
            val refs = tracks.flatMap { it.chapters }.toSet()
            val fromTrack = tracks.firstOrNull { it.id in refs }?.let(::titles).orEmpty()
            val chapters = fromTrack.ifEmpty { udta.get("chpl")?.let { nero(it.data()) }.orEmpty() }
            return AudioInfo(text("©nam"), text("©ART").ifEmpty { text("aART") }, text("©alb"), tag("trkn")?.takeIf { it.size >= 4 }?.let { u8(it, 3) }?.takeIf { it > 0 }, duration, chapters, tag("covr"))
        }

        private fun track(b: List<Box>): Track? {
            val head = b.get("tkhd")?.data() ?: return null
            val mdia = b.get("mdia")?.inside() ?: return null
            val md = mdia.get("mdhd")?.data() ?: return null
            val refs = b.get("tref")?.inside()?.get("chap")?.data()?.let { d -> (0 until d.size / 4).map { u32(d, it * 4) } }.orEmpty()
            return Track(u32(head, if (head[0].toInt() == 1) 20 else 12), u32(md, if (md[0].toInt() == 1) 20 else 12).coerceAtLeast(1), refs, mdia.get("minf")?.inside()?.get("stbl"))
        }

        /** Главы дорожкой с подписями: так их пишут Apple и большинство программ. */
        private fun titles(t: Track): List<AudioChapter> {
            val s = t.table?.inside() ?: return emptyList()
            val stts = s.get("stts")?.data() ?: return emptyList()
            val stsz = s.get("stsz")?.data() ?: return emptyList()
            val stsc = s.get("stsc")?.data() ?: return emptyList()
            val wide = s.get("co64")?.data()
            val narrow = s.get("stco")?.data()
            val n = u32(stsz, 8).toInt().coerceIn(0, MAX_CHAPTERS)
            val same = u32(stsz, 4).toInt()
            val sizes = IntArray(n) { if (same > 0) same else u32(stsz, 12 + it * 4).toInt() }
            val chunks = if (wide != null) LongArray(u32(wide, 4).toInt().coerceIn(0, MAX_CHAPTERS)) { (u32(wide, 8 + it * 8) shl 32) or u32(wide, 12 + it * 8) } else LongArray(u32(narrow ?: return emptyList(), 4).toInt().coerceIn(0, MAX_CHAPTERS)) { u32(narrow, 8 + it * 4) }
            val runs = List(u32(stsc, 4).toInt().coerceIn(0, MAX_CHAPTERS)) { u32(stsc, 8 + it * 12).toInt() to u32(stsc, 12 + it * 12).toInt() }
            val times = LongArray(n)
            var k = 0
            var clock = 0L
            for (r in 0 until u32(stts, 4).toInt().coerceIn(0, MAX_CHAPTERS)) { val d = u32(stts, 12 + r * 8); repeat(u32(stts, 8 + r * 8).toInt().coerceIn(0, n - k)) { times[k++] = clock; clock += d } }
            val out = ArrayList<AudioChapter>()
            var i = 0
            for (c in chunks.indices) {
                var at = chunks[c]
                val per = runs.lastOrNull { it.first <= c + 1 }?.second ?: 1
                for (x in 0 until per) {
                    if (i >= n) return out
                    val b = bytes(ch, at, sizes[i].coerceIn(0, 4096))
                    val len = if (b.size < 2) 0 else ((u8(b, 0) shl 8) or u8(b, 1)).coerceAtMost(b.size - 2)
                    val utf16 = len >= 2 && (u8(b, 2) == 0xFE && u8(b, 3) == 0xFF || u8(b, 2) == 0xFF && u8(b, 3) == 0xFE)
                    out += AudioChapter(String(b, if (b.size < 2) 0 else 2, len, if (utf16) Charsets.UTF_16 else Charsets.UTF_8).trim(), times[i] * 1000 / t.scale)
                    at += sizes[i]
                    i++
                }
            }
            return out
        }

        private fun nero(b: ByteArray): List<AudioChapter> {
            var i = if (b[0].toInt() == 0) 4 else 8
            val n = u8(b, i++)
            return List(n) {
                val start = ((u32(b, i) shl 32) or u32(b, i + 4)) / 10_000
                val len = u8(b, i + 8)
                val name = String(b, i + 9, len, Charsets.UTF_8)
                i += 9 + len
                AudioChapter(name, start)
            }
        }
    }

    private const val MAX_TAG = 32 * 1024 * 1024
    private const val MAX_CHAPTERS = 20_000
}
