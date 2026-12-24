package app.anre.core

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.util.zip.ZipInputStream

/** Место чтения из Moon+: своего устройства глав у нас нет, поэтому переносится доля книги. */
data class MoonPosition(val path: String, val progress: Float) {
    val fileName: String get() = moonFileName(path)
}

fun moonFileName(path: String) = path.replace('\\', '/').substringAfterLast('/').lowercase()

/** Оформление из Moon+. null — такого параметра в копии нет. */
data class MoonStyle(
    val fontSize: Float? = null, val bold: Boolean? = null, val justify: Boolean? = null, val hyphens: Boolean? = null, val indent: Boolean? = null,
    val lineSpace: Float? = null, val paragraphSpace: Float? = null,
    val left: Int? = null, val right: Int? = null, val top: Int? = null, val bottom: Int? = null,
    val ink: Long? = null, val paper: Long? = null, val font: String? = null, val volumeKeys: Boolean? = null, val keepScreen: Boolean? = null,
) {
    val isEmpty get() = this == MoonStyle()
}

/**
 * Резервная копия Moon+ Reader (.mrpro, .mrstd): обычный ZIP с настройками Android и базой книг.
 * Формат нигде официально не описан, поэтому файлы внутри узнаются по содержимому, а не по именам,
 * и всё незнакомое пропускается.
 */
