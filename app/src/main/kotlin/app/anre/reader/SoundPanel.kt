package app.anre.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.anre.R
import app.anre.app
import app.anre.core.Ambience
import app.anre.tts.SoundService
import app.anre.tts.label
import app.anre.ui.Hint
import app.anre.ui.LocalSettings
import app.anre.ui.Section
import app.anre.ui.SliderRow
import app.anre.ui.clock
import kotlinx.coroutines.delay

/** Дождь, камин, лес: выбор, громкость и таймер. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoundPanel() {
    val context = LocalContext.current
    val app = context.app
    val s = LocalSettings.current
    val now by SoundService.state.collectAsState()
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(now?.sleepAt) { while (now?.sleepAt != null) { tick = System.currentTimeMillis(); delay(1000) } }
    Section(stringResource(R.string.sounds))
    FlowRow(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        Ambience.entries.forEach { a -> FilterChip(now?.sound == a, { if (now?.sound == a) SoundService.stop(context) else SoundService.play(context, a, s.soundVolume) }, { Text(stringResource(a.label())) }) }
    }
    SliderRow(stringResource(R.string.sound_volume), s.soundVolume, 0.05f..1f, (s.soundVolume * 100).toInt().toString() + "%", live = true) { v -> SoundService.volume(v); app.update { it.copy(soundVolume = v) } }
    if (now != null) {
        val left = now?.sleepAt?.let { it - tick }
        Text(stringResource(R.string.sleep_timer) + if (left != null) " · " + clock(left) else "", Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        FlowRow(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
            listOf(0, 15, 30, 45, 60, 120).forEach { m -> AssistChip({ SoundService.sleep(m) }, { Text(if (m == 0) stringResource(R.string.off) else stringResource(R.string.minutes, m)) }) }
        }
    }
    Hint(stringResource(R.string.sounds_hint), Modifier.padding(20.dp))
}
