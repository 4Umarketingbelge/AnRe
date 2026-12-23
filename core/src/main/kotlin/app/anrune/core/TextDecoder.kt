package app.anrune.core

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

object TextDecoder {
    private val declared = Regex("""(?:encoding|charset)\s*=\s*["']?\s*([A-Za-z0-9_\-]+)""", RegexOption.IGNORE_CASE)

    // Самые частые буквы русского текста: по ним отличаются однобайтные кодировки.
    private const val FREQUENT = "оеаинтсрвл"
    private const val SAMPLE = 64 * 1024

    fun decode(bytes: ByteArray): String {
        val cs = detect(bytes)
        return String(bytes, cs).removePrefix("\uFEFF").replace("\u0000", "")
    }

    fun detect(bytes: ByteArray): Charset {
        if (bytes.startsWith(0xEF, 0xBB, 0xBF)) return Charsets.UTF_8
        if (bytes.startsWith(0xFF, 0xFE)) return Charsets.UTF_16LE
        if (bytes.startsWith(0xFE, 0xFF)) return Charsets.UTF_16BE
        utf16WithoutBom(bytes)?.let { return it }
        if (isUtf8(bytes)) return Charsets.UTF_8
        // Объявление проверяется после UTF-8: файлы часто пересохраняют, не меняя заголовок.
        val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
        declared.find(head)?.let { m ->
            val cs = runCatching { charset(m.groupValues[1]) }.getOrNull()
            if (cs != null && cs != Charsets.UTF_8 && !cs.name().startsWith("UTF-16")) return cs
        }
        val sample = bytes.copyOf(minOf(bytes.size, SAMPLE))
        return listOf("windows-1251", "KOI8-R", "IBM866")
            .mapNotNull { runCatching { charset(it) }.getOrNull() }
            .maxByOrNull { score(String(sample, it)) } ?: Charsets.UTF_8
    }

    private fun score(s: String): Int {
        var r = 0
        var prevLower = false
        for (c in s) {
            when (c) {
                in 'а'..'я', 'ё' -> { r += if (c in FREQUENT) 3 else 1; prevLower = true; continue }
                // Прописная сразу после строчной — признак перепутанной КОИ-8.
                in 'А'..'Я', 'Ё' -> r += if (prevLower) -3 else 0
                in '\u2500'..'\u25FF', in '\u0080'..'\u009F', '\uFFFD' -> r -= 4
                else -> if (c.code in 0x400..0x4FF) r -= 2
            }
            prevLower = false
        }
        return r
    }

    private fun isUtf8(bytes: ByteArray): Boolean = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes))
        true
    } catch (_: CharacterCodingException) {
        false
    }

    private fun utf16WithoutBom(b: ByteArray): Charset? {
        val n = minOf(b.size, 2000) and 1.inv()
        if (n < 8) return null
        // Старший байт латиницы и кириллицы в UTF-16 — 0x00 или 0x04.
        fun share(from: Int) = (from until n step 2).count { b[it].toInt() == 0 || b[it].toInt() == 4 } * 2.0 / n
        val zeros = (0 until n).count { b[it].toInt() == 0 }
        if (zeros == 0) return null
        return when {
            share(1) > 0.9 && share(0) < 0.5 -> Charsets.UTF_16LE
            share(0) > 0.9 && share(1) < 0.5 -> Charsets.UTF_16BE
            else -> null
        }
    }

    internal fun ByteArray.startsWith(vararg prefix: Int) =
        size >= prefix.size && prefix.indices.all { this[it].toInt() and 0xFF == prefix[it] }
}
