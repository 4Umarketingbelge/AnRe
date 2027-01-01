package app.anre.data

import kotlinx.serialization.Serializable

/** Место в книге. [base] — какое из чужих мест устройство уже видело, когда читатель сдвинулся. */
@Serializable
data class SyncPlace(val chapter: Int, val block: Int, val offset: Int, val excerpt: String = "", val title: String = "", val progress: Float = 0f, val at: Long, val base: Long = 0)

@Serializable
data class SyncStatus(val status: BookStatus = BookStatus.NEW, val finishedAt: Long? = null, val timesRead: Int = 0, val at: Long)

@Serializable
data class SyncOpinion(val rating: Int = 0, val favorite: Boolean = false, val at: Long, val kind: BookKind = BookKind.AUTO)

/** Книга в общем файле: без текста, только приметы, по которым её узнаёт другое устройство. */
@Serializable
data class SyncBook(
    val id: String, val title: String = "", val author: String = "", val chapters: Int = 0,
    val hashes: List<String> = emptyList(), val marks: List<String> = emptyList(), val url: String = "",
    val place: SyncPlace? = null, val status: SyncStatus? = null, val opinion: SyncOpinion? = null,
)

/** Заметка; bookId в ней — номер книги в общем файле. */
@Serializable
data class SyncNote(val note: Note, val at: Long)

@Serializable
data class SyncData(
    val books: List<SyncBook> = emptyList(), val notes: List<SyncNote> = emptyList(),
    /** Удалённые заметки: когда удалены. Без этого списка они возвращались бы с другого устройства. */
    val deleted: Map<String, Long> = emptyMap(),
    val sessions: List<Session> = emptyList(), val clearedAt: Long = 0,
)

/** Какой книга была на этом устройстве в прошлый раз: по разнице видно, что изменил читатель. */
@Serializable
data class SyncHere(
    val entry: String, val chapter: Int, val block: Int, val offset: Int, val status: BookStatus, val finishedAt: Long? = null, val timesRead: Int = 0,
    val rating: Int = 0, val favorite: Boolean = false, /** Самое позднее место, о котором читатель здесь знает. */ val known: Long = 0,
    val kind: BookKind = BookKind.AUTO,
)

/** Всё, что устройство помнит между обменами. */
@Serializable
data class SyncState(val data: SyncData = SyncData(), val here: Map<String, SyncHere> = emptyMap(), val sessions: Boolean = false)

/**
 * Слияние без сервера и без «главного» устройства. У каждого значения есть время изменения, заметки и сеансы складываются,
 * удалённое помнится отдельно. Порядок обменов не важен: если чья-то запись потерялась, она дойдёт при следующем обмене.
 */
