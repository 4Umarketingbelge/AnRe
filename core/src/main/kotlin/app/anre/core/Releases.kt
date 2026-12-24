package app.anre.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Новая версия приложения, которую можно скачать. */
data class AppRelease(val name: String, val build: Int, val url: String, val notes: String = "")

/** Выпуски на странице проекта в GitHub. Пробные помечены там как prerelease. */
object Releases {
    const val LATEST = "https://api.github.com/repos/4Umarketingbelge/AnRe/releases/latest"
    /** Все последние выпуски, вместе с пробными. */
    const val ALL = "https://api.github.com/repos/4Umarketingbelge/AnRe/releases?per_page=10"

    @Serializable private class Release(val body: String? = null, val assets: List<Asset> = emptyList())
    @Serializable private class Asset(val name: String, @SerialName("browser_download_url") val url: String)

    private val json = Json { ignoreUnknownKeys = true }

    /** null — ничего новее [current] нет. */
    fun newest(text: String, current: Int): AppRelease? = newest(json.decodeFromString<Release>(text), current)

    /** То же для списка выпусков. */
    fun newestOf(text: String, current: Int): AppRelease? = json.decodeFromString<List<Release>>(text).mapNotNull { newest(it, current) }.maxByOrNull { it.build }

    private fun newest(r: Release, current: Int): AppRelease? =
        r.assets.mapNotNull { a -> DriveFolder.build(a.name)?.takeIf { it > current }?.let { AppRelease(a.name, it, a.url, r.body.orEmpty().trim()) } }.maxByOrNull { it.build }
}
