package cz.netbite.sshpal.term

import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A pane in which an agent asks. */
data class AskingPane(val pane: String, val window: String, /** The one of its window that takes the keys. */ val active: Boolean, val asking: Asking)

/** The open pane's text; [onlyScreen] when its program keeps no history. */
class PaneText(val text: String, val width: Int, val onlyScreen: Boolean)

/** Whether an agent runs there; a guess good enough to choose how its text is shown, and for nothing else. */
val TmuxWindow.isAgent get() = isClaude || command == "codex" || command == "node" || Agents.VERSION.matches(command)

/** How many windows of a server work, wait for an answer, or stopped while nobody looked. */
data class AgentCount(val waiting: Int, val working: Int, val stopped: Int)

enum class Outcome {
    /** On its way, or sent and not yet seen to do anything. */
    Sending, Sent,
    /** The question is gone from the screen. */
    Answered,
    /** The program moved its mark to the choice and wants Enter as well. */
    OnlyMarked,
    /** Sent, and the same question still stands there. */
    Unchanged,
    /** Not sent. */
    OtherQuestion, Scrolled, Synchronized, TooLate, NoConnection,
    /** The connection broke at the moment of sending. */
    Unknown;

    val busy get() = this == Sending || this == Sent
}

data class Answering(val question: Question, val choice: Choice, val outcome: Outcome)

/**
 * Which agents of a server wait for the person, read from the visible lines of their panes, and the way an answer goes
 * back. Nothing here runs by itself: a screen that is open calls [look].
 */
