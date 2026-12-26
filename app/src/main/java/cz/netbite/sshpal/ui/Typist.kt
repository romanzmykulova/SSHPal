package cz.netbite.sshpal.ui

import android.view.KeyCharacterMap
import android.view.KeyEvent
import cz.netbite.sshpal.ui.StickyModifiers.Companion.ALT
import cz.netbite.sshpal.ui.StickyModifiers.Companion.CTRL
import cz.netbite.sshpal.ui.StickyModifiers.Companion.SHIFT
import cz.netbite.sshpal.term.harmless
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.VTermKey
import java.util.concurrent.Executors

/**
 * The one way from every keyboard to the program: hardware keys, soft keyboards and the key rows. Keeps their
 * order, and off the main thread, because the emulator lets a key wait while it draws.
 */
class Typist(private val emulator: TerminalEmulator, val modifiers: StickyModifiers) {

    /** A key came past the soft keyboard: what that one remembers no longer lies before the cursor. */
    var onAside: () -> Unit = {}

    /** Shift+Enter depends on the program in the window. */
    var onNewline: () -> Unit = { character('\n'.code) }

    /** Several lines that a soft keyboard brings at once, from its own clipboard for example. */
    var onLines: (String) -> Unit = { paste(it) }

    private var accent = 0

    private fun later(run: TerminalEmulator.() -> Unit) = QUEUE.execute { runCatching { emulator.run() } }

    /** Takes a held Ctrl or Alt from the key rows. */
    fun key(code: Int, extra: Int = 0) {
        val mods = modifiers.take() or extra
        onAside()
        send(code, mods)
    }

    private fun send(code: Int, mods: Int) = when {
        // The library writes these with a modifier in a form that most programs print instead of obeying.
        code == VTermKey.ENTER && mods == SHIFT -> onNewline()
        code == VTermKey.BACKSPACE && mods and CTRL != 0 -> character(DELETE, ALT)
        code == VTermKey.ENTER || code == VTermKey.BACKSPACE || code == VTermKey.ESCAPE -> later { dispatchKey(mods and ALT, code) }
        else -> later { dispatchKey(mods, code) }
    }

    fun character(codePoint: Int, mods: Int = 0) {
        val c = if (mods and CTRL != 0) control(codePoint) else codePoint
        later { if (c == 0) dispatchCharacter((mods and ALT) or CTRL, ' '.code) else dispatchCharacter(mods and ALT, c) }
    }

    /** One character as if from a key: takes a held Ctrl or Alt. */
    fun press(codePoint: Int, extra: Int = 0) {
        val mods = modifiers.take() or extra
        onAside()
        character(codePoint, mods)
    }

    fun backspace(times: Int) = repeat(times) { later { dispatchKey(0, VTermKey.BACKSPACE) } }
    fun forwardDelete(times: Int) = repeat(times) { later { dispatchKey(0, VTermKey.DEL) } }
    fun move(by: Int) = repeat(kotlin.math.abs(by)) { later { dispatchKey(0, if (by < 0) VTermKey.LEFT else VTermKey.RIGHT) } }

    /** Text from a soft keyboard. True when a held Ctrl or Alt turned its beginning into a command. */
    fun type(typed: String): Boolean {
        val text = harmless(typed)
        if (text.isEmpty()) return false
        val mods = modifiers.take()
        if ('\n' in text.dropLast(1) && mods == 0) {
            // From the keyboard's own clipboard: pasted, so that a program can take it as one piece.
            onLines(text)
            return false
        }
        var first = true
        text.codePoints().forEach { c ->
            if (c == '\n'.code) send(VTermKey.ENTER, 0) else character(c, if (first) mods else 0)
            first = false
        }
        return mods != 0
    }

    private fun paste(text: String) = later { pasteText(harmless(text)) }

    /** Text that comes from neither a key nor the soft keyboard, after everything typed before it. */
    fun insert(text: String) {
        onAside()
        paste(text)
    }

