package app.anre.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsWalk
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.core.DayPart
import app.anre.core.Habit
import app.anre.core.HabitBook
import app.anre.core.HabitKind
import app.anre.core.Hero
import app.anre.core.HeroTrait
import app.anre.core.MeasureKind
import app.anre.data.Session
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.launch

private fun partLabel(p: DayPart) = when (p) { DayPart.MORNING -> R.string.habits_morning; DayPart.DAY -> R.string.habits_day; DayPart.EVENING -> R.string.habits_evening }
private fun traitLabel(t: HeroTrait) = when (t) {
    HeroTrait.STRENGTH -> R.string.trait_strength; HeroTrait.ENDURANCE -> R.string.trait_endurance; HeroTrait.AGILITY -> R.string.trait_agility
    HeroTrait.CARE -> R.string.trait_care; HeroTrait.WISDOM -> R.string.trait_wisdom
}
private fun measureLabel(m: MeasureKind) = when (m) {
    MeasureKind.WEIGHT -> R.string.measure_weight; MeasureKind.HEIGHT -> R.string.measure_height; MeasureKind.WAIST -> R.string.measure_waist
    MeasureKind.PULSE -> R.string.measure_pulse; MeasureKind.PUSHUPS -> R.string.measure_pushups
}
private fun rank(level: Int) = when {
    level < 3 -> R.string.hero_rank_1; level < 5 -> R.string.hero_rank_2; level < 8 -> R.string.hero_rank_3
    level < 12 -> R.string.hero_rank_4; level < 20 -> R.string.hero_rank_5; else -> R.string.hero_rank_6
}

@Composable
private fun habitName(h: Habit, b: HabitBook) = if (h.kind == HabitKind.STEPS) stringResource(R.string.habit_steps_goal, b.stepGoal) else h.name

@Composable
private fun rememberHero(b: HabitBook, sessions: List<Session>): Hero = remember(b, sessions) { Hero.of(b, sessions.stats().byDay.mapValues { (it.value / 60_000).toInt() }) }

/** Поздравление с новым уровнем — один раз, на том экране, где читатель его получил. */
@Composable
private fun LevelUp(b: HabitBook, hero: Hero) {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    LaunchedEffect(hero.level) {
        if (hero.level <= b.seenLevel) return@LaunchedEffect
        context.app.habits.edit { it.copy(seenLevel = maxOf(it.seenLevel, hero.level)) }
        context.app.scope.launch { snackbar.showSnackbar(context.getString(R.string.hero_level_up, hero.level, context.getString(rank(hero.level)))) }
    }
}

