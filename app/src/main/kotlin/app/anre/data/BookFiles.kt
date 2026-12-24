package app.anre.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.anre.core.AssetSink
import app.anre.core.BookException
import app.anre.core.BookError
import app.anre.core.Chapter
import app.anre.core.ParsedBook
import app.anre.core.words
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import app.anre.core.WordIndex
import kotlinx.coroutines.ensureActive

@Serializable
data class ChapterInfo(val title: String, val level: Int, val chars: Int, val words: Int, val blocks: Int)

@Serializable
data class BookIndex(val annotation: String = "", val chapters: List<ChapterInfo> = emptyList(), val images: Map<String, String> = emptyMap())

/**
 * Книга на диске. Главы лежат отдельными файлами, поэтому при чтении в памяти только соседние.
 *
 *     books/<id>/source.<ext>   исходный файл
 *     books/<id>/cover.jpg
 *     books/<id>/content/       текущая редакция
 *     books/<id>/pending/       новая редакция до подтверждения
 *     books/<id>/previous/      предыдущая редакция
 */
class BookFiles(filesDir: File, private val cacheDir: File) {
    val root = File(filesDir, "books").apply { mkdirs() }
    val fonts = File(filesDir, "fonts").apply { mkdirs() }
    private val audioCovers = File(filesDir, "audio")

    fun dir(id: String) = File(root, id)
    fun content(id: String): File {
        val c = File(dir(id), "content")
        // Сбой между двумя переименованиями при обновлении: возвращаем прежнюю редакцию.
        if (!c.exists()) previous(id).takeIf { it.exists() }?.renameTo(c)
        return c
    }
    fun pending(id: String) = File(dir(id), "pending")
    fun previous(id: String) = File(dir(id), "previous")
    fun cover(id: String) = File(dir(id), "cover.jpg")
    fun source(id: String): File? = dir(id).listFiles()?.firstOrNull { it.name.startsWith("source.") }
    private val born = System.currentTimeMillis() - 2000
    fun temp(suffix: String = ".tmp"): File = File.createTempFile("import", suffix, File(cacheDir, "import").apply { mkdirs() })
    fun staging(): File = File(root, ".staging-" + java.util.UUID.randomUUID()).apply { mkdirs() }

    /** Остатки прерванного импорта. */
    fun cleanUp() {
        // Книга, открытая сразу после запуска, уже могла завести свои временные файлы.
        fun old(f: File) = f.lastModified() < born
        root.listFiles()?.filter { it.name.startsWith(".staging-") && old(it) }?.forEach { it.deleteRecursively() }
        File(cacheDir, "import").listFiles()?.filter(::old)?.forEach { it.deleteRecursively() }
    }

    /** Переносит подготовленную книгу на место. Обложка, выбранная читателем раньше, остаётся. */
    fun install(id: String, staging: File) {
        val to = dir(id).apply { mkdirs() }
        File(to, "content").deleteRecursively()
        source(id)?.takeIf { old -> staging.listFiles().orEmpty().any { it.name.startsWith("source.") } && old.exists() }?.delete()
        // Папка content появляется последней: пока её нет, книга считается неподготовленной.
        staging.listFiles().orEmpty().sortedBy { it.name == "content" }.forEach { f ->
            if (!f.renameTo(File(to, f.name))) throw BookException(BookError.DAMAGED, "rename")
        }
        staging.deleteRecursively()
    }

    fun delete(id: String) { dir(id).deleteRecursively() }

    class ImageSink(private val dir: File) : AssetSink {
        val names = LinkedHashMap<String, String>()
        override fun put(name: String, data: java.io.InputStream) {
            dir.mkdirs()
            val file = "${names.size}." + name.substringAfterLast('.', "img").filter { it.isLetterOrDigit() }.take(5)
            File(dir, file).outputStream().use { data.copyTo(it) }
            names[name] = file
        }
    }

    fun imageSink(content: File) = ImageSink(File(content, "img"))

