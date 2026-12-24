package app.anre.core

import org.jsoup.Jsoup
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Разбор страниц сайтов: устройство разное, а текст, главы и шапка должны находиться всегда. */
class WebPageTest {
    private val prose = List(12) { "Снег шёл весь вечер, и дорога к маяку пропала из виду, абзац $it." }
    private fun ps() = prose.joinToString("") { "<p>$it</p>" }

    /** Произведение со списком частей, шапкой и блоком похожих работ. */
    private val work = """<html><head><title>Свет маяка — Книга фанфиков</title><meta property="og:title" content="Свет маяка"></head><body>
        <nav class="menu"><a href="/find">Найти</a><a href="/fanfiction/books">Фэндомы</a></nav>
        <h1 class="heading">Свет маяка</h1><a class="creator-username" href="/authors/77">Анна Рунина</a>
        <div class="mb"><strong>Фэндом:</strong><div><a href="/f/1">Шерлок</a></div></div>
        <div class="mb"><strong>Пэйринг и персонажи:</strong><div><a href="/p/1">Шерлок Холмс/Джон Ватсон</a></div></div>
        <div class="mb"><strong>Метки:</strong><div><a href="/t/1">Ангст</a> <a href="/t/2">Флафф</a></div></div>
        <div class="mb"><strong>Описание:</strong><div>История смотрителя, который ждал один корабль.</div></div>
        <ul class="list-of-fanfic-parts">${(1..12).joinToString("") { """<li><a href="/readfic/12345/${900 + it}#part_content"><h3>Глава $it. Ветер</h3></a></li>""" }}</ul>
        <section class="related"><a href="/readfic/55555/1">Глава 1 другой работы</a><a href="/readfic/55556/2">Глава 2 другой работы</a></section></body></html>"""

    @Test fun workPage() {
        val p = WebPage.parse(work, "https://fic.example/readfic/12345")
        assertEquals("Свет маяка" to "Анна Рунина", p.title to p.author)
        assertEquals((901..912).map { "https://fic.example/readfic/12345/$it" }, p.chapters.map { it.url })
        assertEquals("Глава 3. Ветер", p.chapters[2].title)
        val info = FanDetector.detect(BookMeta(title = p.title, annotation = p.about), emptyList())
        assertEquals("Шерлок", info.fandom)
        assertEquals("Ангст, Флафф", info.tags)
    }

    @Test fun chapterPageWithoutListAndWithComments() {
        val html = """<html><head><title>Глава 2 | Сайт</title></head><body><div id="wrap"><div class="header-menu"><a href="/">Главная</a></div>
            <h2>Глава 2. Лёд</h2><div id="content" class="text">${ps()}<div class="ads">Купите слона</div></div>
            <div><a href="/work/7/1">← Предыдущая глава</a> <a href="/work/7">Оглавление</a> <a href="/work/7/3">Следующая глава →</a></div>
            <div id="comments">${List(60) { "<div class='comment'><p>Очень понравилось, жду продолжения, спасибо автору за эту историю!</p></div>" }.joinToString("")}</div></div></body></html>"""
        val p = WebPage.parse(html, "https://fic.example/work/7/2#top")
        val text = assertNotNull(p.text).text()
        assertTrue(prose.all { it in text })
        assertFalse("слона" in text || "понравилось" in text)
        assertEquals(listOf("https://fic.example/work/7/3", "https://fic.example/work/7/1", "https://fic.example/work/7"), listOf(p.next, p.previous, p.contents))
        assertEquals("Глава 2. Лёд", p.chapter)
        assertTrue(p.chapters.isEmpty())
    }

    /** Старые сайты: абзацы через <br> прямо в ячейке таблицы, кнопка вместо ссылки. */
    @Test fun oldSite() {
        val html = """<html><head><title>Сказка</title></head><body><table><tr><td class="nav-menu"><a href="/a">Раздел</a></td><td>${prose.joinToString("<br><br>")}</td></tr></table>
            <button type="button" onclick="self.location='/s/123/2/Fairy'">Next &gt;</button><a href="https://other.example/s/123/2">next</a></body></html>"""
        val p = WebPage.parse(html, "https://old.example/s/123/1/Fairy")
        assertTrue(prose.last() in p.text!!.text())
        assertEquals("https://old.example/s/123/2/Fairy", p.next)
    }

    /** Каждый абзац в своём div, а в конце — строка переходов. */
    @Test fun paragraphsInDivs() {
        val html = "<html><body><article><div class='story'>${prose.joinToString("") { "<div>$it</div>" }}<div><a href='/b/1-2'>Глава вперёд</a></div></div></article></body></html>"
        val p = WebPage.parse(html, "https://x.example/b/1-1")
        assertEquals(prose.joinToString(" "), p.text!!.text())
        assertEquals("https://x.example/b/1-2", p.next)
    }

    @Test fun newestFirstListIsReversedAndPagesAreNotChapters() {
        val list = (9 downTo 1).joinToString("") { "<a href='/novel/fire/chapter-$it'>Chapter $it</a>" }
        val pages = (1..30).joinToString("") { "<a href='/novel/fire?page=$it'>$it</a>" }
        val p = WebPage.parse("<html><body><div class='chapter-list'>$list</div><div>$pages</div></body></html>", "https://x.example/novel/fire")
        assertEquals((1..9).map { "Chapter $it" }, p.chapters.map { it.title })
        assertNull(p.text)
    }

    @Test fun offersFileOnlyForThisBook() {
        fun files(body: String) = WebPage.parse("<html><body>$body</body></html>", "https://lib.example/b/5").files.map { it.url }
        assertEquals(listOf("https://lib.example/b/5/fb2", "https://lib.example/d/5.epub"), files("<a href='/b/5/fb2'>(fb2)</a><a href='/d/5.epub'>epub</a>"))
        assertTrue(files((1..5).joinToString("") { "<a href='/b/$it/fb2'>(fb2)</a>" }).isEmpty(), "это список книг")
    }

    @Test fun emptyAndBrokenPages() {
        for (html in listOf("", "<", "просто строка", "<html><body><form><input type=password></form><p>Войдите, чтобы читать.</p></body></html>")) assertNull(WebPage.parse(html, "https://x.example/a").text)
        WebPage.parse("<a href='http://[::'>x</a><a href='//'>y</a><a href='?'>Глава 1</a><a href='%%'>Глава 2</a>", "https://x.example/a/b/c?x=1")
    }

    /** Собранный файл читается как книга: по главе на страницу, название и шапка на месте. */
    @Test fun assembledBookIsParsed() {
        val body = Jsoup.parse("<div><h1>Глава 1</h1>${ps()}<h2>Письмо</h2><p>Дорогая <i>Анна</i> &amp; Ко</p></div>").body()
        val html = WebBook.html("Свет \"маяка\" & Ко", "Анна <Рунина>", "Фэндом: Шерлок\nИстория.", "https://x/1", listOf(WebBook.Part("Глава 1", body), WebBook.Part("Глава 2", body)))
        val f = java.io.File.createTempFile("web", ".html").apply { writeText(html) }
        val b = BookParser.parse(f, "b.html")
        f.delete()
        assertEquals(listOf("Глава 1", "Глава 2"), b.chapters.map { it.title })
        assertEquals("Свет \"маяка\" & Ко" to "Анна <Рунина>", b.meta.title to b.meta.author)
        assertEquals(listOf("Глава 1") + prose + listOf("Письмо", "Дорогая Анна & Ко"), b.chapters[0].blocks.map { it.text })
        assertEquals("Шерлок", FanDetector.detect(b.meta, b.chapters).fandom)
    }
}