class MoonBackup(val style: MoonStyle, val positions: List<MoonPosition>, val databases: List<File>, val unknownKeys: Int) {
    companion object {
        private val SQLITE = "SQLite format 3".toByteArray()
        private val PLACE = Regex("""\d+@\d+#\d+:(\d{1,3}(?:[.,]\d+)?)%""")
        private const val PREFS_LIMIT = 16L * 1024 * 1024
        private const val DB_LIMIT = 256L * 1024 * 1024

        /** Базы книг распаковываются в [temp]; удалить их должен вызывающий. */
        fun read(file: File, temp: File): MoonBackup {
            val maps = ArrayList<Map<String, String>>()
            val databases = ArrayList<File>()
            fun take(head: ByteArray, rest: java.io.InputStream) {
                // SequenceInputStream закрывает прочитанный поток, а архив ещё нужен.
                val all = java.io.SequenceInputStream(head.inputStream(), object : java.io.FilterInputStream(rest) { override fun close() {} })
                if (head.size >= SQLITE.size && SQLITE.indices.all { head[it] == SQLITE[it] }) {
                    databases += File.createTempFile("moon", ".db", temp).also { f -> f.outputStream().use { all.copyLimited(it, DB_LIMIT) } }
                } else if (String(head, Charsets.ISO_8859_1).trimStart('\u00EF', '\u00BB', '\u00BF', ' ', '\n', '\r').let { it.startsWith("<?xml") || it.startsWith("<map") }) {
                    maps += prefs(TextDecoder.decode(all.readLimited(PREFS_LIMIT)))
                }
            }
            val head = file.inputStream().use { it.readAtMost(4) }
            try {
                if (head.size >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) ZipInputStream(file.inputStream().buffered()).use { zip ->
                    var n = 0
                    while (true) {
                        val e = zip.nextEntry ?: break
                        if (++n > Limits.ZIP_ENTRIES) throw BookException(BookError.TOO_LARGE)
                        if (!e.isDirectory) take(zip.readAtMost(64), zip)
                    }
                } else file.inputStream().buffered().use { take(it.readAtMost(64), it) }
            } catch (e: Exception) {
                databases.forEach { it.delete() }
                throw e as? BookException ?: BookException(BookError.DAMAGED, "moon backup", e)
            }
            val positions = maps.flatMap { m -> m.mapNotNull { (k, v) -> progress(v)?.takeIf { '/' in k || '.' in k }?.let { MoonPosition(k, it) } } }.distinctBy { it.path }
            val options = maps.map { m -> m.filterValues { progress(it) == null } }.maxByOrNull { known(it) }.orEmpty()
            val style = style(options)
            if (style.isEmpty && positions.isEmpty() && databases.isEmpty()) throw BookException(BookError.UNSUPPORTED, "not a Moon+ backup")
            return MoonBackup(style, positions, databases, options.size - known(options))
        }

        internal fun progress(v: String) = PLACE.find(v)?.groupValues?.get(1)?.replace(',', '.')?.toFloatOrNull()?.div(100)?.takeIf { it in 0f..1f }

        internal fun prefs(xml: String): Map<String, String> {
            val map = Jsoup.parse(xml, "", Parser.xmlParser()).children().firstOrNull { it.normalName() == "map" } ?: return emptyMap()
            return map.children().filter { it.hasAttr("name") }.associate { it.attr("name") to if (it.hasAttr("value")) it.attr("value") else it.wholeText() }
        }

        private val KEYS = mapOf(
            "size" to listOf("fontsize", "textsize"), "bold" to listOf("fontbold", "textbold"), "justify" to listOf("textjustified", "justified", "textjustify", "justify", "justifytext"),
            "hyphens" to listOf("hyphenation", "texthyphenation", "hyphenate", "enablehyphenation"), "indent" to listOf("indentparagraph", "paragraphindent", "firstlineindent"),
            "line" to listOf("linespace", "linespacing"), "paragraph" to listOf("paragraphspace", "paragraphspacing"),
            "left" to listOf("leftmargin", "marginleft"), "right" to listOf("rightmargin", "marginright"), "top" to listOf("topmargin", "margintop"), "bottom" to listOf("bottommargin", "marginbottom"),
            "ink" to listOf("fontcolor", "textcolor"), "paper" to listOf("backgroundcolor", "bgcolor"), "font" to listOf("fontname", "fontfamily"),
            "volume" to listOf("volumekeyturnpage", "volumekeyevents", "volumekeys", "usevolumekeys"), "screen" to listOf("keepscreenawake", "keepscreenon"),
        )
        private fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        private val ALL = KEYS.values.flatten().toSet()
        private fun known(m: Map<String, String>) = m.keys.count { key(it) in ALL }

        internal fun style(m: Map<String, String>): MoonStyle {
            val byKey = m.entries.associate { key(it.key) to it.value.trim() }
            fun raw(k: String) = KEYS.getValue(k).firstNotNullOfOrNull(byKey::get)
            // Значение вне разумных границ означает, что ключ понят неверно: лучше не трогать настройку.
            fun number(k: String, range: ClosedFloatingPointRange<Float>) = raw(k)?.toFloatOrNull()?.takeIf { it in range }
            fun flag(k: String) = when (raw(k)?.lowercase()) { "true", "1" -> true; "false", "0" -> false; else -> null }
            fun color(k: String) = raw(k)?.toLongOrNull()?.takeIf { it in Int.MIN_VALUE.toLong()..0xFFFFFFFFL }?.let { 0xFF000000L or (it and 0xFFFFFFL) }
            val ink = color("ink")
            val paper = color("paper")
            val readable = ink != null && paper != null && contrast(ink, paper) >= 2.5
            return MoonStyle(
                fontSize = number("size", 8f..60f), bold = flag("bold"), justify = flag("justify"), hyphens = flag("hyphens"), indent = flag("indent"),
                lineSpace = number("line", -10f..40f), paragraphSpace = number("paragraph", 0f..60f),
                left = number("left", 0f..200f)?.toInt(), right = number("right", 0f..200f)?.toInt(), top = number("top", 0f..200f)?.toInt(), bottom = number("bottom", 0f..200f)?.toInt(),
                ink = ink.takeIf { readable }, paper = paper.takeIf { readable }, font = raw("font")?.takeIf { it.isNotBlank() },
                volumeKeys = flag("volume"), keepScreen = flag("screen"),
            )
        }

        fun contrast(a: Long, b: Long): Double {
            fun light(c: Long): Double {
                fun ch(shift: Int) = ((c shr shift) and 0xFF).toDouble().div(255).let { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
                return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
            }
            val x = light(a); val y = light(b)
            return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
        }
    }
}
