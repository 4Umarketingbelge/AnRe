package app.anre.core

import org.jsoup.Jsoup
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Адреса и разметка сняты с самих сайтов 24 декабря 2026 года. */
class BookSitesTest {
    @Test fun anyChapterLeadsToItsWork() {
        val cases = mapOf(
            "https://author.today/work/668074" to "https://author.today/work/668074",
            "https://author.today/reader/668074/6411543?x=1" to "https://author.today/work/668074",
            "https://m.ficbook.net/readfic/415130/41704434#part_content" to "https://ficbook.net/readfic/415130",
            "https://ficbook.net/readfic/018dd274-4e68-7dda-987c-52023244e3bb" to "https://ficbook.net/readfic/018dd274-4e68-7dda-987c-52023244e3bb",
            "https://fanfics.me/fic254705" to "https://fanfics.me/fic254705",
            "https://fanfics.me/read.php?id=254705&chapter=1" to "https://fanfics.me/fic254705",
            "http://samlib.ru/k/kamber/miss_granger.shtml" to "https://samlib.ru/k/kamber/miss_granger.shtml",
            "https://archiveofourown.org/collections/yule/works/77/chapters/99" to "https://archiveofourown.org/works/77",
            "https://archiveofourown.org/downloads/77/Light.html?updated_at=1" to "https://archiveofourown.org/works/77",
        )
        for ((url, work) in cases) assertEquals(work, BookSites.of(url)?.work(url), url)
    }

    @Test fun otherPagesAreNotWorks() {
        for (u in listOf("https://author.today/", "https://ficbook.net/faq", "https://samlib.ru/janr/index_janr_35-1.shtml", "https://samlib.ru/k/kamber/", "https://samlib.ru/k/kamber/indexdate.shtml", "https://fanfics.me/rules")) {
            assertNull(BookSites.of(u)!!.work(u), u)
        }
        for (u in listOf("https://example.com/work/1", "https://author.today.example.com/work/1", "https://notficbook.net/readfic/1", "мусор", "")) assertNull(BookSites.of(u), u)
        assertTrue(BookSites.isClosed("https://www.royalroad.com/fiction/1"))
        assertTrue(!BookSites.isClosed("https://ficbook.net/"))
    }

    private fun chapters(url: String, html: String) = BookSites.chapters("<html><head><title>Тень</title></head><body><h1>Тень</h1>$html</body></html>", url)

    @Test fun readsContentsOfEachSite() {
        val at = chapters("https://author.today/work/1", """<ul class="list-unstyled table-of-content"><li><a href="/reader/1/10">Глава 1. Дом</a><span class="chapter-publish-time"><span class="hint-top-right">1 окт</span></span></li><li><a href="/reader/1/11">Глава 2. Лес</a></li><li><span>Глава 3. Платная</span></li></ul>""")!!
        assertEquals(listOf("Глава 1. Дом", "Глава 2. Лес", "Глава 3. Платная"), at.entries.map { it.title })
        assertEquals(listOf("https://author.today/reader/1/10", "https://author.today/reader/1/11", "https://author.today/work/1#Глава 3. Платная"), at.entries.map { it.id })
        val fb = chapters("https://ficbook.net/readfic/415130", """<ul class="list-of-fanfic-parts clearfix"><li><a href="/readfic/415130/41#part_content">Часть 1. Крыло</a><a href="/readfic/415130/41#comments">Отзывы: 3</a></li><li><a href="/readfic/415130/42#part_content">Часть 2. Зеркало</a></li></ul>""")!!
        assertEquals(listOf("Часть 1. Крыло", "Часть 2. Зеркало"), fb.entries.map { it.title })
        val me = chapters("https://fanfics.me/fic5", """<ul><li id="chapter_"><div class="FicContentsChapterName"><a href="/read.php?id=5&chapter=0#start_read">Глава 1</a></div></li><li><div class="FicContentsChapterName"><a href="/read.php?id=5&chapter=1#start_read">Глава 2.</a></div></li></ul>""")!!
        assertEquals(2, me.entries.size)
    }

