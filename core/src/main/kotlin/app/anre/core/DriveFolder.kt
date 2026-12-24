package app.anre.core

import org.jsoup.Jsoup

data class DriveFile(val id: String, val name: String) {
    /** Номер сборки — последнее число в имени: AnRe-3.0.0-alpha02-30102.apk. */
    val build: Int? get() = Regex("""^AnRe\b.*?(\d{5,9})(?: \(\d+\))?\.apk$""", RegexOption.IGNORE_CASE).find(name)?.groupValues?.get(1)?.toIntOrNull()
}

/** Папка Google Диска, открытая по ссылке: список файлов читается без входа в аккаунт. */
object DriveFolder {
    fun id(link: String): String? {
        val s = link.trim()
        return Regex("""(?:/folders/|[?&]id=)([A-Za-z0-9_-]{10,})""").find(s)?.groupValues?.get(1) ?: s.takeIf { Regex("[A-Za-z0-9_-]{20,}").matches(it) }
    }

    fun listUrl(id: String) = "https://drive.google.com/embeddedfolderview?id=$id#list"
    fun fileUrl(id: String) = "https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t"

    fun parse(html: String): List<DriveFile> = Jsoup.parse(html).select("a[href*=/file/d/]").mapNotNull { a ->
        val id = Regex("""/file/d/([A-Za-z0-9_-]+)""").find(a.attr("href"))?.groupValues?.get(1) ?: return@mapNotNull null
        DriveFile(id, (a.selectFirst(".flip-entry-title") ?: a).text().trim())
    }.distinctBy { it.id }

    fun newest(files: List<DriveFile>, current: Int): DriveFile? = files.filter { (it.build ?: 0) > current }.maxByOrNull { it.build ?: 0 }
}
