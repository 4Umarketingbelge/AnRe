package app.anre

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import app.anre.core.Anchor
import app.anre.core.Block
import app.anre.core.BlockType
import app.anre.core.Replacer
import app.anre.data.PageTheme
import app.anre.data.Typography
import app.anre.reader.DisplayBlock
import app.anre.reader.DisplayChapter
import app.anre.reader.Fonts
import app.anre.reader.Page
import app.anre.reader.PagedView
import app.anre.reader.Paginator
import app.anre.reader.ReaderModel
import app.anre.reader.Typesetter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class PaginatorTest {
    private val density = Density(2f)
    private val measurer = TextMeasurer(createFontFamilyResolver(testApp), density, LayoutDirection.Ltr, 0)
    private val chapter = DisplayChapter(
        0, "Глава",
        (listOf(Block(BlockType.HEADING, "Глава первая")) + (1..60).map { n ->
            when {
                n % 17 == 0 -> Block(BlockType.BREAK)
                n % 11 == 0 -> Block(BlockType.QUOTE, paragraph(1, n))
                n == 30 -> Block(BlockType.HEADING, "Глава вторая")
                n == 40 -> Block(BlockType.TEXT, List(30) { paragraph(2, it) }.joinToString(" "))
                else -> Block(BlockType.TEXT, paragraph(1, n))
            }
        }).mapIndexed { i, b -> DisplayBlock(0, i, b, Replacer(emptyList()).apply(b.text)) },
    )

    private fun pages(type: Typography, width: Int = 660, height: Int = 1300): List<Page> =
        Paginator.paginate(chapter, Typesetter(measurer, density, testApp.files.fonts, type, PageTheme.BUILT_IN[0], "ru", width, height) { null }, height)

    /** Ни одна строка не теряется, не повторяется и не вылезает за страницу — при разных кеглях и полях. */
    @Test fun everyLineIsShownExactlyOnce() {
        for (type in listOf(Typography(), Typography(size = 30f, font = "ptserif"), Typography(size = 11f, lineHeight = 1f, hyphens = false, wordSpacing = 0.1f))) {
            for ((w, h) in listOf(660 to 1300, 1200 to 500, 300 to 90)) {
                val pages = pages(type, w, h)
                val shown = pages.flatMap { it.slices }.filter { it.item.layout != null }.groupBy { it.item.block.index }
                for (b in chapter.blocks.filter { it.shown.isNotEmpty() }) {
                    val text = shown[b.index].orEmpty().joinToString("") { b.shown.substring(it.startOffset, it.endOffset) }
                    assertEquals(b.shown, text, "${type.size} $w×$h block ${b.index}")
                }
                for (p in pages) {
                    p.slices.zipWithNext().forEach { (a, b) -> assertTrue(b.y >= a.y + a.height, "строки наезжают") }
                    if (p.slices.size > 1) assertTrue(p.slices.last().let { it.y + it.height } <= h, "страница выше экрана")
                }
            }
        }
    }

    @Test fun headingIsNotLeftAtPageBottom() {
        for (size in 14..24) pages(Typography(size = size.toFloat())).dropLast(1).forEach { p ->
            assertTrue(p.slices.size < 2 || p.slices.last().item.block.raw.type != BlockType.HEADING, "кегль $size")
        }
    }

    /** Смена кегля возвращает к тому же месту книги. */
    @Test fun placeIsFoundAfterFontChange() {
        val block = chapter.blocks[40]
        val offset = block.shown.length / 2
        for (size in listOf(12f, 18f, 27f, 40f)) {
            val pages = pages(Typography(size = size))
            val page = pages[pages.indexOfLast { it.startsAtOrBefore(block.index, offset) }]
            assertTrue(page.slices.any { it.item.block.index == block.index && offset in it.startOffset until it.endOffset }, "кегль $size")
        }
    }

    /** Границы слова в выровненной строке совпадают с тем, где Android рисует его на самом деле. */
    @Test fun highlightMatchesJustifiedText() {
        val set = Typesetter(measurer, density, testApp.files.fonts, Typography(), PageTheme.BUILT_IN[0], "ru", 660, 1300) { null }
        val m = set.measure(chapter.blocks[40])
        val l = m.layout!!
        val red = androidx.compose.ui.graphics.Color.Red
        var checked = 0
        for (line in 0 until 12) {
            val from = l.getLineStart(line)
            val end = l.getLineEnd(line, visibleEnd = true)
            val space = l.layoutInput.text.substring(from, end).lastIndexOf(' ').takeIf { it > 0 } ?: continue
            val a = from + space + 1
            // Фон из стиля текста Android рисует вместе с буквами — это эталон.
            val text = androidx.compose.ui.text.buildAnnotatedString { append(l.layoutInput.text); addStyle(androidx.compose.ui.text.SpanStyle(background = red), a, end) }
            val painted = measurer.measure(text, l.layoutInput.style, constraints = l.layoutInput.constraints, density = density)
            val bmp = android.graphics.Bitmap.createBitmap(m.width, m.height, android.graphics.Bitmap.Config.ARGB_8888)
            androidx.compose.ui.text.TextPainter.paint(androidx.compose.ui.graphics.Canvas(android.graphics.Canvas(bmp)), painted)
            val y = l.getLineTop(line).toInt() + 3
            val xs = (0 until bmp.width).filter { bmp.getPixel(it, y) == android.graphics.Color.RED }
            val span = m.span(line, a, end)
            assertTrue(kotlin.math.abs(xs.first() - span.start) < 3, "строка $line: ${xs.first()} и ${span.start}")
            assertEquals(a, m.offsetAt(xs.first() + 2f, y + 10f), "касание, строка $line")
            checked++
        }
        assertTrue(checked > 8)
    }

    @Test fun brokenFontIsRejected() {
        assertEquals(false, Fonts.isFont(file("bad.ttf", "это не шрифт")))
    }

    /** Соседняя глава ещё верстается, а читатель уже ушёл далеко: её подготовка не должна убрать страницу у него из-под глаз. */
    @Test fun farJumpKeepsItsPage() = runBlocking<Unit> {
        val b = importBook(fb2(chapters = 12))
        val model = ReaderModel.open(testApp, b.id)!!
        // Фоновая подготовка идёт по шагам, когда скажет проверка.
        val steps = LinkedBlockingQueue<Runnable>()
        val background = CoroutineScope(object : CoroutineDispatcher() { override fun dispatch(context: CoroutineContext, block: Runnable) { steps += block } })
        val view = PagedView(model, background)
        val set = Typesetter(measurer, density, testApp.files.fonts, Typography(), PageTheme.BUILT_IN[0], "ru", 660, 1300) { null }
        view.layout(set, 1300)
        steps.take().run()
        model.go(Anchor(8))
        view.layout(set, 1300)
        while (true) (steps.poll(2, TimeUnit.SECONDS) ?: break).run()
        assertEquals(8, view.chapter)
        assertEquals(setOf(7, 8, 9), view.pages.keys.toSet())
        testApp.finish()
    }
}