    @Test fun workOfOnePartAndPageWithoutContents() {
        val text = "<div>" + "<p>Маяк горел всю ночь, и смотритель не спал до самого утра.</p>".repeat(8) + "</div>"
        assertEquals(listOf("Тень"), chapters("https://ficbook.net/readfic/7", text)!!.entries.map { it.title })
        assertNull(chapters("https://ficbook.net/readfic/7", "<p>Подтвердите, что вы не робот.</p>"))
    }

    @Test fun countsChaptersAlreadyInTheBook() {
        val toc = listOf("Глава 1. Дом", "Глава 2. Лес", "Глава 3. Река")
        assertEquals(2, BookSites.have(toc, listOf("Титул", "Глава 1. Дом", "Глава 2.  Лес!")))
        assertEquals(0, BookSites.have(toc, emptyList()))
        // Названия не совпали: остаётся число глав.
        assertEquals(1, BookSites.have(toc, listOf("Начало")))
        assertEquals(3, BookSites.have(toc, List(9) { "x$it" }))
    }

    private fun ao3(chapters: String) = """<html><head><title>Light - Ann - Sherlock</title></head><body>
        <div id="preface"><p class="message"><b>Posted originally on the Archive at <a href="http://archiveofourown.org/works/77">http://archiveofourown.org/works/77</a>.</b></p>
        <div class="meta"><dl class="tags"><dt>Rating:</dt><dd><a href="#">Teen And Up Audiences</a></dd><dt>Fandoms:</dt><dd><a>Sherlock (TV)</a></dd><dt>Stats:</dt><dd>Published: 2020-01-02 Words: 5000 Chapters: 2/?</dd></dl>
        <h1>Light</h1><div class="byline">by <a rel="author" href="/users/ann">Ann</a></div><p>Summary</p><blockquote class="userstuff"><p>A lamp &amp; a sea.</p></blockquote></div></div>
        <div id="chapters" class="userstuff">$chapters</div><div id="afterword"><p>Please drop by.</p></div></body></html>"""

    @Test fun splitsAo3FileIntoChapters() {
        val html = Ao3File.book(ao3("""<div class="meta group"><h2 class="heading">1. Fog</h2><p>Chapter Notes</p></div><div class="userstuff"><p>One.</p><p>Two.</p></div><div class="meta group"><h2 class="heading">2. Lamp</h2></div><div class="userstuff"><p>Three.</p></div>"""), "https://archiveofourown.org/downloads/77/work.html")!!
        val book = parse(html)
        assertEquals(listOf("Light", "Ann"), listOf(book.meta.title, book.meta.author))
        assertEquals(listOf("1. Fog", "2. Lamp"), book.chapters.map { it.title })
        assertTrue(book.chapters[0].blocks.map { it.text }.containsAll(listOf("Chapter Notes", "One.", "Two.")))
        val fan = FanDetector.detect(book.meta, book.chapters)
        assertEquals(listOf("Шерлок", "T", "WIP"), listOf(fan.fandom, fan.ageRating, fan.completion?.name))
        assertEquals("https://archiveofourown.org/works/77", Jsoup.parse(html).selectFirst("link[rel=canonical]")!!.attr("href"))
    }

    @Test fun ao3WorkOfOneChapterAndOrdinaryPage() {
        assertEquals(1, parse(Ao3File.book(ao3("<p>One.</p><p>Two.</p>"), "https://archiveofourown.org/works/77")!!).chapters.size)
        // Страница работы на сайте показывает одну главу: принять её за всю книгу нельзя.
        assertNull(Ao3File.book("""<div class="preface group"><h2>Light</h2></div><div id="chapters"><p>One.</p></div>""", "https://archiveofourown.org/works/77"))
        assertNull(Ao3File.book("<h1>Shields are up!</h1>", "https://archiveofourown.org/works/77"))
    }

    private fun parse(html: String): ParsedBook {
        val f = File.createTempFile("ao3", ".html").apply { writeText(html); deleteOnExit() }
        return BookParser.parse(f, "ao3.html")
    }
}
