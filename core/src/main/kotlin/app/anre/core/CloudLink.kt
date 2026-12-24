package app.anre.core

/** Папка в облаке, открытая по ссылке. Вход в аккаунт не нужен. */
sealed interface CloudLink {
    /** Не меняется, даже если ту же папку добавили другой ссылкой. */
    val key: String

    data class Drive(val id: String) : CloudLink { override val key get() = "drive:$id" }
    /** [url] сразу отдаёт содержимое: папку — одним архивом. */
    data class Dropbox(val url: String, val folder: Boolean) : CloudLink { override val key get() = "dropbox:" + url.substringBefore('?') }

    companion object {
        fun parse(link: String): CloudLink? {
            val s = link.trim().let { if ("://" in it) it else "https://$it" }
            val u = runCatching { java.net.URI(s) }.getOrNull() ?: return null
            val host = u.host?.lowercase()?.removePrefix("www.") ?: return null
            val path = u.rawPath.orEmpty()
            return when (host) {
                "drive.google.com" -> DriveFolder.id(s)?.let(::Drive)
                "dropbox.com" -> {
                    val folder = path.startsWith("/scl/fo/") || path.startsWith("/sh/")
                    if (!folder && !path.startsWith("/scl/fi/") && !path.startsWith("/s/")) return null
                    val query = u.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() && !it.startsWith("dl=") && !it.startsWith("raw=") } + "dl=1"
                    Dropbox("https://www.dropbox.com$path?" + query.joinToString("&"), folder)
                }
                else -> null
            }
        }
    }
}
