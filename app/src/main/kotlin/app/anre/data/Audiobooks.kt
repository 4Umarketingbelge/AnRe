package app.anre.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import app.anre.core.Anchor
import app.anre.core.AudioFile
import app.anre.core.AudioGroup
import app.anre.core.AudioInfo
import app.anre.core.AudioMatch
import app.anre.core.AudioShelf
import app.anre.core.AudioTrack
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable data class AudioMark(val title: String, val start: Long)

/** Один файл записи. [marks] — главы внутри него; пусто — весь файл и есть глава. */
@Serializable data class AudioPart(val uri: String, val name: String, val durationMs: Long = 0, val marks: List<AudioMark> = emptyList())

/** Глава записи: файл, начало и конец в нём. */
data class AudioSpot(val part: Int, val title: String, val startMs: Long, val endMs: Long)

private val PARTS = ListSerializer(AudioPart.serializer())
val AudioItem.files: List<AudioPart> get() = runCatching { AppJson.decodeFromString(PARTS, parts) }.getOrDefault(emptyList())
fun encodeParts(l: List<AudioPart>) = AppJson.encodeToString(PARTS, l)

fun spots(files: List<AudioPart>): List<AudioSpot> = files.flatMapIndexed { i, p ->
    if (p.marks.isEmpty()) listOf(AudioSpot(i, p.name, 0, p.durationMs))
    else p.marks.mapIndexed { k, m -> AudioSpot(i, m.title, if (k == 0) 0 else m.start, p.marks.getOrNull(k + 1)?.start ?: p.durationMs) }
}
/** Миллисекунды от начала всей записи. */
fun overall(files: List<AudioPart>, part: Int, ms: Long) = files.take(part).sumOf { it.durationMs } + ms
fun place(files: List<AudioPart>, overall: Long): Pair<Int, Long> {
    var left = overall.coerceAtLeast(0)
    files.forEachIndexed { i, p -> if (left < p.durationMs || i == files.lastIndex) return i to left.coerceAtMost(p.durationMs); left -= p.durationMs }
    return 0 to 0
}
val AudioItem.progress: Float get() = if (finished) 1f else if (durationMs <= 0) 0f else (overall(files, part, positionMs).toFloat() / durationMs).coerceIn(0f, 1f)

/** Итог добавления: сколько записей новых, сколько уже было, сколько файлов не прочиталось. */
data class AudioAdded(val added: Int, val known: Int, val failed: Int, val tooMany: Boolean = false, val last: String? = null)

/** Аудиокниги читателя. Файлы не копируются: записи большие, и держать их дважды незачем. */
class Audiobooks(private val context: Context, private val library: Library) {
    private val dao = library.dao
    private val lock = Mutex()
    /** Сколько файлов просмотрено и сколько всего; null — ничего не добавляется. */
    val adding = MutableStateFlow<Pair<Int, Int>?>(null)