    /** A key that goes down on a hardware keyboard, or one that a soft keyboard sends as such. */
    fun down(e: KeyEvent): Boolean {
        // Combinations with this key belong to Android.
        if (e.isMetaPressed || KeyEvent.isModifierKey(e.keyCode)) return false
        val right = e.metaState and KeyEvent.META_ALT_RIGHT_ON != 0
        val left = e.metaState and KeyEvent.META_ALT_LEFT_ON != 0 || (!right && e.isAltPressed)
        var mods = (if (e.isShiftPressed) SHIFT else 0) or (if (e.isCtrlPressed) CTRL else 0) or (if (left) ALT else 0)
        val numberPadMoves = !e.isNumLockOn && e.keyCode in PAD_MOVES
        (if (numberPadMoves) PAD_MOVES[e.keyCode] else NAMED[e.keyCode])?.let {
            accent = 0
            key(it, if (right) mods or ALT else mods)
            return true
        }
        val plain = e.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv()
        val pad = e.keyCode - KeyEvent.KEYCODE_NUMPAD_0
        val base = if (pad in 0..9) '0'.code + pad else e.getUnicodeChar(plain)
        val third = if (right) e.getUnicodeChar(plain or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON) else 0
        // The right Alt writes a third character where the layout has one, and is an ordinary Alt elsewhere.
        val writes = third != 0 && third != base
        if (right && !writes) mods = mods or ALT
        var c = if (writes) third else base
        if (c == 0) return false
        val held = mods or modifiers.held()
        if (held and (CTRL or ALT) != 0) {
            accent = 0
            // Ctrl+C is the same key also while the keyboard writes Cyrillic or Greek.
            if ((c and KeyCharacterMap.COMBINING_ACCENT != 0 || c > 127) && e.keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) c = 'a'.code + e.keyCode - KeyEvent.KEYCODE_A
            press(c and KeyCharacterMap.COMBINING_ACCENT_MASK, mods)
            return true
        }
        if (c and KeyCharacterMap.COMBINING_ACCENT != 0) {
            c = c and KeyCharacterMap.COMBINING_ACCENT_MASK
            if (accent == 0) {
                accent = c
                return true
            }
        }
        val before = accent
        accent = 0
        val joined = if (before != 0) KeyCharacterMap.getDeadChar(before, c) else 0
        if (joined != 0) press(joined) else {
            if (before != 0) press(before)
            press(c)
        }
        return true
    }

    companion object {
        private val QUEUE = Executors.newSingleThreadExecutor { Thread(it, "typing").apply { isDaemon = true } }
        private const val DELETE = 0x7f

        /** What terminals have always sent for Ctrl with a character; one without a meaning stays itself. */
        fun control(codePoint: Int): Int = when (val c = Character.toLowerCase(codePoint)) {
            in 'a'.code..'z'.code -> c and 0x1f
            ' '.code, '@'.code, '2'.code -> 0
            '['.code, '3'.code -> 0x1b
            '\\'.code, '4'.code -> 0x1c
            ']'.code, '5'.code -> 0x1d
            '^'.code, '6'.code -> 0x1e
            '_'.code, '/'.code, '-'.code, '7'.code -> 0x1f
            '?'.code, '8'.code -> DELETE
            else -> codePoint
        }

        private val NAMED = mapOf(
            KeyEvent.KEYCODE_ENTER to VTermKey.ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER to VTermKey.ENTER,
            KeyEvent.KEYCODE_TAB to VTermKey.TAB, KeyEvent.KEYCODE_ESCAPE to VTermKey.ESCAPE,
            KeyEvent.KEYCODE_DEL to VTermKey.BACKSPACE, KeyEvent.KEYCODE_FORWARD_DEL to VTermKey.DEL, KeyEvent.KEYCODE_INSERT to VTermKey.INS,
            KeyEvent.KEYCODE_DPAD_UP to VTermKey.UP, KeyEvent.KEYCODE_DPAD_DOWN to VTermKey.DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT to VTermKey.LEFT, KeyEvent.KEYCODE_DPAD_RIGHT to VTermKey.RIGHT,
            KeyEvent.KEYCODE_MOVE_HOME to VTermKey.HOME, KeyEvent.KEYCODE_MOVE_END to VTermKey.END,
            KeyEvent.KEYCODE_PAGE_UP to VTermKey.PAGEUP, KeyEvent.KEYCODE_PAGE_DOWN to VTermKey.PAGEDOWN,
        ) + (0..11).associate { KeyEvent.KEYCODE_F1 + it to VTermKey.FUNCTION_1 + it }

        /** The number pad while Num Lock is off. */
        private val PAD_MOVES = mapOf(
            KeyEvent.KEYCODE_NUMPAD_7 to VTermKey.HOME, KeyEvent.KEYCODE_NUMPAD_8 to VTermKey.UP, KeyEvent.KEYCODE_NUMPAD_9 to VTermKey.PAGEUP,
            KeyEvent.KEYCODE_NUMPAD_4 to VTermKey.LEFT, KeyEvent.KEYCODE_NUMPAD_6 to VTermKey.RIGHT,
            KeyEvent.KEYCODE_NUMPAD_1 to VTermKey.END, KeyEvent.KEYCODE_NUMPAD_2 to VTermKey.DOWN, KeyEvent.KEYCODE_NUMPAD_3 to VTermKey.PAGEDOWN,
            KeyEvent.KEYCODE_NUMPAD_0 to VTermKey.INS, KeyEvent.KEYCODE_NUMPAD_DOT to VTermKey.DEL,
        )
    }
}
