package cz.netbite.sshpal.ui

import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.data.CheckEntity
import cz.netbite.sshpal.monitor.Checks
import cz.netbite.sshpal.monitor.Level
import cz.netbite.sshpal.monitor.Reader
import cz.netbite.sshpal.monitor.Row as CheckRow
import cz.netbite.sshpal.monitor.Template
import cz.netbite.sshpal.monitor.Templates
import cz.netbite.sshpal.monitor.detailText
import cz.netbite.sshpal.term.copyPrivately
import cz.netbite.sshpal.ui.theme.MonoSmall
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Templates first, a check of one's own, or a set copied from another phone. */
@Composable
fun AddCheckScreen(app: SshPalApp, nav: Navigator, serverId: Long, first: Template? = null) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var template by remember { mutableStateOf(first) }
    var pasted by remember { mutableStateOf<List<CheckEntity>?>(null) }

    fun add(checks: List<CheckEntity>) {
        scope.launch {
            app.repository.dao.addChecks(checks.map { it.copy(id = 0, workspaceId = serverId) })
            nav.back()
        }
    }

    val chosen = template
    if (chosen == null) {
        AddCheckView(
            nav::back, snackbar, { template = it },
            onOwn = { nav.back(); nav.open(Route.EditCheck(serverId, null)) },
            onPaste = {
                val text = context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                val found = Checks.import(text, serverId)
                if (found == null) scope.launch { snackbar.showSnackbar(context.getString(R.string.no_checks_in_clipboard)) } else pasted = found
            },
            onCopy = {
                scope.launch {
                    val own = app.repository.dao.observeChecks(serverId).first()
                    if (own.isNotEmpty()) copyPrivately(context, Checks.export(own))
                    snackbar.showSnackbar(context.getString(if (own.isEmpty()) R.string.no_checks_to_copy else R.string.checks_copied))
                }
            },
        )
    } else {
        TemplateView(chosen, { template = null }, { script ->
            app.connections.get(serverId).exec(script)?.takeIf { it.exit == 0 }?.output?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }
        }, ::add)
    }

    pasted?.let { checks ->
        // Pasted commands will run by themselves: the person has to see them first.
        ConfirmDialog(
            pluralStringResource(R.plurals.add_checks, checks.size, checks.size),
            stringResource(R.string.add_checks_text) + "\n\n" + checks.joinToString("\n\n") { "${it.name}:\n${it.command.take(400)}" }.take(2500),
            stringResource(R.string.add), { pasted = null }, danger = false,
        ) { add(checks) }
    }
}

@Composable
fun AddCheckView(
    onBack: () -> Unit,
    snackbar: SnackbarHostState?,
    onTemplate: (Template) -> Unit,
    onOwn: () -> Unit,
    onPaste: () -> Unit,
    onCopy: () -> Unit,
) = Page(stringResource(R.string.add_check), onBack, snackbar = snackbar) { padding ->
    Column(
        Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Templates.all.forEach { t -> Choice(stringResource(t.title), stringResource(t.about)) { onTemplate(t) } }
        Choice(stringResource(R.string.own_check), stringResource(R.string.own_check_about), onOwn)
        SectionTitle(stringResource(R.string.between_phones))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onPaste) { Text(stringResource(R.string.paste_checks)) }
            OutlinedButton(onCopy) { Text(stringResource(R.string.copy_checks)) }
        }
    }
}

