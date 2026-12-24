package app.anre.core

import org.jsoup.Jsoup

data class DriveFile(val id: String, val name: String, val folder: Boolean = false)

/** Папка Google Диска, открытая по ссылке: список файлов читается без входа в аккаунт. */
object DriveFolder {
    private val FOLDER = Regex("""/folders/([A-Za-z0-9_-]{10,})""")
    private val FILE = Regex("""/file/d/([A-Za-z0-9_-]+)""")
    private val APK = Regex("""^AnRe\b.*?(\d{5,9})(?: \(\d+\))?\.apk$""", RegexOption.IGNORE_CASE)

    fun id(link: String): String? {
        val s = link.trim()
        return (FOLDER.find(s) ?: Regex("""[?&]id=([A-Za-z0-9_-]{10,})""").find(s))?.groupValues?.get(1) ?: s.takeIf { Regex("[A-Za-z0-9_-]{20,}").matches(it) }
    }

    fun listUrl(id: String) = "https://drive.google.com/embeddedfolderview?id=$id#list"
    fun fileUrl(id: String) = "https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t"

    class Listing(val title: String, val files: List<DriveFile>)

    /** Документы и таблицы Google в списке не нужны: это не файлы, скачать их как книгу нельзя. */
    fun list(html: String): Listing {
        val page = Jsoup.parse(html)
        val files = page.select("a[href*=/file/d/], a[href*=/folders/]").mapNotNull { a ->
            val href = a.attr("href")
            val dir = FOLDER.find(href)?.groupValues?.get(1)
            val id = dir ?: FILE.find(href)?.groupValues?.get(1) ?: return@mapNotNull null
            DriveFile(id, (a.selectFirst(".flip-entry-title") ?: a).text().trim(), dir != null)
        }.distinctBy { it.id }
        return Listing(page.title().trim(), files)
    }

    /** Номер сборки — последнее число в имени: AnRe-3.0.0-alpha02-30102.apk. */
    fun build(name: String): Int? = APK.find(name)?.groupValues?.get(1)?.toIntOrNull()

    fun newest(files: List<DriveFile>, current: Int): AppRelease? =
        files.mapNotNull { f -> build(f.name)?.takeIf { it > current }?.let { AppRelease(f.name, it, fileUrl(f.id)) } }.maxByOrNull { it.build }
}
