package app.anre.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.anre.R
import app.anre.data.Book
import app.anre.data.BookStatus
import app.anre.data.Session
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Все 24 знака старшего футарка по порядку — награды за чтение. [lines] — отрезки x1,y1,x2,y2 на поле 10×14. */
enum class RuneAward(val title: Int, val task: Int, val goal: Int, vararg val lines: Int) {
    FEHU(R.string.rune_fehu, R.string.rune_fehu_task, 1, 3, 0, 3, 14, 3, 6, 8, 2, 3, 10, 8, 6),
    URUZ(R.string.rune_uruz, R.string.rune_uruz_task, 10, 2, 0, 2, 14, 2, 0, 8, 5, 8, 5, 8, 14),
    THURISAZ(R.string.rune_thurisaz, R.string.rune_thurisaz_task, 1, 3, 0, 3, 14, 3, 3, 8, 7, 8, 7, 3, 11),
    ANSUZ(R.string.rune_ansuz, R.string.rune_ansuz_task, 5, 3, 0, 3, 14, 3, 0, 8, 4, 3, 5, 8, 9),
    RAIDHO(R.string.rune_raidho, R.string.rune_raidho_task, 7, 2, 0, 2, 14, 2, 0, 8, 3, 8, 3, 2, 7, 2, 7, 8, 14),
    KENAZ(R.string.rune_kenaz, R.string.rune_kenaz_task, 10, 7, 2, 3, 7, 3, 7, 7, 12),
    GEBO(R.string.rune_gebo, R.string.rune_gebo_task, 10, 1, 1, 9, 13, 9, 1, 1, 13),
    WUNJO(R.string.rune_wunjo, R.string.rune_wunjo_task, 3, 3, 0, 3, 14, 3, 0, 8, 3, 8, 3, 3, 7),
    HAGALAZ(R.string.rune_hagalaz, R.string.rune_hagalaz_task, 100, 2, 0, 2, 14, 8, 0, 8, 14, 2, 5, 8, 9),
    NAUTHIZ(R.string.rune_nauthiz, R.string.rune_nauthiz_task, 1, 5, 0, 5, 14, 2, 5, 8, 9),
    ISA(R.string.rune_isa, R.string.rune_isa_task, 30, 5, 0, 5, 14),
    JERA(R.string.rune_jera, R.string.rune_jera_task, 12, 5, 2, 2, 5, 2, 5, 5, 8, 5, 6, 8, 9, 8, 9, 5, 12),
    EIHWAZ(R.string.rune_eihwaz, R.string.rune_eihwaz_task, 1_000_000, 5, 0, 5, 14, 5, 0, 8, 3, 5, 14, 2, 11),
    PERTHRO(R.string.rune_perthro, R.string.rune_perthro_task, 5, 2, 0, 2, 14, 2, 0, 5, 3, 5, 3, 8, 0, 2, 14, 5, 11, 5, 11, 8, 14),
    ALGIZ(R.string.rune_algiz, R.string.rune_algiz_task, 10, 5, 0, 5, 14, 5, 6, 1, 1, 5, 6, 9, 1),
    SOWILO(R.string.rune_sowilo, R.string.rune_sowilo_task, 5, 7, 0, 3, 5, 3, 5, 7, 9, 7, 9, 3, 14),
    TIWAZ(R.string.rune_tiwaz, R.string.rune_tiwaz_task, 50, 5, 0, 5, 14, 5, 0, 1, 4, 5, 0, 9, 4),
    BERKANO(R.string.rune_berkano, R.string.rune_berkano_task, 1, 2, 0, 2, 14, 2, 0, 8, 3, 8, 3, 2, 7, 2, 7, 8, 11, 8, 11, 2, 14),
    EHWAZ(R.string.rune_ehwaz, R.string.rune_ehwaz_task, 3, 1, 0, 1, 14, 9, 0, 9, 14, 1, 0, 5, 4, 5, 4, 9, 0),
    MANNAZ(R.string.rune_mannaz, R.string.rune_mannaz_task, 25, 1, 0, 1, 14, 9, 0, 9, 14, 1, 0, 9, 6, 9, 0, 1, 6),
    LAGUZ(R.string.rune_laguz, R.string.rune_laguz_task, 1, 3, 0, 3, 14, 3, 0, 8, 4),
    INGWAZ(R.string.rune_ingwaz, R.string.rune_ingwaz_task, 20, 5, 3, 9, 7, 9, 7, 5, 11, 5, 11, 1, 7, 1, 7, 5, 3),
    DAGAZ(R.string.rune_dagaz, R.string.rune_dagaz_task, 3, 1, 1, 1, 13, 9, 1, 9, 13, 1, 1, 9, 13, 9, 1, 1, 13),
    OTHALA(R.string.rune_othala, R.string.rune_othala_task, 1000, 5, 0, 1, 5, 5, 0, 9, 5, 1, 5, 9, 14, 9, 5, 1, 14),
}

/** Счётчики, которых нет в книгах и сеансах. [people] — герои, открытые в «Кто есть кто». */
data class RuneCounts(val notes: Int = 0, val words: Int = 0, val heard: Int = 0, val people: Int = 0)

