package app.anre.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Русская Викитека в виде каталога. Своего каталога OPDS у русского раздела нет, зато списки книг отдаёт сам сайт,
 * а служба экспорта Викимедиа собирает книгу вместе с главами в EPUB.
 */
object Wikisource {
    private const val API = "https://ru.wikisource.org/w/api.php"
    const val ROOT = "$API?catalog"
    private const val ATOM = "application/atom+xml;profile=opds-catalog"

    private val SECTIONS = listOf(
        "Романы", "Повести", "Рассказы", "Новеллы", "Приключенческая литература", "Историческая проза", "Святочные рассказы",
        "Детская литература", "Сказки", "Русские народные сказки", "Былины", "Басни", "Поэмы", "Пьесы", "Мемуары", "Дневники", "Биографическая проза", "Путешествия",
    )

    fun owns(url: String) = url.startsWith(API)

    // Имя для читателя и фамилия, под которой книги записаны в Викитеке.
    private val FANTASY = listOf(
        "Александр Беляев" to "Беляев", "Герберт Уэллс" to "Уэллс", "Жюль Верн" to "Верн", "Александр Грин" to "Грин", "Александр Богданов" to "Богданов",
        "Константин Циолковский" to "Циолковский", "Генри Райдер Хаггард" to "Хаггард", "Эдгар Берроуз" to "Берроуз",
        "Льюис Кэрролл" to "Кэрролл", "Ганс Христиан Андерсен" to "Андерсен",
    )
    private val DETECTIVES = listOf(
        "Артур Конан Дойл" to "Дойль", "Гилберт Честертон" to "Честертон", "Морис Леблан" to "Леблан", "Гастон Леру" to "Леру", "Эмиль Габорио" to "Габорио",
        "Уилки Коллинз" to "Коллинз", "Эдгар Уоллес" to "Уоллес", "Александр Шкляревский" to "Шкляревский", "Аркадий Кошко" to "Кошко",
    )
    private val MYSTIC = listOf(
        "Эрнст Теодор Амадей Гофман" to "Гофман", "Брэм Стокер" to "Стокер", "Вера Крыжановская" to "Крыжановская",
        "Ганс Гейнц Эверс" to "Эверс", "Владимир Одоевский" to "Одоевский", "Антоний Погорельский" to "Погорельский", "Александр Чаянов" to "Чаянов", "Вильгельм Гауф" to "Гауф",
    )

    /** Жанры, которых в самой Викитеке нет отдельным списком: собраны по авторам. */
    private val GENRES = linkedMapOf(
        "Фантастика и фэнтези" to FANTASY,
        "Детективы" to DETECTIVES,
        "Мистика и ужасы" to MYSTIC,
    )

    /** Экраны, известные заранее: сеть для них не нужна. null — [url] надо спрашивать у сайта. */
    fun local(url: String): Feed? = when {
        url == ROOT -> root()
        url.startsWith("$ROOT=") -> GENRES.entries.firstOrNull { ROOT + "=" + enc(it.key) == url }?.let { (name, authors) ->
            val shelves = if (name == "Фантастика и фэнтези") listOf("Фантастика", "Научная фантастика", "Сказки") else emptyList()
            list(name, shelves.map { it to section(it) } + authors.map { (who, key) -> who to search(enc("intitle:\"$key\"")) })
        }
        else -> null
    }

    private fun root() = list("Викитека", GENRES.keys.map { it to ROOT + "=" + enc(it) } + SECTIONS.map { it to section(it) })
    private fun list(title: String, rows: List<Pair<String, String>>) =
        Feed(title, rows.map { (name, url) -> FeedEntry(url, name, "", "", null, listOf(FeedLink(url, ATOM, "subsection"))) }, null, search("{searchTerms}"), isOpds = true)

    /** Известные произведения с несколькими изданиями лежат в своих подкатегориях: они идут первыми, за ними — отдельные страницы. */
    private fun section(name: String) = query("generator=categorymembers&gcmtitle=${enc(CATEGORY + name)}&gcmlimit=100&$FOLDERS")
    private const val FOLDERS = "gcmtype=subcat"
    private const val PAGES = "gcmtype=page&gcmnamespace=0"
    private const val CATEGORY = "Категория:"
    private fun search(what: String) = query("generator=search&gsrsearch=$what&gsrnamespace=0&gsrlimit=50")
    // Страницы-перечни изданий помечены категорией: скачивать в них нечего.
    private fun query(what: String) = "$API?action=query&format=json&formatversion=2&prop=categories&cllimit=500&clcategories=${enc(LISTS)}&$what"
    private const val LISTS = "Категория:Списки редакций"

