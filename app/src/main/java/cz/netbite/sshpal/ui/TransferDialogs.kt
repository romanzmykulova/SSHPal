package cz.netbite.sshpal.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.data.Transfer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

class TransferActions(val save: () -> Unit, val bring: () -> Unit)

private sealed interface Step {
    data object NewPassword : Step
    data class Password(val file: ByteArray, val wrong: Boolean = false) : Step
    data object Busy : Step
    data class Saved(val count: Int) : Step
    data class Brought(val added: Int, val known: Int) : Step
    data class Failed(val text: Int) : Step
}

/** Saving all servers to a file and bringing them back; the dialogs live here, the caller only shows two buttons. */
@Composable
fun rememberTransfer(app: SshPalApp): TransferActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<Step?>(null) }
    var sealed by remember { mutableStateOf<Pair<Int, ByteArray>?>(null) }
    val prove = stringResource(R.string.unlock_title)

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        val (count, bytes) = sealed ?: return@rememberLauncherForActivityResult
        sealed = null
        if (uri == null) { step = null; return@rememberLauncherForActivityResult }
        scope.launch {
            val written = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) } }.isSuccess }
            step = if (written) Step.Saved(count) else Step.Failed(R.string.transfer_not_written)
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            // Far more than any list of servers; a film picked by mistake must not fill the memory.
            val file = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri)!!.use { it.readUpTo(8 shl 20) } }.getOrNull() }
            step = if (file == null) Step.Failed(R.string.transfer_not_ours) else Step.Password(file)
        }
    }

    when (val now = step) {
        null -> Unit
        Step.Busy -> AlertDialog({}, confirmButton = {}, title = { Text(stringResource(R.string.transfer_busy)) }, text = { CircularProgressIndicator(Modifier.size(28.dp)) })
        Step.NewPassword -> NewPasswordDialog({ step = null }) { password ->
            step = Step.Busy
            scope.launch {
                val parcels = app.repository.parcels()
                sealed = parcels.size to withContext(Dispatchers.Default) { Transfer.seal(parcels, password) }
                create.launch("vpsbuddy-servers-${LocalDate.now()}.vpsbuddy")
            }
        }
        is Step.Password -> SecretDialog(
            stringResource(R.string.transfer_open), stringResource(if (now.wrong) R.string.transfer_wrong else R.string.transfer_open_text), stringResource(R.string.transfer_bring_short),
            onDismiss = { step = null },
        ) { password ->
            step = Step.Busy
            scope.launch {
                step = when (val opened = withContext(Dispatchers.Default) { Transfer.open(now.file, password) }) {
                    Transfer.Opened.NotOurs -> Step.Failed(R.string.transfer_not_ours)
                    Transfer.Opened.WrongPassword -> Step.Password(now.file, wrong = true)
                    is Transfer.Opened.Servers -> app.repository.take(opened.parcels).let { (added, known) -> Step.Brought(added, known) }
                }
            }
        }
        is Step.Saved -> Notice(pluralStringResource(R.plurals.transfer_saved, now.count, now.count), stringResource(R.string.transfer_saved_text)) { step = null }
        is Step.Brought -> Notice(
            pluralStringResource(R.plurals.transfer_added, now.added, now.added),
            if (now.known > 0) pluralStringResource(R.plurals.transfer_known, now.known, now.known) else null,
        ) { step = null }
        is Step.Failed -> Notice(stringResource(now.text), null) { step = null }
    }

    return TransferActions(
        // The file holds the keys to every server: worth a fingerprint, as opening the app is.
        save = { app.lock.ask(context as FragmentActivity, prove) { step = Step.NewPassword } },
        bring = { pick.launch(arrayOf("*/*")) },
    )
}

private fun java.io.InputStream.readUpTo(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (out.size() < limit) {
        val n = read(buffer)
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

@Composable
private fun Notice(title: String, text: String?, onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose, title = { Text(title) }, text = text?.let { { Text(it) } },
    confirmButton = { Button(onClose, Modifier.testTag("notice-ok")) { Text(stringResource(R.string.ok)) } },
)

@Composable
fun NewPasswordDialog(onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.transfer_save)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.transfer_password_text))
                SecretField(first, { first = it }, stringResource(R.string.password), Modifier.testTag("password-1"), help = stringResource(R.string.transfer_password_help, Transfer.SHORTEST_PASSWORD))
                SecretField(second, { second = it }, stringResource(R.string.transfer_password_again), Modifier.testTag("password-2"), error = second.isNotEmpty() && !first.startsWith(second))
            }
        },
        confirmButton = { Button({ onDone(first) }, Modifier.testTag("password-ok"), enabled = first.length >= Transfer.SHORTEST_PASSWORD && first == second) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Asks for one secret; [visible] for codes that need no hiding. */
@Composable
fun SecretDialog(title: String, text: String?, action: String, visible: Boolean = false, label: String = stringResource(R.string.password), onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var secret by remember(title, text) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (text != null) Text(text)
                SecretField(secret, { secret = it }, label, Modifier.testTag("secret"), visible = visible)
            }
        },
        confirmButton = { Button({ onDone(secret) }, Modifier.testTag("secret-ok"), enabled = secret.isNotEmpty()) { Text(action) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun SecretField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier, visible: Boolean = false, error: Boolean = false, help: String? = null) = OutlinedTextField(
    value, onChange, modifier.fillMaxWidth(), label = { Text(label) }, isError = error, supportingText = help?.let { { Text(it) } }, singleLine = true, shape = Rounded,
    visualTransformation = if (visible) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
)