object SyncMerge {
    fun capture(old: SyncState, books: List<Book>, notes: List<Note>, sessions: List<Session>, now: Long): SyncState {
        val entries = LinkedHashMap<String, SyncBook>().apply { old.data.books.forEach { put(it.id, it) } }
        val here = HashMap<String, SyncHere>()
        val noted = notes.groupBy { it.bookId }
        val local = books.associateBy { it.id }
        for ((id, h) in old.here) if (id in local && h.entry in entries) here[id] = h
        val taken = here.values.mapTo(HashSet()) { it.entry }
        val fresh = HashSet<String>()

        val unknown = books.filter { it.id !in here }
        val free = Finder(entries.values.filter { it.id !in taken }, books)
        val found = unknown.associateWith { free.strong(it) }
        for (b in unknown) {
            val e = found[b] ?: free.weak(b)
            val blank = b.openedAt == null && b.status == BookStatus.NEW && b.rating == 0 && !b.favorite && b.kind == BookKind.AUTO && b.id !in noted
            if (e == null && blank) continue
            val entry = e ?: SyncBook(b.id).also { entries[it.id] = it }
            fresh += b.id
            here[b.id] = SyncHere(entry.id, b.chapter, b.block, b.offset, b.status, b.finishedAt, b.timesRead, b.rating, b.favorite, kind = b.kind)
            // Время изменений неизвестно: берём последнее чтение, чтобы старая библиотека не перебила свежие данные.
            val at = b.openedAt ?: b.addedAt
            val mine = SyncBook(
                entry.id, place = b.openedAt?.let { place(b, it, 0) },
                status = if (b.status == BookStatus.NEW && b.timesRead == 0) null else SyncStatus(b.status, b.finishedAt, b.timesRead, at),
                opinion = if (b.rating == 0 && !b.favorite && b.kind == BookKind.AUTO) null else SyncOpinion(b.rating, b.favorite, at, b.kind),
            )
            entries[entry.id] = join(entry, mine, entry.id)
        }
        for ((id, h) in here.toMap()) {
            val b = local.getValue(id)
            var e = entries.getValue(h.entry)
            if (id !in fresh) {
                if (h.chapter != b.chapter || h.block != b.block || h.offset != b.offset) e = e.copy(place = place(b, maxOf(b.openedAt ?: now, (e.place?.at ?: 0) + 1), h.known))
                if (h.status != b.status || h.finishedAt != b.finishedAt || h.timesRead != b.timesRead) e = e.copy(status = SyncStatus(b.status, b.finishedAt, b.timesRead, maxOf(now, (e.status?.at ?: 0) + 1)))
                if (h.rating != b.rating || h.favorite != b.favorite || h.kind != b.kind) e = e.copy(opinion = SyncOpinion(b.rating, b.favorite, maxOf(now, (e.opinion?.at ?: 0) + 1), b.kind))
            }
            entries[h.entry] = e.copy(
                title = b.title, author = b.author, chapters = if (b.ready) b.chapters else e.chapters, url = b.sourceUrl.ifEmpty { e.url },
                hashes = add(e.hashes, b.hash), marks = add(e.marks, b.mark),
            )
            here[id] = SyncHere(h.entry, b.chapter, b.block, b.offset, b.status, b.finishedAt, b.timesRead, b.rating, b.favorite, h.known, b.kind)
        }

        val all = LinkedHashMap<String, SyncNote>().apply { old.data.notes.forEach { put(it.note.id, it) } }
        val deleted = HashMap(old.data.deleted)
        val present = HashSet<String>()
        for (n in notes) {
            val h = here[n.bookId] ?: continue
            present += n.id
            val note = n.copy(bookId = h.entry)
            val was = all[n.id]
            if (was?.note == note) continue
            all[n.id] = SyncNote(note, if (was == null && n.id !in deleted) n.createdAt else maxOf(now, (was?.at ?: 0) + 1, (deleted[n.id] ?: 0) + 1))
            deleted -= n.id
        }
        // Удалил сам читатель: книга на месте и была здесь раньше, а заметки больше нет.
        val stayed = here.filter { it.key !in fresh }.values.mapTo(HashSet()) { it.entry }
        for (n in old.data.notes) if (n.note.id !in present && n.note.bookId in stayed) { all -= n.note.id; deleted[n.note.id] = maxOf(now, n.at + 1) }

        val cleared = if (old.sessions && sessions.isEmpty()) now else old.data.clearedAt
        val times = old.data.sessions + sessions.map { s -> s.copy(bookId = here[s.bookId]?.entry ?: s.bookId) }
        return SyncState(tidy(entries.values, all.values, deleted, times, cleared), here, sessions.isNotEmpty())
    }

    /** Объединяет два состояния. Второе значение — под каким номером теперь живут книги первого. */
    fun join(a: SyncData, b: SyncData): Pair<SyncData, Map<String, String>> {
        val left = Array(b.books.size) { -1 }
        val used = BooleanArray(a.books.size)
        fun pass(keys: (SyncBook) -> List<String>) {
            val map = HashMap<String, Int>()
            a.books.forEachIndexed { i, x -> if (!used[i]) keys(x).forEach { map.putIfAbsent(it, i) } }
            b.books.forEachIndexed { j, y -> if (left[j] < 0) keys(y).firstNotNullOfOrNull { k -> map[k]?.takeIf { !used[it] } }?.let { left[j] = it; used[it] = true } }
        }
        pass { listOf(it.id) }
        pass { it.hashes }
        pass { it.marks }
        pass { listOf(it.url).filter(String::isNotEmpty) }
        // По названию — только если спутать не с чем.
        val oneA = a.books.groupingBy(::label).eachCount()
        val oneB = b.books.groupingBy(::label).eachCount()
        pass { x -> listOfNotNull(label(x)?.takeIf { oneA[it] == 1 && oneB[it] == 1 }) }

        val ra = HashMap<String, String>()
        val rb = HashMap<String, String>()
        val books = ArrayList<SyncBook>()
        b.books.forEachIndexed { j, y ->
            val x = left[j].takeIf { it >= 0 }?.let { a.books[it] }
            if (x == null) { books += y; return@forEachIndexed }
            val id = minOf(x.id, y.id)
            ra[x.id] = id; rb[y.id] = id
            books += join(x, y, id)
        }
        a.books.forEachIndexed { i, x -> if (!used[i]) books += x }

        val deleted = HashMap(a.deleted)
        b.deleted.forEach { (k, v) -> deleted.merge(k, v, ::maxOf) }
        val notes = HashMap<String, SyncNote>()
        fun put(n: SyncNote, r: Map<String, String>) {
            val x = r[n.note.bookId]?.let { n.copy(note = n.note.copy(bookId = it)) } ?: n
            notes.merge(n.note.id, x) { p, q -> if (p.at != q.at) (if (p.at > q.at) p else q) else if (p.toString() >= q.toString()) p else q }
        }
        a.notes.forEach { put(it, ra) }
        b.notes.forEach { put(it, rb) }
        for (n in notes.values.toList()) { val d = deleted[n.note.id] ?: continue; if (d >= n.at) notes -= n.note.id else deleted -= n.note.id }
        val sessions = a.sessions.map { s -> ra[s.bookId]?.let { s.copy(bookId = it) } ?: s } + b.sessions.map { s -> rb[s.bookId]?.let { s.copy(bookId = it) } ?: s }
        return tidy(books, notes.values, deleted, sessions, maxOf(a.clearedAt, b.clearedAt)) to ra
    }

