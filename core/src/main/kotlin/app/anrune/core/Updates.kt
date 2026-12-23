package app.anrune.core

import kotlinx.serialization.Serializable

@Serializable
enum class DiffKind { SAME, ADDED, REMOVED }

@Serializable
data class DiffLine(val kind: DiffKind, val text: String)

/** Что изменилось между сохранённой и новой редакцией книги. */
@Serializable
data class BookDiff(
    /** Старая глава → новая. Отсутствие ключа означает, что глава удалена. */
    val mapping: Map<Int, Int>,
    val changed: List<Int>,
    val removed: List<Int>,
    val added: List<Int>,
) {
    val isEmpty get() = changed.isEmpty() && removed.isEmpty() && added.isEmpty()
    /** Главы только добавлены в конец: старый текст не тронут, подтверждение не нужно. */
    val onlyAppended get() = changed.isEmpty() && removed.isEmpty() && added.isNotEmpty() &&
        mapping.all { it.key == it.value } && added.min() >= mapping.size
}

object BookUpdater {
    fun compare(old: List<Chapter>, new: List<Chapter>): BookDiff {
        val oldText = old.map(::fingerprint)
        val newText = new.map(::fingerprint)
        val mapping = LinkedHashMap<Int, Int>()
        val free = new.indices.toMutableSet()
        fun pair(rule: (Int, Int) -> Boolean) {
            for (i in old.indices) if (i !in mapping) {
                val j = if (i in free && rule(i, i)) i else free.filter { rule(i, it) }.minByOrNull { kotlin.math.abs(it - i) } ?: continue
                mapping[i] = j
                free -= j
            }
        }
        pair { i, j -> oldText[i] == newText[j] }
        pair { i, j -> old[i].title.isNotBlank() && old[i].title.equals(new[j].title, true) }
        pair { i, j -> i == j && (old[i].title.isBlank() || new[j].title.isBlank() || similarity(oldText[i], newText[j]) > 0.4) }
        return BookDiff(
            mapping.toSortedMap(),
            changed = mapping.filter { oldText[it.key] != newText[it.value] }.keys.sorted(),
            removed = old.indices.filter { it !in mapping },
            added = free.sorted(),
        )
    }

    private fun fingerprint(c: Chapter) = c.blocks.filter { it.text.isNotBlank() }.joinToString("\n") { it.text.squash() }

    fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        fun set(s: String) = words(s).map { s.substring(it.start, it.end).lowercase() }.toSet()
        val x = set(a)
        val y = set(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        val common = x.count { it in y }
        return common.toDouble() / (x.size + y.size - common)
    }

    /**
     * Переносит место в новую редакцию. null — абзац удалён, нужна ручная привязка.
     * [strict] выключают для позиции чтения: ей достаточно ближайшего места.
     */
    fun rebind(anchor: Anchor, old: List<Chapter>, new: List<Chapter>, diff: BookDiff, strict: Boolean = true): Anchor? {
        val chapter = diff.mapping[anchor.chapter]
            ?: return if (strict) null else Anchor(anchor.chapter.coerceIn(0, maxOf(0, new.lastIndex)))
        val target = new[chapter].blocks
        val source = old.getOrNull(anchor.chapter)?.blocks?.getOrNull(anchor.block)?.text ?: anchor.excerpt
        val near = target.indices.sortedBy { kotlin.math.abs(it - anchor.block) }
        near.firstOrNull { target[it].text == source }?.let { return anchor.copy(chapter = chapter, block = it) }
        // Абзац, который был и в старой редакции, принадлежит сам себе: похожий сосед не должен забрать чужую заметку.
        val before = old.getOrNull(anchor.chapter)?.blocks?.mapTo(HashSet()) { it.text }.orEmpty()
        val fresh = near.filter { target[it].text !in before }
        if (anchor.excerpt.length > 3) fresh.firstOrNull { anchor.excerpt in target[it].text }?.let {
            return anchor.copy(chapter = chapter, block = it, offset = target[it].text.indexOf(anchor.excerpt))
        }
        val best = fresh.take(60).map { it to similarity(source, target[it].text) }.maxByOrNull { it.second }
        if (best != null && best.second > 0.6) {
            return anchor.copy(chapter = chapter, block = best.first, offset = anchor.offset.coerceAtMost(target[best.first].text.length))
        }
        return if (strict) null else Anchor(chapter, anchor.block.coerceIn(0, maxOf(0, target.lastIndex)))
    }

    /** Построчное сравнение абзацев: наибольшая общая подпоследовательность. */
    fun diff(old: Chapter, new: Chapter): List<DiffLine> {
        val a = old.blocks.map { it.text }.filter { it.isNotBlank() }
        val b = new.blocks.map { it.text }.filter { it.isNotBlank() }
        var head = 0
        while (head < a.size && head < b.size && a[head] == b[head]) head++
        var tail = 0
        while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) tail++
        val x = a.subList(head, a.size - tail)
        val y = b.subList(head, b.size - tail)
        val out = ArrayList<DiffLine>()
        a.take(head).mapTo(out) { DiffLine(DiffKind.SAME, it) }
        if (x.size.toLong() * y.size > 4_000_000) {
            x.mapTo(out) { DiffLine(DiffKind.REMOVED, it) }
            y.mapTo(out) { DiffLine(DiffKind.ADDED, it) }
        } else {
            val lcs = Array(x.size + 1) { IntArray(y.size + 1) }
            for (i in x.indices.reversed()) for (j in y.indices.reversed()) {
                lcs[i][j] = if (x[i] == y[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
            }
            var i = 0
            var j = 0
            while (i < x.size || j < y.size) when {
                i < x.size && j < y.size && x[i] == y[j] -> { out += DiffLine(DiffKind.SAME, x[i]); i++; j++ }
                j >= y.size || i < x.size && lcs[i + 1][j] >= lcs[i][j + 1] -> out += DiffLine(DiffKind.REMOVED, x[i++])
                else -> out += DiffLine(DiffKind.ADDED, y[j++])
            }
        }
        a.takeLast(tail).mapTo(out) { DiffLine(DiffKind.SAME, it) }
        return out
    }
}
