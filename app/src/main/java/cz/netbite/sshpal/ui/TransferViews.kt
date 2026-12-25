package cz.netbite.sshpal.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Difference
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.files.Desk
import cz.netbite.sshpal.files.FileException
import cz.netbite.sshpal.files.FileTrouble
import cz.netbite.sshpal.files.GitException
import cz.netbite.sshpal.files.GitTrouble
import cz.netbite.sshpal.files.Moved
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.files.Place
import cz.netbite.sshpal.files.Transfers
import java.io.File
import java.util.Date
import java.util.Locale

fun bytes(n: Long): String = amount(n).replace(".0 ", " ")

private fun amount(n: Long): String = when {
    n < 1000 -> "$n B"
    n < 10L * 1024 -> "%.1f KB".format(Locale.US, n / 1024.0)
    n < 1024 * 1024 -> "${n / 1024} KB"
    n < 10L * 1024 * 1024 -> "%.1f MB".format(Locale.US, n / 1048576.0)
    n < 1024L * 1024 * 1024 -> "${n / 1048576} MB"
    else -> "%.1f GB".format(Locale.US, n / 1073741824.0)
}

/** Recent things by age, older ones by date. Times are seconds since 1970. */
fun age(context: Context, time: Long, now: Long = System.currentTimeMillis() / 1000): String =
    if (now - time < 60 * 86_400) context.getString(R.string.ago, duration(context, now - time)) else DateFormat.getMediumDateFormat(context).format(Date(time * 1000))

/** What went wrong with files or git, in words that say what to do. */
fun troubleText(context: Context, e: Throwable): String = when (e) {
    is FileException -> when (e.why) {
        FileTrouble.NotConnected -> context.getString(R.string.trouble_not_connected)
        FileTrouble.NoSftp -> context.getString(R.string.trouble_no_sftp)
        FileTrouble.ShellPrints -> context.getString(R.string.trouble_shell_prints, Paths.shown(e.detail))
        FileTrouble.NotAllowed -> context.getString(R.string.trouble_not_allowed)
        FileTrouble.NotThere -> context.getString(R.string.trouble_not_there)
        FileTrouble.NotAFolder -> context.getString(R.string.trouble_not_a_folder)
        FileTrouble.IsAFolder -> context.getString(R.string.trouble_is_a_folder)
        FileTrouble.Special -> context.getString(R.string.trouble_special)
        FileTrouble.UnreadableName -> context.getString(R.string.trouble_unreadable_name)
        FileTrouble.ServerFull -> context.getString(R.string.trouble_server_full)
        FileTrouble.Slow -> context.getString(R.string.trouble_slow)
        FileTrouble.NoPrivateFolder -> context.getString(R.string.trouble_no_private_folder)
        FileTrouble.Phone -> context.getString(R.string.trouble_phone)
        FileTrouble.Other -> context.getString(R.string.trouble_other, Paths.shown(e.detail).ifBlank { "?" })
    }
    is GitException -> when (e.why) {
        GitTrouble.NoFolder -> context.getString(R.string.trouble_not_there)
        GitTrouble.NoGit -> context.getString(R.string.git_no_git)
        GitTrouble.NoRepository -> context.getString(R.string.git_no_repository)
        GitTrouble.NoTemp -> context.getString(R.string.git_no_temp)
        GitTrouble.OwnerBlocked -> context.getString(R.string.git_owner_blocked, Paths.shown(e.detail))
        GitTrouble.NoSwitch -> context.getString(R.string.git_no_switch, Paths.shown(e.detail))
        GitTrouble.TimedOut -> context.getString(R.string.git_timed_out)
        GitTrouble.NoAnswer -> context.getString(R.string.trouble_not_connected)
        GitTrouble.Refused -> context.getString(R.string.git_said, Paths.shown(e.detail).ifBlank { "?" })
    }
    else -> e.message ?: e.javaClass.simpleName
}

/** A path at the end of a message being written. */
fun withPath(draft: String, path: String) = draft + (if (draft.isEmpty() || draft.last().isWhitespace()) "" else " ") + path + " "