@Composable
private fun Choice(title: String, about: String, onClick: () -> Unit) = Surface(
    color = MaterialTheme.colorScheme.surfaceContainer, shape = Rounded,
    modifier = Modifier.fillMaxWidth().clip(Rounded).clickable(onClick = onClick).testTag("choice:$title"),
) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(about, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun TemplateView(template: Template, onBack: () -> Unit, discover: suspend (String) -> List<String>?, onAdd: (List<CheckEntity>) -> Unit) {
    val scope = rememberCoroutineScope()
    val values = remember { mutableStateMapOf<String, String>().apply { template.fields.forEach { put(it.key, it.default) } } }
    var found by remember { mutableStateOf<List<String>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var nothing by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    val first = template.fields.first()

    Page(stringResource(template.title), onBack) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(template.about), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            if (template.discover != null) {
                OutlinedButton({
                    scope.launch {
                        searching = true
                        found = discover(template.discover)
                        nothing = found.isNullOrEmpty()
                        searching = false
                    }
                }, enabled = !searching) {
                    if (searching) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.find_sites))
                }
                if (nothing) Text(stringResource(R.string.no_sites_found), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                found?.forEach { host ->
                    Row(Modifier.fillMaxWidth().clickable { picked = if (host in picked) picked - host else picked + host }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(host in picked, null, Modifier.padding(10.dp))
                        Text(host)
                    }
                }
            }
            template.fields.forEach { f ->
                if (f === first && picked.isNotEmpty()) return@forEach
                PlainField(
                    values[f.key].orEmpty(), { values[f.key] = it }, stringResource(f.label), Modifier.testTag("field:${f.key}"),
                    help = stringResource(f.hint) + if (f.required) "" else " " + stringResource(R.string.may_stay_empty),
                )
            }
            if (picked.isNotEmpty()) Text(stringResource(R.string.star_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(
                {
                    val hosts = picked.ifEmpty { setOf(values[first.key].orEmpty()) }
                    onAdd(hosts.map { h ->
                        // A star stands for the site, so one folder pattern serves all of them.
                        template.build(values.mapValues { (_, v) -> v.replace("*", Templates.hostOf(h)) } + (first.key to h))
                    })
                },
                enabled = picked.isNotEmpty() || template.fields.all { !it.required || values[it.key].orEmpty().isNotBlank() },
                modifier = Modifier.padding(top = 8.dp).testTag("add"),
            ) { Text(if (picked.size > 1) pluralStringResource(R.plurals.add_checks, picked.size, picked.size) else stringResource(R.string.add)) }
        }
    }
}

@Composable
fun EditCheckScreen(app: SshPalApp, nav: Navigator, serverId: Long, id: Long?) {
    val scope = rememberCoroutineScope()
    var check by remember { mutableStateOf<CheckEntity?>(null) }
    LaunchedEffect(id) {
        check = app.repository.dao.observeChecks(serverId).first().firstOrNull { it.id == id }
            ?: CheckEntity(workspaceId = serverId, name = "", command = "", reader = Reader.ExitCode.name)
    }
    check?.let { loaded ->
        EditCheckView(
            loaded, nav::back,
            tryIt = { app.connections.get(serverId).exec(it.command, 45_000)?.let { r -> Checks.read(it, r) } },
            onDelete = {
                scope.launch {
                    app.repository.dao.deleteCheck(loaded)
                    app.monitors.get(serverId).forget(loaded.id)
                    nav.back()
                }
            },
            onSave = {
                scope.launch {
                    app.repository.dao.saveCheck(it)
                    app.monitors.get(serverId).forget(it.id)
                    nav.back()
                }
            },
        )
    }
}

@Composable
fun EditCheckView(
    check: CheckEntity,
    onBack: () -> Unit,
    tryIt: suspend (CheckEntity) -> List<CheckRow>?,
    onDelete: () -> Unit,
    onSave: (CheckEntity) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(check.name) }
    var command by remember { mutableStateOf(check.command) }
    var reader by remember { mutableStateOf(Reader.entries.firstOrNull { it.name == check.reader } ?: Reader.ExitCode) }
    fun text(d: Double?) = d?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }.orEmpty()
    var warnAt by remember { mutableStateOf(text(check.warnAt)) }
    var badAt by remember { mutableStateOf(text(check.badAt)) }
    var unit by remember { mutableStateOf(check.unit) }
    var expect by remember { mutableStateOf(check.expect) }
    var every by remember { mutableStateOf(check.everySeconds.toString()) }
    var trying by remember { mutableStateOf(false) }
    var tried by remember { mutableStateOf<List<CheckRow>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    fun edited() = check.copy(
        name = name.trim(), command = command.trim(), reader = reader.name,
        warnAt = warnAt.replace(',', '.').toDoubleOrNull(), badAt = badAt.replace(',', '.').toDoubleOrNull(),
        unit = unit.trim(), expect = expect, everySeconds = every.toIntOrNull()?.coerceIn(10, 86_400) ?: 60,
    )

    Page(
        stringResource(if (check.id == 0L) R.string.own_check else R.string.edit_check), onBack,
        actions = { if (check.id != 0L) IconButton({ deleting = true }) { Icon(Icons.Outlined.Delete, stringResource(R.string.delete)) } },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PlainField(name, { name = it }, stringResource(R.string.name), Modifier.testTag("check-name"))
            PlainField(
                command, { command = it }, stringResource(R.string.command), Modifier.testTag("check-command"),
                help = stringResource(R.string.check_command_help), minLines = 2, maxLines = 10, style = MonoSmall,
            )
            SectionTitle(stringResource(R.string.reader))
            Reader.entries.forEach { r ->
                val (title, about) = readerText(r)
                Row(Modifier.fillMaxWidth().clip(Rounded).clickable { reader = r }.padding(vertical = 6.dp).testTag("reader:${r.name}")) {
                    RadioButton(reader == r, null, Modifier.padding(horizontal = 8.dp))
                    Column {
                        Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
                        if (reader == r) Text(stringResource(about), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            when (reader) {
                Reader.Number -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlainField(warnAt, { warnAt = it }, stringResource(R.string.warn_at), Modifier.weight(1f))
                    PlainField(badAt, { badAt = it }, stringResource(R.string.bad_at), Modifier.weight(1f))
                    PlainField(unit, { unit = it }, stringResource(R.string.unit), Modifier.weight(1f))
                }
                Reader.Contains -> PlainField(expect, { expect = it }, stringResource(R.string.expected_text))
                else -> Unit
            }
            PlainField(every, { every = it.filter(Char::isDigit).take(5) }, stringResource(R.string.every_seconds), number = true)

            if (tried != null || failed) Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = Rounded, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (failed) Text(stringResource(R.string.monitor_not_connected))
                    tried?.forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            Dot(levelColor(row.level), modifier = Modifier.padding(top = 5.dp))
                            Text("${row.name}: ${detailText(context, row.detail)}", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val ready = name.isNotBlank() && command.isNotBlank()
                Button({ onSave(edited()) }, enabled = ready, modifier = Modifier.testTag("save")) { Text(stringResource(R.string.save)) }
                OutlinedButton({
                    scope.launch {
                        trying = true
                        failed = false
                        tried = tryIt(edited())
                        failed = tried == null
                        trying = false
                    }
                }, enabled = command.isNotBlank() && !trying, modifier = Modifier.testTag("try")) { Text(stringResource(R.string.try_it)) }
                if (trying) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
    }
    if (deleting) ConfirmDialog(
        stringResource(R.string.delete_check_title, check.name), stringResource(R.string.delete_check_text), stringResource(R.string.delete),
        { deleting = false }, onConfirm = onDelete,
    )
}

private fun readerText(reader: Reader): Pair<Int, Int> = when (reader) {
    Reader.List -> R.string.reader_list to R.string.reader_list_about
    Reader.Number -> R.string.reader_number to R.string.reader_number_about
    Reader.ExitCode -> R.string.reader_exit to R.string.reader_exit_about
    Reader.Contains -> R.string.reader_contains to R.string.reader_contains_about
    Reader.Silent -> R.string.reader_silent to R.string.reader_silent_about
    Reader.Show -> R.string.reader_show to R.string.reader_show_about
}
