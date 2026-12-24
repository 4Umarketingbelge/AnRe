package app.anre.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.anre.BuildConfig
import app.anre.R
import app.anre.app
import app.anre.core.BookException
import app.anre.core.DriveFolder
import app.anre.data.BadAddress
import app.anre.data.MoonImport
import app.anre.data.MoonPlan
import app.anre.data.UpdateRejected
import app.anre.data.Updater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Раздел «Обновление AnRe». */
@Composable
fun UpdateSettings() {
    val context = LocalContext.current
    val app = context.app
    val s = LocalSettings.current
    val snackbar = LocalSnackbar.current
    var linking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<String?>(null) }
    var news by remember { mutableStateOf("") }
    val failure by Updater.failure.collectAsState()
    LaunchedEffect(failure) { failure?.let { Updater.failure.value = null; state = context.getString(R.string.update_failed) + if (it.isEmpty()) "" else " ($it)" } }

    fun check() {
        if (busy) return
        busy = true
        app.scope.launch {
            try {
                state = context.getString(R.string.update_checking)
                val found = app.updater.check(s.updateFolder, s.betaUpdates)
                if (found == null) state = context.getString(R.string.update_none)
                else {
                    state = context.getString(R.string.update_loading, found.name) + if (found.notes.isEmpty()) "" else "\n\n" + found.notes
                    news = found.notes
                    val apk = app.updater.download(found)
                    if (!app.updater.allowed()) {
                        state = context.getString(R.string.update_allow)
                        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()))
                    } else { state = context.getString(R.string.update_installing) + if (news.isEmpty()) "" else "\n\n" + news; app.updater.install(apk) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = updateMessage(context, e)
            } finally { busy = false }
        }
    }

    Hint(stringResource(R.string.updates_hint, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE), Modifier.padding(horizontal = 20.dp))
    SwitchRow(stringResource(R.string.auto_update), s.autoUpdate, stringResource(R.string.auto_update_hint)) { on ->
        app.update { it.copy(autoUpdate = on) }
        if (on && !app.updater.allowed()) state = context.getString(R.string.update_allow)
    }
    SwitchRow(stringResource(R.string.beta_updates), s.betaUpdates, stringResource(R.string.beta_updates_hint), enabled = s.updateFolder.isBlank()) { on -> app.update { it.copy(betaUpdates = on) } }
    ActionRow(stringResource(R.string.update_folder), s.updateFolder.ifBlank { stringResource(R.string.update_folder_none) }) { linking = true }
    OutlinedButton(::check, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), enabled = !busy) { Text(stringResource(R.string.update_check)) }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp))
    state?.let { Hint(it, Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }

    if (linking) InputDialog(stringResource(R.string.update_folder), s.updateFolder, stringResource(R.string.update_folder_label), onDismiss = { linking = false }) { link ->
        if (link.isBlank() || DriveFolder.id(link) != null) app.update { it.copy(updateFolder = link) }
        else app.scope.launch { snackbar.showSnackbar(context.getString(R.string.update_bad_link)) }
    }
}

private fun updateMessage(context: Context, e: Exception): String = when (e) {
    is BadAddress -> context.getString(R.string.update_bad_link)
    is UpdateRejected -> context.getString(if (e.closed) R.string.update_closed else R.string.update_foreign)
    else -> networkDetails(context, e)
}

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
