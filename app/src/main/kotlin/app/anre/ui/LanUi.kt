package app.anre.ui

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.anre.LocalNav
import app.anre.R
import app.anre.Route
import app.anre.app
import app.anre.core.LanServer
import app.anre.data.LanCopied
import app.anre.data.LanShelf
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
private fun StayAwake() {
    val w = LocalActivity.current?.window ?: return
    DisposableEffect(w) { w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); onDispose { w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } }
}

/** Адрес телефона для компьютера и для другого устройства. Раздача живёт, пока открыт этот экран. */
@Composable
fun LanScreen() {
    val lan = LocalContext.current.app.lan
    val nav = LocalNav.current
    val now by lan.now.collectAsState()
    DisposableEffect(Unit) { lan.open(); onDispose { lan.close() } }
    StayAwake()
    Screen(stringResource(R.string.lan), nav::back) { m ->
        LazyColumn(m, contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Card(Modifier.fillMaxWidth().padding(20.dp), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
                        val a = now?.address
                        if (a == null) { Text(stringResource(R.string.lan_no_wifi), style = MaterialTheme.typography.titleMedium); Hint(stringResource(R.string.lan_no_wifi_hint)) }
                        else {
                            Text(stringResource(R.string.lan_open_there))
                            SelectionContainer { Text(a, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleLarge) }
                            Hint(stringResource(R.string.lan_hint))
                        }
                    }
                }
            }
            item { ActionRow(stringResource(R.string.lan_take), stringResource(R.string.lan_take_hint)) { nav.open(Route.LanTake) } }
            val events = now?.events.orEmpty()
            if (events.isNotEmpty()) item { Section(stringResource(R.string.lan_received, now?.added ?: 0)) }
            items(events) { e ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
                    Text(e.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Hint(stringResource(if (e.sent) R.string.lan_sent else if (e.ok == true) R.string.lan_added else if (e.ok == null) R.string.lan_known else R.string.lan_failed))
                }
            }
        }
    }
}

/** Забрать книги с устройства, на котором открыт [LanScreen]. */
@Composable
fun LanTakeScreen() {
    val app = LocalContext.current.app
    val nav = LocalNav.current
    var address by rememberSaveable { mutableStateOf("") }
    var shelf by remember { mutableStateOf<LanShelf?>(null) }
    var known by remember { mutableStateOf(emptySet<String>()) }
    val picked = remember { mutableStateMapOf<String, Unit>() }
    var marks by rememberSaveable { mutableStateOf(true) }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var done by remember { mutableStateOf<LanCopied?>(null) }
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    StayAwake()
    fun connect() {
        val a = LanServer.address(address)
        if (a == null) { error = R.string.lan_bad_address; return }
        error = null; busy = true
        scope.launch {
            try {
                val s = app.lan.shelf(a)
                known = app.lan.known(s)
                shelf = s
                picked.clear(); s.books.forEach { if (it.id !in known) picked[it.id] = Unit }
            } catch (e: IOException) { error = R.string.lan_no_answer } finally { busy = false }
        }
    }
    Screen(stringResource(R.string.lan_take_title), nav::back) { m ->
        val s = shelf
        val fresh = remember(s, known) { s?.books.orEmpty().filter { it.id !in known }.sortedBy { it.title.lowercase() } }
        Column(m) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (s == null) item {
                    Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.lan_take_steps))
                        OutlinedTextField(
                            address, { address = it; error = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.lan_address)) }, placeholder = { Text("192.168.1.5:8321/abc234") },
                            isError = error != null, supportingText = error?.let { { Text(stringResource(it)) } },
                            keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Uri, ImeAction.Go), keyboardActions = KeyboardActions(onGo = { connect() }),
                        )
                        Button({ connect() }, enabled = !busy && address.isNotBlank()) { Text(stringResource(if (busy) R.string.lan_connecting else R.string.lan_connect)) }
                    }
                }
                else {
                    item { Hint(stringResource(R.string.lan_there, s.device, s.books.size, known.size), Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
                    item { SwitchRow(stringResource(R.string.lan_marks), marks, stringResource(R.string.lan_marks_hint), enabled = progress == null) { marks = it } }
                    if (fresh.isNotEmpty()) item {
                        val all = fresh.all { it.id in picked }
                        TextButton({ if (all) picked.clear() else fresh.forEach { picked[it.id] = Unit } }, Modifier.padding(horizontal = 8.dp), enabled = progress == null) { Text(stringResource(if (all) R.string.lan_none else R.string.lan_all)) }
                    }
                    items(fresh, key = { it.id }) { b ->
                        val on = b.id in picked
                        Row(Modifier.fillMaxWidth().clickable(enabled = progress == null) { if (on) picked.remove(b.id) else picked[b.id] = Unit }.padding(start = 8.dp, end = 20.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(on, null, Modifier.padding(12.dp))
                            Column(Modifier.weight(1f)) { Text(b.title, maxLines = 2, overflow = TextOverflow.Ellipsis); if (b.author.isNotBlank()) Hint(b.author) }
                        }
                    }
                }
            }
            if (s != null) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(20.dp), Arrangement.spacedBy(10.dp)) {
                    val p = progress
                    val d = done
                    when {
                        p != null -> {
                            Text(stringResource(R.string.lan_copying, p.first, p.second)); LinearProgressIndicator({ if (p.second == 0) 0f else p.first.toFloat() / p.second }, Modifier.fillMaxWidth())
                            TextButton({ job?.cancel() }) { Text(stringResource(R.string.cancel)) }
                        }
                        d != null -> {
                            Text(stringResource(R.string.lan_result, d.added, d.updated))
                            if (d.failed.isNotEmpty()) Text(stringResource(if (d.broken) R.string.lan_broken else R.string.lan_not_copied, d.failed.size, d.failed.take(3).joinToString("; ")), color = MaterialTheme.colorScheme.error)
                            Button({ nav.tab(1) }) { Text(stringResource(R.string.lan_to_library)) }
                        }
                        else -> Button({
                            val a = LanServer.address(address) ?: return@Button
                            val ids = picked.keys.toSet()
                            progress = 0 to ids.size
                            job = scope.launch { try { done = app.lan.copy(a, s, ids, marks) { n, of -> progress = n to of } } finally { progress = null } }
                        }, Modifier.fillMaxWidth(), enabled = picked.isNotEmpty() || marks && known.isNotEmpty()) { Text(if (picked.isEmpty()) stringResource(R.string.lan_only_marks) else stringResource(R.string.lan_copy, picked.size)) }
                    }
                }
            }
        }
    }
}
