package app.anre.core

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WikisourceTest {
    private fun root() = Wikisource.local(Wikisource.ROOT)!!

    private fun answer(vararg pages: String, more: String = "") =
        """{"batchcomplete":true,$more"query":{"pages":[${pages.mapIndexed { i, p -> """{"pageid":$i,"ns":0,"index":${i + 1},"title":"$p"}""" }.joinToString(",")}]}}"""

    @Test fun pageTitlesBecomeWorks() {
        assertEquals("Анна Каренина (Толстой)", Wikisource.work("Анна Каренина (Толстой)/Часть I/Глава XVIII"))
        assertEquals("Анна Каренина (Толстой)", Wikisource.work("Анна Каренина (Толстой)/Часть I/Глава XVIII/ДО"))
        assertEquals("Алые паруса (Грин)/1965", Wikisource.work("Алые паруса (Грин)/1965/Глава 1"))
        assertEquals("Белые ночи (Достоевский)/1988 (СО)", Wikisource.work("Белые ночи (Достоевский)/1988 (СО)"))
        assertEquals("Окончена война. Подписан подлый мир (А. Майков)", Wikisource.work("Окончена война. Подписан подлый мир (А. Майков)"))
        // Статьи энциклопедий, журналы и страницы-указатели книгами не считаются.
        for (p in listOf("Булгаков", "ЭСБЕ/Булгаков, Макарий", "РБС/ВТ/Булгаков, Федор", "Русская мысль/1914", "Мир")) assertNull(Wikisource.work(p), p)
    }

    @Test fun listOfWorks() {
        val first = root().entries.first { it.title == "Романы" }.navigation!!.url
        assertTrue(Wikisource.owns(first))
        // Сначала — произведения, собранные в папки, потом отдельные страницы того же раздела.
        val folders = Wikisource.parse(answer("Категория:Романы по авторам", "Категория:Анна Каренина (Толстой)", more = """"continue":{"gcmcontinue":"subcat|1","continue":"-"},"""), first)
        assertEquals(listOf("Анна Каренина"), folders.entries.map { it.title })
        assertEquals("Толстой", folders.entries.single().summary)
        assertTrue("%D0%90%D0%BD%D0%BD%D0%B0%20" in folders.entries.single().navigation!!.url)
        val url = Wikisource.parse(answer("Категория:Эпистолярные романы"), folders.next!!).also { assertTrue(it.entries.isEmpty()) }.next!!
        assertTrue("gcmtype=page&gcmnamespace=0" in url && "continue" !in url)
        val f = Wikisource.parse(
            answer("На Луне (Циолковский)", "На Луне (Циолковский)/ДО", "Адольф (Констан; Вяземский)/ДО", "Борьба миров (Уэллс; 1945)", "Анна Каренина (Толстой)/Часть I", "Анна Каренина (Толстой)/Часть II",
                more = """"continue":{"gcmcontinue":"page|27 06|1","continue":"gcmcontinue||"},"""), url)
        assertEquals(listOf("На Луне", "Адольф", "Борьба миров", "Анна Каренина"), f.entries.map { it.title })
        val adolf = f.entries[1]
        assertEquals("Констан", adolf.author)
        assertEquals("Перевод: Вяземский\nДореформенная орфография", adolf.summary)
        assertEquals("Издание 1945 года", f.entries[2].summary)
        val file = adolf.downloads.single()
        assertEquals("https://ws-export.wmcloud.org/?lang=ru&format=epub&page=%D0%90%D0%B4%D0%BE%D0%BB%D1%8C%D1%84%20%28%D0%9A%D0%BE%D0%BD%D1%81%D1%82%D0%B0%D0%BD%3B%20%D0%92%D1%8F%D0%B7%D0%B5%D0%BC%D1%81%D0%BA%D0%B8%D0%B9%29%2F%D0%94%D0%9E", file.url)
        assertNotNull(UrlPolicy.normalize(file.url))
        assertNull(adolf.navigation)
        assertEquals("Констан", adolf.related.single().title)
        // Следующая страница — тот же запрос с меткой продолжения, и метка не накапливается.
        assertTrue(f.next!!.startsWith(url) && "gcmcontinue=page%7C27%2006%7C1" in f.next!!)
        val second = Wikisource.parse(answer("Мы (Замятин)", more = """"continue":{"gcmcontinue":"next","continue":"-"},"""), f.next!!)
        assertEquals(1, Regex("[&?]gcmcontinue=").findAll(second.next!!).count())
        assertTrue(second.next!!.endsWith("gcmcontinue=next&continue=-"))
    }

    @Test fun searchAndOddAnswers() {
        val template = root().search!!
        assertTrue("gsrsearch=%D0%BC%D0%B0%D1%8F%D0%BA" in FeedParser.searchUrl(template, "маяк"))
        assertTrue(Wikisource.parse("""{"batchcomplete":true}""", template).entries.isEmpty())
        // Перечень изданий вместо самой книги пропускаем; порядок — как у поиска.
        val f = Wikisource.parse("""{"query":{"pages":[{"title":"Алые паруса (Грин)/1965","index":2},{"title":"Алые паруса (Грин)","index":1,"categories":[{"ns":14,"title":"Категория:Списки редакций"}]},{"title":"Бегущая по волнам (Грин)","index":3}]},"continue":{"gsroffset":50,"continue":"gsroffset||"}}""", template)
        assertEquals(listOf("Алые паруса (Грин)/1965", "Бегущая по волнам (Грин)"), f.entries.map { it.id })
        assertTrue("&gsroffset=50" in f.next!!)
        assertFailsWith<IOException> { Wikisource.parse("You are making too many requests", template) }
        assertFailsWith<IOException> { Wikisource.parse("""{"error":{"code":"badvalue","info":"x"}}""", template) }
    }

    @Test fun genresAreShelvesOfAuthors() {
        val genres = root().entries.map { it.title }.takeWhile { it != "Романы" }
        assertEquals(listOf("Фантастика и фэнтези", "Детективы", "Мистика и ужасы"), genres)
        for (e in root().entries.take(3)) assertTrue(Wikisource.local(e.navigation!!.url)!!.entries.size >= 5, e.title)
        val shelf = Wikisource.local(root().entries[1].navigation!!.url)!!.entries.first { it.title == "Артур Конан Дойл" }.navigation!!.url
        assertNull(Wikisource.local(shelf))
        // Стихи и статьи об авторе на его полку не попадают.
        val f = Wikisource.parse(answer("МЭСБЕ/Дойль", "Конан Дойль (Северянин)", "Грек-толмач (Дойль; Туфанов)", "Одинокая велосипедистка (Дойль; 1904)"), shelf)
        assertEquals(listOf("Грек-толмач", "Одинокая велосипедистка"), f.entries.map { it.title })
    }

    @Test fun librariesHaveSafeAddresses() {
        assertEquals(3, FreeLibraries.all.map { it.url }.toSet().size)
        for (l in FreeLibraries.all) assertEquals(l.url, UrlPolicy.normalize(l.url))
    }

    @Test fun gutenbergIsSearchable() {
        val f = FeedParser.parse("""<feed xmlns="http://www.w3.org/2005/Atom"><title>Project Gutenberg</title><link rel="search" type="application/opensearchdescription+xml" href="https://www.gutenberg.org/catalog/osd-books.xml"/>
            <entry><title>Popular</title><id>1</id><link type="application/atom+xml;profile=opds-catalog" rel="subsection" href="/ebooks/search.opds/?sort_order=downloads"/></entry></feed>""", FreeLibraries.GUTENBERG)
        assertEquals("https://www.gutenberg.org/ebooks/search.opds/?query=jane+austen", FeedParser.searchUrl(f.search!!, "jane austen"))
        val full = FreeLibraries.complete(FreeLibraries.GUTENBERG, f)
        assertEquals(listOf("Popular", "Science fiction", "Fantasy", "Detective stories", "Horror"), full.entries.map { it.title })
        assertEquals("https://www.gutenberg.org/ebooks/search.opds/?query=s.science+s.fiction", full.entries[1].navigation!!.url)
        assertEquals(f, FreeLibraries.complete("https://e.org/opds", f))
    }
}
