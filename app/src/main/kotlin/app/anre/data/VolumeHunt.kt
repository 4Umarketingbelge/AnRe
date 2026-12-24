package app.anre.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.anre.core.Feed
import app.anre.core.FeedEntry
import app.anre.core.FeedParser
import app.anre.core.Volumes
import java.util.PriorityQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Находка в каталоге и то, насколько она похожа на нужный том. */
data class Found(val entry: FeedEntry, val score: Int, val source: String) { val sure get() = score >= Volumes.SURE }

/**
 * Поиск недостающего тома по каталогам читателя. Каталоги устроены по-разному: где-то поиск сразу даёт книги,
 * где-то сперва авторов и серии. Поэтому идём по самым многообещающим разделам, но не больше [BUDGET] страниц на каталог.
 */
class VolumeHunt(val series: String, val author: String, val volume: Int, private val have: Set<String>, private val load: suspend (String) -> Feed, private val template: suspend (String) -> String?) {
    val found = mutableStateListOf<Found>()
    var running by mutableStateOf(false)
        private set
    /** Сколько каталогов не ответило и почему не ответил последний. */
    var failed by mutableIntStateOf(0)
        private set
    var problem by mutableStateOf<Exception?>(null)
        private set
    var done by mutableStateOf(false)
        private set
    private val templates = HashSet<String>()

    fun start(scope: CoroutineScope, feeds: List<FeedSource>) {
        if (running) return
        running = true; done = false; failed = 0; problem = null; found.clear(); templates.clear()
        scope.launch { try { run(feeds) } finally { running = false; done = true } }
    }

    internal suspend fun run(feeds: List<FeedSource>) = coroutineScope {
        val gate = Semaphore(3)
        feeds.map { f ->
            async {
                gate.withPermit {
                    try {
                        withTimeoutOrNull(90_000) { search(f) } ?: throw java.net.SocketTimeoutException(f.url)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed++; problem = e
                    }
                }
            }
        }.awaitAll()
    }

    private class Step(val url: String, val depth: Int, val worth: Int, val within: Boolean)

    private suspend fun search(source: FeedSource) {
        val first = load(source.url)
        val t = first.search ?: first.searchInfo?.let { template(it) }
        val queue = PriorityQueue<Step>(compareByDescending<Step> { it.worth }.thenBy { it.depth })
        val visited = hashSetOf(source.url)
        fun add(url: String, depth: Int, worth: Int, within: Boolean) { if (visited.add(url)) queue += Step(url, depth, worth, within) }
        if (t != null) {
            // Два закреплённых раздела одного сайта ищут одинаково: второй раз его не спрашиваем.
            if (!templates.add(t)) return
            add(FeedParser.searchUrl(t, series), 1, 80, false)
            surname()?.let { add(FeedParser.searchUrl(t, it), 1, 60, false) }
        } else look(first, Step(source.url, 0, 0, false), source, ::add)
        var left = BUDGET
        while (queue.isNotEmpty() && left-- > 0) {
            val s = queue.remove()
            // Одна закрытая страница не отменяет поиска по остальным.
            val feed = try { load(s.url) } catch (e: java.io.IOException) { if (s.depth == 1 && queue.isEmpty() && found.none { it.source == source.title }) throw e; continue }
            if (look(feed, s, source, ::add)) return
            feed.next?.let { add(it, s.depth, s.worth - 1, s.within) }
        }
    }

    /** true — нужный том найден. */
    private fun look(feed: Feed, at: Step, source: FeedSource, add: (String, Int, Int, Boolean) -> Unit): Boolean {
        for (e in feed.entries) {
            val go = e.navigation
            if (e.isBook) {
                val score = Volumes.score(e, series, author, volume, at.within)
                if (score < Volumes.ENOUGH || e.title.trim().lowercase() in have) continue
                if (found.any { it.entry.id == e.id && it.entry.title == e.title }) continue
                val f = Found(e, score, source.title)
                found.add(found.indexOfFirst { it.score < score }.let { if (it < 0) found.size else it }, f)
                if (found.size > 60) found.removeAt(found.lastIndex)
            } else if (go != null && at.depth < 5) {
                val w = Volumes.worth(e.title, series, author)
                if (w > 0) add(go.url, at.depth + 1, w, at.within || w >= 90)
            }
        }
        return found.any { it.sure && it.source == source.title }
    }

    /** «Анна Рунина», «Рунина Анна» и «Рунина А. В.» — ищем по самому длинному слову первого автора. */
    private fun surname() = author.substringBefore(',').split(' ').map { it.trim('.', ' ') }.filter { it.length > 2 }.let { w -> w.lastOrNull()?.takeIf { it.length > 3 } ?: w.maxByOrNull { it.length } }

    companion object { const val BUDGET = 16 }
}