/** What is on its way, over the lower edge of any screen of this server. */
@Composable
fun TransferStrip(transfers: Transfers) {
    val now by transfers.now.collectAsStateWithLifecycle()
    val moving = now ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().testTag("transfer")) {
        Column(Modifier.padding(start = 14.dp, end = 4.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(if (moving.up) R.string.moving_up else R.string.moving_down, Paths.shown(moving.name)),
                        style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                    )
                    val amount = bytes(moving.done) + moving.total?.let { " / " + bytes(it) }.orEmpty()
                    val which = stringResource(R.string.moving_of, moving.index, moving.count).takeIf { moving.count > 1 }
                    Text(listOfNotNull(which, amount).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(transfers::cancel) { Text(stringResource(R.string.cancel)) }
            }
            val total = moving.total
            if (total != null) LinearProgressIndicator({ (moving.done.toFloat() / total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(end = 10.dp))
            else LinearProgressIndicator(Modifier.fillMaxWidth().padding(end = 10.dp))
        }
    }
}

/** Tells how a transfer ended. [onAgent] gets the typed paths and the folder; without it such an end waits for the terminal. */
@Composable
fun TransferEnd(desk: Desk, snackbar: SnackbarHostState, onAgent: (suspend (String, String) -> Unit)?) {
    val context = LocalContext.current
    LaunchedEffect(desk) {
        desk.transfers.ended.collect { end ->
            if (end == null || (end is Moved.Up && end.forAgent && onAgent == null)) return@collect
            desk.transfers.ended.value = null
            when (end) {
                is Moved.Up -> {
                    val folder = Paths.shown(end.folder)
                    if (end.forAgent) onAgent?.invoke(end.names.joinToString(" ") { Paths.typed(Paths.join(end.folder, it)) }, folder)
                    else snackbar.showSnackbar(
                        when {
                            end.names.size == 1 -> context.getString(R.string.uploaded_one, Paths.shown(Paths.join(end.folder, end.names.single())))
                            end.numbered.isNotEmpty() -> context.getString(R.string.uploaded_numbered, folder, end.numbered.joinToString(", ") { Paths.shown(it) }.take(300))
                            else -> context.resources.getQuantityString(R.plurals.uploaded_many, end.names.size, end.names.size, folder)
                        },
                    )
                }
                is Moved.Saved -> snackbar.showSnackbar(context.resources.getQuantityString(R.plurals.saved_files, end.count, end.count))
                is Moved.Share -> if (end.open) openFile(context, end.files.single()) { snackbar.showSnackbar(it) } else shareFiles(context, end.files)
                is Moved.Failed -> {
                    val before = end.doneBefore.takeIf { it > 0 }?.let { " " + context.resources.getQuantityString(R.plurals.transfer_before, it, it) }.orEmpty()
                    snackbar.showSnackbar(context.getString(R.string.transfer_failed, Paths.shown(end.name).ifEmpty { "?" }, troubleText(context, end.error)) + before)
                }
            }
        }
    }
}

private fun shareFiles(context: Context, files: List<File>) {
    val uris = files.map { FileProvider.getUriForFile(context, "${context.packageName}.shared", it) }
    val intent = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
    else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    intent.type = uris.map { context.contentResolver.getType(it) ?: "application/octet-stream" }.distinct().singleOrNull() ?: "*/*"
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The chooser passes the permission on only for what the clip names.
    intent.clipData = android.content.ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
    runCatching { context.startActivity(Intent.createChooser(intent, null)) }
}

/** The other app gets this one file, to read. */
private suspend fun openFile(context: Context, file: File, say: suspend (String) -> Unit) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.shared", file)
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, context.contentResolver.getType(uri) ?: "application/octet-stream").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (runCatching { context.startActivity(intent) }.isFailure) say(context.getString(R.string.drawer_no_app))
}

/** Android's own pickers; neither needs a permission. */
class Pickers(val pictures: () -> Unit, val files: () -> Unit)

@Composable
fun rememberPickers(onPicked: (List<Uri>) -> Unit): Pickers {
    val pictures = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(30)) { if (it.isNotEmpty()) onPicked(it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) onPicked(it) }
    return Pickers(
        { pictures.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
        { runCatching { files.launch(arrayOf("*/*")) } },
    )
}

@Composable
fun AttachSheet(
    /** The login user and the owner of the open tmux, when those are two. */
    other: Pair<String, String>?, onClose: () -> Unit, onPicked: (List<Uri>) -> Unit,
) = PickSheet(
    stringResource(R.string.attach),
    stringResource(R.string.attach_about) + " " + stringResource(R.string.attach_where) + other?.let { (me, owner) -> "\n\n" + stringResource(R.string.attach_other, me, owner) }.orEmpty(),
    onClose, onPicked,
)

/** Stays open until something is picked: the sheet's own launcher has to hear the answer. */
@Composable
fun PickSheet(title: String, about: String, onClose: () -> Unit, onPicked: (List<Uri>) -> Unit) = Sheet(onClose) {
    val pickers = rememberPickers { onClose(); onPicked(it) }
    MenuTitle(title)
    Text(about, Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    MenuRow(stringResource(R.string.pick_pictures), Icons.Outlined.Image, tag = "pick-pictures", onClick = pickers.pictures)
    MenuRow(stringResource(R.string.pick_files), Icons.Outlined.InsertDriveFile, tag = "pick-files", onClick = pickers.files)
}

/** The ways from the terminal into files and changes. */
@Composable
fun FilesRows(folder: String?, onClose: () -> Unit, onFiles: (Place) -> Unit, onAttach: (() -> Unit)? = null) = Column(verticalArrangement = Arrangement.Top) {
    MenuRow(stringResource(R.string.files), Icons.Outlined.Folder, stringResource(R.string.files_about), tag = "files") { onClose(); onFiles(Place.Folder(folder?.ifEmpty { null })) }
    if (!folder.isNullOrEmpty()) MenuRow(stringResource(R.string.changes_here), Icons.Outlined.Difference, stringResource(R.string.changes_here_about), tag = "changes") { onClose(); onFiles(Place.Changes(folder)) }
    if (onAttach != null) MenuRow(stringResource(R.string.attach), Icons.Outlined.AttachFile, stringResource(R.string.attach_about), tag = "attach-menu", onClick = onAttach)
}