    fun write(content: File, book: ParsedBook, images: Map<String, String>): BookIndex {
        val dir = File(content, "c").apply { mkdirs() }
        val marks = WordIndex.Builder()
        val infos = book.chapters.mapIndexed { i, c ->
            chapterFile(dir, i).writeText(AppJson.encodeToString(Chapter.serializer(), c))
            ChapterInfo(c.title, c.level, c.chars, marks.add(c.blocks.asSequence().map { it.text }), c.blocks.size)
        }
        File(content, WordIndex.FILE).writeBytes(marks.bytes())
        File(content, "notes.json").writeText(AppJson.encodeToString(NOTES, book.notes))
        val index = BookIndex(book.meta.annotation, infos, images)
        File(content, "index.json").writeText(AppJson.encodeToString(BookIndex.serializer(), index))
        return index
    }

    fun audioCover(id: String) = File(audioCovers.apply { mkdirs() }, "$id.jpg")
    fun wordIndex(content: File) = File(content, WordIndex.FILE)

    /** Указатель слов для книги, добавленной прежней версией. Записан целиком или не записан вовсе; [still] — та же ли это ещё редакция. */
    suspend fun buildWordIndex(content: File, still: suspend (() -> Unit) -> Unit) {
        val index = File(content, "index.json")
        val stamp = index.lastModified()
        val marks = WordIndex.Builder()
        for (i in index(content).chapters.indices) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            // Повреждённая глава поиску остальных не мешает.
            marks.add(runCatching { chapter(content, i) }.getOrNull()?.blocks.orEmpty().asSequence().map { it.text })
        }
        val temp = temp(".idx")
        try {
            temp.writeBytes(marks.bytes())
            still { if (index.lastModified() == stamp) temp.renameTo(wordIndex(content)) }
        } finally { temp.delete() }
    }

    fun index(content: File): BookIndex = read(File(content, "index.json"), BookIndex.serializer())
    fun chapter(content: File, i: Int): Chapter = read(chapterFile(File(content, "c"), i), Chapter.serializer())
    /** Глава как есть, без разбора: разбирать её стоит, только если искомое в ней встречается. */
    fun rawChapter(content: File, i: Int): String? = try { chapterFile(File(content, "c"), i).readText() } catch (e: java.io.IOException) { null }
    fun chapters(content: File): List<Chapter> = index(content).chapters.indices.map { chapter(content, it) }
    fun notes(content: File): Map<String, String> = runCatching { read(File(content, "notes.json"), NOTES) }.getOrDefault(emptyMap())
    fun image(content: File, index: BookIndex, ref: String): File? = index.images[ref]?.let { File(content, "img/$it") }?.takeIf { it.exists() }

    private fun <T> read(f: File, s: kotlinx.serialization.KSerializer<T>): T = try {
        AppJson.decodeFromString(s, f.readText())
    } catch (e: Exception) {
        throw BookException(BookError.DAMAGED, f.name, e)
    }

    private fun chapterFile(dir: File, i: Int) = File(dir, "%05d.json".format(java.util.Locale.ROOT, i))

    fun saveCover(id: String, bitmap: Bitmap) {
        val w = minOf(COVER_WIDTH, bitmap.width)
        val h = (bitmap.height.toLong() * w / bitmap.width).toInt().coerceIn(1, w * 3)
        val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        // JPEG не хранит прозрачность — подкладываем белое.
        android.graphics.Canvas(out).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(small, 0f, 0f, null) }
        dir(id).mkdirs()
        cover(id).outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 88, it) }
    }

    companion object {
        private const val COVER_WIDTH = 480
        private val NOTES = MapSerializer(String.serializer(), String.serializer())

        /** Уменьшает рисунок при чтении: обложка в 6000 пикселей не должна съесть память. */
        fun decode(file: File, maxWidth: Int, maxHeight: Int = maxWidth * 3): Bitmap? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, o)
            if (o.outWidth <= 0) return null
            var sample = 1
            while (o.outWidth / (sample * 2) >= maxWidth || o.outHeight / (sample * 2) >= maxHeight) sample *= 2
            return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }

        fun size(file: File): Pair<Int, Int>? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, o)
            return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
        }
    }
}
