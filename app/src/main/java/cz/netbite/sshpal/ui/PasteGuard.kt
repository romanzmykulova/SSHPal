package cz.netbite.sshpal.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import cz.netbite.sshpal.R
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.TmuxWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Several lines pasted into a plain shell run one after another. Programs that take a paste as one piece get it at
 * once; tmux does not tell which do, so it is judged by the program, and in doubt the person is asked.
 */
class PasteGuard(private val connection: ServerConnection, private val scope: CoroutineScope, private val insert: (String) -> Unit) {

    class Waiting(val text: String, val window: Any?) {
        val lines = linesOf(text)
    }

    var waiting by mutableStateOf<Waiting?>(null)
        private set
    private var bashTakesWhole: Boolean? = null

    private fun open() = connection.windows.value.firstOrNull { it.active }

    /** An id means something else in another tmux. */
    private fun here() = open()?.let { it.place to it.id }

    fun paste(text: String) {
        if (linesOf(text).size < 2) return insert(text)
        val window = here()
        scope.launch {
            val whole = connection.refreshWindows() && open()?.let { here() == window && takesWhole(it) } == true
            if (whole && here() == window) insert(text) else waiting = Waiting(text, window)
        }
    }

    fun dismiss() {
        waiting = null
    }

    fun confirmed(asked: Waiting) {
        waiting = null
        // The question was about that window.
        if (here() == asked.window) insert(asked.text)
    }

    private suspend fun takesWhole(w: TmuxWindow): Boolean = when {
        w.isClaude || w.command in WHOLE -> true
        w.command == "bash" -> bashTakesWhole ?: connection.exec(BASH, 4_000)?.takeIf { !it.timedOut }?.let { it.output.trim() == "whole" }?.also { bashTakesWhole = it } ?: false
        else -> false
    }

    companion object {
        fun linesOf(text: String) = text.split("\r\n", "\n", "\r").filter { it.isNotBlank() }

        private val WHOLE = setOf("zsh", "fish", "vim", "nvim", "nano", "emacs", "codex", "gemini", "opencode")

        /** Bash does it from 5.1 on, unless its settings say no. */
        private val BASH = """
            grep -qsiE '^[[:space:]]*set[[:space:]]+enable-bracketed-paste[[:space:]]+off' "${'$'}HOME/.inputrc" /etc/inputrc && { echo no; exit; }
            bash -c '[ "${'$'}{BASH_VERSINFO[0]}" -gt 5 ] || { [ "${'$'}{BASH_VERSINFO[0]}" -eq 5 ] && [ "${'$'}{BASH_VERSINFO[1]}" -ge 1 ]; }' && echo whole || echo no
        """.trimIndent()
    }
}

@Composable
fun PasteQuestion(guard: PasteGuard) {
    val asked = guard.waiting ?: return
    ConfirmDialog(
        pluralStringResource(R.plurals.paste_lines_title, asked.lines.size, asked.lines.size),
        stringResource(R.string.paste_lines_text, asked.lines.first().trim().take(120)),
        stringResource(R.string.paste), guard::dismiss, danger = false,
    ) { guard.confirmed(asked) }
}