    /** Находит в общем файле книги, которых это устройство там ещё не узнавало. */
    fun match(books: List<Book>, data: SyncData, taken: Set<String>, all: List<Book>): Map<Book, SyncBook> {
        val free = Finder(data.books.filter { it.id !in taken }, all)
        val strong = books.mapNotNull { b -> free.strong(b)?.let { b to it } }.toMap()
        return strong + books.filter { it !in strong }.mapNotNull { b -> free.weak(b)?.let { b to it } }
    }

    private class Finder(free: Collection<SyncBook>, books: List<Book>) {
        private val left = free.associateByTo(HashMap()) { it.id }
        private val hashes = HashMap<String, String>()
        private val marks = HashMap<String, String>()
        private val urls = HashMap<String, String>()
        private val labels = free.groupBy(::label)
        private val own = books.groupingBy { label(it.title, it.author) }.eachCount()
        init { for (e in free) { e.hashes.forEach { hashes[it] = e.id }; e.marks.forEach { marks[it] = e.id }; if (e.url.isNotEmpty()) urls[e.url] = e.id } }
        private fun take(id: String?) = id?.let { left.remove(it) }
        fun strong(b: Book) = take(b.id) ?: take(hashes[b.hash]) ?: take(marks[b.mark]) ?: take(urls[b.sourceUrl])
        fun weak(b: Book): SyncBook? { val k = label(b.title, b.author) ?: return null; return if (own[k] == 1) labels[k]?.singleOrNull()?.let { take(it.id) } else null }
    }

    private fun label(b: SyncBook) = label(b.title, b.author)
    private fun label(title: String, author: String): String? =
        if (title.isBlank() || author.isBlank()) null else (title.trim() + "\n" + author.trim()).lowercase().replace('ё', 'е')

    private fun place(b: Book, at: Long, base: Long) = SyncPlace(b.chapter, b.block, b.offset, b.excerpt, b.chapterTitle, b.progress, at, base)
    private fun add(l: List<String>, s: String) = if (s.isEmpty() || s in l) l else (l + s).takeLast(12)

    private fun join(a: SyncBook, b: SyncBook, id: String): SyncBook {
        val newer = if ((a.place?.at ?: 0) >= (b.place?.at ?: 0)) a else b
        fun <T : Any> last(x: T?, y: T?, at: (T) -> Long): T? =
            if (x == null) y else if (y == null) x else if (at(x) != at(y)) (if (at(x) > at(y)) x else y) else if (x.toString() >= y.toString()) x else y
        return SyncBook(
            id, newer.title.ifEmpty { a.title.ifEmpty { b.title } }, newer.author.ifEmpty { a.author.ifEmpty { b.author } }, maxOf(a.chapters, b.chapters),
            (a.hashes + b.hashes).distinct().sorted().takeLast(12), (a.marks + b.marks).distinct().sorted().takeLast(12), a.url.ifEmpty { b.url },
            farther(a.place, b.place), last(a.status, b.status) { it.at }, last(a.opinion, b.opinion) { it.at },
        )
    }

    /**
     * Чьё место главнее. Если читатель сдвинулся, уже зная о чужом месте, верно его последнее решение.
     * Если устройства читали врозь, остаётся то место, где прочитано больше: ничего не нужно искать заново.
     */
    fun farther(a: SyncPlace?, b: SyncPlace?): SyncPlace? {
        if (a == null || b == null) return a ?: b
        if (a.at == b.at) return if (a.toString() >= b.toString()) a else b
        val aKnew = a.base >= b.at
        val bKnew = b.base >= a.at
        if (aKnew != bKnew) return if (aKnew) a else b
        if (a.progress != b.progress) return if (a.progress > b.progress) a else b
        return if (a.at > b.at) a else b
    }

    private fun tidy(books: Collection<SyncBook>, notes: Collection<SyncNote>, deleted: Map<String, Long>, sessions: List<Session>, cleared: Long) = SyncData(
        books.sortedBy { it.id }, notes.sortedBy { it.note.id }, deleted.toSortedMap(), sessions.distinctBy { it.id }.filter { it.start >= cleared }.sortedBy { it.id }, cleared,
    )
}
