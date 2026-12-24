package app.anre.core

/** Найденный аудиофайл. [ref] — его адрес на устройстве. */
class AudioTrack(val name: String, val folder: String, val size: Long, val info: AudioInfo, val ref: String)

class AudioGroup(val title: String, val author: String, val tracks: List<AudioTrack>)

/** Раскладывает файлы по книгам. Обычно папка — это книга, но бывают папки дисков внутри книги и папки, где книг несколько. */
object AudioShelf {
    private val DISC = Regex("""(?:cd|dvd|disc|disk|диск|часть|part)[\s._-]*\d+""", RegexOption.IGNORE_CASE)
    private const val WHOLE_BOOK = 90 * 60_000L

    fun group(tracks: List<AudioTrack>): List<AudioGroup> {
        val out = ArrayList<AudioGroup>()
        for ((_, l) in tracks.groupBy { home(it.folder) }.toSortedMap(AudioFile.NATURAL)) {
            val sorted = l.sortedWith(ORDER)
            val (books, chapters) = sorted.partition { it.name.endsWith(".m4b", true) }
            // M4B — это уже целая книга; несколько частей одной книги узнаются по общему альбому.
            books.groupBy { it.info.album.trim().lowercase().ifEmpty { it.ref } }.values.forEach { out += build(it) }
            if (chapters.isEmpty()) continue
            val albums = chapters.groupBy { it.info.album.trim().lowercase() }
            when {
                albums.size == 1 -> out += build(chapters)
                // У каждого файла своё название альбома: либо это сборник целых книг, либо подписи сделаны как попало.
                albums.size == chapters.size -> if (chapters.all { it.info.durationMs >= WHOLE_BOOK }) chapters.forEach { out += build(listOf(it)) } else out += build(chapters)
                else -> {
                    // Файл без подписи посреди подписанных — обычно вступление к самой большой книге папки.
                    val main = albums.filterKeys { it.isNotEmpty() }.maxBy { it.value.size }.key
                    chapters.groupBy { t -> t.info.album.trim().lowercase().ifEmpty { main } }.values.forEach { out += build(it) }
                }
            }
        }
        return out
    }

    /** Папка книги: «Книга/CD 2» — это всё ещё «Книга». */
    private fun home(folder: String): String { val last = folder.substringAfterLast('/'); return if (DISC.matches(last.trim())) folder.substringBeforeLast('/', "") else folder }

    private val ORDER = Comparator<AudioTrack> { a, b -> AudioFile.NATURAL.compare(a.folder, b.folder).takeIf { it != 0 } ?: AudioFile.NATURAL.compare(a.name, b.name) }

    private fun build(list: List<AudioTrack>): AudioGroup {
        // Номерам дорожек верим, только если они есть у всех и не повторяются.
        val tracks = list.groupBy { it.folder }.values.flatMap { l ->
            val n = l.mapNotNull { it.info.track }
            if (n.size == l.size && n.toSet().size == l.size) l.sortedBy { it.info.track } else l
        }
        val first = tracks.first()
        fun common(of: (AudioTrack) -> String) = tracks.map(of).filter { it.isNotBlank() }.groupingBy { it.trim() }.eachCount().maxByOrNull { it.value }?.takeIf { it.value * 2 >= tracks.size }?.key.orEmpty()
        val folder = home(first.folder).substringAfterLast('/')
        val bare = first.name.substringBeforeLast('.')
        var author = common { it.info.author }
        var title = common { it.info.album }.ifEmpty { if (tracks.size == 1) first.info.title.ifBlank { bare } else folder.ifEmpty { bare } }
        val dash = title.split(" - ", " — ", limit = 2)
        if (author.isEmpty() && dash.size == 2) { author = dash[0].trim(); title = dash[1].trim() }
        return AudioGroup(title, author, tracks)
    }
}
