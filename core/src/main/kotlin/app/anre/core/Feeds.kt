package app.anre.core

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class FeedLink(val url: String, val type: String, val rel: String, val title: String = "")

data class FeedEntry(
    val id: String,
    val title: String,
    val author: String,
    val summary: String,
    val updated: Long?,
    val links: List<FeedLink>,
    val genres: List<String> = emptyList(),
) {
    /** Всё, что каталог предлагает скачать, даже в форматах, которых читалка не знает. */
    val offers: List<FeedLink> get() = links.filter { "acquisition" in it.rel }
    val isBook: Boolean get() = offers.isNotEmpty()

    private val catalogs get() = links.filter { "atom+xml" in it.type && "acquisition" !in it.rel && it.rel != "self" && it.rel != "search" }

    /**
     * Куда ведёт раздел каталога. У книги такого перехода нет: её ссылки на автора и серию — это [related],
     * иначе нажатие на книгу уводило бы на страницу автора.
     */
    val navigation: FeedLink? get() = if (isBook) null else catalogs.firstOrNull { it.rel != "related" } ?: catalogs.firstOrNull()

    /** Соседние полки книги: другие книги автора, серия. */
    val related: List<FeedLink> get() = if (isBook) catalogs.filter { it.title.isNotBlank() }.distinctBy { it.url } else emptyList()
    val page: FeedLink? get() = links.firstOrNull { "html" in it.type || it.type.isEmpty() }
    val cover: FeedLink? get() = links.firstOrNull { "thumbnail" in it.rel } ?: links.firstOrNull { "/image" in it.rel || "cover" in it.rel }

    /** Файлы, которые читалка умеет открыть; удобные для перевёрстки форматы первыми. */
    val downloads: List<FeedLink> get() = links.filter { "acquisition" in it.rel && "buy" !in it.rel && "borrow" !in it.rel && "audio" !in it.type && rank(it.type) < 99 }.sortedBy { rank(it.type) }

    private fun rank(t: String) = ORDER.indexOfFirst { it in t }.let { if (it < 0) 99 else it }

    private companion object {
        val ORDER = listOf("fb2", "epub", "fictionbook", "officedocument.wordprocessing", "docx", "rtf", "html", "txt", "text/plain", "mobipocket", "amazon", "comicbook", "cbr", "pdf", "djvu")
    }
}

data class Feed(val title: String, val entries: List<FeedEntry>, val next: String?, val search: String?, val isOpds: Boolean, val searchInfo: String? = null)

object FeedParser {
    fun parse(xml: String, baseUrl: String): Feed {
        val doc = parseXml(xml)
        val root = doc.children().firstOrNull { it.local() in setOf("feed", "rss", "rdf", "entry") }
            ?: throw BookException(BookError.UNSUPPORTED, "not a feed")
        return if (root.local() == "feed" || root.local() == "entry") atom(root, baseUrl) else rss(root, baseUrl)
    }

    private fun atom(root: Element, base: String): Feed {
        fun links(e: Element) = e.childrenNamed("link").filter { it.attr("href").isNotEmpty() }
            .map { FeedLink(resolve(base, it.attr("href")), it.attr("type"), it.attr("rel"), it.attr("title")) }
        // Каталог может отдать описание одной книги отдельным документом.
        val single = root.local() == "entry"
        val own = if (single) emptyList() else links(root)
        val entries = (if (single) listOf(root) else root.childrenNamed("entry")).map { e ->
            val body = e.child("summary") ?: e.child("content")
            FeedEntry(
                id = e.child("id")?.text()?.ifEmpty { null } ?: links(e).firstOrNull()?.url ?: e.child("title")?.text().orEmpty(),
                title = e.child("title")?.text().orEmpty(),
                author = e.childrenNamed("author").mapNotNull { it.child("name")?.text() }.joinToString(", "),
                summary = plain(body),
                updated = (e.child("updated") ?: e.child("published"))?.text()?.let(::date),
                links = links(e),
                genres = e.childrenNamed("category").map { it.attr("label").ifBlank { it.attr("term") }.trim() }.filter { it.isNotEmpty() && "://" !in it }.distinct(),
            )
        }
        return Feed(
            root.child("title")?.text().orEmpty(), entries, own.firstOrNull { it.rel == "next" }?.url,
            own.firstOrNull { it.rel == "search" && "{searchTerms}" in it.url }?.url ?: GUTENBERG.takeIf { base.startsWith("https://www.gutenberg.org/") },
            isOpds = (own + entries.flatMap { it.links }).any { "opds" in it.type || "opds-spec" in it.rel },
            searchInfo = own.firstOrNull { it.rel == "search" && "opensearchdescription" in it.type }?.url,
        )
    }