/** Через сколько дней перерыва возвращение к книге считается возвращением. */
private const val AWAY_DAYS = 30L

/** Сколько уже сделано для каждой руны. Считается заново по истории; отдельно хранятся только открытые герои. */
fun runeProgress(books: List<Book>, sessions: List<Session>, counts: RuneCounts, zone: ZoneId = ZoneId.systemDefault()): Map<RuneAward, Int> {
    val own = books.filter { !it.isDocument }
    val done = own.filter { it.status == BookStatus.FINISHED || it.timesRead > 0 }
    val times = sessions.map { Instant.ofEpochMilli(it.start).atZone(zone) to it }
    val days = times.filter { it.second.durationMs >= 60_000 }.map { it.first.toLocalDate() }.toSet()
    var best = 0
    for (d in days) if (d.minusDays(1) !in days) { var n = 1; while (d.plusDays(n.toLong()) in days) n++; best = maxOf(best, n) }
    return RuneAward.entries.associateWith { r ->
        when (r) {
            RuneAward.FEHU -> done.size
            RuneAward.URUZ -> done.size
            RuneAward.THURISAZ -> done.count { it.words >= 150_000 }
            RuneAward.ANSUZ -> done.flatMap { LibraryFilter.parts(it.fandom) }.distinct().size
            RuneAward.RAIDHO -> best
            RuneAward.KENAZ -> times.count { (t, s) -> t.hour < 5 && s.durationMs >= 600_000 }
            RuneAward.GEBO -> counts.notes
            RuneAward.WUNJO -> own.count { it.rating == 5 }
            RuneAward.HAGALAZ -> (sessions.sumOf { it.durationMs } / 3_600_000).toInt()
            RuneAward.NAUTHIZ -> sessions.groupBy { it.bookId }.values.count { own ->
                own.sortedBy { it.start }.zipWithNext().any { (a, b) -> b.start - a.start - a.durationMs >= TimeUnit.DAYS.toMillis(AWAY_DAYS) }
            }
            RuneAward.ISA -> best
            RuneAward.JERA -> done.mapNotNull { it.finishedAt }.groupingBy { Instant.ofEpochMilli(it).atZone(zone).year }.eachCount().values.maxOrNull() ?: 0
            RuneAward.EIHWAZ -> sessions.sumOf { it.words.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            RuneAward.PERTHRO -> done.flatMap { LibraryFilter.parts(it.genre) }.distinctBy { it.lowercase() }.size
            RuneAward.ALGIZ -> own.count { it.favorite }
            RuneAward.SOWILO -> times.count { (t, s) -> t.hour in 5..7 && s.durationMs >= 600_000 }
            RuneAward.TIWAZ -> done.size
            RuneAward.BERKANO -> own.count { it.timesRead > 1 }
            RuneAward.EHWAZ -> done.filter { it.series.isNotBlank() }.groupingBy { it.series.trim().lowercase() }.eachCount().values.maxOrNull() ?: 0
            RuneAward.MANNAZ -> counts.people
            RuneAward.LAGUZ -> counts.heard
            RuneAward.INGWAZ -> counts.words
            RuneAward.DAGAZ -> ((times.groupBy({ it.first.toLocalDate() }, { it.second.durationMs }).values.maxOfOrNull { it.sum() } ?: 0) / 3_600_000).toInt()
            // Вся библиотека, как и раньше: открытая руна не должна погаснуть оттого, что часть файлов ушла в документы.
            RuneAward.OTHALA -> books.size
        }
    }
}

@Composable
fun RuneCollection(books: List<Book>, sessions: List<Session>, counts: RuneCounts) {
    val got = remember(books, sessions, counts) { runeProgress(books, sessions, counts) }
    var open by remember { mutableStateOf<RuneAward?>(null) }
    val lit = got.count { (r, n) -> n >= r.goal }
    Section(stringResource(R.string.runes_title, lit, RuneAward.entries.size))
    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        RuneAward.entries.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { r ->
                    val on = got.getValue(r) >= r.goal
                    Surface(Modifier.weight(1f), RoundedCornerShape(14.dp), if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.clickable { open = r }.padding(vertical = 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                            Glyph(r, on)
                            Text(stringResource(r.title), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
    open?.let { r ->
        AlertDialog(
            { open = null }, title = { Text(stringResource(r.title), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }, icon = { Glyph(r, got.getValue(r) >= r.goal) },
            text = { Column { Text(stringResource(r.task)); Hint(stringResource(R.string.rune_progress, minOf(got.getValue(r), r.goal), r.goal), Modifier.padding(top = 8.dp)) } },
            confirmButton = { TextButton({ open = null }) { Text(stringResource(R.string.close)) } },
        )
    }
}

@Composable
private fun Glyph(r: RuneAward, on: Boolean) {
    val color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
    Canvas(Modifier.size(30.dp, 42.dp)) {
        val u = size.width / 10
        for (i in r.lines.indices step 4) drawLine(color, Offset(r.lines[i] * u, r.lines[i + 1] * u), Offset(r.lines[i + 2] * u, r.lines[i + 3] * u), 1.1f * u, StrokeCap.Round)
    }
}
