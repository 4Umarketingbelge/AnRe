package app.anre.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.anre.core.BookError
import app.anre.core.BookException
import app.anre.core.Dictionary
import app.anre.core.DictionaryBuilder
import app.anre.core.DictionaryEntry
import app.anre.core.DictionaryImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/** Словарь в списке. [builtIn] — вложен в приложение, удалить его нельзя, только выключить. */
data class DictionaryItem(val id: String, val name: String, val about: String, val entries: Int, val builtIn: Boolean)

/** Толковые и двуязычные словари: вложенные в приложение и добавленные читателем. Интернет не нужен. */
class Dictionaries(private val context: Context) {
    private val dir = File(context.filesDir, "dictionaries").apply { mkdirs() }
    private val open = HashMap<String, Dictionary>()
    private val lock = Mutex()

    /** Набор вложенных словарей зависит от сборки: в версии для Google Play нет англо-русского. */
    private val builtIn by lazy { val there = context.assets.list("dict").orEmpty().toSet(); listOf("ru", "en-ru").filter { "$it.adx" in there } }

    private fun get(id: String): Dictionary? = open[id] ?: runCatching {
        val file = File(dir, "$id.adx")
        if (id !in builtIn) Dictionary.open(file)
        else runCatching {
            // Словарь лежит в пакете несжатым и читается прямо оттуда, места на телефоне второй раз не занимает.
            val fd = context.assets.openFd("dict/$id.adx")
            Dictionary.open(FileInputStream(fd.fileDescriptor).channel, fd.startOffset, fd.length)
        }.getOrElse {
            val copy = File(context.cacheDir, "$id.adx")
            context.assets.open("dict/$id.adx").use { i -> copy.outputStream().use { i.copyTo(it) } }
            Dictionary.open(copy)
        }
    }.getOrNull()?.also { open[id] = it }

    private fun own() = dir.listFiles { f -> f.name.endsWith(".adx") }.orEmpty().sortedBy { it.lastModified() }.map { it.name.removeSuffix(".adx") }

    suspend fun list(): List<DictionaryItem> = lock.withLock {
        withContext(Dispatchers.IO) { (own() + builtIn).mapNotNull { id -> get(id)?.let { DictionaryItem(id, it.info.name, it.info.about, it.info.entries, id in builtIn) } } }
    }

    /** Статьи о слове по словарям. Свои словари читателя идут первыми. */
    suspend fun find(word: String, off: Set<String> = emptySet()): List<Pair<String, List<DictionaryEntry>>> = lock.withLock {
        withContext(Dispatchers.IO) {
            (own() + builtIn).filter { it !in off }.mapNotNull { id ->
                val d = get(id) ?: return@mapNotNull null
                runCatching { d.find(word) }.getOrDefault(emptyList()).ifEmpty { null }?.let { d.info.name to it }
            }
        }
    }

    suspend fun delete(id: String) = lock.withLock { if (id !in builtIn) { open.remove(id)?.close(); File(dir, "$id.adx").delete() } }

    /** Добавляет словарь из выбранных файлов или архива. Возвращает название. */
    suspend fun import(uris: List<Uri>): String = withContext(Dispatchers.IO) {
        val temp = File(context.cacheDir, "dictionary-" + UUID.randomUUID()).apply { mkdirs() }
        try {
            val files = ArrayList<File>()
            for (u in uris) {
                val name = context.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: u.lastPathSegment.orEmpty()
                val low = name.lowercase()
                val input = context.contentResolver.openInputStream(u) ?: throw BookException(BookError.MISSING)
                input.buffered().use { i ->
                    when {
                        low.endsWith(".zip") -> ZipInputStream(i).let { z -> while (true) { val e = z.nextEntry ?: break; if (!e.isDirectory) files += save(temp, e.name, z) } }
                        low.endsWith(".tar.gz") || low.endsWith(".tgz") -> untar(GZIPInputStream(i), temp, files)
                        low.endsWith(".tar") -> untar(i, temp, files)
                        low.endsWith(".bz2") || low.endsWith(".xz") || low.endsWith(".rar") || low.endsWith(".7z") -> throw BookException(BookError.UNSUPPORTED)
                        else -> files += save(temp, name, i)
                    }
                }
            }
            val builder = DictionaryBuilder(temp)
            val name = DictionaryImport.read(files, builder)
            if (builder.count == 0) throw BookException(BookError.EMPTY)
            val out = File(temp, "ready.adx")
            builder.finish(out, name)
            Dictionary.open(out).close()
            val target = File(dir, UUID.randomUUID().toString() + ".adx")
            if (!out.renameTo(target)) out.copyTo(target)
            name
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun save(dir: File, name: String, i: InputStream): File {
        val f = File(dir, "f${dir.list()!!.size}-" + name.substringAfterLast('/').substringAfterLast('\\').take(120).ifEmpty { "x" })
        f.outputStream().use { o -> val b = ByteArray(1 shl 16); var n = 0L; while (true) { val r = i.read(b); if (r < 0) break; n += r; if (n > LIMIT) throw BookException(BookError.TOO_LARGE); o.write(b, 0, r) } }
        // Приставка нужна, чтобы одинаковые имена не затёрли друг друга, но части StarDict узнают друг друга по имени.
        val plain = File(dir, f.name.substringAfter('-'))
        return if (!plain.exists() && f.renameTo(plain)) plain else f
    }

    private fun untar(i: InputStream, dir: File, files: ArrayList<File>) {
        val head = ByteArray(512)
        while (true) {
            var n = 0
            while (n < 512) { val r = i.read(head, n, 512 - n); if (r < 0) return; n += r }
            if (head.all { it == 0.toByte() }) return
            val name = head.decodeToString(0, 100).substringBefore('\u0000')
            val size = head.decodeToString(124, 136).trim('\u0000', ' ').toLongOrNull(8) ?: throw BookException(BookError.DAMAGED)
            if (size !in 0..LIMIT) throw BookException(BookError.TOO_LARGE)
            val type = head[156].toInt().toChar()
            val part = object : InputStream() {
                var left = size
                override fun read(): Int = if (left <= 0) -1 else i.read().also { if (it < 0) throw IOException("cut") else left-- }
                override fun read(b: ByteArray, off: Int, len: Int): Int { if (left <= 0) return -1; val r = i.read(b, off, minOf(len.toLong(), left).toInt()); if (r < 0) throw IOException("cut"); left -= r; return r }
            }
            if (type == '0' || type == '\u0000') files += save(dir, name, part)
            else { val b = ByteArray(8192); while (part.read(b) >= 0) Unit }
            var pad = ((512 - size % 512) % 512).toInt()
            while (pad > 0) { val s = i.skip(pad.toLong()).toInt(); if (s <= 0) { if (i.read() < 0) return; pad-- } else pad -= s }
        }
    }

    companion object {
        private const val LIMIT = 1500L * 1024 * 1024
    }
}