    /** Описание без разметки, но с сохранёнными строками. */
    private fun plain(e: Element?): String {
        if (e == null) return ""
        // Разметка бывает и вложенной (type="xhtml"), и спрятанной в текст (type="html").
        val doc = Jsoup.parse(if (e.childrenSize() > 0) e.html() else e.wholeText())
        doc.select("br, p, div, li").forEach { it.before("\uE000"); it.after("\uE000") }
        return doc.text().split('\uE000').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    /** Описание поиска, на которое ссылается Project Gutenberg, с сайта убрано, а сам поиск работает. */
    internal const val GUTENBERG = "https://www.gutenberg.org/ebooks/search.opds/?query={searchTerms}"

    /** Шаблон поиска из описания OpenSearch, на которое ссылается каталог. */
    fun searchTemplate(xml: String, baseUrl: String): String? =
        parseXml(xml).allNamed("url").filter { "{searchTerms}" in it.attr("template") }
            .let { l -> l.firstOrNull { "atom+xml" in it.attr("type") } ?: l.firstOrNull { "html" !in it.attr("type") } }
            ?.let { resolve(baseUrl, it.attr("template")) }

    private fun rss(root: Element, base: String): Feed {
        val channel = root.child("channel") ?: root
        val items = root.allNamed("item").map { e ->
            val links = e.childrenNamed("enclosure").map { FeedLink(resolve(base, it.attr("url")), it.attr("type"), "http://opds-spec.org/acquisition") }
            val page = e.child("link")?.text()?.trim().orEmpty()
            FeedEntry(
                id = e.child("guid")?.text()?.ifEmpty { null } ?: page.ifEmpty { e.child("title")?.text().orEmpty() },
                title = Jsoup.parse(e.child("title")?.wholeText().orEmpty()).text(),
                author = (e.child("creator") ?: e.child("author"))?.text().orEmpty(),
                summary = Jsoup.parse(e.child("description")?.wholeText().orEmpty()).text(),
                updated = (e.child("pubdate") ?: e.child("date"))?.text()?.let(::date),
                links = links + if (page.isEmpty()) emptyList() else listOf(FeedLink(resolve(base, page), "text/html", "alternate")),
            )
        }
        return Feed(channel.child("title")?.text().orEmpty(), items, null, null, false)
    }

    fun searchUrl(template: String, query: String): String =
        template.replace("{searchTerms}", java.net.URLEncoder.encode(query, "UTF-8")).replace(Regex("""\{[^}]*\?\}"""), "")

    fun resolve(base: String, href: String): String =
        runCatching { URI(base).resolve(href.trim().replace(ILLEGAL) { "%%%02X".format(it.value[0].code) }).toString() }
            .getOrDefault(href).replace("%7B", "{").replace("%7D", "}")

    private val ILLEGAL = Regex("""[ {}|\[\]"<>^`\\]""")

    private fun date(s: String): Long? =
        runCatching { OffsetDateTime.parse(s.trim()).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { Instant.from(DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.ENGLISH).parse(s.trim())).toEpochMilli() }.getOrNull()
}

/** Открытый HTTP допустим только внутри домашней сети — там живут Calibre и домашние серверы. */
object UrlPolicy {
    fun normalize(raw: String): String? {
        val s = raw.trim()
        val url = if ("://" in s) s else "https://$s"
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        return when (uri.scheme.lowercase()) {
            "https" -> url
            // Обычный сайт по http просим по https; если он так не умеет, решает читатель.
            "http" -> if (isLocal(host)) url else secure(uri)
            else -> null
        }
    }

    fun isWeb(url: String): Boolean = runCatching { URI(url).let { it.scheme.lowercase() == "http" && it.host != null } }.getOrDefault(false)

    private fun secure(uri: URI): String? =
        if (uri.port !in setOf(-1, 80, 443)) null
        else "https://" + uri.host + (uri.rawPath ?: "") + (uri.rawQuery?.let { "?$it" } ?: "")

    fun isLocal(host: String): Boolean {
        val h = host.lowercase().trim('[', ']')
        if (h == "localhost" || h.endsWith(".local") || h == "::1") return true
        val p = h.split('.').map { it.toIntOrNull() ?: return false }
        return p.size == 4 && p.all { it in 0..255 } &&
            (p[0] == 10 || p[0] == 127 || p[0] == 192 && p[1] == 168 || p[0] == 172 && p[1] in 16..31)
    }
}
