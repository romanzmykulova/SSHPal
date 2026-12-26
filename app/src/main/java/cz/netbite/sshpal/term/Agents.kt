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
data class AskingPane(
    val pane: String,
    val window: String,
    /** The one of its window that takes the keys. */
    val active: Boolean,
    val asking: Asking,
    /** Ids repeat from one tmux to the next. */
    val place: TmuxPlace? = null,
)

/** The open pane's text; [onlyScreen] when its program keeps no history. */
class PaneText(val text: String, val width: Int, val onlyScreen: Boolean)

/** Whether an agent runs there; a guess good enough to choose how its text is shown, and for nothing else. */
val TmuxWindow.isAgent get() = isClaude || command == "codex" || command == "node" || Agents.VERSION.matches(command)

/** How many windows of a server work, wait for an answer, or stopped while nobody looked. */
data class AgentCount(val waiting: Int, val working: Int, val stopped: Int)

enum class Outcome {
    /** On its way, or sent and not yet seen to do anything. */
    Sending, Sent,
    /** The screen shows another question or none. */
    Answered,
    /** The program moved its mark to the choice and wants Enter as well. */
    OnlyMarked,
    /** Sent, and the same question still stands there. */
    Unchanged,
    /** Not sent. */
    OtherQuestion, Scrolled, Synchronized, TooLate, TooOld, NoConnection,
    /** The connection broke at the moment of sending. */
    Unknown;

    val busy get() = this == Sending || this == Sent
}

data class Answering(val question: Question, val choice: Choice, val outcome: Outcome)

/**
 * Which agents of a server wait for the person, read from the visible lines of their panes, and the way an answer goes
 * back. Nothing here runs by itself: a screen that is open calls [look].
 *
 * @param exec runs a script in which `tmux` means the one at the given place
 * @param here the tmux that is open now; an answer goes to the one its question was read from
 */
