package cz.netbite.sshpal.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.ui.theme.Mono
import cz.netbite.sshpal.ui.theme.MonoBody

/** Which keys stand in the second row, in which order, and keys of one's own. [saved] is null for the standard ones. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeysScreen(saved: String?, onBack: () -> Unit, onChange: (String?) -> Unit) = Page(stringResource(R.string.keys_title), onBack) { padding ->
    val keys = remember(saved) { RowKeys.read(saved) }
    // Null outside, the place of the edited key inside; the end means a new one.
    var editing by remember { mutableStateOf<Int?>(null) }
    fun save(new: List<RowKey>) = onChange(RowKeys.write(new).takeIf { new != RowKeys.standard })
    fun swap(a: Int, b: Int) = save(keys.toMutableList().also { val k = it[a]; it[a] = it[b]; it[b] = k })

    Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(stringResource(R.string.keys_about), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SectionTitle(stringResource(R.string.keys_shown))
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = Rounded, modifier = Modifier.fillMaxWidth()) {
            Column {
                keys.forEachIndexed { i, key ->
                    val what = describe(key)
                    Row(
                        Modifier.fillMaxWidth().then(if (key.id == null) Modifier.clickable { editing = i } else Modifier).testTag("row-key:$i").padding(start = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(key.label, Modifier.widthIn(min = 52.dp, max = 110.dp), fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(what, Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton({ swap(i, i - 1) }, enabled = i > 0) { Icon(Icons.Default.ArrowUpward, stringResource(R.string.key_earlier, what)) }
                        IconButton({ swap(i, i + 1) }, enabled = i < keys.lastIndex) { Icon(Icons.Default.ArrowDownward, stringResource(R.string.key_later, what)) }
                        IconButton({ save(keys - key) }) { Icon(Icons.Default.Close, stringResource(R.string.key_remove, what)) }
                    }
                }
                if (keys.isEmpty()) Text(stringResource(R.string.keys_none), Modifier.padding(16.dp))
            }
        }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ editing = keys.size }, Modifier.testTag("own-key")) {
                Icon(Icons.Default.Add, null, Modifier.padding(end = 6.dp))
                Text(stringResource(R.string.key_own))
            }
            if (saved != null) OutlinedButton({ onChange(null) }) { Text(stringResource(R.string.keys_reset)) }
        }
        SectionTitle(stringResource(R.string.keys_more))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 24.dp)) {
            (RowKeys.standard + RowKeys.more).filter { it !in keys }.forEach { key ->
                SuggestionChip({ save(keys + key) }, { Text(key.label, fontFamily = Mono) }, Modifier.testTag("add-key:${key.id}"))
            }
        }
    }

    editing?.let { at ->
        OwnKeyDialog(keys.getOrNull(at), { editing = null }) { new -> save(if (at < keys.size) keys.toMutableList().also { it[at] = new } else keys + new) }
    }
}

/** For the list and for people who hear the screen. */
@Composable
fun describe(key: RowKey): String = when {
    key.name != null -> stringResource(key.name)
    key.keys.isNotEmpty() -> key.keys
    key.enter -> stringResource(R.string.key_types_enter, key.text)
    else -> key.text
}

@Composable
fun OwnKeyDialog(key: RowKey?, onDismiss: () -> Unit, onDone: (RowKey) -> Unit) {
    var presses by remember { mutableStateOf(key == null || key.keys.isNotEmpty()) }
    var keys by remember { mutableStateOf(key?.keys.orEmpty()) }
    var text by remember { mutableStateOf(key?.text.orEmpty()) }
    var enter by remember { mutableStateOf(key?.enter == true) }
    var label by remember { mutableStateOf(key?.label.orEmpty()) }
    val good = if (presses) keys.isNotBlank() && parseKeys(keys) != null else text.isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.key_own)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(presses, { presses = true }, SegmentedButtonDefaults.itemShape(0, 2)) { Text(stringResource(R.string.key_presses), maxLines = 1) }
                    SegmentedButton(!presses, { presses = false }, SegmentedButtonDefaults.itemShape(1, 2)) { Text(stringResource(R.string.key_types), maxLines = 1) }
                }
                if (presses) {
                    val wrong = keys.isNotBlank() && !good
                    PlainField(keys, { keys = it }, stringResource(R.string.key_presses), Modifier.testTag("own-key-keys"), placeholder = "Ctrl+B", help = stringResource(if (wrong) R.string.key_presses_wrong else R.string.key_presses_help), error = wrong)
                } else {
                    PlainField(text, { text = it }, stringResource(R.string.key_types), Modifier.testTag("own-key-text"))
                    Row(Modifier.fillMaxWidth().toggleable(enter, role = Role.Switch, onValueChange = { enter = it }), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.key_with_enter), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Switch(enter, null)
                    }
                }
                PlainField(label, { label = it.take(12) }, stringResource(R.string.key_label), Modifier.testTag("own-key-label"), help = stringResource(R.string.may_stay_empty))
            }
        },
        confirmButton = {
            Button(
                {
                    onDismiss()
                    val name = label.trim().ifEmpty { (if (presses) keys else text).trim().take(12) }
                    onDone(if (presses) RowKey(name, keys = keys.trim()) else RowKey(name.ifEmpty { "␣" }, text = text, enter = enter))
                },
                enabled = good,
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
