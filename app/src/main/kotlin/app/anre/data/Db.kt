package app.anre.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.Upsert
import app.anre.core.Anchor
import app.anre.core.BookFormat
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import androidx.room.ColumnInfo
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

enum class BookStatus { NEW, PLANNED, READING, FINISHED, REREADING, PAUSED, DROPPED, WAITING }

/** Где лежит файл: среди книг или на полке «Документы». AUTO — читатель не решал, см. [Book.isDocument]. */
enum class BookKind { AUTO, BOOK, DOCUMENT }

@Serializable
@Entity(tableName = "books", indices = [Index("hash"), Index("mark"), Index("openedAt")])
data class Book(
    @PrimaryKey val id: String,
    val title: String,
    val author: String = "",
    val series: String = "",
    val seriesIndex: Double? = null,
    val genre: String = "",
    val language: String = "",
    val translator: String = "",
    val fandom: String = "",
    val characters: String = "",
    val pairing: String = "",
    val ageRating: String = "",
    /** Дописан ли фанфик: имя [app.anre.core.Completion] или пусто. */
    val completion: String = "",
    val tags: String = "",
    val folder: String = "",
    val format: String,
    val hash: String,
    val sizeBytes: Long = 0,
    /** Число глав, а для PDF и комиксов — страниц. */
    val chapters: Int = 0,
    val words: Int = 0,
    val chars: Int = 0,
    val addedAt: Long,
    val openedAt: Long? = null,
    val finishedAt: Long? = null,
    val timesRead: Int = 0,
    val status: BookStatus = BookStatus.NEW,
    val favorite: Boolean = false,
    val rating: Int = 0,
    val chapter: Int = 0,
    val block: Int = 0,
    val offset: Int = 0,
    val excerpt: String = "",
    val chapterTitle: String = "",
    val progress: Float = 0f,
    val sourceUrl: String = "",
    val subscribed: Boolean = false,
    val checkedAt: Long? = null,
    val updatedAt: Long? = null,
    val newChapters: Int = 0,
    val firstNewChapter: Int? = null,
    /** Новая редакция скачана и ждёт решения читателя. */
    val pending: Boolean = false,
    /** Время смены обложки; 0 — обложки нет. */
    val cover: Long = 0,
    val prefs: String = "",
    /** Отпечаток начала и длины файла: по нему быстро находятся кандидаты в дубликаты. */
    val mark: String = "",
    /** Имя исходного файла и, если книга из папки, его адрес и имя внутри архива. */
    val fileName: String = "",
    val uri: String = "",
    val entry: String = "",
    val modified: Long = 0,
    /** false — книга уже на полке, но ещё не перенесена в библиотеку: известны только название и автор. */
    val ready: Boolean = true,
    /** Почему книгу не удалось подготовить (имя BookError). */
    val problem: String = "",
    /** Куда файл поставил сам читатель. */
    @ColumnInfo(defaultValue = "AUTO") val kind: BookKind = BookKind.AUTO,
) {
    val anchor get() = Anchor(chapter, block, offset, excerpt)
    val bookFormat get() = runCatching { BookFormat.valueOf(format) }.getOrDefault(BookFormat.UNKNOWN)
    val wordsLeft get() = ((1 - progress) * words).toInt()

    /**
     * Документ, а не книга: стоит на своей полке и не попадает в статистику. Пока читатель не решил сам, документом считается короткий текстовый файл
     * без примет книги. Автор в DOCX и HTML не примета: туда его пишет сама программа.
     */
    val isDocument: Boolean get() = when (kind) {
        BookKind.BOOK -> false
        BookKind.DOCUMENT -> true
        BookKind.AUTO -> bookFormat in PAPERS && sourceUrl.isBlank() && fandom.isBlank() && series.isBlank() && (author.isBlank() || bookFormat !in PLAIN) &&
            (if (words > 0) words <= PAPER_WORDS else sizeBytes <= PAPER_BYTES)
    }

    private companion object {
        val PLAIN = setOf(BookFormat.TXT, BookFormat.MARKDOWN)
        val PAPERS = PLAIN + setOf(BookFormat.DOCX, BookFormat.ODT, BookFormat.RTF, BookFormat.HTML)
        /** Примерно три авторских листа, полтора часа чтения. */
        const val PAPER_WORDS = 20_000
        /** Пока файл не разобран, число слов неизвестно. */
        const val PAPER_BYTES = 250_000L
    }
}

