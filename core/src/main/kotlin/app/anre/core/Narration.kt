package app.anre.core

import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Фраза, которую произносят одним голосом. Границы — в исходном тексте абзаца. */
data class Phrase(val start: Int, val end: Int, val speech: Boolean = false, val speaker: String = "", val gender: Gender = Gender.UNKNOWN)

/** Голос из установленных на устройстве. */
data class VoiceInfo(val id: String, val language: String, val network: Boolean = false)

/** Чем читать фразу; [voice] пуст — голосом движка по умолчанию. */
data class Role(val voice: String, val pitch: Float)

object Narration {
    /** Движки отказываются от фраз длиннее четырёх тысяч знаков. */
    const val LIMIT = 3_500

    /** Фразы каждого абзаца главы. С ролями предложение делится ещё и на реплику и слова автора. */
    fun script(blocks: List<Block>, hidden: Set<Int>, roles: Boolean): List<List<Phrase>> {
        val silent = { i: Int -> i in hidden || blocks[i].type == BlockType.IMAGE || blocks[i].type == BlockType.BREAK }
        val cast = if (roles) Dialogue.scene(blocks.mapIndexed { i, b -> if (silent(i) || b.type == BlockType.HEADING) "" else b.text }) else null
        return blocks.mapIndexed { i, b ->
            if (silent(i)) emptyList()
            else (cast?.get(i)?.ifEmpty { null } ?: listOf(SpeechPart(0, b.text.length, false))).flatMap { p ->
                sentences(b.text.substring(p.start, p.end)).flatMap { cut(b.text, p.start + it.first, p.start + it.last + 1) }
                    .map { (a, z) -> Phrase(a, z, p.speech, p.speaker, p.gender) }
            }.let { all -> all.filter { p -> (p.start until p.end).any { b.text[it].isLetterOrDigit() } }.ifEmpty { all.take(1) } }
        }
    }

    private fun cut(t: String, from: Int, to: Int): List<Pair<Int, Int>> {
        if (to - from <= LIMIT) return listOf(from to to)
        val out = ArrayList<Pair<Int, Int>>()
        var a = from
        while (to - a > LIMIT) {
            val space = t.lastIndexOf(' ', a + LIMIT - 1).takeIf { it > a } ?: (a + LIMIT - 1)
            out += a to space + 1
            a = space + 1
        }
        if (a < to) out += a to to
        return out
    }

    private val MALE = setOf("rud", "ruf", "iol", "iom", "tpd", "aleksandr", "alexander", "artemiy", "pavel", "yuriy", "yuri", "dmitry", "maxim", "nikolay", "mikhail", "evgeniy", "alan", "bdl", "vitaliy", "aleksandr-hq", "ruslan", "denis")
    private val FEMALE = setOf("ruc", "rue", "dfc", "sfg", "iob", "iog", "tpc", "tpf", "anna", "elena", "irina", "tatiana", "victoria", "viktoriia", "milena", "katya", "lyubov", "arina", "umka", "clb", "slt", "evgeniya", "svetlana", "olga", "natalia", "natasha", "alyona")

    /** Мужской голос или женский. Android этого не сообщает, поэтому узнаём по известным именам. */
    fun gender(voice: String): Gender {
        val bits = voice.lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }
        return when {
            "female" in bits || bits.any { it in FEMALE } -> Gender.FEMALE
            "male" in bits || bits.any { it in MALE } -> Gender.MALE
            else -> Gender.UNKNOWN
        }
    }

    /**
     * Голос для фразы. Герой узнаётся по имени и звучит одинаково во всей книге. Если подходящего голоса нет,
     * остаётся голос рассказчика, но выше или ниже.
     */
    fun role(p: Phrase, narrator: String, male: String, female: String, voices: List<VoiceInfo>, language: String): Role {
        if (!p.speech) return Role(narrator, 1f)
        val seed = Stemmer.stem(p.speaker.lowercase()).fold(7) { h, c -> h * 31 + c.code } and 0x7fffffff
        // Небольшая разница в высоте отличает героев с одним голосом.
        val shade = if (p.speaker.isEmpty()) 0f else (seed / 97 % 5 - 2) * 0.035f
        val chosen = when (p.gender) { Gender.MALE -> male; Gender.FEMALE -> female; Gender.UNKNOWN -> "" }
        if (chosen.isNotEmpty() && voices.any { it.id == chosen }) return Role(chosen, 1f + shade)
        val local = voices.filter { !it.network && it.language == language.substringBefore('-') && it.id != narrator && p.gender != Gender.UNKNOWN && gender(it.id) == p.gender }.sortedBy { it.id }
        if (local.isNotEmpty()) return Role(local[seed % local.size].id, 1f + shade)
        val own = if (narrator.isEmpty()) Gender.UNKNOWN else gender(narrator)
        val base = if (own == p.gender && own != Gender.UNKNOWN) 1.06f else when (p.gender) { Gender.MALE -> 0.86f; Gender.FEMALE -> 1.16f; Gender.UNKNOWN -> 1.06f }
        return Role(narrator, base + shade)
    }
}

