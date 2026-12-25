package cz.netbite.sshpal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.KeyboardHide
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.ui.theme.Mono
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.connectbot.terminal.ModifierManager
import org.connectbot.terminal.VTermKey

enum class Sticky { Off, Once, Locked }

/** Ctrl and Alt for a keyboard that has neither: one tap holds for the next key, a second tap locks. */
class StickyModifiers : ModifierManager {
    var ctrl by mutableStateOf(Sticky.Off)
    var alt by mutableStateOf(Sticky.Off)

    override fun isCtrlActive() = ctrl != Sticky.Off
    override fun isAltActive() = alt != Sticky.Off
    override fun isShiftActive() = false

    override fun clearTransients() {
        if (ctrl == Sticky.Once) ctrl = Sticky.Off
        if (alt == Sticky.Once) alt = Sticky.Off
    }

    /** The bits libvterm uses. */
    fun held(): Int = (if (isAltActive()) ALT else 0) or (if (isCtrlActive()) CTRL else 0)
    fun take(): Int = held().also { clearTransients() }

    companion object {
        const val SHIFT = 1
        const val ALT = 2
        const val CTRL = 4

        fun next(s: Sticky) = when (s) {
            Sticky.Off -> Sticky.Once
            Sticky.Once -> Sticky.Locked
            Sticky.Locked -> Sticky.Off
        }
    }
}

@Composable
fun KeyRows(
    typist: Typist,
    keyboardShown: Boolean,
    composerShown: Boolean,
    keys: List<RowKey>,
    onEditKeys: () -> Unit,
    onNewline: () -> Unit,
    onPaste: () -> Unit,
    onComposer: () -> Unit,
    onKeyboard: () -> Unit,
) {
    val modifiers = typist.modifiers
    fun key(code: Int, extra: Int = 0) = typist.key(code, extra)

    val main: @Composable RowScope.() -> Unit = {
        Key("esc", stringResource(R.string.key_escape)) { key(VTermKey.ESCAPE) }
        Key("tab", stringResource(R.string.key_tab)) { key(VTermKey.TAB) }
        Key("⇧tab", stringResource(R.string.key_shift_tab), weight = 1.15f) { key(VTermKey.TAB, StickyModifiers.SHIFT) }
        StickyKey("ctrl", modifiers.ctrl) { modifiers.ctrl = StickyModifiers.next(modifiers.ctrl) }
        StickyKey("alt", modifiers.alt) { modifiers.alt = StickyModifiers.next(modifiers.alt) }
        Key("←", stringResource(R.string.key_left), repeat = true) { key(VTermKey.LEFT) }
        Key("↑", stringResource(R.string.key_up), repeat = true) { key(VTermKey.UP) }
        Key("↓", stringResource(R.string.key_down), repeat = true) { key(VTermKey.DOWN) }
        Key("→", stringResource(R.string.key_right), repeat = true) { key(VTermKey.RIGHT) }
    }
    val more: @Composable RowScope.() -> Unit = {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            keys.forEach { key ->
                val wide = when {
                    key.id == null -> Modifier.widthIn(min = 43.dp)
                    key.label.length > 3 -> Modifier.width(50.dp)
                    key.label.length == 3 -> Modifier.width(46.dp)
                    else -> Modifier.width(43.dp)
                }
                KeyFace(wide, describe(key), MaterialTheme.colorScheme.surfaceContainerHigh, null, key.repeat, { if (key.id == "Shift+Enter") onNewline() else key.send(typist) }) {
                    KeyLabel(key.label, MaterialTheme.colorScheme.onSurface, if (key.id == null) Modifier.padding(horizontal = 10.dp) else Modifier)
                }
            }
            KeyFace(Modifier.width(43.dp), stringResource(R.string.keys_choose), Color.Transparent, null, false, onEditKeys) {
                Icon(Icons.Outlined.Edit, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IconKey(Icons.Outlined.ContentPaste, stringResource(R.string.paste), false, onPaste)
        IconKey(Icons.Outlined.EditNote, stringResource(R.string.write_message), composerShown, onComposer)
        IconKey(
            if (keyboardShown) Icons.Outlined.KeyboardHide else Icons.Outlined.Keyboard,
            stringResource(if (keyboardShown) R.string.hide_keyboard else R.string.show_keyboard), false, onKeyboard,
        )
    }
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 3.dp, vertical = 3.dp),
    ) {
        if (LocalConfiguration.current.screenHeightDp < 480) {
            // A phone on its side has width to spare and no height.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1.2f), content = main)
                Row(Modifier.weight(1f), content = more)
            }
        } else {
            Row(Modifier.fillMaxWidth(), content = main)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = more)
        }
    }
}

private val KeyShape = RoundedCornerShape(7.dp)
private val KEY_HEIGHT = 42.dp

@Composable
private fun RowScope.Key(
    label: String,
    description: String,
    modifier: Modifier? = null,
    weight: Float = 1f,
    repeat: Boolean = false,
    onPress: () -> Unit,
) = KeyFace(modifier ?: Modifier.weight(weight), description, MaterialTheme.colorScheme.surfaceContainerHigh, null, repeat, onPress) {
    KeyLabel(label, MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun RowScope.StickyKey(label: String, state: Sticky, onPress: () -> Unit) {
    val (back, front) = when (state) {
        Sticky.Off -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurface
        Sticky.Once -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        Sticky.Locked -> MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.onPrimary
    }
    val said = stringResource(
        when (state) {
            Sticky.Off -> R.string.modifier_off
            Sticky.Once -> R.string.modifier_once
            Sticky.Locked -> R.string.modifier_locked
        },
    )
    KeyFace(Modifier.weight(1f), label, back, said, false, onPress) { KeyLabel(label, front) }
}

@Composable
private fun IconKey(icon: ImageVector, description: String, on: Boolean, onPress: () -> Unit) = KeyFace(
    Modifier.width(43.dp), description,
    if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, null, false, onPress,
) {
    Icon(icon, null, tint = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary)
}

@Composable
private fun KeyLabel(text: String, color: Color, modifier: Modifier = Modifier) = Text(
    text, modifier, color = color, fontFamily = Mono, maxLines = 1, softWrap = false,
    // Arrow glyphs are small beside words.
    // The keys keep their width, so the words on them grow only as far as they fit.
    fontSize = (if (text.length == 1) 17.sp else 13.sp) * LocalDensity.current.fontScale.let { it.coerceAtMost(1.15f) / it },
)

/** Acts on touch down, like a keyboard; holding repeats when [repeat] is set. Dragging the row does not press. */
@Composable
private fun KeyFace(
    modifier: Modifier,
    description: String,
    background: Color,
    said: String?,
    repeat: Boolean,
    onPress: () -> Unit,
    content: @Composable () -> Unit,
) {
    val press by rememberUpdatedState(onPress)
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var down by remember { mutableStateOf(false) }
    Box(
        modifier.padding(2.dp).height(KEY_HEIGHT).clip(KeyShape)
            .background(if (down) MaterialTheme.colorScheme.outline else background)
            .testTag("key:$description")
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = description
                if (said != null) stateDescription = said
                onClick { press(); true }
            }
            .pointerInput(repeat) {
                awaitEachGesture {
                    awaitFirstDown()
                    down = true
                    haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                    val repeater = if (repeat) {
                        press()
                        scope.launch {
                            delay(380)
                            while (true) {
                                press()
                                delay(55)
                            }
                        }
                    } else null
                    val up = waitForUpOrCancellation()
                    repeater?.cancel()
                    if (!repeat && up != null) press()
                    down = false
                }
            },
        contentAlignment = Alignment.Center,
    ) { content() }
}