enum class NoteKind { BOOKMARK, HIGHLIGHT, ERROR, /** Слово из словаря, сохранённое в личный список. */ WORD }

@Serializable
@Entity(tableName = "notes", indices = [Index("bookId")])
data class Note(
    @PrimaryKey val id: String,
    val bookId: String,
    val kind: NoteKind,
    val color: Int = 0,
    val chapter: Int,
    val block: Int,
    val start: Int = 0,
    val end: Int = 0,
    val quote: String = "",
    val comment: String = "",
    val createdAt: Long,
    /** Абзац исчез из новой редакции: место нужно указать вручную. */
    val detached: Boolean = false,
    /** Повторение слова: ступень (0 — ещё не спрашивали) и когда спросить снова. */
    @ColumnInfo(defaultValue = "0") val step: Int = 0,
    @ColumnInfo(defaultValue = "0") val due: Long = 0,
)

@Serializable
@Entity(tableName = "sessions", indices = [Index("start")])
data class Session(@PrimaryKey val id: String, val bookId: String, val start: Long, val durationMs: Long, val words: Int)

@Serializable
@Entity(tableName = "shelves")
data class Shelf(
    @PrimaryKey val id: String,
    val name: String,
    /** Правило умной полки — сохранённый отбор; пусто — книги на полку ставит читатель. */
    @ColumnInfo(defaultValue = "") val rule: String = "",
)

@Serializable
@Entity(tableName = "shelf_books", primaryKeys = ["shelfId", "bookId"], indices = [Index("bookId")])
data class ShelfBook(val shelfId: String, val bookId: String)

enum class RuleKind { DISPLAY, SPEECH }

@Serializable
@Entity(tableName = "rules")
data class Rule(
    @PrimaryKey val id: String,
    val kind: RuleKind,
    val from: String,
    val to: String,
    /** Пусто — правило действует во всех книгах. */
    val fandom: String = "",
    val caseSensitive: Boolean = true,
    val inflect: Boolean = true,
    val enabled: Boolean = true,
)

@Serializable
@Entity(tableName = "feeds")
data class FeedSource(
    @PrimaryKey val url: String,
    val title: String,
    val opds: Boolean,
    val subscribed: Boolean = false,
    val checkedAt: Long? = null,
)

@Serializable
@Entity(tableName = "feed_items", primaryKeys = ["feedUrl", "itemId"])
data class FeedItem(
    val feedUrl: String, val itemId: String, val title: String, val url: String, val seenAt: Long, val unread: Boolean = true,
)

/** Аудиокнига из файлов читателя. Сами файлы остаются там, где лежат. */
@Serializable
@Entity(tableName = "audio", indices = [Index("bookId"), Index("mark")])
data class AudioItem(
    @PrimaryKey val id: String,
    val title: String,
    val author: String = "",
    /** Список [AudioPart] по порядку. */
    val parts: String,
    /** По именам и размерам файлов узнаётся та же запись, добавленная снова. */
    val mark: String = "",
    val durationMs: Long = 0,
    /** Где остановились: файл и место в нём. */
    val part: Int = 0,
    val positionMs: Long = 0,
    val speed: Float = 1f,
    val addedAt: Long,
    val openedAt: Long? = null,
    val finished: Boolean = false,
    /** Время смены обложки; 0 — обложки нет. */
    val cover: Long = 0,
    /** Та же книга в тексте. */
    val bookId: String = "",
    /** Места, которые читатель совместил сам: «знак:миллисекунда» через запятую. */
    val points: String = "",
)

