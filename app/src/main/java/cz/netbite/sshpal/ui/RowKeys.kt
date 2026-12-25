package cz.netbite.sshpal.ui

import cz.netbite.sshpal.R
import cz.netbite.sshpal.ui.StickyModifiers.Companion.ALT
import cz.netbite.sshpal.ui.StickyModifiers.Companion.CTRL
import cz.netbite.sshpal.ui.StickyModifiers.Companion.SHIFT
import org.connectbot.terminal.VTermKey

/** One key to press; [code] is a named key, else [character] is typed. */
data class Press(val mods: Int, val code: Int?, val character: Int = 0)

/** A key of the second row: it either presses [keys], one after another, or types [text]. */
data class RowKey(
    val label: String,
    val keys: String = "",
    val text: String = "",
    val enter: Boolean = false,
    val name: Int? = null,
    val repeat: Boolean = false,
    /** Null for a key somebody made. */
    val id: String? = null,
) {
    fun send(typist: Typist) {
        if (keys.isNotEmpty()) parseKeys(keys)?.forEach { if (it.code != null) typist.key(it.code, it.mods) else typist.press(it.character, it.mods) }
        else if (!enter && text.codePointCount(0, text.length) == 1) typist.press(text.codePointAt(0))
        else {
            typist.onAside()
            typist.type(if (enter) text + "\n" else text)
        }
    }
}

object RowKeys {
    private fun char(c: String) = c to RowKey(c, text = c, id = c)
    private fun keys(label: String, keys: String, name: Int? = null, repeat: Boolean = false) = keys to RowKey(label, keys, name = name, repeat = repeat, id = keys)

    /** The order everybody begins with. */
    val standard: List<RowKey> = listOf(
        keys("^C", "Ctrl+C", R.string.key_interrupt), keys("⏎", "Enter", R.string.key_enter), keys("⇧⏎", "Shift+Enter", R.string.key_newline),
        char("/"), char("|"), char("~"), char("-"), keys("⌫", "Backspace", R.string.key_backspace, true),
        keys("home", "Home", R.string.key_home), keys("end", "End", R.string.key_end),
        keys("pgup", "PageUp", R.string.key_page_up, true), keys("pgdn", "PageDown", R.string.key_page_down, true),
    ).map { it.second }

    val more: List<RowKey> = (
        listOf(keys("del", "Delete", R.string.key_delete, true), keys("ins", "Insert"), keys("^D", "Ctrl+D"), keys("^Z", "Ctrl+Z"), keys("^R", "Ctrl+R"), keys("^L", "Ctrl+L"), keys("^B", "Ctrl+B"), keys("^O", "Ctrl+O")) +
            "\\_*&;:=+$#@%!?'\"`()[]{}<>.,".map { char("$it") } + (1..12).map { keys("F$it", "F$it") }
        ).map { it.second }

    private val known = (standard + more).associateBy { it.id }

    fun write(keys: List<RowKey>): String = keys.joinToString("\n") { k ->
        if (k.id != null) "=${k.id}" else listOf(if (k.keys.isNotEmpty()) "k" else if (k.enter) "e" else "t", clean(k.label), clean(k.keys.ifEmpty { k.text })).joinToString("\t")
    }

    fun read(saved: String?): List<RowKey> = saved?.lines()?.mapNotNull { line ->
        if (line.startsWith("=")) return@mapNotNull known[line.drop(1)]
        val f = line.split('\t', limit = 3)
        if (f.size < 3 || f[2].isEmpty()) null
        else when (f[0]) {
            "k" -> RowKey(f[1], keys = f[2]).takeIf { parseKeys(f[2]) != null }
            "t", "e" -> RowKey(f[1], text = f[2], enter = f[0] == "e")
            else -> null
        }
    } ?: standard

    private fun clean(s: String) = s.replace(Regex("[\\t\\r\\n]"), " ")
}

private val NAMES = mapOf(
    "enter" to VTermKey.ENTER, "tab" to VTermKey.TAB, "esc" to VTermKey.ESCAPE, "escape" to VTermKey.ESCAPE, "backspace" to VTermKey.BACKSPACE,
    "delete" to VTermKey.DEL, "del" to VTermKey.DEL, "insert" to VTermKey.INS, "ins" to VTermKey.INS, "home" to VTermKey.HOME, "end" to VTermKey.END,
    "pageup" to VTermKey.PAGEUP, "pgup" to VTermKey.PAGEUP, "pagedown" to VTermKey.PAGEDOWN, "pgdn" to VTermKey.PAGEDOWN,
    "up" to VTermKey.UP, "down" to VTermKey.DOWN, "left" to VTermKey.LEFT, "right" to VTermKey.RIGHT,
) + (1..12).associate { "f$it" to VTermKey.FUNCTION_0 + it }

private val MODIFIERS = mapOf("ctrl+" to CTRL, "alt+" to ALT, "shift+" to SHIFT)

/** Reads for example "Ctrl+B PageUp"; null when something in it is no key. */
fun parseKeys(text: String): List<Press>? = text.trim().split(Regex("\\s+")).map { word ->
    var rest = word
    var mods = 0
    while (true) {
        val (prefix, bit) = MODIFIERS.entries.firstOrNull { rest.length > it.key.length && rest.startsWith(it.key, ignoreCase = true) } ?: break
        mods = mods or bit
        rest = rest.drop(prefix.length)
    }
    val name = rest.lowercase()
    when {
        rest.isEmpty() -> return null
        name in NAMES -> Press(mods, NAMES[name])
        name == "space" -> Press(mods, null, ' '.code)
        rest.codePointCount(0, rest.length) != 1 -> return null
        // People write Ctrl+B and mean the key, not a capital.
        mods and SHIFT != 0 -> Press(mods, null, rest.uppercase().codePointAt(0))
        mods != 0 -> Press(mods, null, name.codePointAt(0))
        else -> Press(0, null, rest.codePointAt(0))
    }
}
