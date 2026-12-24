package app.anre.core

import kotlin.math.ln

enum class TasteField(val weight: Double) { PAIRING(5.0), AUTHOR(4.0), FANDOM(2.5), TAG(1.5), CHARACTER(1.2), GENRE(1.0) }

/** То, по чему книги похожи друг на друга. Списки — через запятую, как они лежат в библиотеке. */
class Traits(
    val id: String, val title: String,
    author: String = "", fandom: String = "", pairing: String = "", characters: String = "", tags: String = "", genre: String = "",
) {
    val features: Map<Pair<TasteField, String>, String> = buildMap {
        fun add(f: TasteField, s: String) = s.split(',', ';').map { it.trim() }.filter { it.length > 1 }.forEach { putIfAbsent(f to key(f, it), it) }
        add(TasteField.AUTHOR, author); add(TasteField.FANDOM, fandom); add(TasteField.PAIRING, pairing)
        add(TasteField.CHARACTER, characters); add(TasteField.TAG, tags); add(TasteField.GENRE, genre)
    }

    /** «Шерлок/Джон» и «Джон/Шерлок» — один и тот же пейринг. */
    private fun key(f: TasteField, s: String) = s.lowercase().replace('ё', 'е').let { if (f == TasteField.PAIRING) it.split('/').map(String::trim).sorted().joinToString("/") else it }
}

/** Почему книга в подборке: признак и прочитанная книга, в которой он тоже есть. */
data class Suggestion(val id: String, val field: TasteField, val value: String, val because: String, val score: Double)

/** Подбирает непрочитанное по тому, что понравилось. Всё считается на телефоне. */
object Taste {
    /** [read] — прочитанное с оценкой от −1 (не понравилось) до 2 (любимое). */
    fun suggest(read: List<Pair<Traits, Double>>, unread: List<Traits>, limit: Int): List<Suggestion> {
        if (read.none { it.second > 0 }) return emptyList()
        class Known(var sum: Double, var best: Double, var title: String)
        val liked = HashMap<Pair<TasteField, String>, Known>()
        for ((t, w) in read) for (f in t.features.keys) {
            val k = liked.getOrPut(f) { Known(0.0, -9.0, "") }
            k.sum += w
            if (w > k.best) { k.best = w; k.title = t.title }
        }
        // «Жанр: роман» есть у половины полки и ни о чём не говорит, а редкая метка — говорит.
        val common = HashMap<Pair<TasteField, String>, Int>()
        for (t in unread) for (f in t.features.keys) common.merge(f, 1, Int::plus)
        val total = unread.size + 1.0
        val all = unread.mapNotNull { t ->
            var score = 0.0
            var top: Pair<TasteField, String>? = null
            var most = 0.0
            for (f in t.features.keys) {
                val k = liked[f] ?: continue
                val rare = 0.3 + ln(total / common.getValue(f)) / ln(total + 1)
                val part = k.sum / (kotlin.math.abs(k.sum) + 1.0) * f.first.weight * rare
                score += part
                if (part > most && k.best > 0) { most = part; top = f }
            }
            val f = top ?: return@mapNotNull null
            if (score <= 0.4) null else Suggestion(t.id, f.first, t.features.getValue(f), liked.getValue(f).title, score)
        }.sortedWith(compareByDescending<Suggestion> { it.score }.thenBy { it.id })
        // Не больше трёх книг по одной причине, пока есть другие.
        val out = LinkedHashSet<Suggestion>()
        val times = HashMap<Pair<TasteField, String>, Int>()
        for (s in all) if (out.size < limit && times.merge(s.field to s.value.lowercase(), 1, Int::plus)!! <= 3) out += s
        for (s in all) if (out.size < limit) out += s
        return out.toList()
    }
}
