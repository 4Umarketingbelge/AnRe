package app.anre.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import app.anre.core.BookError
import app.anre.core.BookException
import app.anre.core.Limits
import app.anre.core.MoonBackup
import app.anre.core.MoonStyle
import app.anre.core.copyLimited
import app.anre.core.moonFileName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class MoonBook(val path: String, val title: String, val author: String, val progress: Float?, val favorite: Boolean)
data class MoonMatch(val book: Book, val from: MoonBook)
data class MoonPlan(val style: MoonStyle, val matches: List<MoonMatch>, val missing: List<String>, val unknownKeys: Int)

/** Перенос из резервной копии Moon+ Reader: сначала [read] показывает, что распознано, затем [apply] переносит выбранное. */
class MoonImport(private val context: Context, private val library: Library) {
    suspend fun read(uri: Uri): MoonPlan = withContext(Dispatchers.IO) {
        val temp = library.files.temp()
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw BookException(BookError.MISSING)
            input.use { s -> temp.outputStream().use { s.copyLimited(it, Limits.FILE) } }
            read(temp)
        } catch (e: BookException) { throw e } catch (e: Exception) { throw BookException(Library.reason(e), "moon", e) } finally { temp.delete() }
    }

    suspend fun read(file: File): MoonPlan = withContext(Dispatchers.IO) {
        val m = MoonBackup.read(file, library.files.temp().also { it.delete() }.parentFile!!)
        try {
            val progress = m.positions.associate { it.path.lowercase() to it.progress }
            val shelf = m.databases.flatMap { runCatching { books(it, progress) }.getOrDefault(emptyList()) }
            val seen = shelf.map { it.path.lowercase() }.toSet()
            val all = shelf + m.positions.filter { it.path.lowercase() !in seen }.map { MoonBook(it.path, "", "", it.progress, false) }
            match(m.style, all.distinctBy { it.path.lowercase() }, m.unknownKeys)
        } finally { m.databases.forEach { it.delete(); File(it.path + "-journal").delete(); File(it.path + "-wal").delete(); File(it.path + "-shm").delete() } }
    }

    private fun books(file: File, progress: Map<String, Float>): List<MoonBook> = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
        db.rawQuery("SELECT * FROM books", null).use { c ->
            fun col(vararg n: String) = n.firstNotNullOfOrNull { name -> c.columnNames.indexOfFirst { it.equals(name, true) }.takeIf { it >= 0 } }
            val path = col("filename", "lowerFilename") ?: return@use emptyList()
            val title = col("book", "title")
            val author = col("author")
            val favorite = col("favorite")
            buildList {
                while (c.moveToNext()) {
                    fun text(i: Int?) = i?.let { runCatching { c.getString(it) }.getOrNull() }.orEmpty().trim()
                    val p = text(path).ifEmpty { continue }
                    add(MoonBook(p, text(title), text(author), progress[p.lowercase()], text(favorite).let { it.isNotEmpty() && it != "0" && !it.equals("false", true) }))
                }
            }
        }
    }

    private suspend fun match(style: MoonStyle, from: List<MoonBook>, unknown: Int): MoonPlan {
        val ours = library.dao.allBooks()
        fun key(s: String) = s.lowercase().replace('ё', 'е').filter { it.isLetterOrDigit() }
        // Книга из архива известна и под именем архива, и под своим.
        val byFile = HashMap<String, MutableSet<Book>>()
        ours.forEach { b -> listOf(b.fileName, Uri.decode(b.uri)).map(::moonFileName).filter { it.isNotEmpty() }.toSet().forEach { byFile.getOrPut(it) { LinkedHashSet() } += b } }
        val byTitle = ours.filter { it.author.isNotBlank() }.groupBy { key(it.title) to key(it.author) }
        val matches = ArrayList<MoonMatch>()
        val missing = ArrayList<String>()
        for (m in from) {
            val same = byFile[moonFileName(m.path)].orEmpty()
            val parent = m.path.replace('\\', '/').substringBeforeLast('/', "").lowercase()
            val b = same.singleOrNull() ?: same.filter { it.folder.isNotEmpty() && parent.endsWith(it.folder.lowercase()) }.singleOrNull()
                ?: byTitle[key(m.title) to key(m.author)]?.singleOrNull()
            if (b != null) matches += MoonMatch(b, m) else missing += m.title.ifEmpty { m.path.substringAfterLast('/') }
        }
        return MoonPlan(style, matches.distinctBy { it.book.id }, missing, unknown)
    }

    /** Возвращает число книг, у которых что-то изменилось. Прогресс, накопленный уже здесь, не трогаем. */
    suspend fun applyBooks(plan: MoonPlan): Int {
        var changed = 0
        for ((b, m) in plan.matches) if (library.transfer(b.id, m.progress, m.favorite)) changed++
        return changed
    }

    companion object {
        /** Единицы Moon+ не документированы: межстрочный промежуток и поля переносятся приблизительно. */
        fun apply(s: AppSettings, m: MoonStyle): AppSettings {
            val size = (m.fontSize ?: s.type.size).coerceIn(10f, 48f)
            fun margin(v: Int?, old: Int) = v?.coerceIn(0, 80) ?: old
            val font = m.font?.lowercase()?.let { f -> when { "mono" in f || "courier" in f -> "mono"; "sans" in f || "roboto" in f -> "sans"; "literata" in f -> "literata"; "serif" in f -> "ptserif"; else -> null } }
            val type = s.type.copy(
                size = size, weight = when (m.bold) { true -> 700; false -> 400; null -> s.type.weight }, justify = m.justify ?: s.type.justify, hyphens = m.hyphens ?: s.type.hyphens,
                indent = when (m.indent) { true -> s.type.indent.coerceAtLeast(1f); false -> 0f; null -> s.type.indent },
                lineHeight = m.lineSpace?.let { (1.2f + it / size).coerceIn(1f, 2.5f) } ?: s.type.lineHeight,
                paragraphSpacing = m.paragraphSpace?.let { (it / size).coerceIn(0f, 2f) } ?: s.type.paragraphSpacing,
                left = margin(m.left, s.type.left), right = margin(m.right, s.type.right), top = margin(m.top, s.type.top), bottom = margin(m.bottom, s.type.bottom),
                font = font ?: s.type.font,
            )
            val ink = m.ink
            val paper = m.paper
            val themed = if (ink == null || paper == null) s else s.copy(customThemes = s.customThemes.filter { it.id != THEME } + PageTheme(THEME, paper, ink, ink, name = "Moon+"), theme = THEME, night = false)
            return themed.copy(type = type, mode = ReadMode.PAGES, volumeKeys = m.volumeKeys ?: s.volumeKeys, keepScreenOn = m.keepScreen ?: s.keepScreenOn)
        }

        private const val THEME = "moon"
    }
}
