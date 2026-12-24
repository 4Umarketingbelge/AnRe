package app.anre.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.anre.R
import app.anre.core.BlockType
import app.anre.core.MarkKind
import app.anre.data.BookFiles
import app.anre.data.PageTheme
import app.anre.data.Typography
import java.io.File
import androidx.compose.ui.graphics.lerp
import app.anre.core.KindSpan
import app.anre.core.TextKind
import app.anre.data.Look
import app.anre.data.PhraseLook

object Fonts {
    val BUILT_IN = listOf("literata", "ptserif", "sans", "mono")
    private val cache = HashMap<Pair<String, Int>, FontFamily>()

    val PtSerif = FontFamily(
        Font(R.font.ptserif_regular), Font(R.font.ptserif_bold, FontWeight.Bold),
        Font(R.font.ptserif_italic, style = FontStyle.Italic), Font(R.font.ptserif_bolditalic, FontWeight.Bold, FontStyle.Italic),
    )

    @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
    private fun literata(weight: Int): FontFamily {
        val bold = (weight + 300).coerceAtMost(900)
        fun v(w: Int) = FontVariation.Settings(FontVariation.weight(w))
        return FontFamily(
            Font(R.font.literata, FontWeight(weight), variationSettings = v(weight)),
            Font(R.font.literata, FontWeight(bold), variationSettings = v(bold)),
            Font(R.font.literata_italic, FontWeight(weight), FontStyle.Italic, variationSettings = v(weight)),
            Font(R.font.literata_italic, FontWeight(bold), FontStyle.Italic, variationSettings = v(bold)),
        )
    }

    @Synchronized
    fun family(dir: File, name: String, weight: Int): FontFamily = cache.getOrPut(name to if (name == "literata") weight else 0) {
        when (name) {
            "literata" -> literata(weight)
            "ptserif" -> PtSerif
            "sans" -> FontFamily.SansSerif
            "mono" -> FontFamily.Monospace
            else -> File(dir, name).takeIf { it.exists() && isFont(it) }?.let { FontFamily(Font(it)) } ?: PtSerif
        }
    }

    /** Повреждённый файл роняет вёрстку, поэтому проверяем его до использования. */
    fun isFont(f: File): Boolean = runCatching { android.graphics.Typeface.Builder(f).build() != null }.getOrDefault(false)
}

/** Измеренный блок. Рисунок хранит размер, текст — раскладку строк. */
class Measured(
    val block: DisplayBlock, val layout: TextLayoutResult?, val image: File?, val width: Int, val height: Int, val before: Int, val after: Int,
    /** Измеряет короткий кусочек текста; null — блок не выровнен по ширине. */
    private val ruler: ((String) -> Float)? = null,
) {
    /**
     * Прибавка к каждому пробелу строки при выравнивании по ширине. Android рисует её, но во многих версиях
     * не учитывает в координатах букв: без поправки подсветка и касания съезжают на полслова.
     */
    private fun stretch(l: TextLayoutResult, line: Int): Float {
        if (ruler == null || line == l.lineCount - 1) return 0f
        val from = l.getLineStart(line)
        val end = l.getLineEnd(line, visibleEnd = true)
        val text = l.layoutInput.text
        if (end <= from || text[end - 1] == '\n' || text.getOrNull(end) == '\n') return 0f
        val gaps = (from until end).count { text[it] == ' ' }
        if (gaps == 0) return 0f
        val broken = text[end - 1].isLetter() && text.getOrNull(end)?.isLetter() == true
        // У перенесённого слова правый край последней буквы Android считает уже вместе с дефисом.
        val right = if (broken) l.getBoundingBox(end - 1).left + ruler(text[end - 1] + "-") else l.getBoundingBox(end - 1).right
        return ((width - right) / gaps).coerceAtLeast(0f)
    }

    /** Горизонтальные границы знаков [from, to) в пределах строки. */
    fun span(line: Int, from: Int, to: Int): ClosedFloatingPointRange<Float> {
        val l = layout ?: return 0f..0f
        val s = stretch(l, line)
        val text = l.layoutInput.text
        val first = l.getLineStart(line)
        val before = (first until from).count { text[it] == ' ' }
        val inside = (from until to).count { text[it] == ' ' }
        val a = l.getBoundingBox(from)
        val b = l.getBoundingBox((to - 1).coerceAtLeast(from))
        return minOf(a.left, b.left) + s * before..maxOf(a.right, b.right) + s * (before + inside)
    }

    fun offsetAt(x: Float, y: Float): Int {
        val l = layout ?: return 0
        val line = l.getLineForVerticalPosition(y)
        val s = stretch(l, line)
        if (s == 0f) return l.getOffsetForPosition(androidx.compose.ui.geometry.Offset(x, y))
        val text = l.layoutInput.text
        var shift = 0f
        for (i in l.getLineStart(line) until l.getLineEnd(line, visibleEnd = true)) {
            val b = l.getBoundingBox(i)
            if (x < (b.left + b.right) / 2 + shift) return i
            if (text[i] == ' ') shift += s
        }
        return l.getLineEnd(line, visibleEnd = true)
    }
}