@Entity(tableName = "checks")
data class CheckLog(@PrimaryKey(autoGenerate = true) val id: Long = 0, val at: Long, val title: String, val result: String, val failed: Boolean)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM books ORDER BY COALESCE(openedAt, addedAt) DESC") fun books(): Flow<List<Book>>
    @Query("SELECT * FROM books") suspend fun allBooks(): List<Book>
    @Query("SELECT * FROM books WHERE id = :id") fun bookFlow(id: String): Flow<Book?>
    @Query("SELECT * FROM books WHERE id = :id") suspend fun book(id: String): Book?
    @Query("SELECT * FROM books WHERE hash = :hash AND hash != '' LIMIT 1") suspend fun byHash(hash: String): Book?
    @Query("SELECT * FROM books WHERE mark = :mark AND mark != ''") suspend fun byMark(mark: String): List<Book>
    @Query("SELECT * FROM books WHERE ready = 0 AND problem = '' ORDER BY (openedAt IS NOT NULL) DESC, addedAt LIMIT 1 OFFSET :skip") suspend fun nextToPrepare(skip: Int): Book?
    @Query("SELECT COUNT(*) FROM notes") fun noteCount(): Flow<Int>
    @Query("SELECT COUNT(*) FROM notes WHERE kind = 'WORD'") fun wordCount(): Flow<Int>
    @Query("SELECT COUNT(*) FROM audio WHERE finished = 1") fun heardCount(): Flow<Int>
    @Query("SELECT COUNT(*) FROM books WHERE ready = 0 AND problem = ''") fun waiting(): Flow<Int>
    @Query("SELECT COUNT(*) FROM books WHERE problem != ''") fun broken(): Flow<Int>
    @Query("UPDATE books SET problem = '' WHERE id IN (:ids)") suspend fun clearProblems(ids: List<String>)
    @Query("SELECT * FROM books WHERE openedAt IS NOT NULL ORDER BY openedAt DESC LIMIT 1") suspend fun lastOpened(): Book?
    @Query("SELECT * FROM books WHERE subscribed = 1 AND sourceUrl != ''") suspend fun subscribedBooks(): List<Book>
    @Query("SELECT * FROM books WHERE ready = 1 AND problem = '' AND fandom = ''") suspend fun withoutFandom(): List<Book>
    @Query("SELECT id FROM books WHERE ready = 1 AND format NOT IN ('PDF', 'CBZ', 'CBR', 'DJVU')") suspend fun textIds(): List<String>
    @Insert suspend fun insert(book: Book)
    @Insert suspend fun insertAll(books: List<Book>)
    @Update suspend fun update(book: Book)
    @Query("DELETE FROM books WHERE id = :id") suspend fun deleteBook(id: String)

    /** Только позиция: параллельная правка карточки не должна её затереть, и наоборот. */
    @Query(
        "UPDATE books SET chapter = :chapter, block = :block, offset = :offset, excerpt = :excerpt, chapterTitle = :title, " +
            "progress = :progress, openedAt = :at WHERE id = :id",
    )
    suspend fun setPosition(id: String, chapter: Int, block: Int, offset: Int, excerpt: String, title: String, progress: Float, at: Long)
    @Query("UPDATE books SET prefs = :prefs WHERE id = :id") suspend fun setPrefs(id: String, prefs: String)
    @Query("UPDATE books SET newChapters = 0, firstNewChapter = NULL WHERE id = :id") suspend fun clearNew(id: String)

    @Query("SELECT * FROM notes ORDER BY createdAt DESC") fun notes(): Flow<List<Note>>
    @Query("SELECT * FROM notes") suspend fun allNotes(): List<Note>
    @Query("SELECT * FROM notes WHERE bookId = :id ORDER BY chapter, block, start") fun notesOf(id: String): Flow<List<Note>>
    @Query("SELECT * FROM notes WHERE bookId IN (:ids) ORDER BY chapter, block, start") fun notesOf(ids: List<String>): Flow<List<Note>>
    @Query("SELECT * FROM notes WHERE bookId = :id ORDER BY chapter, block, start") suspend fun notesList(id: String): List<Note>
    @Upsert suspend fun save(note: Note)
    @Upsert suspend fun saveNotes(notes: List<Note>)
    @Query("DELETE FROM notes WHERE id = :id") suspend fun deleteNote(id: String)
    @Query("DELETE FROM notes WHERE bookId = :id") suspend fun deleteNotesOf(id: String)

    @Query("SELECT * FROM sessions ORDER BY start DESC") fun sessions(): Flow<List<Session>>
    @Query("SELECT * FROM sessions") suspend fun allSessions(): List<Session>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertSessions(s: List<Session>)
    @Query("UPDATE sessions SET bookId = :to WHERE bookId = :from") suspend fun moveSessions(from: String, to: String)
    @Query("DELETE FROM sessions WHERE bookId = :id") suspend fun deleteSessionsOf(id: String)
    @Query("DELETE FROM sessions") suspend fun clearSessions()
    @Query("DELETE FROM sessions WHERE start < :at") suspend fun clearSessionsBefore(at: Long)

    @Query("SELECT * FROM notes WHERE kind = 'WORD' ORDER BY createdAt DESC") fun words(): Flow<List<Note>>
    @Query("SELECT * FROM notes WHERE kind = 'HIGHLIGHT' AND LENGTH(quote) >= 12 ORDER BY id") fun highlights(): Flow<List<Note>>
    @Query("UPDATE notes SET step = :step, due = :due WHERE id = :id") suspend fun setTraining(id: String, step: Int, due: Long)

    @Query("SELECT * FROM audio ORDER BY COALESCE(openedAt, addedAt) DESC") fun audio(): Flow<List<AudioItem>>
    @Query("SELECT * FROM audio") suspend fun allAudio(): List<AudioItem>
    @Query("SELECT * FROM audio WHERE id = :id") fun audioFlow(id: String): Flow<AudioItem?>
    @Query("SELECT * FROM audio WHERE id = :id") suspend fun audioItem(id: String): AudioItem?
    @Query("SELECT * FROM audio WHERE bookId = :bookId AND bookId != '' ORDER BY COALESCE(openedAt, addedAt) DESC LIMIT 1") suspend fun audioOf(bookId: String): AudioItem?
    @Upsert suspend fun save(a: AudioItem)
    /** Только место: правка карточки и ход записи не должны затирать друг друга. */
    @Query("UPDATE audio SET part = :part, positionMs = :ms, openedAt = :at, finished = :finished WHERE id = :id") suspend fun setHeard(id: String, part: Int, ms: Long, at: Long, finished: Boolean)
    @Query("UPDATE audio SET title = :title WHERE id = :id") suspend fun setAudioTitle(id: String, title: String)
    @Query("UPDATE audio SET speed = :speed WHERE id = :id") suspend fun setSpeed(id: String, speed: Float)
    @Query("UPDATE audio SET bookId = :bookId, points = :points WHERE id = :id") suspend fun setText(id: String, bookId: String, points: String)
    @Query("UPDATE audio SET parts = :parts, durationMs = :total WHERE id = :id") suspend fun setParts(id: String, parts: String, total: Long)
    @Query("UPDATE audio SET bookId = :to WHERE bookId = :from") suspend fun moveAudio(from: String, to: String)
    @Query("UPDATE audio SET bookId = '', points = '' WHERE bookId = :bookId") suspend fun forgetText(bookId: String)
    @Query("DELETE FROM audio WHERE id = :id") suspend fun deleteAudio(id: String)

    @Query("SELECT * FROM shelves ORDER BY name") fun shelves(): Flow<List<Shelf>>
    @Query("SELECT * FROM shelf_books") fun shelfBooks(): Flow<List<ShelfBook>>
    @Query("SELECT * FROM shelves") suspend fun allShelves(): List<Shelf>
    @Query("SELECT * FROM shelf_books") suspend fun allShelfBooks(): List<ShelfBook>
    @Upsert suspend fun save(shelf: Shelf)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun link(l: ShelfBook)
    @Query("DELETE FROM shelf_books WHERE shelfId = :shelf AND bookId = :book") suspend fun unlink(shelf: String, book: String)
    @Query("DELETE FROM shelf_books WHERE bookId = :book") suspend fun unlinkBook(book: String)
    @Query("DELETE FROM shelf_books WHERE shelfId = :shelf") suspend fun clearShelf(shelf: String)
    @Query("DELETE FROM shelves WHERE id = :id") suspend fun deleteShelf(id: String)

    @Query("SELECT * FROM rules ORDER BY `from`") fun rules(): Flow<List<Rule>>
    @Query("SELECT * FROM rules") suspend fun allRules(): List<Rule>
    @Upsert suspend fun save(rule: Rule)
    @Query("DELETE FROM rules WHERE id = :id") suspend fun deleteRule(id: String)

    @Query("SELECT * FROM feeds ORDER BY title") fun feeds(): Flow<List<FeedSource>>
    @Query("SELECT * FROM feeds") suspend fun allFeeds(): List<FeedSource>
    @Upsert suspend fun save(feed: FeedSource)
    @Query("DELETE FROM feeds WHERE url = :url") suspend fun deleteFeed(url: String)
    @Query("DELETE FROM feed_items WHERE feedUrl = :url") suspend fun deleteFeedItems(url: String)
    @Query("SELECT * FROM feed_items WHERE unread = 1 ORDER BY seenAt DESC LIMIT 200") fun newItems(): Flow<List<FeedItem>>
    @Query("SELECT itemId FROM feed_items WHERE feedUrl = :url") suspend fun knownItems(url: String): List<String>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertItems(items: List<FeedItem>)
    @Query("UPDATE feed_items SET unread = 0 WHERE feedUrl = :url AND itemId = :item") suspend fun markRead(url: String, item: String)

    @Query("SELECT * FROM checks ORDER BY at DESC LIMIT 100") fun checks(): Flow<List<CheckLog>>
    @Insert suspend fun log(c: CheckLog)
    @Query("DELETE FROM checks WHERE id NOT IN (SELECT id FROM checks ORDER BY at DESC LIMIT 300)") suspend fun trimChecks()
}

