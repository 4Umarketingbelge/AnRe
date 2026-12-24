package app.anre.core

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

/**
 * Сайт, где люди публикуют свои книги. Здесь записано, что приложению на нём можно делать самому,
 * а что читатель делает на странице сайта своими руками.
 */
enum class BookSite(
    val title: String,
    val home: String,
    private val hosts: Set<String>,
    /** Номер или имя произведения в адресе; первая непустая группа. */
    private val work: Regex,
    private val address: String,
    /** Строки оглавления на открытой всем странице произведения. null — следить по оглавлению не нужно или нельзя. */
    val toc: String?,
    /** Сайт отдаёт файл книги любому, без входа: AnRe скачивает и обновляет её без участия читателя. */
    val direct: Boolean = false,
    /** Файл дописанной книги можно взять по той же ссылке, что нажал читатель, с его же входом. */
    val renews: Boolean = false,
) {
    AUTHOR_TODAY("Author.Today", "https://author.today/", setOf("author.today"), Regex("""^/(?:work|reader)/(\d+)"""), "https://author.today/work/%s", ".table-of-content li", renews = true),
    FICBOOK("Фикбук", "https://ficbook.net/", setOf("ficbook.net"), Regex("""^/readfic/([\w-]+)"""), "https://ficbook.net/readfic/%s", ".list-of-fanfic-parts > li"),
    FANFICS_ME("Fanfics.me", "https://fanfics.me/", setOf("fanfics.me"), Regex("""^/fic(\d+)|^/read\.php\?(?:.*&)?id=(\d+)"""), "https://fanfics.me/fic%s", ".FicContentsChapterName"),
    SAMLIB("Самиздат", "https://samlib.ru/", setOf("samlib.ru", "zhurnal.lib.ru", "budclub.ru"), Regex("""^/([a-z]/[\w-]+/(?!index|about)[\w.-]+\.shtml)"""), "https://samlib.ru/%s", null, direct = true),
    AO3("Archive of Our Own", "https://archiveofourown.org/", setOf("archiveofourown.org"), Regex("""^/(?:collections/[\w-]+/)?(?:works|downloads)/(\d+)"""), "https://archiveofourown.org/works/%s", null, direct = true);

    /** Адрес страницы произведения, на какой бы его главе ни был читатель. */
    fun work(url: String): String? {
        if (BookSites.of(url) != this) return null
        val at = URI(url).let { it.rawPath.orEmpty() + (it.rawQuery?.let { q -> "?$q" } ?: "") }
        return work.find(at)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.let { address.format(it) }
    }

    internal fun owns(host: String) = host in hosts
}

object BookSites {
    /** Правила сайта запрещают программам читать его страницы. */
    private val CLOSED = setOf("royalroad.com")

    private fun host(url: String) = runCatching { URI(url.trim()).host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") }.getOrNull()

    fun of(url: String): BookSite? = host(url)?.let { h -> BookSite.entries.firstOrNull { it.owns(h) } }
    /** Библиотека вошедшего читателя на Author.Today. Её адрес знает только сам сайт: в нём имя читателя. */
    fun isLibrary(url: String): Boolean = of(url) == BookSite.AUTHOR_TODAY && LIBRARY.matches(URI(url).path.orEmpty())
    private val LIBRARY = Regex("""/u/[^/]+/library(/\w+)?/?""")

    fun isClosed(url: String): Boolean = host(url) in CLOSED

    /** Оглавление со страницы произведения как лента, где каждая глава — запись. null — это не страница произведения. */
    fun chapters(html: String, url: String): Feed? {
        val site = of(url) ?: return null
        val work = site.work(url) ?: return null
        val doc = Jsoup.parse(html, work)
        val list = site.toc?.let(doc::select).orEmpty().mapNotNull { e ->
            val a = e.selectFirst("a[href]")
            val title = (a ?: e).text().squash()
            title.takeIf { it.isNotEmpty() }?.let { entry(a?.absUrl("href")?.substringBefore('#')?.ifEmpty { null } ?: "$work#$title", it) }
        }.distinctBy { it.id }
        val page = WebPage.parse(html, work)
        // У работы из одной части оглавления нет: видно только её текст.
        val all = list.ifEmpty { if (page.text != null) listOf(entry(work, page.title)) else return null }
        return Feed(page.title, all, null, null, isOpds = false)
    }

    private fun entry(url: String, title: String) = FeedEntry(url, title, "", "", null, listOf(FeedLink(url, "text/html", "alternate")))

    /**
     * Сколько строк оглавления уже есть в книге. Главу узнаём по названию: в файле бывает и титул, и аннотация,
     * поэтому одно число глав ничего не доказывает.
     */
    fun have(listed: List<String>, book: List<String>): Int {
        fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val own = book.map(::key).filter { it.isNotEmpty() }.toSet()
        val last = listed.indexOfLast { key(it) in own }
        return if (last >= 0) last + 1 else minOf(book.size, listed.size)
    }
}

/** Файл HTML, который AO3 предлагает скачать: вся работа на одной странице. */
object Ao3File {
    fun book(html: String, url: String): String? {
        val doc: Document = Jsoup.parse(html, url)
        val text = doc.selectFirst("#chapters") ?: return null
        // Шапка с этим номером есть только в скачанном файле: на обычной странице работы может быть одна глава из многих.
        val head = doc.selectFirst("#preface") ?: return null
        val title = head.selectFirst("h1")?.text()?.squash().orEmpty().ifEmpty { doc.title().substringBefore(" - ").squash() }
        val author = head.select("a[rel=author]").map { it.text().squash() }.distinct().joinToString(", ")
        val labels = head.select("dl dt").mapNotNull { dt -> dt.nextElementSibling()?.takeIf { it.normalName() == "dd" }?.let { dt.text().squash().trimEnd(':') + ": " + it.text().squash() } }
        val summary = head.selectFirst("blockquote")?.text()?.squash().orEmpty()
        val parts = ArrayList<WebBook.Part>()
        var name = ""
        var body = Element("div")
        fun close() { if (body.hasText() || name.isNotEmpty()) parts += WebBook.Part(name, body) }
        for (e in text.childNodes().toList()) {
            val h = (e as? Element)?.let { if (it.normalName() == "h2") it else it.selectFirst("h2.heading") }
            if (h != null) {
                close()
                name = h.text().squash()
                body = Element("div")
                h.remove()
            }
            if (e !== h) body.appendChild(e.clone())
        }
        close()
        if (parts.none { it.body.hasText() }) return null
        return WebBook.html(title, author, (labels + summary).filter { it.isNotBlank() }.joinToString("\n"), BookSite.AO3.work(url) ?: FicLinks.find(html) ?: url, parts)
    }
}