    suspend fun addFolder(tree: Uri): AudioAdded {
        runCatching { context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        return withContext(Dispatchers.IO) {
            val docs = library.documents(listOf(tree), AudioFile.EXT + PICTURES) {}.toList()
            val root = runCatching { android.provider.DocumentsContract.getTreeDocumentId(tree).substringAfterLast(':').substringAfterLast('/') }.getOrDefault("")
            val (pictures, audio) = docs.partition { it.name.substringAfterLast('.').lowercase() in PICTURES }
            // Обложка, лежащая рядом с файлами: cover.jpg, folder.jpg или единственная картинка папки.
            val near = pictures.groupBy { it.folder }.mapValues { (_, l) -> (l.firstOrNull { p -> NAMED.any { p.name.startsWith(it, true) } } ?: l.first()).uri }
            add(audio.map { Triple(it.uri, it.name, it.size to listOf(root, it.folder).filter(String::isNotEmpty).joinToString("/")) }) { folder -> near[folder.removePrefix(root).trimStart('/')] }
        }
    }

    suspend fun addFiles(uris: List<Uri>): AudioAdded = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        // Система хранит ограниченное число доступов и молча забывает старые — так можно потерять папку с книгами.
        if (resolver.persistedUriPermissions.size + uris.size > GRANTS) return@withContext AudioAdded(0, 0, 0, tooMany = true)
        val list = uris.map { u ->
            runCatching { resolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val (name, size) = describe(u)
            Triple(u, name, size to "")
        }.filter { it.second.substringAfterLast('.').lowercase() in AudioFile.EXT || resolver.getType(it.first).orEmpty().startsWith("audio/") }
        if (list.isEmpty()) AudioAdded(0, 0, uris.size) else add(list) { null }
    }

    private fun describe(u: Uri): Pair<String, Long> = runCatching {
        context.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) (c.getString(0) ?: "") to (if (c.isNull(1)) 0L else c.getLong(1)) else null
        }
    }.getOrNull() ?: (u.lastPathSegment.orEmpty().substringAfterLast('/') to 0L)

    private suspend fun add(list: List<Triple<Uri, String, Pair<Long, String>>>, picture: (String) -> Uri?): AudioAdded {
        lock.lock()
        try {
            var failed = 0
            val tracks = list.mapIndexedNotNull { i, (uri, name, about) ->
                currentCoroutineContext().ensureActive()
                adding.value = i to list.size
                val info = read(uri)
                if (info == null) { failed++; null } else AudioTrack(name, about.second, about.first, info, uri.toString())
            }
            adding.value = list.size to list.size
            var added = 0
            var known = 0
            var last: String? = null
            val books = dao.allBooks()
            for (g in AudioShelf.group(tracks)) {
                val parts = g.tracks.map { t ->
                    val title = t.info.title.ifBlank { t.name.substringBeforeLast('.') }
                    AudioPart(t.ref, title, t.info.durationMs, t.info.chapters.map { AudioMark(it.title, it.startMs) })
                }
                val mark = sha(g.tracks.joinToString("\n") { it.name + ":" + it.size })
                val same = dao.allAudio().firstOrNull { it.mark == mark }
                if (same != null) {
                    // Та же запись: место остаётся, а доступ к файлам обновляется — папку могли перенести.
                    known++; last = same.id
                    dao.save(same.copy(parts = encodeParts(parts.zip(same.files.takeIf { it.size == parts.size } ?: parts) { n, o -> n.copy(durationMs = n.durationMs.takeIf { it > 0 } ?: o.durationMs) })))
                    continue
                }
                val id = UUID.randomUUID().toString()
                val bytes = g.tracks.firstNotNullOfOrNull { it.info.cover } ?: picture(g.tracks.first().folder)?.let { u -> runCatching { context.contentResolver.openInputStream(u)?.use { it.readBytes() } }.getOrNull() }
                val cover = bytes != null && saveCover(id, bytes)
                dao.save(
                    AudioItem(
                        id, g.title.ifBlank { parts.first().name }, g.author, encodeParts(parts), mark, parts.sumOf { it.durationMs }, addedAt = System.currentTimeMillis(),
                        cover = if (cover) System.currentTimeMillis() else 0, bookId = sameBook(books, g)?.id.orEmpty(),
                    ),
                )
                added++; last = id
            }
            return AudioAdded(added, known, failed, last = last)
        } finally { adding.value = null; lock.unlock() }
    }

    /** null — файл не открылся вовсе. */
    private fun read(uri: Uri): AudioInfo? = try {
        val info = context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
            // Облачная папка может отдать поток без произвольного доступа: тогда хватит и того, что скажет система.
            try { FileInputStream(fd.fileDescriptor).channel.use(AudioFile::read) } catch (e: java.io.IOException) { AudioInfo() }
        } ?: return null
        if (info.durationMs > 0) info else ask(uri, info)
    } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    private fun ask(uri: Uri, i: AudioInfo): AudioInfo {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            fun s(k: Int) = r.extractMetadata(k)?.trim().orEmpty()
            AudioInfo(
                i.title.ifEmpty { s(MediaMetadataRetriever.METADATA_KEY_TITLE) }, i.author.ifEmpty { s(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST).ifEmpty { s(MediaMetadataRetriever.METADATA_KEY_ARTIST) } },
                i.album.ifEmpty { s(MediaMetadataRetriever.METADATA_KEY_ALBUM) }, i.track ?: s(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER).substringBefore('/').toIntOrNull(),
                s(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0, i.chapters, i.cover ?: r.embeddedPicture,
            )
        } catch (e: Exception) { i } finally { runCatching { r.release() } }
    }

    private fun saveCover(id: String, bytes: ByteArray): Boolean = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) return false
        o.inJustDecodeBounds = false
        o.inSampleSize = 1
        while (maxOf(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= 700) o.inSampleSize *= 2
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o) ?: return false
        library.files.audioCover(id).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }
    }.getOrDefault(false)

    /** Та же книга на полке: название совпадает целиком, а автор ему не противоречит. */
    private fun sameBook(books: List<Book>, g: AudioGroup): Book? {
        val title = fold(g.title)
        if (title.length < 3) return null
        val author = fold(g.author).split(' ').filter { it.length > 2 }.toSet()
        return books.filter { fold(it.title) == title && !it.bookFormat.isPaged }.filter { b -> author.isEmpty() || b.author.isBlank() || fold(b.author).split(' ').any { it in author } }.maxByOrNull { it.openedAt ?: 0 }
    }
    private fun fold(s: String) = s.lowercase().replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    suspend fun delete(item: AudioItem) = withContext(Dispatchers.IO) {
        dao.deleteAudio(item.id)
        library.files.audioCover(item.id).delete()
        // Папку могут делить несколько записей и книги, а доступ к отдельному файлу больше никому не нужен.
        val used = dao.allAudio().flatMap { it.files }.mapTo(HashSet()) { it.uri }
        for (p in item.files) if (p.uri !in used && "/tree/" !in p.uri) runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(p.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    // ---------- Переход между текстом и записью ----------

    private fun points(a: AudioItem) = a.points.split(',').mapNotNull { p -> p.split(':').mapNotNull(String::toLongOrNull).takeIf { it.size == 2 }?.let { it[0] to it[1] } }

    private fun match(a: AudioItem, content: File): AudioMatch {
        val files = a.files
        return AudioMatch(library.files.index(content).chapters.map { it.title to it.chars }, spots(files).map { it.title to (it.endMs - it.startMs).toInt().coerceAtLeast(0) }, points(a))
    }

    private fun chars(content: File, at: Anchor): Long =
        library.files.index(content).chapters.take(at.chapter).sumOf { it.chars.toLong() } + library.files.chapter(content, at.chapter).blocks.take(at.block).sumOf { it.text.length } + at.offset

    /** Где в записи звучит это место текста: файл и миллисекунды. */
    suspend fun toAudio(a: AudioItem, at: Anchor): Pair<Int, Long>? = quietly { val c = library.files.content(a.bookId); place(a.files, match(a, c).toAudio(chars(c, at))) }

    /** Место текста, которое сейчас звучит. */
    suspend fun toText(a: AudioItem, part: Int, ms: Long): Anchor? = quietly {
        val content = library.files.content(a.bookId)
        var left = match(a, content).toText(overall(a.files, part, ms))
        val index = library.files.index(content).chapters
        var c = 0
        while (c < index.lastIndex && left >= index[c].chars) left -= index[c++].chars
        val blocks = library.files.chapter(content, c).blocks
        var b = 0
        while (b < blocks.lastIndex && left >= blocks[b].text.length) left -= blocks[b++].text.length
        Anchor(c, b)
    }

    /** Читатель сам указал, что это место текста звучит именно сейчас. Точка поблизости заменяет прежнюю. */
    suspend fun align(a: AudioItem, at: Anchor, part: Int, ms: Long) {
        val (x, y) = quietly { chars(library.files.content(a.bookId), at) to overall(a.files, part, ms) } ?: return
        val kept = points(a).filter { (c, t) -> kotlin.math.abs(t - y) > 60_000 && (c < x) == (t < y) }
        dao.setText(a.id, a.bookId, (kept + (x to y)).sortedBy { it.first }.joinToString(",") { "${it.first}:${it.second}" })
    }

    private suspend fun <T> quietly(block: () -> T): T? = withContext(Dispatchers.IO) { try { block() } catch (e: java.io.IOException) { null } catch (e: IndexOutOfBoundsException) { null } }

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        private val PICTURES = setOf("jpg", "jpeg", "png", "webp")
        private val NAMED = listOf("cover", "folder", "front", "обложка")
        /** Android 10 и старше помнят 128 доступов; оставляем запас для папок с книгами. */
        private const val GRANTS = 100
    }
}