class Agents(
    private val exec: suspend (TmuxPlace?, String) -> String?,
    private val here: () -> TmuxPlace? = { null },
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    /** The same for a question that may wait a moment for others. */
    private val ask: suspend (TmuxPlace?, String) -> String? = exec,
) {
    private val _asking = MutableStateFlow<List<AskingPane>>(emptyList())
    val asking: StateFlow<List<AskingPane>> = _asking.asStateFlow()

    private val _answering = MutableStateFlow<Answering?>(null)
    val answering: StateFlow<Answering?> = _answering.asStateFlow()

    private class Known(val sum: String, val asking: Asking?)
    private var known = emptyMap<String, Known>()
    private var knownAt: TmuxPlace? = null
    private val looking = Mutex()

    suspend fun look() = looking.withLock {
        val place = here()
        if (place != knownAt) known = emptyMap()
        knownAt = place
        val said = ask(place, lookScript(known.mapValues { it.value.sum }.filterValues { it != NO_SUM }))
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
            val now = if (screen.isEmpty()) known[f[1]]?.takeIf { it.sum == f[6] } ?: continue else Known(f[6], Prompts.read(f[1], screen.joinToString("\n").removeSuffix("."), place))
            fresh[f[1]] = now
            // While it is scrolled back, or shares its keys with other panes, a digit would go elsewhere.
            if (now.asking != null) found += AskingPane(f[1], f[2], f[3] == "1", if (f[4] == "0" && f[5] == "0") now.asking else now.asking.copy(question = null), place)
        }
        known = fresh
        _asking.value = found
    }

    /** Forgets the last answer's result, for example when the person has read it. */
    fun seen() = _answering.update { if (it?.outcome?.busy == true) it else null }

    /**
     * Sends the number of [choice], if [question] still stands in its pane. tmux itself compares and types in one step:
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
        val first = exec(question.place, screenScript(question.pane)) ?: return Outcome.NoConnection
        val (now, width) = NOW.matchEntire(first.substringBefore('\n'))?.destructured ?: return Outcome.OtherQuestion
        val until = now.toLong() + PATIENCE / 1000
        var screen = screenOf(first)
        repeat(TRIES) {
            if (clock() - tapped > PATIENCE) return Outcome.TooLate
            if (Prompts.read(question.pane, screen.removeSuffix("."), question.place)?.question != question) return Outcome.OtherQuestion
            val said = exec(question.place, sendScript(question.pane, screen, width.toInt(), choice.number, until)) ?: return Outcome.Unknown
            when (said.substringBefore('\n')) {
                "sent" -> return Outcome.Sent
                "late" -> return Outcome.TooLate
                "scrolled" -> return Outcome.Scrolled
                "synchronized" -> return Outcome.Synchronized
                "old" -> return Outcome.TooOld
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
            val said = exec(question.place, screenScript(question.pane)) ?: continue
            read = true
            last = Prompts.read(question.pane, screenOf(said).removeSuffix("."), question.place)
            // The next question can have the same words, about another command over them.
            if (last?.question != question) return Outcome.Answered
        }
        return if (!read) Outcome.Unknown else if (last?.selected == choice.number && choice.number != 1) Outcome.OnlyMarked else Outcome.Unchanged
    }

    private fun screenOf(said: String) = said.lines().filter { it.startsWith("|") }.joinToString("\n") { it.drop(1) }

    companion object {
        /** Claude Code can appear under its version number. */
        internal val VERSION = Regex("""\d+\.\d+\.\d+""")
        private val PANE = Regex("%[0-9]{1,9}")
        private val WINDOW = Regex("@[0-9]{1,9}")
        private val NOW = Regex("now ([0-9]{1,15}) ([0-9]{1,5})")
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

        fun screenScript(pane: String) = "echo \"now \$(date +%s) \$(tmux display-message -p -t ${checked(pane)} '#{pane_width}' 2>/dev/null </dev/null)\"\n${capture(checked(pane))}\n$SHOW"

        /**
         * Asks tmux in which row each line of [screen] stands, and whether its keys go to this pane alone. A line the
         * terminal broke is asked for in pieces of [width]; whatever tmux could read as a sign of its own is any character.
         */
        internal fun rowsOf(screen: String, width: Int): String {
            val rows = screen.removeSuffix(".").lines().flatMap { it.chunked(width.coerceAtLeast(1)) }.map { row ->
                buildString { row.trim().codePoints().forEach { c -> append(if (c == 32 || c < 128 && Character.isLetterOrDigit(c)) c.toChar() else '?') } }
            }.filter { row -> row.any(Char::isLetterOrDigit) }.distinct()
            // tmux takes no command over 16 kB. The question is at the end.
            var room = 6_000
            return "#{pane_in_mode}#{?pane_synchronized,1,0}" + rows.takeLastWhile { row -> room -= row.length + 6; room > 0 }.joinToString("") { "|#{C:$it}" }
        }

        /**
         * Compares the whole screen with [screen] and only then types [number]; [until] is on the server's clock.
         * Between that comparison and the key another question can appear. So tmux says before it where the lines stand,
         * and types only if they stand there still: it reads nothing from the program between those two.
         */
        fun sendScript(pane: String, screen: String, width: Int, number: Int, until: Long): String {
            require(number in 1..9)
            val p = checked(pane)
            // Line by line: the screen inside must not be touched by any trimming.
            return listOf(
                "want=${shellQuote(screen)}",
                "s=\$(tmux display-message -p -t $p '#{?pane_in_mode,1,0}#{?pane_synchronized,1,0}' 2>/dev/null </dev/null)",
                "case \$s in 00) ;; 1?) echo scrolled; exit 0;; 01) echo synchronized; exit 0;; *) echo gone; exit 0;; esac",
                "[ \"\$(date +%s)\" -le $until ] || { echo late; exit 0; }",
                "rows=${shellQuote(rowsOf(screen, width))}",
                "at=\$(tmux display-message -p -t $p \"\$rows\" 2>/dev/null </dev/null)",
                capture(p),
                "if [ \"\$x\" = \"\$want\" ]; then",
                "case \$at in *[!0-9\\|]*|'') echo gone; exit 0;; *[1-9]*) ;; *) echo old; exit 0;; esac",
                "r=\$(tmux if-shell -F -t $p \"#{==:\$rows,\$at}\" \"send-keys -l -t $p $number ; display-message -p sent\" 'display-message -p moved' 2>/dev/null </dev/null)",
                "[ \"\$r\" = moved ] || { echo \"\${r:-unsure}\"; exit 0; }",
                capture(p),
                "fi",
                "echo changed",
                SHOW,
            ).joinToString("\n")
        }

        private fun checked(pane: String) = "'${pane.also { require(PANE.matches(it)) }}'"

        /** Codex says it in the title: "[ ! ] Action Required", its mark blinking. */
        private val TITLE = Regex("""^\[ [!.] ] Action Required\b.*""")

        fun waiting(windows: List<TmuxWindow>, asking: List<AskingPane>): Set<String> =
            windows.filter { w -> asking.any { it.window == w.id && it.place == w.place } || TITLE.matches(w.title) && !w.isShell }.map { it.id }.toSet()

        fun count(seen: Overview?, asking: List<AskingPane>, finished: Set<String>): AgentCount {
            val windows = seen?.sessions.orEmpty().flatMap { it.second }.distinctBy { it.id }
            val ids = windows.map { it.id }.toSet()
            val waiting = waiting(windows, asking)
            return AgentCount(waiting.size, windows.count { it.working && it.id !in waiting }, ((finished intersect ids) - waiting).size)
        }
    }
}
