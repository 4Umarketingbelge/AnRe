package app.anre.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.anre.R
import app.anre.app
import app.anre.core.TextKind
import app.anre.data.Look
import app.anre.data.PhraseLook
import app.anre.reader.TONES

private fun kindTitle(k: TextKind) = when (k) {
    TextKind.SPEECH -> R.string.look_speech
    TextKind.THOUGHT -> R.string.look_thought
    TextKind.LETTER -> R.string.look_letter
    TextKind.CHAT, TextKind.PHRASE -> R.string.look_chat
}

/** Свои правила оформления: реплики, мысли, письма, переписка и любые слова читателя. */
@Composable
fun LooksEditor() {
    val app = LocalContext.current.app
    val s = LocalSettings.current
    var adding by remember { mutableStateOf(false) }
    Section(stringResource(R.string.looks))
    Hint(stringResource(R.string.looks_hint), Modifier.padding(horizontal = 20.dp))
    for (k in listOf(TextKind.SPEECH, TextKind.THOUGHT, TextKind.LETTER, TextKind.CHAT)) {
        val look = s.looks[k]
        SwitchRow(stringResource(kindTitle(k)), look != null) { on -> app.update { it.copy(looks = if (on) it.looks + (k to Look.default(k)) else it.looks - k) } }
        if (look != null) LookRow(look, whole = k == TextKind.LETTER || k == TextKind.CHAT) { n -> app.update { it.copy(looks = it.looks + (k to n)) } }
    }
    s.phrases.forEachIndexed { i, p ->
        Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("«${p.text}»", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconAction(Icons.Default.Delete, R.string.delete) { app.update { it.copy(phrases = it.phrases - p) } }
        }
        LookRow(p.look, whole = false) { n -> app.update { st -> st.copy(phrases = st.phrases.mapIndexed { x, old -> if (x == i) old.copy(look = n) else old }) } }
    }
    TextButton({ adding = true }, Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.look_phrase)) }
    if (adding) InputDialog(stringResource(R.string.look_phrase), confirm = stringResource(R.string.add), onDismiss = { adding = false }) { t ->
        if (t.isNotBlank()) app.update { it.copy(phrases = it.phrases.filter { p -> !p.text.equals(t, true) } + PhraseLook(t, Look(tone = 1, bold = true))) }
    }
}

@Composable
private fun LookRow(look: Look, whole: Boolean, onChange: (Look) -> Unit) = Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val label = stringResource(R.string.look_color)
        for (i in 0..TONES.size) Box(
            Modifier.size(40.dp).clickable { onChange(look.copy(tone = i)) }.semantics { contentDescription = "$label ${i + 1}"; selected = look.tone == i }
                .then(if (look.tone == i) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier),
            Alignment.Center,
        ) { Box(Modifier.size(24.dp).background(TONES.getOrNull(i - 1) ?: MaterialTheme.colorScheme.onSurface, CircleShape)) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(look.italic, { onChange(look.copy(italic = !look.italic)) }, { Text(stringResource(R.string.look_italic)) })
        FilterChip(look.bold, { onChange(look.copy(bold = !look.bold)) }, { Text(stringResource(R.string.look_bold)) })
        if (whole) FilterChip(look.back, { onChange(look.copy(back = !look.back)) }, { Text(stringResource(R.string.look_back)) })
        for ((f, l) in listOf("sans" to R.string.font_sans, "mono" to R.string.font_mono)) FilterChip(look.font == f, { onChange(look.copy(font = if (look.font == f) "" else f)) }, { Text(stringResource(l)) })
    }
}
