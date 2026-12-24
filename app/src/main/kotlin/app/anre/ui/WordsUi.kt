package app.anre.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.anre.LocalNav
import app.anre.R
import app.anre.app
import app.anre.core.BookException
import app.anre.core.DictionaryEntry
import app.anre.data.DictionaryItem
import kotlinx.coroutines.launch
import app.anre.reader.Sheet

/** Короткое толкование для строки под выделенным словом. */
fun brief(e: DictionaryEntry): String = "${e.word} — " + e.text.lines().joinToString(" ").replace(Regex("\\s+"), " ").take(220)

/** Поиск слова в словарях устройства. */
@Composable
fun DictionaryPanel(word: String, onSave: ((String, String) -> Unit)?) {
    val context = LocalContext.current
    val app = context.app
    val s = LocalSettings.current
    var query by remember(word) { mutableStateOf(word) }
    val found by produceState<List<Pair<String, List<DictionaryEntry>>>?>(null, query, s.dictionariesOff) { value = app.dictionaries.find(query, s.dictionariesOff) }
    LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.8f)) {
        item { OutlinedTextField(query, { query = it.take(80) }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), singleLine = true, label = { Text(stringResource(R.string.dictionary)) }) }
        val list = found
        if (list != null && list.isEmpty() && query.isNotBlank()) item { Hint(stringResource(R.string.word_not_found), Modifier.padding(20.dp)) }
        list.orEmpty().forEach { (name, entries) ->
            item { Section(name) }
            items(entries) { e ->
                Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, bottom = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(e.word, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (onSave != null) TextButton({ onSave(e.word, brief(e)) }) { Text(stringResource(R.string.save_word)) }
                    }
                    SelectionContainer { Text(e.text, Modifier.padding(end = 12.dp)) }
                }
            }
        }
        item {
            TextButton({
                val i = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").putExtra(Intent.EXTRA_PROCESS_TEXT, query).putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
                runCatching { context.startActivity(Intent.createChooser(i, null)) }
            }, Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.other_app)) }
        }
    }
}

/** Какие словари есть, какие включены, и добавление своих. */
@Composable
fun DictionariesScreen() {
    val context = LocalContext.current
    val app = context.app
    val nav = LocalNav.current
    val s = LocalSettings.current
    val snackbar = LocalSnackbar.current
    var version by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var trying by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf<String?>(null) }
    val list by produceState<List<DictionaryItem>>(emptyList(), version) { value = app.dictionaries.list() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) app.scope.launch {
            busy = true
            val message = try { context.getString(R.string.dictionary_added, app.dictionaries.import(uris)) }
            catch (e: BookException) { context.getString(R.string.dictionary_bad) }
            catch (e: java.io.IOException) { context.getString(R.string.dictionary_bad) }
            catch (e: SecurityException) { context.getString(R.string.dictionary_bad) }
            finally { busy = false }
            version++
            snackbar.showSnackbar(message)
        }
    }
    Screen(stringResource(R.string.word_dictionaries), nav::back, actions = { IconAction(Icons.Default.Add, R.string.add, enabled = !busy) { runCatching { pick.launch(arrayOf("*/*")) } } }) { m ->
        LazyColumn(m) {
            item { Hint(stringResource(R.string.word_dictionaries_hint), Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(20.dp)) }
            items(list, key = { it.id }) { d ->
                Row(Modifier.fillMaxWidth().clickable(enabled = d.about.isNotEmpty()) { about = if (about == d.id) null else d.id }.padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.name)
                        Hint(stringResource(R.string.dictionary_entries, d.entries))
                        if (about == d.id) Hint(d.about)
                    }
                    if (!d.builtIn) IconAction(Icons.Default.Delete, R.string.delete) { app.scope.launch { app.dictionaries.delete(d.id); version++ } }
                    Switch(d.id !in s.dictionariesOff, { on -> app.update { it.copy(dictionariesOff = if (on) it.dictionariesOff - d.id else it.dictionariesOff + d.id) } })
                }
            }
            item { TextButton({ trying = true }, Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.find_word)) } }
        }
    }
    if (trying) Sheet({ trying = false }) { DictionaryPanel("", null) }
}