class Agents(private val exec: suspend (String) -> String?, private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private val _asking = MutableStateFlow<List<AskingPane>>(emptyList())
    val asking: StateFlow<List<AskingPane>> = _asking.asStateFlow()

    private val _answering = MutableStateFlow<Answering?>(null)
    val answering: StateFlow<Answering?> = _answering.asStateFlow()

    private class Known(val sum: String, val asking: Asking?)
    private var known = emptyMap<String, Known>()
    private val looking = Mutex()

    suspend fun look() = looking.withLock {
        val said = exec(lookScript(known.mapValues { it.value.sum }.filterValues { it != NO_SUM }))
        if (said == null || !said.endsWith(END)) return@withLock
        val fresh = HashMap<String, Known>()
        val found = mutableListOf<AskingPane>()
        var i = 0
        val lines = said.lines()
        while (i < lines.size) {
            val f = lines[i++].split(' ')
            val screen = mutableListOf<String>()
            while (i < lines.size && lines[i].startsWith("|")) screen += lines[i++].drop(1)
            if (f.size != 7 || f[0] != "pane" || !PANE.matches(f[1]) || !WINDOW.matches(f[2])) continue
            val now = if (screen.isEmpty()) known[f[1]]?.takeIf { it.sum == f[6] } ?: continue else Known(f[6], Prompts.read(f[1], screen.joinToString("\n").removeSuffix(".")))
            fresh[f[1]] = now
            // While it is scrolled back, or shares its keys with other panes, a digit would go elsewhere.
            if (now.asking != null) found += AskingPane(f[1], f[2], f[3] == "1", if (f[4] == "0" && f[5] == "0") now.asking else now.asking.copy(question = null))
        }
        known = fresh
        _asking.value = found
    }

    /** Forgets the last answer's result, for example when the person has read it. */
    fun seen() = _answering.update { if (it?.outcome?.busy == true) it else null }

    /**
     * Sends the number of [choice], if [question] still stands in its pane. The server compares and sends in one step:
     * a question that comes between the tap and its arrival gets nothing. Never Enter, which could answer the next one.
     */
    suspend fun answer(question: Question, choice: Choice) {
        if (_answering.value?.outcome?.busy == true || choice !in question.choices) return
        fun say(outcome: Outcome) { _answering.value = Answering(question, choice, outcome) }
        say(Outcome.Sending)
        val tapped = clock()
        try {
            val sent = send(question, choice, tapped)
            say(sent)
            if (sent != Outcome.Sent) return look()
            say(confirm(question, choice))
            look()
        } finally {
            if (_answering.value?.outcome?.busy == true) say(Outcome.Unknown)
        }
    }

    private suspend fun send(question: Question, choice: Choice, tapped: Long): Outcome {
        val first = exec(screenScript(question.pane)) ?: return Outcome.NoConnection
        val until = (first.substringBefore('\n').removePrefix("now ").toLongOrNull() ?: return Outcome.OtherQuestion) + PATIENCE / 1000
        var screen = screenOf(first)
        repeat(TRIES) {
            if (clock() - tapped > PATIENCE) return Outcome.TooLate
            if (Prompts.read(question.pane, screen.removeSuffix("."))?.question != question) return Outcome.OtherQuestion
            val said = exec(sendScript(question.pane, screen, choice.number, until)) ?: return Outcome.Unknown
            when (said.substringBefore('\n')) {
                "sent" -> return Outcome.Sent
                "late" -> return Outcome.TooLate
                "scrolled" -> return Outcome.Scrolled
                "synchronized" -> return Outcome.Synchronized
                // Something moved since the last reading, a clock for example: look again whether it is still this question.
                "changed" -> screen = screenOf(said)
                else -> return Outcome.Unknown
            }
        }
        return Outcome.OtherQuestion
    }

    private suspend fun confirm(question: Question, choice: Choice): Outcome {
        val until = clock() + CONFIRM
        var last: Asking? = null
        var read = false
        while (clock() < until) {
            delay(200)
            val said = exec(screenScript(question.pane)) ?: continue
            read = true
            last = Prompts.read(question.pane, screenOf(said).removeSuffix("."))
            if (last?.question?.asked != question.asked) return Outcome.Answered
        }
        return if (!read) Outcome.Unknown else if (last?.selected == choice.number && choice.number != 1) Outcome.OnlyMarked else Outcome.Unchanged
    }

    private fun screenOf(said: String) = said.lines().filter { it.startsWith("|") }.joinToString("\n") { it.drop(1) }

    companion object {
        /** Claude Code can appear under its version number. */
        internal val VERSION = Regex("""\d+\.\d+\.\d+""")
        private val PANE = Regex("%[0-9]{1,9}")
        private val WINDOW = Regex("@[0-9]{1,9}")
        private const val END = "## end"
        private const val NO_SUM = "none"
        private const val TRIES = 6

        /** An answer older than this is not sent any more. */
        private const val PATIENCE = 10_000L
        private const val CONFIRM = 4_000L

        /** The dot keeps the empty rows at the end, which the shell would drop. */
        private fun capture(pane: String) = "x=\$(tmux -u capture-pane -p -J -t $pane 2>/dev/null </dev/null; echo .)"
        private const val SHOW = "printf '%s\\n' \"\$x\" | sed 's/^/|/'"

        /**
         * Every pane in which an agent runs (`node` is how Codex appears when npm installed it); its lines only when they
         * hold the words of a help line and differ from what the phone has.
         */
        fun lookScript(known: Map<String, String>) = """
            known=${shellQuote(known.entries.joinToString(" ", " ", " ") { "${it.key}:${it.value}" })}
            tmux -u list-panes -a -F '#{pane_id} #{window_id} #{pane_active} #{?pane_synchronized,1,0} #{?pane_in_mode,1,0} #{pane_current_command}' 2>/dev/null </dev/null | sort -u | while read -r p w a s m c; do
              case ${'$'}c in claude|claude.exe|codex|node|[0-9]*.[0-9]*.[0-9]*) ;; *) continue;; esac
              ${capture("\"\$p\"")}
              case ${'$'}(printf '%s' "${'$'}x" | tr -s ' \n' '  ') in *"sc to cancel"*|*"sc to exit"*|*"enter to submit a"*|*"g to edit in"*) ;; *) continue;; esac
              k=${'$'}(printf '%s' "${'$'}x" | { cksum || md5sum; } 2>/dev/null | cut -d ' ' -f 1)
              [ -n "${'$'}k" ] || k=$NO_SUM
              echo "pane ${'$'}p ${'$'}w ${'$'}a ${'$'}s ${'$'}m ${'$'}k"
              case ${'$'}known in *" ${'$'}p:${'$'}k "*) ;; *) $SHOW;; esac
            done
            echo '$END'
        """.trimIndent()

        fun screenScript(pane: String) = "echo \"now \$(date +%s)\"\n${capture(checked(pane))}\n$SHOW"

        /** Compares the whole screen with [screen] and only then types [number]; [until] is on the server's clock. */
        fun sendScript(pane: String, screen: String, number: Int, until: Long): String {
            require(number in 1..9)
            val p = checked(pane)
            // Line by line: the screen inside must not be touched by any trimming.
            return listOf(
                "want=${shellQuote(screen)}",
                "s=\$(tmux display-message -p -t $p '#{?pane_in_mode,1,0}#{?pane_synchronized,1,0}' 2>/dev/null </dev/null)",
                "case \$s in 00) ;; 1?) echo scrolled; exit 0;; 01) echo synchronized; exit 0;; *) echo gone; exit 0;; esac",
                "[ \"\$(date +%s)\" -le $until ] || { echo late; exit 0; }",
                capture(p),
                "[ \"\$x\" = \"\$want\" ] && { tmux send-keys -l -t $p $number </dev/null && echo sent; exit 0; }",
                "echo changed",
                SHOW,
            ).joinToString("\n")
        }

        private fun checked(pane: String) = "'${pane.also { require(PANE.matches(it)) }}'"

        /** Codex says it in the title: "[ ! ] Action Required", its mark blinking. */
        private val TITLE = Regex("""^\[ [!.] ] Action Required\b.*""")

        fun waiting(windows: List<TmuxWindow>, asking: List<AskingPane>): Set<String> =
            asking.map { it.window }.toSet() + windows.filter { TITLE.matches(it.title) && !it.isShell }.map { it.id }

        fun count(seen: Overview?, asking: List<AskingPane>, finished: Set<String>): AgentCount {
            val windows = seen?.sessions.orEmpty().flatMap { it.second }.distinctBy { it.id }
            val ids = windows.map { it.id }.toSet()
            val waiting = waiting(windows, asking) intersect ids
            return AgentCount(waiting.size, windows.count { it.working && it.id !in waiting }, ((finished intersect ids) - waiting).size)
        }
    }
}
