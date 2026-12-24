package app.anre.core

import org.jsoup.Jsoup
import java.io.InputStream
import java.nio.channels.Channels
import java.nio.channels.SeekableByteChannel
import java.security.MessageDigest

/**
 * Что видно о книге без чтения целиком. [entry] — имя внутри ZIP, если книга лежит в архиве.
 * [mark] — отпечаток начала и длины: разные отпечатки означают разные файлы, одинаковые проверяются полностью.
 */
data class Peek(val entry: String?, val name: String, val format: BookFormat, val meta: BookMeta, val size: Long, val mark: String)

/** Быстрый осмотр файла при обходе папок: с диска читаются только начало и карточка книги. */
object BookPeek {
    private const val HEAD = 64 * 1024

    /** Пустой список — в архиве нет книг. */
    fun peek(ch: SeekableByteChannel, name: String): List<Peek> {
        ch.position(0)
        val head = stream(ch).readAtMost(HEAD)
        var zip: RandomZip? = null
        fun zip() = zip ?: RandomZip(ch).also { zip = it }
        val format = guard { BookParser.detect(head.copyOf(minOf(4096, head.size)), name) { BookParser.detectZip(zip()) } }
        if (format == BookFormat.ARCHIVE) return guard {
            val z = zip()
            BookParser.innerBooks(z).mapNotNull { n ->
                // Одна испорченная запись не отменяет остальные книги архива.
                try { inner(z, z.entry(n)!!) } catch (e: BookException) { null }
            }.ifEmpty { throw BookException(BookError.DAMAGED, "no readable books") }
        }
        if (format == BookFormat.UNKNOWN && head.size > 1 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) return emptyList()
        if (!format.supported) throw BookException(BookError.UNSUPPORTED, format.label)
        val meta = guard {
            when (format) {
                BookFormat.FB2 -> { ch.position(0); Fb2Parser.peek(stream(ch)) }
                BookFormat.EPUB -> EpubParser(zip()).peek()
                BookFormat.DOCX, BookFormat.ODT -> officeMeta(zip())
                BookFormat.MOBI -> MobiParser(ch).meta()
                BookFormat.HTML -> BookMeta(title = Jsoup.parse(TextDecoder.decode(head)).title())
                else -> BookMeta()
            }
        }
        return listOf(Peek(null, name, format, tidy(meta, name), ch.size(), mark(head, ch.size())))
    }

    private fun inner(z: RandomZip, e: RandomZip.Entry): Peek? {
        val name = e.name.substringAfterLast('/')
        val head = z.open(e, Limits.UNPACKED).use { it.readAtMost(HEAD) }
        // Архив в архиве: EPUB внутри ZIP. Подробности станут известны при подготовке.
        val format = BookParser.detect(head.copyOf(minOf(4096, head.size)), name) {
            when (BookParser.extension(name)) { "epub" -> BookFormat.EPUB; "docx" -> BookFormat.DOCX; "odt" -> BookFormat.ODT; "cbz" -> BookFormat.CBZ; else -> BookFormat.UNKNOWN }
        }
        if (!format.supported) return null
        val meta = if (format == BookFormat.FB2) z.open(e, Limits.UNPACKED).use { Fb2Parser.peek(it) } else BookMeta()
        return Peek(e.name, name, format, tidy(meta, name), e.size, mark(head, e.size))
    }

    fun mark(head: ByteArray, size: Long): String {
        val d = MessageDigest.getInstance("SHA-256").digest(head)
        return "$size-" + (0 until 16).joinToString("") { "%02x".format(d[it]) }
    }

    fun mark(file: java.io.File) = mark(file.inputStream().use { it.readAtMost(HEAD) }, file.length())

    private fun tidy(m: BookMeta, name: String) = m.copy(
        title = m.title.squash().ifEmpty { BookParser.titleFromName(name) }, author = m.author.squash(), language = m.language.trim().take(2).lowercase(),
    )

    // Закрытие обёртки не должно закрывать сам канал: он ещё понадобится.
    private fun stream(ch: SeekableByteChannel): InputStream = object : java.io.FilterInputStream(Channels.newInputStream(ch)) { override fun close() {} }

    /** Любая неожиданность в чужом файле превращается в понятную ошибку этой книги, а не в падение. */
    private fun <T> guard(block: () -> T): T = try { block() } catch (e: BookException) { throw e } catch (e: OutOfMemoryError) {
        throw BookException(BookError.TOO_LARGE, "out of memory", e)
    } catch (e: StackOverflowError) { throw BookException(BookError.DAMAGED, "nested too deep", e) } catch (e: java.io.IOException) { throw e } catch (e: Exception) {
        throw BookException(BookError.DAMAGED, e.message ?: e.javaClass.simpleName, e)
    }
}