/** Оттенки для своего оформления. Смешиваются с чернилами темы, поэтому читаются и днём, и ночью. */
val TONES = listOf(0xFFC98A1E, 0xFF7B5FC4, 0xFF2F8F5B, 0xFF2F78B8, 0xFFC2483F, 0xFF8A8A8A).map(::Color)
fun tone(i: Int, theme: PageTheme): Color = TONES.getOrNull(i - 1)?.let { lerp(Color(theme.ink), it, 0.6f) } ?: Color.Unspecified

/** Превращает блоки в строки по настройкам оформления. Не зависит от экрана и годится для фонового потока. */
class Typesetter(
    private val measurer: TextMeasurer,
    private val density: Density,
    private val fontsDir: File,
    val type: Typography,
    val theme: PageTheme,
    private val language: String,
    private val width: Int,
    private val maxHeight: Int,
    private val looks: Map<TextKind, Look> = emptyMap(),
    private val phrases: List<PhraseLook> = emptyList(),
    private val image: (DisplayBlock) -> File?,
) {
    private val family = Fonts.family(fontsDir, type.font, type.weight)
    private val ink = Color(theme.ink)
    private val accent = Color(theme.accent)
    private val em = with(density) { type.size.sp.toPx() }
    private val widths = java.util.concurrent.ConcurrentHashMap<String, Float>()
    private val ruler: (String) -> Float = { s ->
        widths.getOrPut(s) { measurer.measure(s, style(BlockType.TEXT).copy(textIndent = TextIndent.None), density = density).multiParagraph.maxIntrinsicWidth }
    }

    fun measure(b: DisplayBlock): Measured {
        val t = b.raw.type
        val gap = (em * type.paragraphSpacing).toInt()
        if (t == BlockType.IMAGE) {
            val file = image(b)
            val size = file?.let(BookFiles::size) ?: return Measured(b, null, null, width, 0, 0, 0)
            // Мелкие рисунки не растягиваем больше чем вдвое, крупные вписываем в страницу.
            var w = minOf(width.toFloat(), size.first * density.density).coerceAtLeast(minOf(width.toFloat(), size.first.toFloat()))
            var h = w * size.second / size.first
            val limit = maxHeight - em
            if (h > limit) { w *= limit / h; h = limit }
            return Measured(b, null, file, w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1), (em * 0.5f).toInt(), (em * 0.5f).toInt())
        }
        if (t == BlockType.BREAK) return Measured(b, null, null, width, (em * 1.2f).toInt(), 0, 0)
        val inset = if (t == BlockType.QUOTE || t == BlockType.POEM) (em * 1.5f).toInt() else 0
        val w = (width - inset).coerceAtLeast(1)
        val layout = measurer.measure(
            annotate(b), style(t), constraints = Constraints(minWidth = w, maxWidth = w), density = density, softWrap = true,
        )
        val (before, after) = when (t) {
            BlockType.HEADING -> (em * 0.8f).toInt() to (em * 0.9f).toInt()
            BlockType.SUBTITLE -> (em * 0.6f).toInt() to (em * 0.5f).toInt()
            BlockType.TABLE, BlockType.CODE -> (em * 0.5f).toInt() to (em * 0.5f).toInt()
            else -> 0 to gap
        }
        return Measured(b, layout, null, layout.size.width, layout.size.height, before, after, if (type.justify && (t == BlockType.TEXT || t == BlockType.QUOTE || t == BlockType.LIST)) ruler else null)
    }

    private fun look(k: KindSpan): Look? = if (k.kind == TextKind.PHRASE) phrases.getOrNull(k.rule)?.look else looks[k.kind]

    /** Подложка письма или переписки. */
    fun back(b: DisplayBlock): Color? = b.kinds.firstOrNull { it.kind == TextKind.LETTER || it.kind == TextKind.CHAT }?.let(::look)?.takeIf { it.back }?.let { ink.copy(alpha = 0.07f) }

    fun inset(t: BlockType) = if (t == BlockType.QUOTE || t == BlockType.POEM) (em * 1.5f).toInt() else 0

    private fun style(t: BlockType): TextStyle {
        val body = t == BlockType.TEXT || t == BlockType.QUOTE || t == BlockType.LIST
        val heading = t == BlockType.HEADING || t == BlockType.SUBTITLE
        val size = when (t) {
            BlockType.HEADING -> type.size * type.headingScale
            BlockType.SUBTITLE -> type.size * (1 + (type.headingScale - 1) / 2)
            BlockType.CODE, BlockType.TABLE -> type.size * 0.9f
            else -> type.size
        }
        return TextStyle(
            color = if (t == BlockType.HEADING) accent else ink,
            fontSize = size.sp,
            fontFamily = if (t == BlockType.CODE) FontFamily.Monospace else family,
            fontWeight = if (heading) FontWeight((type.weight + 300).coerceAtMost(900)) else FontWeight(type.weight),
            fontStyle = if (t == BlockType.QUOTE) FontStyle.Italic else FontStyle.Normal,
            letterSpacing = type.letterSpacing.em,
            lineHeight = (size * (if (heading) minOf(type.lineHeight, 1.3f) else type.lineHeight)).sp,
            textAlign = when {
                heading -> TextAlign.Center
                body && type.justify -> TextAlign.Justify
                else -> TextAlign.Start
            },
            textIndent = if (t == BlockType.TEXT) TextIndent(firstLine = (type.size * type.indent).sp) else TextIndent.None,
            hyphens = if (body && type.hyphens) Hyphens.Auto else Hyphens.None,
            lineBreak = if (heading) LineBreak.Heading else LineBreak.Paragraph,
            localeList = LocaleList(language.ifEmpty { "ru" }),
        )
    }

    private fun annotate(b: DisplayBlock): AnnotatedString = buildAnnotatedString {
        append(b.shown)
        for (m in b.text.marks(b.raw.marks)) {
            val span = when (m.kind) {
                MarkKind.NOTE -> SpanStyle(color = accent, fontSize = 0.75.em, baselineShift = BaselineShift.Superscript)
                MarkKind.LINK -> SpanStyle(color = accent, textDecoration = TextDecoration.Underline)
                MarkKind.SUP -> SpanStyle(fontSize = 0.7.em, baselineShift = BaselineShift.Superscript)
                MarkKind.SUB -> SpanStyle(fontSize = 0.7.em, baselineShift = BaselineShift.Subscript)
                else -> if (!type.publisherStyles) null else when (m.kind) {
                    MarkKind.BOLD -> SpanStyle(fontWeight = FontWeight((type.weight + 300).coerceAtMost(900)))
                    // Курсив внутри курсивной цитаты выделяется прямым начертанием.
                    MarkKind.ITALIC -> SpanStyle(fontStyle = if (b.raw.type == BlockType.QUOTE) FontStyle.Normal else FontStyle.Italic)
                    MarkKind.UNDERLINE -> SpanStyle(textDecoration = TextDecoration.Underline)
                    MarkKind.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                    MarkKind.CODE -> SpanStyle(fontFamily = FontFamily.Monospace)
                    else -> null
                }
            }
            if (span != null && m.end > m.start) addStyle(span, m.start.coerceIn(0, length), m.end.coerceIn(0, length))
        }
        for (k in b.kinds) {
            val look = look(k) ?: continue
            if (k.end <= k.start) continue
            addStyle(SpanStyle(
                color = tone(look.tone, theme),
                fontStyle = if (look.italic) FontStyle.Italic else null,
                fontWeight = if (look.bold) FontWeight((type.weight + 300).coerceAtMost(900)) else null,
                fontFamily = if (look.font.isEmpty()) null else Fonts.family(fontsDir, look.font, type.weight),
            ), k.start.coerceIn(0, length), k.end.coerceIn(0, length))
        }
        if (type.wordSpacing > 0f) {
            val gap: TextUnit = (type.letterSpacing + type.wordSpacing).em
            b.shown.forEachIndexed { i, c -> if (c == ' ') addStyle(SpanStyle(letterSpacing = gap), i, i + 1) }
        }
    }
}

