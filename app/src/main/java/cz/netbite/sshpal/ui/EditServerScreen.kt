package cz.netbite.sshpal.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.files.Folders
import cz.netbite.sshpal.ssh.KeyPairGenerator
import cz.netbite.sshpal.term.copyPrivately
import cz.netbite.sshpal.term.shellQuote
import cz.netbite.sshpal.ui.theme.MonoSmall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun EditServerScreen(app: SshPalApp, nav: Navigator, id: Long?) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var loaded by remember { mutableStateOf(id == null) }
    var original by remember { mutableStateOf<WorkspaceEntity?>(null) }
    var publicKey by remember { mutableStateOf<String?>(null) }
    var hasKey by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var ofAgent by remember { mutableStateOf(false) }
    /** Agents whose administrator this entry is. */
    var agents by remember { mutableStateOf("") }

    LaunchedEffect(id) {
        if (id == null) return@LaunchedEffect
        original = app.repository.byId(id)
        ofAgent = app.setups.administratorOf(id) != null
        agents = app.setups.administeredBy(id).joinToString { it.name }
        withContext(Dispatchers.IO) {
            hasKey = app.repository.keys.hasKey(id)
            publicKey = app.repository.keys.loadPublicKey(id)
        }
        loaded = true
    }

    Page(
        title = stringResource(if (id == null) R.string.add_server else R.string.edit_server),
        onBack = nav::back,
        actions = {
            if (original != null) IconButton({ deleting = true }) { Icon(Icons.Outlined.Delete, stringResource(R.string.delete)) }
        },
    ) { padding ->
        if (loaded) {
            EditServerForm(
                original, hasKey, publicKey,
                Modifier.padding(padding),
                remember { app.desks.folders(id) },
                onGuide = { nav.open(GuideRoute.Start) },
                onRights = id?.takeIf { ofAgent }?.let { { nav.open(RightsRoute(it)) } },
                onCopy = { copyPrivately(context, it) },
                onShare = { shareText(context, it) },
            ) { server, privateKey, passphrase, newPublic ->
                scope.launch {
                    val saved = app.repository.save(server)
                    if (original == null) app.setups.added(saved)
                    if (privateKey != null) {
                        withContext(Dispatchers.IO) {
                            app.repository.keys.savePrivateKey(saved, privateKey, passphrase)
                            app.repository.keys.savePublicKey(saved, newPublic.orEmpty())
                        }
                    }
                    // An open connection would go on typing into the machine the entry led to before.
                    if (privateKey != null || original?.let { Triple(it.host, it.port, it.username) } != Triple(server.host, server.port, server.username)) app.connections.disconnect(saved)
                    nav.back()
                }
            }
        }
    }

    if (deleting) {
        ConfirmDialog(
            stringResource(R.string.delete_server_title, original?.name.orEmpty()),
            if (agents.isEmpty()) stringResource(R.string.delete_server_text) else stringResource(R.string.delete_administrator_text, agents),
            stringResource(R.string.delete),
            { deleting = false },
        ) {
            scope.launch {
                original?.let {
                    app.connections.forget(it.id)
                    app.setups.forget(it.id)
                    app.setups.forgetKeys(it.id)
                    app.repository.delete(it)
                }
                nav.show(Route.Servers)
                nav.back()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditServerForm(
    original: WorkspaceEntity?,
    hasKey: Boolean,
    storedPublicKey: String?,
    modifier: Modifier = Modifier,
    folders: Folders? = null,
    onCopy: (String) -> Unit = {},
    onShare: (String) -> Unit = {},
    onGuide: () -> Unit = {},
    /** Only where the app made a user for the agent. */
    onRights: (() -> Unit)? = null,
    onSave: (WorkspaceEntity, privateKey: String?, passphrase: String?, publicKey: String?) -> Unit,
) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(original?.name.orEmpty()) }
    var host by remember { mutableStateOf(original?.host.orEmpty()) }
    var port by remember { mutableStateOf((original?.port ?: 22).toString()) }
    var user by remember { mutableStateOf(original?.username.orEmpty()) }
    var folder by remember { mutableStateOf(original?.defaultCwd.orEmpty()) }
    var command by remember { mutableStateOf(original?.startCommand ?: "claude") }

    var pasting by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var publicKey by remember { mutableStateOf(storedPublicKey?.takeIf { it.isNotBlank() }) }
    var keyError by remember { mutableStateOf<String?>(null) }
    val badKey = stringResource(R.string.key_unreadable)

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            key = runCatching { context.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrDefault("")
            pasting = true
            keyError = null
        }
    }

    Column(
        modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (original == null) TextButton(onGuide, Modifier.testTag("guide")) { Text(stringResource(R.string.guide_step_by_step)) }
        PlainField(host, { host = it }, stringResource(R.string.address), Modifier.testTag("host"), placeholder = "server.example.com")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PlainField(user, { user = it }, stringResource(R.string.user), Modifier.weight(1f).testTag("user"), placeholder = "root")
            PlainField(port, { port = it.filter(Char::isDigit).take(5) }, stringResource(R.string.port), Modifier.width(104.dp).testTag("port"), number = true)
        }
        PlainField(name, { name = it }, stringResource(R.string.name), placeholder = stringResource(R.string.name_hint))
        PathField(folder, { folder = it }, stringResource(R.string.folder), folders, help = stringResource(R.string.folder_help))
        PlainField(command, { command = it }, stringResource(R.string.start_command), help = stringResource(R.string.start_command_help))

        if (onRights != null) {
            SectionTitle(stringResource(R.string.rights_section))
            ChoiceCard(stringResource(R.string.rights_title), stringResource(R.string.rights_line), Modifier.testTag("rights"), onClick = onRights)
        }

        SectionTitle(stringResource(R.string.key))
        val status = when {
            key.isNotEmpty() && !pasting -> R.string.key_new
            hasKey -> R.string.key_stored
            else -> R.string.key_none
        }
        Text(stringResource(status), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

        publicKey?.let { line ->
            val install = "mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo ${shellQuote(line)} >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = Rounded, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.public_key), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.public_key_about), style = MaterialTheme.typography.bodyMedium)
                    SelectionContainer { Text(line, style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    FlowRow {
                        TextButton({ onCopy(line) }) { Text(stringResource(R.string.copy_public_key)) }
                        TextButton({ onShare(line) }) { Text(stringResource(R.string.share)) }
                    }
                    Text(stringResource(R.string.key_install), style = MaterialTheme.typography.bodyMedium)
                    TextButton({ onCopy(install) }) { Text(stringResource(R.string.copy_command)) }
                }
            }
        }

        if (pasting) {
            PlainField(
                key, { key = it; keyError = null }, stringResource(R.string.private_key), Modifier.testTag("key"),
                minLines = 4, maxLines = 8, style = MonoSmall, error = keyError != null, help = keyError,
                placeholder = "-----BEGIN OPENSSH PRIVATE KEY-----",
            )
            OutlinedTextField(
                passphrase, { passphrase = it; keyError = null },
                label = { Text(stringResource(R.string.passphrase)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true, shape = Rounded, modifier = Modifier.fillMaxWidth(),
            )
            TextButton({ pickFile.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.key_from_file)) }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({
                    val made = KeyPairGenerator.generateEd25519("vpsbuddy-" + android.os.Build.MODEL)
                    key = made.privatePem
                    passphrase = ""
                    publicKey = made.publicSshLine
                }) { Text(stringResource(if (hasKey || key.isNotEmpty()) R.string.key_make_another else R.string.key_make)) }
                TextButton({ pasting = true; key = ""; publicKey = null }) { Text(stringResource(R.string.key_import)) }
            }
        }

        Button(
            onClick = {
                val pem = key.trim().takeIf { it.isNotEmpty() }?.plus("\n")
                val line = if (pem != null && pasting) KeyPairGenerator.publicLine(pem, passphrase) else publicKey
                if (pem != null && line == null) keyError = badKey
                else onSave(
                    (original ?: WorkspaceEntity(name = "", host = "", username = "", defaultCwd = "")).copy(
                        name = name.trim().ifEmpty { host.trim() },
                        host = host.trim(),
                        port = port.toIntOrNull()?.coerceIn(1, 65535) ?: 22,
                        username = user.trim(),
                        defaultCwd = folder.trim(),
                        startCommand = command.trim(),
                    ),
                    pem, passphrase, line,
                )
            },
            enabled = host.isNotBlank() && user.isNotBlank(),
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 32.dp).testTag("save"),
        ) { Text(stringResource(R.string.save)) }
    }
}
