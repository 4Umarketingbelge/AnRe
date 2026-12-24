package app.anre.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import app.anre.R
import app.anre.app
import app.anre.core.BookException
import app.anre.data.MoonImport
import app.anre.data.MoonPlan
import kotlinx.coroutines.launch

/** Перенос из Moon+ Reader: сначала показываем, что распознано, и только потом что-то меняем. */
@Composable
fun MoonSettings() {
    val context = LocalContext.current
    val app = context.app
    val snackbar = LocalSnackbar.current
    var plan by remember { mutableStateOf<MoonPlan?>(null) }
    var busy by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null && !busy) {
            busy = true
            app.scope.launch {
                try { plan = app.moon.read(uri) } catch (e: BookException) { snackbar.showSnackbar(context.getString(R.string.moon_bad)) } finally { busy = false }
            }
        }
    }
    Section(stringResource(R.string.moon_title))
    ActionRow(stringResource(R.string.moon_pick), stringResource(R.string.moon_hint)) { pick.launch(arrayOf("*/*")) }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp))
    plan?.let { p ->
        MoonDialog(p, { plan = null }) { style, books ->
            app.scope.launch {
                val n = if (books) app.moon.applyBooks(p) else 0
                if (style) app.settings.updateData { MoonImport.apply(it, p.style) }
                snackbar.showSnackbar(context.getString(R.string.moon_done, n))
            }
        }
    }
}

@Composable
fun MoonDialog(p: MoonPlan, onClose: () -> Unit, onApply: (style: Boolean, books: Boolean) -> Unit) {
    var style by remember { mutableStateOf(!p.style.isEmpty) }
    var books by remember { mutableStateOf(p.matches.isNotEmpty()) }
    AlertDialog(
        onClose, title = { Text(stringResource(R.string.moon_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                @Composable fun Toggle(title: String, hint: String, on: Boolean, enabled: Boolean, set: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) { Text(title); Hint(hint) }
                    Switch(on, set, enabled = enabled)
                }
                Toggle(stringResource(R.string.moon_style), moonStyle(p), style, !p.style.isEmpty) { style = it }
                Toggle(stringResource(R.string.moon_books), stringResource(R.string.moon_books_hint, p.matches.size, p.missing.size), books, p.matches.isNotEmpty()) { books = it }
                if (p.missing.isNotEmpty()) Hint(stringResource(R.string.moon_missing, p.missing.take(8).joinToString(", ") + if (p.missing.size > 8) "…" else ""))
                Hint(stringResource(R.string.moon_limits))
            }
        },
        confirmButton = { TextButton({ onApply(style, books); onClose() }, enabled = style || books) { Text(stringResource(R.string.moon_apply)) } },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun moonStyle(p: MoonPlan): String {
    val m = p.style
    if (m.isEmpty) return stringResource(R.string.moon_no_style)
    return listOfNotNull(
        m.fontSize?.let { stringResource(R.string.font_size) + " %.0f".format(it) },
        R.string.colors.takeIf { m.ink != null && m.paper != null }?.let { stringResource(it) },
        R.string.line_height.takeIf { m.lineSpace != null }?.let { stringResource(it) },
        R.string.margins.takeIf { m.left != null || m.right != null || m.top != null || m.bottom != null }?.let { stringResource(it) },
        R.string.justify.takeIf { m.justify != null }?.let { stringResource(it) },
        R.string.hyphens.takeIf { m.hyphens != null }?.let { stringResource(it) },
        R.string.volume_keys.takeIf { m.volumeKeys != null }?.let { stringResource(it) },
    ).joinToString(", ").ifEmpty { stringResource(R.string.moon_other_style) }
}