/** Часть блока на странице: строки [firstLine, lastLine], верх на высоте [y]. */
class Slice(val item: Measured, val y: Int, val firstLine: Int, val lastLine: Int) {
    val top: Float get() = item.layout?.getLineTop(firstLine) ?: 0f
    val height: Int get() = item.layout?.let { (it.getLineBottom(lastLine) - top).toInt() } ?: item.height
    val startOffset: Int get() = item.layout?.getLineStart(firstLine) ?: 0
    val endOffset: Int get() = item.layout?.getLineEnd(lastLine) ?: 0
}

class Page(val chapter: Int, val slices: List<Slice>) {
    val first: Slice? get() = slices.firstOrNull()

    /** Стоит ли место (по исходному тексту) не раньше начала страницы. */
    fun startsAtOrBefore(block: Int, rawOffset: Int): Boolean {
        val s = first ?: return true
        val b = s.item.block
        return b.index < block || b.index == block && b.text.toRaw(s.startOffset) <= rawOffset
    }
}

object Paginator {
    fun paginate(chapter: DisplayChapter, set: Typesetter, height: Int): List<Page> {
        val pages = ArrayList<Page>()
        var slices = ArrayList<Slice>()
        var y = 0
        fun flush() { if (slices.isNotEmpty()) pages += Page(chapter.index, slices); slices = ArrayList(); y = 0 }
        for ((n, b) in chapter.blocks.withIndex()) {
            val m = set.measure(b)
            val layout = m.layout
            if (slices.isNotEmpty()) y += m.before
            if (layout == null) {
                if (m.height == 0 || b.raw.type == BlockType.BREAK && slices.isEmpty()) continue
                if (y + m.height > height) { flush(); if (b.raw.type == BlockType.BREAK) continue }
                slices += Slice(m, y, 0, 0)
                y += m.height + m.after
                continue
            }
            var line = 0
            while (line < layout.lineCount) {
                val top = layout.getLineTop(line)
                var last = line
                while (last < layout.lineCount && layout.getLineBottom(last) - top <= height - y) last++
                var fit = last - line
                val rest = layout.lineCount - line
                if (fit < rest && slices.isNotEmpty()) {
                    // Одинокая строка внизу или вверху страницы не остаётся.
                    if (fit == 1 && line == 0 && rest > 1) fit = 0
                    if (rest - fit == 1 && fit > 2) fit--
                }
                if (fit <= 0) {
                    if (slices.isNotEmpty()) { flush(); continue }
                    fit = 1
                }
                slices += Slice(m, y, line, line + fit - 1)
                y += (layout.getLineBottom(line + fit - 1) - top).toInt()
                line += fit
                if (line < layout.lineCount) flush()
            }
            y += m.after
            // Заголовок не отрывается от следующего абзаца.
            if (b.raw.type == BlockType.HEADING && n < chapter.blocks.lastIndex && slices.size > 1 && height - y < height / 8) {
                val moved = slices.removeAt(slices.lastIndex)
                flush()
                slices += Slice(moved.item, 0, moved.firstLine, moved.lastLine)
                y = moved.height + m.after
            }
        }
        flush()
        return pages.ifEmpty { listOf(Page(chapter.index, emptyList())) }
    }
}