    @Serializable private class Answer(val query: Query? = null, val `continue`: Map<String, JsonPrimitive> = emptyMap(), val error: Failure? = null)
    @Serializable private class Query(val pages: List<Page> = emptyList())
    @Serializable private class Page(val title: String, val index: Int = 0, val categories: List<Category> = emptyList())
    @Serializable private class Category(val title: String)
    @Serializable private class Failure(val code: String = "", val info: String = "")

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String, url: String): Feed {
        val a = try { json.decodeFromString<Answer>(text) } catch (e: IllegalArgumentException) { throw IOException("not a wiki answer") }
        // Чаще всего это «поиск перегружен, зайдите позже».
        a.error?.let { throw IOException(it.code + ": " + it.info) }
        val author = Regex("""gsrsearch=intitle%3A%22(.+?)%22""").find(url)?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") }
        val found = a.query?.pages.orEmpty().sortedBy { it.index }.filter { it.categories.isEmpty() }.mapNotNull { work(it.title) }.distinct()
            // На полке автора — только его книги, без статей о нём.
            .filter { w -> author == null || w.substringBefore('/').substringAfterLast('(').substringBefore(';').split(' ', '-', ',', ')').contains(author) }
        // Одна книга часто лежит в двух орфографиях: в списке хватит современной.
        val folders = a.query?.pages.orEmpty().map { it.title }.filter { it.startsWith(CATEGORY) }.map { it.removePrefix(CATEGORY) }.filter { NAME.matches(it) }
        val shown = found.filter { old(it) == null || old(it) !in found }
        return Feed("Викитека", folders.map(::folder) + shown.map(::entry), next(url, a.`continue`), search("{searchTerms}"), isOpds = true)
    }

    private fun next(url: String, more: Map<String, JsonPrimitive>): String? {
        if (more.keys.all { it == "continue" }) return if (FOLDERS in url) url.split('&').filterNot { it.startsWith("gcmcontinue=") || it.startsWith("continue=") }.joinToString("&").replace(FOLDERS, PAGES) else null
        return url.split('&').filterNot { p -> more.keys.any { p.startsWith("$it=") } }.joinToString("&") + more.entries.joinToString("") { "&" + it.key + "=" + enc(it.value.content) }
    }

    private val EDITION = Regex("""ДО|СО|Версия.*|.*\((ДО|СО)\)|\d{4}.*""")
    private fun old(title: String) = title.takeIf { it.endsWith("/ДО") }?.removeSuffix("/ДО")

    /** Название произведения по названию страницы: глава ведёт к своей книге. null — статья, указатель или журнал. */
    internal fun work(page: String): String? {
        val parts = page.split('/')
        if (page.startsWith(CATEGORY) || !NAME.matches(parts[0])) return null
        return if (parts.size > 1 && EDITION.matches(parts[1])) parts[0] + "/" + parts[1] else parts[0]
    }

    private val NAME = Regex("""(.+?) \(([^()]+)\)""")

    private fun folder(name: String): FeedEntry {
        val (title, by) = NAME.matchEntire(name)!!.destructured
        return FeedEntry(CATEGORY + name, title, "", by, null, listOf(FeedLink(section(name), ATOM, "subsection")))
    }

    private fun entry(work: String): FeedEntry {
        val name = work.substringBefore('/')
        val (title, by) = NAME.matchEntire(name)!!.destructured
        // «Уэллс; Богораз, 1927»: сначала автор, потом переводчик и год.
        val people = by.split(';', ',').map { it.trim() }.filter { p -> p.isNotEmpty() && p.none { it.isDigit() } }
        val author = people.firstOrNull().orEmpty()
        val notes = listOfNotNull(
            people.drop(1).takeIf { ';' in by && it.isNotEmpty() }?.joinToString(", ", "Перевод: "),
            Regex("""\d{4}""").find(work.removePrefix(title))?.value?.let { "Издание $it года" },
            "Дореформенная орфография".takeIf { work.endsWith("ДО") || work.endsWith("(ДО)") },
        )
        val links = listOfNotNull(
            FeedLink("https://ws-export.wmcloud.org/?lang=ru&format=epub&page=" + enc(work), "application/epub+zip", "http://opds-spec.org/acquisition/open-access"),
            FeedLink("https://ru.wikisource.org/wiki/" + enc(work.replace(' ', '_')).replace("%2F", "/"), "text/html", "alternate"),
            author.takeIf { it.isNotEmpty() }?.let { FeedLink(search(enc("intitle:\"$it\"")), ATOM, "related", it) },
        )
        return FeedEntry(work, title, author, notes.joinToString("\n"), null, links)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/** Бесплатная библиотека, о которой приложение знает с самого начала. */
class FreeLibrary(val title: String, val url: String)

/** Только собрания, которые раздают книги законно: права истекли или автор разрешил. */
object FreeLibraries {
    const val GUTENBERG = "https://www.gutenberg.org/ebooks.opds/"

    /** Жанровых полок в каталоге Project Gutenberg нет, но поиск по теме их заменяет. */
    private val SHELVES = listOf("Science fiction" to "s.science s.fiction", "Fantasy" to "s.fantasy s.fiction", "Detective stories" to "s.detective", "Horror" to "s.horror")

    fun complete(url: String, feed: Feed): Feed = if (url != GUTENBERG) feed else feed.copy(entries = feed.entries + SHELVES.map { (name, query) ->
        FeedEntry("anre:$query", name, "", "", null, listOf(FeedLink(FeedParser.searchUrl(FeedParser.GUTENBERG, query), "application/atom+xml;profile=opds-catalog", "subsection")))
    })

    val all = listOf(
        FreeLibrary("Викитека", Wikisource.ROOT),
        FreeLibrary("Project Gutenberg", GUTENBERG),
        FreeLibrary("Wikisource", "https://ws-export.wmcloud.org/opds/en/Ready_for_export.xml"),
    )
}