@Database(
    entities = [Book::class, Note::class, Session::class, Shelf::class, ShelfBook::class, Rule::class, FeedSource::class, FeedItem::class, CheckLog::class, AudioItem::class],
    version = 3,
)
abstract class AnreDb : RoomDatabase() {
    abstract fun dao(): LibraryDao

    companion object {
        // Разрушающая миграция намеренно не включена: потеря каталога хуже падения.
        fun open(context: Context, name: String = "library.db"): AnreDb = Room.databaseBuilder(context, AnreDb::class.java, name).addMigrations(V2, V3).build()

        val V3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("ALTER TABLE books ADD COLUMN kind TEXT NOT NULL DEFAULT 'AUTO'")
        }

        /** Только добавляет: ни одна прежняя запись не переписывается. */
        val V2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN step INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE notes ADD COLUMN due INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE shelves ADD COLUMN rule TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS audio (id TEXT NOT NULL, title TEXT NOT NULL, author TEXT NOT NULL, parts TEXT NOT NULL, mark TEXT NOT NULL, durationMs INTEGER NOT NULL, " +
                        "part INTEGER NOT NULL, positionMs INTEGER NOT NULL, speed REAL NOT NULL, addedAt INTEGER NOT NULL, openedAt INTEGER, finished INTEGER NOT NULL, cover INTEGER NOT NULL, " +
                        "bookId TEXT NOT NULL, points TEXT NOT NULL, PRIMARY KEY(id))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_audio_bookId ON audio (bookId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_audio_mark ON audio (mark)")
            }
        }
    }
}