/** Уровень внутри ромба — того же, что стоит над книгой в знаке приложения. */
@Composable
private fun LevelRune(level: Int, color: Color, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.hero_level, level)
    Box(modifier.semantics(mergeDescendants = true) { contentDescription = label }, Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width; val h = size.height; val line = w * 0.045f
            fun rhomb(inset: Float) = Path().apply { moveTo(w / 2, inset); lineTo(w - inset, h / 2); lineTo(w / 2, h - inset); lineTo(inset, h / 2); close() }
            drawPath(rhomb(line), color, style = Stroke(line, join = StrokeJoin.Round))
            drawPath(rhomb(w * 0.14f), color.copy(alpha = 0.45f), style = Stroke(line * 0.5f, join = StrokeJoin.Round))
        }
        Text(level.toString(), color = color, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun HabitRow(h: Habit, b: HabitBook, day: LocalDate) {
    val app = LocalContext.current.app
    val done = b.done(h, day)
    val steps = b.stepsOn(day)
    Row(
        Modifier.fillMaxWidth().toggleable(done, role = Role.Checkbox) { app.habits.mark(h.id, it) }.padding(horizontal = 16.dp, vertical = 10.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Icon(if (done) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, null, tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            Text(habitName(h, b), color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            if (h.kind == HabitKind.BREAK) Hint(stringResource(R.string.habits_rest_hint))
            if (h.kind == HabitKind.STEPS && steps > 0) {
                LinearProgressIndicator({ (steps.toFloat() / b.stepGoal.coerceAtLeast(1)).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                Hint(stringResource(R.string.habit_steps_now, steps))
            }
        }
        Text(stringResource(R.string.habits_reward, Hero.reward(h.kind)), style = MaterialTheme.typography.labelMedium, color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun Panel(content: @Composable () -> Unit) =
    Surface(Modifier.fillMaxWidth().padding(horizontal = 20.dp), RoundedCornerShape(18.dp), MaterialTheme.colorScheme.surfaceContainer) { Column(Modifier.padding(vertical = 6.dp)) { content() } }

/** Блок на главной: герой одной строкой и то, что намечено на эту часть дня. */
@Composable
fun HabitsHome(b: HabitBook, sessions: List<Session>) {
    val nav = LocalNav.current
    val hero = rememberHero(b, sessions)
    LevelUp(b, hero)
    val now = ZonedDateTime.now()
    val day = HabitBook.heroDay(now)
    val part = b.partAt(now)
    Column {
        ShelfTitle(stringResource(R.string.habits)) { nav.open(Route.Habits) }
        Panel {
            Row(Modifier.fillMaxWidth().clickable { nav.open(Route.Habits) }.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                LevelRune(hero.level, MaterialTheme.colorScheme.primary, Modifier.size(48.dp))
                Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(rank(hero.level)), style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator({ hero.into.toFloat() / hero.span }, Modifier.fillMaxWidth())
                    Hint(stringResource(R.string.hero_xp, hero.into, hero.span))
                }
            }
            // Пропущенное раньше в этот же день остаётся на виду, пока его не сделали.
            val rows = DayPart.entries.filter { it <= part }.flatMap { p -> if (p == part) b.of(p) else b.left(p, day) }
            rows.forEach { HabitRow(it, b, day) }
            if (rows.isEmpty()) Hint(stringResource(R.string.habits_part_done), Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
        }
    }
}

@Composable
fun HabitsScreen() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    val book by app.habits.book.collectAsState(null)
    val sessions by app.dao.sessions().collectAsState(emptyList())
    LaunchedEffect(Unit) { app.wakeHabits() }
    Screen(stringResource(R.string.habits), nav::back, { IconAction(Icons.Default.Settings, R.string.settings_title) { nav.open(Route.Settings(SettingsPart.HABITS)) } }) { m ->
        val b = book ?: return@Screen
        if (!b.on) { Empty(stringResource(R.string.habits), stringResource(R.string.habits_on_hint), m) { TextButton({ nav.open(Route.Settings(SettingsPart.HABITS)) }) { Text(stringResource(R.string.turn_on)) } }; return@Screen }
        val hero = rememberHero(b, sessions)
        LevelUp(b, hero)
        val day = HabitBook.heroDay(ZonedDateTime.now())
        LazyColumn(m, contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
            item { HeroCard(b, hero, day) }
            item { Allowances(b) }
            DayPart.entries.forEach { p ->
                val own = b.of(p)
                if (own.isNotEmpty()) item { Section(stringResource(partLabel(p))); Panel { own.forEach { HabitRow(it, b, day) } } }
            }
            item { Section(stringResource(R.string.hero_traits)); Traits(hero) }
            item { Section(stringResource(R.string.hero_measures)); Measures(b, day) }
            item { Section(stringResource(R.string.habits_week)); Week(b, day) }
            item { HeroRunes(b, hero) }
        }
    }
}

@Composable
private fun HeroCard(b: HabitBook, hero: Hero, day: LocalDate) {
    val plain = LocalSettings.current.eink
    val ink = if (plain) Color.Black else Color(0xFFF4F0E8)
    val soft = if (plain) Color.Black else Color(0xFFC9C5CF)
    val gold = if (plain) Color.Black else Gold
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp).clip(RoundedCornerShape(24.dp))
            .then(if (plain) Modifier.border(1.dp, Color.Black, RoundedCornerShape(24.dp)) else Modifier.nightLandscape()),
    ) {
        Row(Modifier.padding(20.dp), Arrangement.spacedBy(18.dp), Alignment.CenterVertically) {
            LevelRune(hero.level, gold, Modifier.size(84.dp))
            Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.hero_level, hero.level).uppercase(), color = gold, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Text(stringResource(rank(hero.level)), color = ink, style = MaterialTheme.typography.headlineSmall)
                LinearProgressIndicator({ hero.into.toFloat() / hero.span }, Modifier.fillMaxWidth(), color = gold, trackColor = soft.copy(alpha = 0.35f))
                Text(stringResource(R.string.hero_xp, hero.into, hero.span), color = soft, style = MaterialTheme.typography.bodySmall)
                val streak = b.streak(day)
                if (streak > 0) Text(pluralStringResource(R.plurals.streak, streak, streak), color = soft, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun Traits(hero: Hero) = Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
    val top = HeroTrait.entries.maxOf { hero.traits[it] ?: 0 }.coerceAtLeast(1)
    HeroTrait.entries.forEach { t ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(traitLabel(t)), Modifier.weight(0.42f), style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator({ (hero.traits[t] ?: 0).toFloat() / top }, Modifier.weight(0.5f))
            Text(hero.traitLevel(t).toString(), Modifier.weight(0.08f), textAlign = TextAlign.End, color = MaterialTheme.colorScheme.primary, maxLines = 1, softWrap = false)
        }
    }
    Hint(stringResource(R.string.hero_traits_hint))
}

/** Число, как его набрал читатель: с запятой или точкой. Невозможные значения не принимаются. */
fun measureValue(k: MeasureKind, text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in k.range }
private fun measured(v: Double) = if (v == Math.rint(v)) v.toLong().toString() else "%.1f".format(v)
private val DAY_MONTH: DateTimeFormatter get() = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())

@Composable
private fun Measures(b: HabitBook, day: LocalDate) {
    val app = LocalContext.current.app
    var open by remember { mutableStateOf<MeasureKind?>(null) }
    Panel {
        MeasureKind.entries.forEach { k ->
            val last = b.latest(k)
            val first = b.measures.filter { it.kind == k }.minByOrNull { it.day }
            Row(Modifier.fillMaxWidth().clickable { open = k }.padding(horizontal = 16.dp, vertical = 11.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Text(stringResource(measureLabel(k)), Modifier.weight(1f))
                if (last != null && first != null && last.day != first.day) {
                    val d = last.value - first.value
                    Hint(stringResource(R.string.measure_change, (if (d > 0) "+" else "") + measured(d).replace('-', '−'), LocalDate.parse(first.day).format(DAY_MONTH)))
                }
                Text(last?.let { measured(it.value) } ?: "—", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
    Hint(stringResource(R.string.hero_measures_hint), Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
    open?.let { k ->
        var text by remember(k) { mutableStateOf(b.latest(k)?.let { measured(it.value) }.orEmpty()) }
        val value = measureValue(k, text)
        AlertDialog(
            { open = null }, title = { Text(stringResource(measureLabel(k))) },
            text = {
                OutlinedTextField(
                    text, { text = it }, singleLine = true, isError = text.isNotBlank() && value == null,
                    supportingText = { if (text.isNotBlank() && value == null) Text(stringResource(R.string.measure_bad)) },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                )
            },
            confirmButton = { TextButton({ value?.let { v -> app.habits.edit { it.measure(k, v, day) } }; open = null }, enabled = value != null) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton({ open = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Семь дней: строка на привычку, кружок на день. */
@Composable
private fun Week(b: HabitBook, today: LocalDate) {
    val days = (6L downTo 0L).map(today::minusDays)
    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("", Modifier.weight(1f))
            days.forEach { d -> Text(d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()), Modifier.size(22.dp, 16.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall, softWrap = false, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        b.active.forEach { h ->
            val name = habitName(h, b)
            val said = name + ": " + stringResource(R.string.rune_progress, days.count { b.done(h, it) }, 7)
            Row(Modifier.semantics(mergeDescendants = true) { contentDescription = said }, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                days.forEach { d ->
                    Box(Modifier.size(22.dp), Alignment.Center) {
                        val dot = Modifier.size(14.dp)
                        if (b.done(h, d)) Box(dot.background(MaterialTheme.colorScheme.primary, CircleShape)) else Box(dot.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))
                    }
                }
            }
        }
    }
}

/**
 * Руны героя. Старший футарк целиком отдан чтению, поэтому здесь знаки, которые к нему добавили англосаксы.
 * [lines] — отрезки x1,y1,x2,y2 на поле 10×14.
 */
enum class HeroRune(val title: Int, val task: Int, val goal: Int, vararg val lines: Int) {
    OS(R.string.hrune_os, R.string.hrune_os_task, 1, 2, 0, 2, 14, 2, 0, 6, 3, 6, 3, 9, 1, 2, 5, 6, 8, 6, 8, 9, 6),
    AC(R.string.hrune_ac, R.string.hrune_ac_task, 1, 2, 0, 2, 14, 2, 0, 6, 3, 6, 3, 9, 1, 2, 5, 8, 9),
    YR(R.string.hrune_yr, R.string.hrune_yr_task, 7, 2, 0, 2, 14, 2, 0, 8, 5, 8, 5, 8, 14, 5, 7, 5, 14),
    IOR(R.string.hrune_ior, R.string.hrune_ior_task, 10, 5, 0, 5, 14, 1, 3, 9, 11, 9, 3, 1, 11),
    CWEORTH(R.string.hrune_cweorth, R.string.hrune_cweorth_task, 4, 5, 0, 5, 14, 5, 5, 2, 9, 2, 9, 0, 6, 5, 5, 8, 9, 8, 9, 10, 6),
    CALC(R.string.hrune_calc, R.string.hrune_calc_task, 100, 5, 0, 5, 14, 5, 8, 1, 13, 5, 8, 9, 13),
    STAN(R.string.hrune_stan, R.string.hrune_stan_task, 30, 1, 0, 1, 14, 9, 0, 9, 14, 1, 0, 5, 4, 5, 4, 9, 0, 1, 14, 5, 10, 5, 10, 9, 14),
    EAR(R.string.hrune_ear, R.string.hrune_ear_task, 100_000, 5, 5, 5, 14, 5, 5, 3, 1, 3, 1, 0, 6, 5, 5, 7, 1, 7, 1, 10, 6),
    GAR(R.string.hrune_gar, R.string.hrune_gar_task, 10, 1, 1, 9, 13, 9, 1, 1, 13, 5, 3, 8, 7, 8, 7, 5, 11, 5, 11, 2, 7, 2, 7, 5, 3),
}

fun heroRuneProgress(b: HabitBook, hero: Hero): Map<HeroRune, Int> {
    val walks = b.habits.filter { it.kind == HabitKind.STEPS }.map { it.id }.toSet()
    val marks = b.marks.values.sumOf { it.size }
    val best = b.bestStreak()
    return HeroRune.entries.associateWith {
        when (it) {
            HeroRune.AC, HeroRune.CALC -> marks
            HeroRune.OS -> b.whole.size
            HeroRune.YR, HeroRune.STAN -> best
            HeroRune.IOR -> b.marks.values.count { ids -> ids.any(walks::contains) }
            HeroRune.CWEORTH -> b.measures.map { m -> m.day }.distinct().size
            HeroRune.EAR -> b.steps.values.sum()
            HeroRune.GAR -> hero.level
        }
    }
}

@Composable
private fun HeroRunes(b: HabitBook, hero: Hero) {
    val got = remember(b, hero) { heroRuneProgress(b, hero) }
    var open by remember { mutableStateOf<HeroRune?>(null) }
    Section(stringResource(R.string.hero_runes, got.count { (r, n) -> n >= r.goal }, HeroRune.entries.size))
    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        HeroRune.entries.chunked(3).forEach { row ->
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
private fun Glyph(r: HeroRune, on: Boolean) {
    val color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
    Canvas(Modifier.size(30.dp, 42.dp)) {
        val u = size.width / 10
        for (i in r.lines.indices step 4) drawLine(color, Offset(r.lines[i] * u, r.lines[i + 1] * u), Offset(r.lines[i + 2] * u, r.lines[i + 3] * u), 1.1f * u, StrokeCap.Round)
    }
}

private fun openAppSettings(c: Context) { runCatching { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${c.packageName}".toUri())) } }

private fun wanted(b: HabitBook, c: Context): Array<String> = listOfNotNull(
    Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 && b.remind },
    Manifest.permission.ACTIVITY_RECOGNITION.takeIf { Build.VERSION.SDK_INT >= 29 && b.needsSteps && c.app.habits.hasCounter },
).toTypedArray()

/** Чего не хватает, чтобы всё работало. Когда всё разрешено, здесь пусто. */
@SuppressLint("InlinedApi")
@Composable
private fun Allowances(b: HabitBook) {
    val context = LocalContext.current
    val app = context.app
    var asked by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        asked++
        // После двух отказов система больше не спрашивает: остаются только её настройки.
        if (ok) app.wakeHabits() else openAppSettings(context)
    }
    val notes = remember(asked, b) { context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() }
    val steps = remember(asked, b) { app.habits.stepsAllowed() }
    if (b.remind && !notes) ActionRow(stringResource(R.string.habits_allow_notes), stringResource(R.string.habits_allow_notes_hint), Icons.Default.NotificationsOff) {
        if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else openAppSettings(context)
    }
    if (b.needsSteps && app.habits.hasCounter && !steps) ActionRow(stringResource(R.string.habits_allow_steps), stringResource(R.string.habits_allow_steps_hint), Icons.Default.DirectionsWalk) { ask.launch(Manifest.permission.ACTIVITY_RECOGNITION) }
}

private fun clock(m: Int) = "%02d:%02d".format(m / 60, m % 60)

/** Раздел «Привычки» в «Опциях». */
@Composable
fun HabitSettings() {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val book by app.habits.book.collectAsState(null)
    val b = book ?: HabitBook()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { app.wakeHabits() }
    fun set(f: (HabitBook) -> HabitBook) = app.habits.edit(f)
    SwitchRow(stringResource(R.string.habits_on), b.on, stringResource(R.string.habits_on_hint)) { on ->
        app.habits.turn(on)
        if (on) wanted(if (b.habits.isEmpty()) b.copy(habits = app.habits.preset()) else b, context).let { if (it.isEmpty()) app.wakeHabits() else ask.launch(it) }
    }
    if (!b.on) return
    ActionRow(stringResource(R.string.habits_stats_hint)) { nav.open(Route.Habits) }
    Allowances(b)
    if (b.needsSteps && !app.habits.hasCounter) Hint(stringResource(R.string.habits_no_counter), Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
    SwitchRow(stringResource(R.string.habits_remind), b.remind) { v -> set { it.copy(remind = v) } }
    @Composable fun Time(title: Int, value: Int, range: IntRange, change: (HabitBook, Int) -> HabitBook) =
        SliderRow(stringResource(title), value.toFloat(), range.first.toFloat()..range.last.toFloat(), clock(value)) { v -> set { change(it, Math.round(v / 15) * 15) } }
    if (b.remind) {
        Time(R.string.habits_morning_at, b.morningAt, 300..720) { x, v -> x.copy(morningAt = v) }
        Time(R.string.habits_evening_at, b.eveningAt, 1020..1425) { x, v -> x.copy(eveningAt = v) }
        if (b.active.any { it.kind == HabitKind.BREAK }) SliderRow(stringResource(R.string.habits_sit), b.sitMinutes.toFloat(), 30f..180f, duration(b.sitMinutes)) { v -> set { it.copy(sitMinutes = Math.round(v / 15) * 15) } }
    }
    Time(R.string.habits_day_from, b.dayFrom, 540..840) { x, v -> x.copy(dayFrom = v) }
    Time(R.string.habits_day_to, b.dayTo, 900..1260) { x, v -> x.copy(dayTo = v) }
    if (b.active.any { it.kind == HabitKind.STEPS }) SliderRow(stringResource(R.string.habits_step_goal), b.stepGoal.toFloat(), 1000f..20000f, b.stepGoal.toString()) { v -> set { it.copy(stepGoal = Math.round(v / 500) * 500) } }
    val free = remember { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
    if (!free) ActionRow(stringResource(R.string.habits_battery), stringResource(R.string.habits_battery_hint), Icons.Default.BatteryAlert) {
        runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    var editing by remember { mutableStateOf<Habit?>(null) }
    Section(stringResource(R.string.habits_list)) { IconAction(Icons.Default.Add, R.string.habits_add) { editing = Habit(UUID.randomUUID().toString(), "", DayPart.MORNING) } }
    DayPart.entries.forEach { p -> b.of(p).forEach { h -> ActionRow(habitName(h, b), stringResource(partLabel(p)) + " · " + stringResource(traitLabel(h.trait))) { editing = h } } }
    if (b.habits.any { h -> h.gone && app.habits.preset().any { it.id == h.id } }) TextButton({
        val ids = app.habits.preset().map { it.id }
        set { x -> x.copy(habits = x.habits.map { if (it.id in ids) it.copy(gone = false) else it }).weigh(HabitBook.heroDay(ZonedDateTime.now())) }
    }, Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.habits_restore)) }
    editing?.let { h ->
        HabitDialog(h, exists = b.habits.any { it.id == h.id }, { editing = null }) { n ->
            set { x -> x.copy(habits = if (x.habits.any { it.id == n.id }) x.habits.map { if (it.id == n.id) n else it } else x.habits + n).weigh(HabitBook.heroDay(ZonedDateTime.now())) }
        }
    }
}

@Composable
private fun HabitDialog(h: Habit, exists: Boolean, onClose: () -> Unit, onSave: (Habit) -> Unit) {
    var name by remember { mutableStateOf(h.name) }
    var part by remember { mutableStateOf(h.part) }
    var trait by remember { mutableStateOf(h.trait) }
    AlertDialog(
        onClose, title = { Text(stringResource(if (exists) R.string.habits else R.string.habits_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                // У шагов имя складывается из нормы, а разминка живёт только днём.
                if (h.kind != HabitKind.STEPS) OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.title)) }, singleLine = true)
                if (h.kind != HabitKind.BREAK) { Hint(stringResource(R.string.habits_part)); Choice(DayPart.entries, { it == part }, { stringResource(partLabel(it)) }) { part = it } }
                Hint(stringResource(R.string.habits_trait)); Choice(HeroTrait.entries - HeroTrait.WISDOM, { it == trait }, { stringResource(traitLabel(it)) }) { trait = it }
            }
        },
        confirmButton = { TextButton({ onSave(h.copy(name = name.trim(), part = part, trait = trait)); onClose() }, enabled = h.kind == HabitKind.STEPS || name.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton({ if (exists) onSave(h.copy(gone = true)); onClose() }) { Text(stringResource(if (exists) R.string.delete else R.string.cancel)) } },
    )
}
