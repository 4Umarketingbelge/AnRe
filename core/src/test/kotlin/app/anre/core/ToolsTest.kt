package app.anre.core

import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToolsTest {
    @Test fun replacesNamesInAllCases() {
        val r = Replacer(Replacer.parseRules("Снегг=Снейп\nПолумна=Луна"))
        assertEquals("Снейп увидел Луну. Снейпа окликнули, со Снейпом был Гарри.", r.apply("Снегг увидел Полумну. Снегга окликнули, со Снеггом был Гарри.").text)
        assertEquals("Снеггирь", r.apply("Снеггирь").text)
    }

    @Test fun replacementKeepsPositions() {
        val raw = "Тут Снегг вошёл"
        val d = Replacer(listOf(ReplaceRule("Снегг", "Северус"))).apply(raw)
        assertEquals("Тут Северус вошёл", d.text)
        val at = raw.indexOf("вошёл")
        assertEquals(d.text.indexOf("вошёл"), d.toDisplay(at))
        assertEquals(at, d.toRaw(d.toDisplay(at)))
        assertEquals(raw.length, d.toRaw(d.text.length))
    }

    @Test fun searchFindsWordForms() {
        val text = "Старые маяки горели. Он шёл к старому маяку."
        assertEquals(listOf("Старые маяки", "старому маяку"), Query("старый маяк", true).find(text).map { text.substring(it.first, it.last + 1) })
        assertEquals(1, Query("маяку", false).find(text).size)
        assertEquals(1, Query("елка", false).find("Ёлка").size)
    }

    @Test fun splitsSentences() {
        val t = "А. С. Пушкин родился здесь. «Правда?» Да… нет! Конец"
        assertEquals(listOf("А. С. Пушкин родился здесь.", "«Правда?»", "Да… нет!", "Конец"), sentences(t).map { t.substring(it.first, it.last + 1) })
    }

    @Test fun cleanerHidesOnlySelected() {
        val c = Chapter("Глава 1", 0, listOf(
            Block(BlockType.HEADING, "Глава 1"), Block(BlockType.TEXT, "Глава 1"), Block(BlockType.TEXT, "Он вошёл."),
            Block(BlockType.BREAK), Block(BlockType.BREAK), Block(BlockType.TEXT, "Прим. переводчика: игра слов."), Block(BlockType.TEXT, "https://example.org/x"),
        ))
        assertEquals(setOf(1, 4, 5, 6), Cleaner.hidden(c, CleanRule.entries.toSet()).keys)
        assertEquals(setOf(6), Cleaner.hidden(c, setOf(CleanRule.LINKS)).keys)
    }

    private val old = listOf(chapter("Глава 1", "Первый абзац.", "Второй абзац."), chapter("Глава 2", "Третий абзац про маяк.", "Четвёртый."))

    @Test fun appendedChaptersNeedNoConfirmation() {
        val d = BookUpdater.compare(old, old + chapter("Глава 3", "Новое."))
        assertTrue(d.onlyAppended)
        assertEquals(listOf(2), d.added)
    }

    @Test fun rebindsNotesAfterRewrite() {
        val new = listOf(chapter("Предисловие", "Привет."), old[0], chapter("Глава 2", "Вставка.", "Третий абзац про маяк."))
        val d = BookUpdater.compare(old, new)
        assertEquals(mapOf(0 to 1, 1 to 2), d.mapping)
        assertEquals(listOf(1), d.changed)
        assertEquals(false, d.onlyAppended)
        assertEquals(Anchor(2, 1, 3, "про маяк"), BookUpdater.rebind(Anchor(1, 0, 3, "про маяк"), old, new, d))
        assertNull(BookUpdater.rebind(Anchor(1, 1, 0, "Четвёртый."), old, new, d))
        assertEquals(2, BookUpdater.rebind(Anchor(1, 1), old, new, d, strict = false)?.chapter)
        assertEquals(listOf(DiffKind.ADDED, DiffKind.SAME, DiffKind.REMOVED), BookUpdater.diff(old[1], new[2]).map { it.kind })
    }

    /** Устройство записи — как в больших русских каталогах: ссылка на автора стоит раньше файлов. */
    @Test fun bookEntryIsNotMistakenForItsAuthor() {
        val feed = FeedParser.parse("""<?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom" xmlns:dc="http://purl.org/dc/terms/"><title>Новинки</title>
            <link href="/opds-opensearch.xml" rel="search" type="application/opensearchdescription+xml"/>
            <link href="/opds/new/1/new" rel="next" type="application/atom+xml;profile=opds-catalog"/>
            <entry><title>Маяк</title><id>tag:book:7</id><author><name>Рунина Анна</name><uri>/a/5</uri></author>
              <link href="/opds/author/5" rel="related" type="application/atom+xml" title="Все книги автора Рунина Анна"/>
              <link href="/opds/sequence/3" rel="related" type="application/atom+xml" title="Все книги серии Маяки"/>
              <link href="/b/7" rel="alternate" type="text/html" title="Книга на сайте"/>
              <category term="Приключения" label="Приключения"/>
              <content type="text/html">&lt;p class="book"&gt;История смотрителя.&lt;/p&gt;Год издания: 2020&lt;br/&gt;Формат: fb2</content>
              <link href="/i/7/7/cover.jpg" rel="http://opds-spec.org/image" type="image/jpeg"/>
              <link href="/i/7/7/small.jpg" rel="http://opds-spec.org/image/thumbnail" type="image/jpeg"/>
              <link href="/b/7/mobi" rel="http://opds-spec.org/acquisition/open-access" type="application/x-mobipocket-ebook"/>
              <link href="/b/7/html" rel="http://opds-spec.org/acquisition/open-access" type="application/html+zip"/>
              <link href="/b/7/epub" rel="http://opds-spec.org/acquisition/open-access" type="application/epub+zip"/>
              <link href="/b/7/fb2" rel="http://opds-spec.org/acquisition/open-access" type="application/fb2+zip"/></entry>
            <entry><title>По сериям</title><id>s</id><link href="/opds/s" type="application/atom+xml;profile=opds-catalog"/></entry></feed>""", "https://e.org/opds/new")
        val (book, section) = feed.entries
        assertTrue(book.isBook)
        assertNull(book.navigation)
        assertEquals(listOf("https://e.org/b/7/fb2", "https://e.org/b/7/epub", "https://e.org/b/7/html", "https://e.org/b/7/mobi"), book.downloads.map { it.url })
        assertEquals(4, book.offers.size)
        assertEquals(listOf("https://e.org/opds/author/5", "https://e.org/opds/sequence/3"), book.related.map { it.url })
        assertEquals("https://e.org/i/7/7/small.jpg", book.cover?.url)
        assertEquals("История смотрителя.\nГод издания: 2020\nФормат: fb2", book.summary)
        assertEquals(listOf("Приключения"), book.genres)
        assertEquals("https://e.org/opds/s", section.navigation?.url)
        assertEquals("https://e.org/opds/new/1/new", feed.next)
        assertNull(feed.search)
        val found = FeedParser.searchTemplate("""<OpenSearchDescription><Url type="text/html" template="/find?q={searchTerms}"/><Url type="application/atom+xml" template="/opds/search?q={searchTerms}"/></OpenSearchDescription>""", feed.searchInfo!!)
        assertEquals("https://e.org/opds/search?q=%D0%BC%D0%B0%D1%8F%D0%BA", FeedParser.searchUrl(found!!, "маяк"))
    }

    @Test fun singleEntryDocumentIsAFeed() {
        val f = FeedParser.parse("""<entry xmlns="http://www.w3.org/2005/Atom"><title>Маяк</title><id>1</id><link href="a.epub" rel="http://opds-spec.org/acquisition" type="application/epub+zip"/></entry>""", "https://e.org/b/1")
        assertEquals("https://e.org/b/a.epub", f.entries.single().downloads.single().url)
        assertTrue(f.isOpds)
    }

    @Test fun parsesOpdsAndRss() {
        val opds = FeedParser.parse("""<?xml version="1.0"?><feed><title>Каталог</title><link rel="next" href="?p=2"/>
            <link rel="search" type="application/atom+xml" href="/s?q={searchTerms}"/>
            <entry><title>Книга</title><id>1</id><author><name>Автор</name></author><updated>2026-01-02T03:04:05Z</updated>
            <link rel="http://opds-spec.org/acquisition" type="application/pdf" href="b.pdf"/>
            <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="b.epub"/></entry>
            <entry><title>Раздел</title><id>2</id><link type="application/atom+xml;profile=opds-catalog" href="/sub"/></entry></feed>""", "https://e.org/opds/root")
        assertTrue(opds.isOpds)
        assertEquals("https://e.org/opds/b.epub", opds.entries[0].downloads.first().url)
        assertEquals("https://e.org/sub", opds.entries[1].navigation?.url)
        assertEquals("https://e.org/s?q=%D0%B0+b", FeedParser.searchUrl(opds.search!!, "а b"))
        val rss = FeedParser.parse("""<rss><channel><title>Лента</title><item><title>Глава 121</title><link>https://e.org/121</link><guid>g</guid><pubDate>Wed, 02 Dec 2026 10:00:00 +0300</pubDate><description><![CDATA[<b>Новая</b> глава]]></description></item></channel></rss>""", "https://e.org/")
        assertEquals("Новая глава", rss.entries.single().summary)
        assertEquals("https://e.org/121", rss.entries.single().page?.url)
        assertTrue(rss.entries.single().updated != null)
    }

    @Test fun authorTools() {
        val c = chapter("", "Дверь открылась. Старая дверь скрипнула.")
        assertEquals("дверь", AuthorTools.repeats(c).single().word)
        assertEquals(TextVolume(5, 40, 36), AuthorTools.volume(c))
    }

    @Test fun statistics() {
        val day = 86_400_000L
        val s = ReadingStats(listOf(SessionInfo("a", 0, 600_000, 2000), SessionInfo("b", day, 600_000, 2000), SessionInfo("b", day, 1000, 9000)), ZoneOffset.UTC)
        val sum = s.summary(LocalDate.of(1970, 1, 1), LocalDate.of(1970, 1, 2))
        assertEquals(2, sum.books)
        assertEquals(200, sum.wordsPerMinute)
        assertEquals(2, s.streak(LocalDate.of(1970, 1, 3)))
        assertEquals(0, s.streak(LocalDate.of(1970, 1, 5)))
    }
}
