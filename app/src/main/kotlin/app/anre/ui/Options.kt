package app.anre.ui

import android.os.Build
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.ui.graphics.vector.ImageVector
import app.anre.R

/** Разделы «Опций» в том порядке, в каком они стоят на экране. */
enum class SettingsPart(val title: Int, val hint: Int, val icon: ImageVector) {
    LOOK(R.string.appearance, R.string.part_look, Icons.Default.Palette),
    READING(R.string.reading, R.string.part_reading, Icons.AutoMirrored.Filled.MenuBook),
    HABITS(R.string.habits, R.string.part_habits, Icons.Default.TaskAlt),
    CONTROLS(R.string.controls, R.string.part_controls, Icons.Default.TouchApp),
    VOICE(R.string.part_voice_title, R.string.part_voice, Icons.Default.Headphones),
    BOOKS(R.string.part_books_title, R.string.part_books, Icons.Default.Folder),
    NETWORK(R.string.network, R.string.part_network, Icons.Default.Wifi),
    BACKUP(R.string.part_backup_title, R.string.part_backup, Icons.Default.Backup),
    PRIVACY(R.string.privacy, R.string.part_privacy, Icons.Default.Lock),
    UPDATES(R.string.updates_title, R.string.part_updates, Icons.Default.SystemUpdate),
}

/** Настройка, которую можно найти поиском. [target] — строка раздела, к которой прокрутить; null — просто открыть раздел. */
class Option(val part: SettingsPart, val title: Int, val hint: Int? = null, val target: Int? = title)

/** Сюда попадает только то, что в разделе есть всегда, а не появляется после другого переключателя. */
val OPTIONS: List<Option> = buildList {
    fun MutableList<Option>.all(part: SettingsPart, vararg titles: Int) = titles.forEach { add(Option(part, it)) }
    with(SettingsPart.LOOK) {
        listOf(R.string.font, R.string.font_size, R.string.font_weight, R.string.line_height, R.string.paragraph_spacing, R.string.margins, R.string.colors, R.string.theme_order, R.string.justify, R.string.hyphens)
            .forEach { add(Option(this, it, target = R.string.page_style)) }
        add(Option(this, R.string.page_style, R.string.page_style_hint))
        add(Option(this, R.string.eink, R.string.eink_hint)); add(Option(this, R.string.cover_colors, R.string.cover_colors_hint))
        all(this, R.string.schedule, R.string.evening_mode, R.string.night_theme)
        if (Build.VERSION.SDK_INT >= 33) add(Option(this, R.string.app_language, R.string.app_language_hint))
    }
    with(SettingsPart.READING) {
        add(Option(this, R.string.mode_pages, target = null)); add(Option(this, R.string.mode_scroll, target = null))
        all(this, R.string.turn_animation, R.string.two_pages, R.string.focus_paragraph, R.string.keep_screen, R.string.orientation, R.string.own_brightness, R.string.extra_dim, R.string.status_line)
        add(Option(this, R.string.recap_setting, R.string.recap_setting_hint))
    }
    add(Option(SettingsPart.HABITS, R.string.habits_on, R.string.habits_on_hint))
    all(SettingsPart.CONTROLS, R.string.volume_keys, R.string.swipe_brightness, R.string.swipe_font, R.string.double_tap)
    with(SettingsPart.VOICE) {
        all(this, R.string.tts_voice, R.string.speed, R.string.pitch, R.string.pause_between)
        add(Option(this, R.string.tts_roles, R.string.tts_roles_hint)); add(Option(this, R.string.dictionaries, R.string.dictionaries_hint)); add(Option(this, R.string.word_dictionaries, R.string.word_dictionaries_short))
    }
    with(SettingsPart.BOOKS) {
        add(Option(this, R.string.add_whole_folder, target = R.string.folders)); add(Option(this, R.string.cloud_add, target = R.string.folders))
        add(Option(this, R.string.keep_copies, R.string.keep_copies_hint)); add(Option(this, R.string.auto_fandom, R.string.auto_fandom_hint)); add(Option(this, R.string.fandoms, R.string.fandoms_hint))
        all(this, R.string.moon_title)
    }
    with(SettingsPart.NETWORK) { add(Option(this, R.string.allow_network, R.string.network_hint)); add(Option(this, R.string.background_checks, R.string.background_hint)); add(Option(this, R.string.author_today_tab, R.string.author_today_tab_hint)); add(Option(this, R.string.sites_forget, R.string.sites_forget_hint)) }
    with(SettingsPart.BACKUP) {
        add(Option(this, R.string.auto_backup, R.string.auto_backup_hint)); add(Option(this, R.string.backup_full, R.string.backup_full_hint)); add(Option(this, R.string.backup_marks, R.string.backup_marks_hint))
        add(Option(this, R.string.restore, R.string.restore_hint)); add(Option(this, R.string.sync, R.string.sync_hint)); add(Option(this, R.string.lan_devices, R.string.lan_devices_hint))
    }
    with(SettingsPart.PRIVACY) {
        add(Option(this, R.string.lock_library, R.string.lock_hint)); add(Option(this, R.string.keep_stats, R.string.keep_stats_hint))
        all(this, R.string.clear_stats, R.string.goal_minutes, R.string.goal_books)
    }
    with(SettingsPart.UPDATES) {
        add(Option(this, R.string.auto_update, R.string.auto_update_hint)); add(Option(this, R.string.beta_updates, R.string.beta_updates_hint)); all(this, R.string.update_folder)
    }
}

private fun plain(s: String) = s.lowercase().replace('ё', 'е')

/** Короткая основа слова: «шрифты» находят «Шрифт», а «цель» — «цели». */
private fun stem(w: String) = when { w.length > 4 -> w.take(maxOf(4, w.length - 2)); w.length == 4 -> w.take(3); else -> w }

/** Сначала то, что совпало в названии, потом в пояснении. Описание раздела помогает, только если больше ничего не нашлось. */
fun findOptions(query: String, text: (Int) -> String): List<Option> {
    val words = plain(query).split(' ', ',', '-').filter { it.isNotEmpty() }.map(::stem)
    if (words.isEmpty()) return emptyList()
    val ranked = OPTIONS.mapNotNull { o ->
        val title = plain(text(o.title))
        val near = title + " " + o.hint?.let { plain(text(it)) }.orEmpty() + " " + plain(text(o.part.title))
        val far = near + " " + plain(text(o.part.hint))
        when { words.all { it in title } -> o to 0; words.all { it in near } -> o to 1; words.all { it in far } -> o to 2; else -> null }
    }.sortedBy { it.second }
    return ranked.filter { it.second < 2 }.ifEmpty { ranked }.map { it.first }
}
