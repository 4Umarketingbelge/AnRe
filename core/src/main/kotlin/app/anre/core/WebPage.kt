package app.anre.core

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.TextNode
import java.net.URI

data class WebLink(val url: String, val title: String)

/**
 * Страница сайта с произведением: сам текст, список глав и соседние главы.
 * Под конкретный сайт ничего не подогнано: всё определяется по устройству страницы.
 */
class WebPage(
    val url: String,
    val title: String,
    val author: String,
    val about: String,
    /** Название этой главы, если оно есть на странице. */
    val chapter: String,
    /** null — на странице нет сплошного текста. */
    val text: Element?,
    val chapters: List<WebLink>,
    val next: String?,
    val previous: String?,
    val contents: String?,
    /** Готовые файлы книги, если сайт предлагает ровно эту книгу, а не список. */
    val files: List<WebLink>,
) {
    companion object {
        fun parse(html: String, url: String): WebPage {
            val doc = Jsoup.parse(html, url)
            val here = clean(url)
            val links = doc.select("a[href], button[onclick], input[onclick]").mapNotNull { e -> target(e, url)?.let { e to it } }.filter { sameHost(it.second, here) }
            val chapters = chapters(links, here)
            val meta = labels(doc)
            val author = author(doc)
            val text = mainText(doc)
            return WebPage(
                url = here, title = title(doc), author = author,
                about = (meta + listOf(doc.meta("og:description").ifEmpty { doc.meta("description") })).filter { it.isNotBlank() }.joinToString("\n").take(4_000),
                chapter = text?.let { heading(doc, it) }.orEmpty(),
                text = text, chapters = chapters,
                next = (doc.selectFirst("link[rel=next], a[rel=next]")?.let { target(it, url) } ?: links.firstOrNull { (e, _) -> NEXT.matches(e.label()) }?.second)?.takeIf { it != here && sameHost(it, here) },
                previous = (doc.selectFirst("link[rel=prev], a[rel=prev]")?.let { target(it, url) } ?: links.firstOrNull { (e, _) -> PREVIOUS.matches(e.label()) }?.second)?.takeIf { it != here && sameHost(it, here) },
                contents = links.firstOrNull { (e, _) -> CONTENTS.matches(e.label()) }?.second?.takeIf { it != here },
                files = files(links),
            )
        }

        private fun Document.meta(key: String) = selectFirst("meta[property=$key], meta[name=$key]")?.attr("content").orEmpty().trim()
        private fun Element.label() = (text().ifBlank { attr("value").ifBlank { attr("title").ifBlank { attr("aria-label") } } }).squash()

        /** Якорь внутри страницы — это та же страница. */
        fun clean(url: String) = url.substringBefore('#')

        private fun target(e: Element, base: String): String? {
            val href = e.attr("href").ifEmpty { JUMP.find(e.attr("onclick"))?.groupValues?.get(1).orEmpty() }
            if (href.isBlank() || href.startsWith("#") || href.startsWith("javascript:", true) || href.startsWith("mailto:", true)) return null
            return clean(FeedParser.resolve(base, href)).takeIf { it.startsWith("http://") || it.startsWith("https://") }
        }

        private fun host(url: String) = runCatching { URI(url).host.lowercase().removePrefix("www.") }.getOrNull()
        fun sameHost(a: String, b: String) = host(a) != null && host(a) == host(b)

        private fun title(doc: Document): String {
            val h1 = doc.select("h1").map { it.text().squash() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            val raw = doc.meta("og:title").ifEmpty { doc.title() }.squash()
            // «Название — Сайт фанфиков»: заголовок на самой странице короче и точнее.
            if (h1.isNotEmpty() && raw.contains(h1, true)) return h1
            return raw.split(" — ", " | ", " – ", " :: ").firstOrNull { it.isNotBlank() }?.trim().orEmpty().ifEmpty { h1 }
        }

        private fun author(doc: Document): String =
            doc.meta("author").ifEmpty { doc.selectFirst("a[rel=author], [itemprop=author], .byline a, .author a, a.author, .creator-username, .creator a, a[href*=/authors/]")?.text()?.squash().orEmpty() }.take(200)

        /** Шапка фанфика: «Фэндом: …», «Метки: …». По ней потом заполняются поля книги. */
        private fun labels(doc: Document): List<String> {
            val out = LinkedHashSet<String>()
            for (e in doc.select("dt, th, strong, b, span, div, h5, h6, p, label")) {
                val own = e.text().trim().removeSuffix(":").trim()
                if (own.length !in 3..40 || !FanDetector.isLabel(own)) continue
                val value = if (e.normalName() == "dt" || e.normalName() == "th") e.nextElementSibling()?.let(::listed).orEmpty()
                else e.parent()?.let { listed(it, e.text()) }.orEmpty()
                if (value.isNotBlank() && value.length < 800) out += "$own: $value"
                if (out.size > 20) break
            }
            return out.toList()
        }

        /** «Ангст Флафф» → «Ангст, Флафф»: метки на сайтах — это соседние ссылки. */
        private fun listed(e: Element, label: String = ""): String {
            val tags = e.select("a").map { it.text().squash() }.filter { it.isNotEmpty() }
            val text = e.text().squash().removePrefix(label.squash()).trim(' ', ':')
            return if (tags.size > 1 && tags.sumOf { it.length } * 10 > text.length * 6) tags.joinToString(", ") else text
        }

        // ---------- Основной текст ----------

        private val BLOCKISH = setOf("p", "div", "blockquote", "ul", "ol", "table", "section", "article", "h1", "h2", "h3", "h4", "h5", "h6", "pre")

        fun mainText(doc: Document): Element? {
            var best: Element? = null
            var top = 0
            for (e in doc.body().select("div, article, section, main, td, body")) {
                var score = 0
                for (n in e.childNodes()) {
                    if (n is TextNode) score += n.text().trim().length
                    if (n is Element) when (n.normalName()) {
                        "p", "blockquote", "i", "em", "b", "strong", "span" -> score += proper(n)
                        // Бывает, что каждый абзац лежит в своём div.
                        "div" -> if (n.children().none { it.normalName() in BLOCKISH }) score += proper(n)
                    }
                }
                if (score > top && e.parents().none(::isAside) && !isAside(e)) { top = score; best = e }
            }
            val found = best?.takeIf { top >= MIN_TEXT }?.clone() ?: return null
            found.select("script, style, form, button, input, select, textarea, nav, aside, iframe, noscript, svg").remove()
            found.allElements.filter { it !== found && (isAside(it) || HIDDEN.containsMatchIn(it.attr("style"))) }.forEach { it.remove() }
            // Строка из одних ссылок внизу текста — это переходы между главами.
            found.select("p, div").filter { d -> val t = d.text(); t.isNotEmpty() && t.length < 120 && d.select("a").sumOf { it.text().length } * 10 > t.length * 8 }.forEach { it.remove() }
            return found
        }

        private fun proper(e: Element) = (e.text().length - e.select("a").sumOf { it.text().length }).coerceAtLeast(0)
        private fun isAside(e: Element) = ASIDE.containsMatchIn(e.className() + " " + e.id())

        private fun heading(doc: Document, text: Element): String {
            val inside = text.select("h1, h2, h3, h4").firstOrNull { it.hasText() }?.text()?.squash()
            if (inside != null && inside.length < 160) return inside
            return doc.select("h1, h2, h3, h4, [itemprop=headline], .title-area").map { it.text().squash() }.firstOrNull { it.length < 160 && CHAPTER.containsMatchIn(it) }.orEmpty()
        }

        // ---------- Список глав ----------

        private fun chapters(links: List<Pair<Element, String>>, here: String): List<WebLink> {
            val groups = links.filter { (e, u) -> e.normalName() == "a" && u != here || CHAPTER.containsMatchIn(e.label()) }.groupBy { (_, u) -> shape(u) }
            var best = emptyList<WebLink>()
            for (g in groups.values) {
                val list = g.filter { related(it.second, here) }.groupBy { it.second }.map { (u, same) -> WebLink(u, same.map { it.first.label() }.maxByOrNull { l -> if (CHAPTER.containsMatchIn(l)) 1_000 else l.length }.orEmpty()) }.filter { it.title.isNotBlank() }
                if (list.size < 2) continue
                val named = list.count { CHAPTER.containsMatchIn(it.title) }
                val placed = g.count { (e, _) -> e.parents().take(6).any { TOC.containsMatchIn(it.className() + " " + it.id()) } }
                // «1 2 3 …» — это номера страниц, а не главы.
                if (list.all { it.title.all(Char::isDigit) } || named * 10 < list.size * 6 && placed * 10 < g.size * 8) continue
                if (list.size > best.size) best = list
            }
            // Некоторые сайты показывают новые главы первыми.
            val numbers = best.mapNotNull { l -> Regex("""\d+""").find(l.title)?.value?.toIntOrNull() }
            val falls = numbers.zipWithNext().count { (a, b) -> b < a }
            return if (numbers.size > best.size / 2 && falls * 2 > numbers.size - 1) best.asReversed().toList() else best
        }

        private fun shape(url: String) = url.replace(Regex("""\d+"""), "#").let { u ->
            // /book/имя/глава-такая-то: последняя часть адреса у каждой главы своя.
            val path = u.substringBefore('?')
            if ('#' in path.substringAfterLast('/') || '?' in u || path.count { it == '/' } < 5) u else path.substringBeforeLast('/') + "/*"
        }

        /** Глава принадлежит этой книге, а не соседней: у них общий номер произведения или общее начало адреса. */
        private fun related(url: String, here: String): Boolean {
            val a = URI(here).let { it.path + "?" + it.query.orEmpty() }
            val b = URI(url).let { it.path + "?" + it.query.orEmpty() }
            val ids = Regex("""\d{3,}""").findAll(a).map { it.value }.toList()
            if (ids.isNotEmpty()) return Regex("""\d{3,}""").findAll(b).any { it.value == ids.first() }
            val stem = a.substringBefore('?').trimEnd('/')
            return stem.length > 1 && (b.startsWith("$stem/") || b.startsWith(stem.substringBeforeLast('/') + "/") && stem.count { it == '/' } > 1)
        }

        private fun files(links: List<Pair<Element, String>>): List<WebLink> = listOf("fb2", "epub").mapNotNull { ext ->
            links.map { it.second }.filter { u -> val p = u.substringBefore('?').lowercase(); p.endsWith(".$ext") || p.endsWith(".$ext.zip") || p.endsWith("/$ext") }.distinct().singleOrNull()?.let { WebLink(it, ext) }
        }

        private const val MIN_TEXT = 200
        private val JUMP = Regex("""location(?:\.href)?\s*=\s*['"]([^'"]+)['"]""")
        private val HIDDEN = Regex("""display\s*:\s*none""")
        private val ASIDE = Regex("""comment|review|share|social|advert|banner|promo|sidebar|footer|related|recommend|cookie|breadcrumb|(^|[\s_-])(ad|ads|nav|menu)($|[\s_-])""", RegexOption.IGNORE_CASE)
        private val TOC = Regex("""chapter|toc($|[\s_-])|table-of-contents|fanfic-parts|glav|contents-list""", RegexOption.IGNORE_CASE)
        private val CHAPTER = Regex("""^\s*(\d{1,4}\s*[.):—–-]|(глава|часть|том|эпизод|chapter|part|episode)\s*[\dIVXLC№#]|\d+[-‐]?(я|ая)?\s+(глава|часть|chapter)|пролог|эпилог|предисловие|послесловие|интерлюди|prolog|epilog|interlude)""", RegexOption.IGNORE_CASE)
        private val NEXT = Regex("""[\s>»→]*(следующая(\s+(глава|часть|страница))?|(глава|часть)\s+впер[её]д|впер[её]д|далее|next(\s+(chapter|part|page))?)[\s>»→]*""", RegexOption.IGNORE_CASE)
        private val PREVIOUS = Regex("""[\s<«←]*(предыдущая(\s+(глава|часть|страница))?|назад|prev(ious)?(\s+(chapter|part|page))?)[\s<«←]*""", RegexOption.IGNORE_CASE)
        private val CONTENTS = Regex("""\W*(оглавление|содержание|список глав|все главы|table of contents|contents|index|chapter list|all chapters)\W*""", RegexOption.IGNORE_CASE)
    }
}

/** Собирает скачанные главы в один файл, который читалка хранит и обновляет как обычную книгу. */
object WebBook {
    class Part(val title: String, val body: Element)

    fun html(title: String, author: String, about: String, url: String, parts: List<Part>): String = buildString {
        fun esc(s: String) = Entities.escape(s.squashLines()).replace("\"", "&quot;")
        append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>").append(esc(title)).append("</title>")
        append("<meta name=\"author\" content=\"").append(esc(author)).append("\"><meta name=\"description\" content=\"").append(esc(about)).append("\">")
        append("<link rel=\"canonical\" href=\"").append(esc(url)).append("\"></head><body><article>\n")
        for (p in parts) {
            if (parts.size > 1 || p.title.isNotEmpty()) append("<h2>").append(esc(p.title.ifEmpty { "***" })).append("</h2>\n")
            val body = p.body.clone()
            // Деление на главы задаём мы: заголовки внутри текста остаются жирными строками.
            val first = body.select("h1, h2, h3, h4, h5, h6").firstOrNull()
            if (first != null && first.text().squash().equals(p.title, true)) first.remove()
            body.select("h1, h2, h3, h4, h5, h6").forEach { h -> h.tagName("p"); h.html("<b>" + h.html() + "</b>") }
            append("<div>").append(body.html()).append("</div>\n")
        }
        append("</article></body></html>")
    }

    private fun String.squashLines() = lines().joinToString("\n") { it.squash() }.trim()

    /** Название главы из списка полезнее, чем с её страницы: там часто стоит название всей книги. */
    fun chapterTitle(listed: String, onPage: String, work: String, number: Int): String {
        val a = listed.squash().removePrefix(work).trim(' ', '-', '—', ':')
        if (a.isNotEmpty()) return a.take(200)
        return onPage.takeIf { it.isNotEmpty() && !it.equals(work, true) } ?: number.toString()
    }
}
