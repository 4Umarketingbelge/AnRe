package app.anre.core

import kotlinx.serialization.Serializable
import java.io.IOException
import java.io.InputStream

@Serializable
enum class BlockType { TEXT, HEADING, SUBTITLE, QUOTE, POEM, CODE, LIST, TABLE, IMAGE, BREAK }

@Serializable
enum class MarkKind { BOLD, ITALIC, UNDERLINE, STRIKE, SUP, SUB, CODE, LINK, NOTE }

/** Оформление участка [start, end) текста блока. [ref] — адрес ссылки или ключ сноски. */
@Serializable
data class Mark(val start: Int, val end: Int, val kind: MarkKind, val ref: String? = null)

/** Абзац, заголовок, рисунок… — минимальная единица, к которой привязаны позиции и заметки. */
@Serializable
data class Block(
    val type: BlockType,
    val text: String = "",
    val marks: List<Mark> = emptyList(),
    val ref: String? = null,
    val rows: List<List<String>> = emptyList(),
)

@Serializable
data class Chapter(val title: String, val level: Int = 0, val blocks: List<Block>) {
    val chars: Int get() = blocks.sumOf { it.text.length }
}

@Serializable
data class BookMeta(
    val title: String = "",
    val author: String = "",
    val series: String = "",
    val seriesIndex: Double? = null,
    val genre: String = "",
    val language: String = "",
    val annotation: String = "",
    val translator: String = "",
)

data class ParsedBook(
    val meta: BookMeta,
    val chapters: List<Chapter>,
    val notes: Map<String, String> = emptyMap(),
    val cover: String? = null,
)

enum class BookFormat(val label: String, val supported: Boolean = true) {
    FB2("FB2"), EPUB("EPUB"), TXT("TXT"), PDF("PDF"), DOCX("DOCX"), HTML("HTML"), MARKDOWN("MD"),
    RTF("RTF"), ODT("ODT"), CBZ("CBZ"), ARCHIVE("ZIP"), MOBI("MOBI"), DJVU("DJVU"), CBR("CBR"),
    DOC("DOC", false),
    UNKNOWN("?", false);

    /** Страницы с фиксированной геометрией: текст не перестраивается. */
    val isPaged: Boolean get() = this == PDF || this == CBZ || this == CBR || this == DJVU
}

/** Сюда парсер складывает рисунки, чтобы не держать их в памяти. */
fun interface AssetSink {
    fun put(name: String, data: InputStream)
}

/** MISSING — исходный файл перенесли или удалили до того, как книга попала в библиотеку целиком. */
enum class BookError { UNSUPPORTED, DRM, DAMAGED, TOO_LARGE, EMPTY, MISSING, NETWORK }

class BookException(val error: BookError, detail: String = error.name, cause: Throwable? = null) :
    IOException(detail, cause)

object Limits {
    /**
     * Один текстовый файл или одна запись архива с текстом. Разобранная книга занимает в памяти
     * примерно вдесятеро больше текста, поэтому на слабом телефоне предел ниже.
     */
    val TEXT = (Runtime.getRuntime().maxMemory() / 16).coerceIn(8L * 1024 * 1024, 32L * 1024 * 1024)
    /** Один рисунок. */
    const val ASSET = 32L * 1024 * 1024
    /** Всё, что распаковано из одного архива при импорте. */
    const val UNPACKED = 256L * 1024 * 1024
    /** Файл книги целиком. */
    const val FILE = 1024L * 1024 * 1024
    const val ZIP_ENTRIES = 20_000
}

/** Место в книге. Отрывок нужен, чтобы найти абзац после обновления текста. */
@Serializable
data class Anchor(val chapter: Int = 0, val block: Int = 0, val offset: Int = 0, val excerpt: String = "") : Comparable<Anchor> {
    override fun compareTo(other: Anchor) = compareValuesBy(this, other, { it.chapter }, { it.block }, { it.offset })
}
