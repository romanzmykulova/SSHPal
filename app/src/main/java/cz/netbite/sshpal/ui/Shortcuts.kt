package cz.netbite.sshpal.ui

import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.netbite.sshpal.R
import cz.netbite.sshpal.ui.theme.MonoSmall

/** A real keyboard is connected and open, and the person did not ask Android for the one on the screen as well. */
@Composable
fun hardwareKeyboard(): Boolean {
    val context = LocalContext.current
    var both by remember { mutableStateOf(screenKeyboardAsWell(context)) }
    // The switch is in Android's settings, so it changes only while the app is away.
    LifecycleResumeEffect(context) {
        both = screenKeyboardAsWell(context)
        onPauseOrDispose {}
    }
    val connected = LocalConfiguration.current.let {
        it.keyboard != Configuration.KEYBOARD_NOKEYS && it.keyboard != Configuration.KEYBOARD_UNDEFINED && it.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES
    }
    return connected && !both
}

/** Android's switch "Show on-screen keyboard while a physical keyboard is active". */
private fun screenKeyboardAsWell(context: Context) =
    runCatching { Settings.Secure.getInt(context.contentResolver, "show_ime_with_hard_keyboard", 0) == 1 }.getOrDefault(false)

/** A tablet, an unfolded phone or a monitor. The screen counts, not the window: pulling a window's edge must not change the letters. */
fun largeScreen(context: Context): Boolean {
    val screen = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
    return minOf(screen.width(), screen.height()) >= 600 * context.resources.configuration.densityDpi / 160
}

@Composable
fun largeScreen(): Boolean {
    val context = LocalContext.current
    return remember(LocalConfiguration.current) { largeScreen(context) }
}

/** Only combinations that a terminal cannot pass on, so no program misses them. */
enum class Shortcut(val label: Int, val keys: String, val code: Int, val shift: Boolean) {
    Copy(R.string.shortcut_copy, "Ctrl+Shift+C", KeyEvent.KEYCODE_C, true),
    Paste(R.string.paste, "Ctrl+Shift+V", KeyEvent.KEYCODE_V, true),
    NextWindow(R.string.shortcut_next, "Ctrl+Tab", KeyEvent.KEYCODE_TAB, false),
    PreviousWindow(R.string.shortcut_previous, "Ctrl+Shift+Tab", KeyEvent.KEYCODE_TAB, true),
    Window(R.string.shortcut_window, "Ctrl+Shift+1 … 9", KeyEvent.KEYCODE_1, true),
    NewWindow(R.string.new_window, "Ctrl+Shift+T", KeyEvent.KEYCODE_T, true),
    Larger(R.string.shortcut_larger, "Ctrl++", KeyEvent.KEYCODE_PLUS, false),
    Smaller(R.string.shortcut_smaller, "Ctrl+−", KeyEvent.KEYCODE_MINUS, false),
    Message(R.string.write_message, "Ctrl+Shift+M", KeyEvent.KEYCODE_M, true),
    List(R.string.shortcuts, "Ctrl+Shift+K", KeyEvent.KEYCODE_K, true),
}

fun shortcutOf(e: KeyEvent): Shortcut? {
    if (e.isMetaPressed || e.isAltPressed) return null
    if (e.keyCode == KeyEvent.KEYCODE_INSERT && e.isShiftPressed != e.isCtrlPressed) return if (e.isShiftPressed) Shortcut.Paste else Shortcut.Copy
    if (!e.isCtrlPressed) return null
    return when (e.keyCode) {
        KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_NUMPAD_ADD -> Shortcut.Larger
        // With Shift it is Ctrl+_, which editors and shells use.
        KeyEvent.KEYCODE_MINUS -> Shortcut.Smaller.takeIf { !e.isShiftPressed }
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> Shortcut.Smaller
        in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> Shortcut.Window.takeIf { e.isShiftPressed }
        else -> Shortcut.entries.firstOrNull { it.code == e.keyCode && it.shift == e.isShiftPressed }
    }
}

/** For Android's own list of shortcuts (the search key with a slash). */
fun shortcutGroup(context: Context) = KeyboardShortcutGroup(
    context.getString(R.string.app_name),
    Shortcut.entries.map { KeyboardShortcutInfo(context.getString(it.label), it.code, KeyEvent.META_CTRL_ON or if (it.shift) KeyEvent.META_SHIFT_ON else 0) },
)

@Composable
fun ShortcutsDialog(onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.shortcuts)) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()).testTag("shortcuts"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Shortcut.entries.forEach { ShortcutLine(stringResource(it.label), it.keys) }
            ShortcutLine(stringResource(R.string.key_newline), "Shift+Enter")
            Text(stringResource(R.string.shortcuts_about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    },
    confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.ok)) } },
)

@Composable
private fun ShortcutLine(what: String, keys: String) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(what, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    Text(keys, style = MonoSmall, color = MaterialTheme.colorScheme.primary)
}

/** With a real keyboard Enter sends a message, as on a computer; Shift+Enter begins a new line. */
fun sends(e: KeyEvent): Boolean {
    val enter = e.keyCode == KeyEvent.KEYCODE_ENTER || e.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
    return enter && !e.isShiftPressed && (e.isCtrlPressed || e.device?.let { !it.isVirtual && it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC } == true)
}

/** Stands where the key rows were while a real keyboard does their work. */
@Composable
fun KeyboardStrip(keysShown: Boolean, onKeys: () -> Unit, onMessage: () -> Unit, onShortcuts: () -> Unit) = Row(
    Modifier.fillMaxWidth().height(36.dp).background(MaterialTheme.colorScheme.surfaceContainerLow).testTag("keyboard-strip"),
    verticalAlignment = Alignment.CenterVertically,
) {
    @Composable fun word(text: String, tag: String, onClick: () -> Unit) = Text(
        text, Modifier.clickable(onClick = onClick).height(36.dp).wrapContentHeight().padding(horizontal = 14.dp).testTag(tag),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
    )
    word((if (keysShown) "▾ " else "▴ ") + stringResource(R.string.strip_keys), "strip-keys", onKeys)
    word(stringResource(R.string.composer_hint), "strip-message", onMessage)
    Spacer(Modifier.weight(1f))
    word(stringResource(R.string.shortcuts), "strip-shortcuts", onShortcuts)
}

/** Straight into the terminal a keyboard may only write letters; this says where it may do more. */
@Composable
fun TypingTip(onOpen: () -> Unit, onClose: () -> Unit) = Row(
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(start = 14.dp).testTag("typing-tip"),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(stringResource(R.string.typing_tip), Modifier.weight(1f).padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
    TextButton(onOpen) { Text(stringResource(R.string.typing_tip_open)) }
    IconButton(onClose) { Icon(Icons.Default.Close, stringResource(R.string.close), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer) }
}