/** Звук без сжатия: один канал, 16 бит. */
class Pcm(val rate: Int, val samples: ShortArray) {
    /** Голоса разных движков звучат с разной частотой, а в одном файле она одна. */
    fun at(target: Int): ShortArray {
        if (target == rate || samples.isEmpty()) return samples
        val n = (samples.size.toLong() * target / rate).toInt()
        return ShortArray(n) { i ->
            val x = i.toDouble() * rate / target
            val a = x.toInt().coerceAtMost(samples.lastIndex)
            val b = minOf(a + 1, samples.lastIndex)
            (samples[a] + (samples[b] - samples[a]) * (x - a)).toInt().toShort()
        }
    }
}

object Wav {
    /** Читает WAV от синтезатора речи. Размер в заголовке бывает нулевым: тогда звук идёт до конца файла. */
    fun read(input: InputStream): Pcm {
        val d = DataInputStream(input.buffered())
        fun tag() = ByteArray(4).also(d::readFully).toString(Charsets.ISO_8859_1)
        fun int() = Integer.reverseBytes(d.readInt())
        fun short() = java.lang.Short.reverseBytes(d.readShort()).toInt() and 0xffff
        try {
            if (tag() != "RIFF") throw BookException(BookError.DAMAGED)
            int()
            if (tag() != "WAVE") throw BookException(BookError.DAMAGED)
            var format = 1; var channels = 1; var rate = 0; var bits = 16
            while (true) {
                val id = tag()
                val size = int()
                if (id == "data") {
                    if (rate !in 4_000..192_000 || channels !in 1..8) throw BookException(BookError.DAMAGED)
                    val bytes = if (size <= 0) d.readBytes() else d.readNBytesSafe(size)
                    return Pcm(rate, samples(bytes, format, bits, channels))
                }
                if (id == "fmt ") {
                    format = short(); channels = short(); rate = int(); int(); short(); bits = short()
                    skip(d, size - 16)
                    if (format == 0xFFFE) format = if (bits == 32) 3 else 1
                } else skip(d, size)
                if (size and 1 == 1) d.skipBytes(1)
            }
            @Suppress("UNREACHABLE_CODE") error("")
        } catch (e: EOFException) {
            throw BookException(BookError.DAMAGED, cause = e)
        }
    }

    private fun skip(d: DataInputStream, n: Int) { var left = n; while (left > 0) { val s = d.skipBytes(left); if (s <= 0) throw EOFException(); left -= s } }

    private fun InputStream.readNBytesSafe(n: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(n, 1 shl 20))
        val buf = ByteArray(1 shl 16)
        var left = n
        while (left > 0) { val r = read(buf, 0, minOf(left, buf.size)); if (r < 0) break; out.write(buf, 0, r); left -= r }
        return out.toByteArray()
    }

    private fun samples(b: ByteArray, format: Int, bits: Int, channels: Int): ShortArray {
        val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        val step = bits / 8 * channels
        if (step == 0 || format !in setOf(1, 3) || bits !in setOf(8, 16, 24, 32)) throw BookException(BookError.UNSUPPORTED)
        return ShortArray(b.size / step) { i ->
            var sum = 0f
            for (c in 0 until channels) {
                val at = i * step + c * bits / 8
                sum += when (bits) {
                    8 -> ((b[at].toInt() and 0xff) - 128) * 256f
                    16 -> buf.getShort(at).toFloat()
                    24 -> ((b[at + 2].toInt() shl 8) or (b[at + 1].toInt() and 0xff)).toFloat()
                    else -> if (format == 3) buf.getFloat(at) * 32767 else (buf.getInt(at) shr 16).toFloat()
                }
            }
            (sum / channels).coerceIn(-32768f, 32767f).toInt().toShort()
        }
    }

    fun header(rate: Int, bytes: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + bytes); put("WAVEfmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
        putInt(rate); putInt(rate * 2); putShort(2); putShort(16); put("data".toByteArray()); putInt(bytes)
    }.array()
}

/** Собирает звуковой файл из кусочков речи. */
interface AudioSink : AutoCloseable {
    fun write(samples: ShortArray)
    /** Дописывает файл до конца. Без этого файл считается испорченным. */
    fun finish()
}

class WavSink(private val file: File, private val rate: Int) : AudioSink {
    private val out: OutputStream = file.outputStream().buffered().also { it.write(ByteArray(44)) }
    private var bytes = 0L
    override fun write(samples: ShortArray) {
        val b = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach(b::putShort)
        out.write(b.array())
        bytes += samples.size * 2L
    }
    override fun finish() {
        out.close()
        java.io.RandomAccessFile(file, "rw").use { it.write(Wav.header(rate, bytes.coerceAtMost(Int.MAX_VALUE - 64L).toInt())) }
    }
    override fun close() = out.close()
}
