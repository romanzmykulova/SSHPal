package cz.netbite.sshpal.term

fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

data class TmuxSession(
    val id: String,
    val name: String,
    val activity: Long,
    val group: String,
    val attached: Int,
    val windows: Int,
    /** Non-empty for a session made by this app: the name of the session it joined. */
    val joined: String,
    /** The tmux it lives in; an id means something else in another one. */
    val place: TmuxPlace? = null,
) {
    val isPhone: Boolean get() = joined.isNotEmpty()
}

data class TmuxWindow(
    val id: String,
    val index: Int,
    val name: String,
    val autoNamed: Boolean,
    val title: String,
    val active: Boolean,
    val bell: Boolean,
    val command: String,
    val path: String,
    val host: String,
    /** Scrolled back: keys would go to tmux instead of the program. */
    val scrolled: Boolean = false,
    val panes: Int = 1,
    /** One pane fills the window and hides the others. */
    val zoomed: Boolean = false,
    /** The tmux it lives in; an id means something else in another one. */
    val place: TmuxPlace? = null,
) {
    /**
     * What a person recognises: a name somebody gave the window, else the title its program set
     * (Claude Code writes its task there), else the program.
     */
    val label: String
        get() = when {
            !autoNamed -> name
            title.isNotBlank() && title != host && !title.startsWith("$host:") -> title.dropWhile { it in MARKS || it.isWhitespace() || it in BRAILLE }.ifBlank { command }
            // Five tabs called bash say nothing; the folder does.
            isShell -> path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
            else -> command.ifBlank { name }
        }

    /** Claude Code spins a braille mark in its title while it works and rests on a star. */
    val working: Boolean get() = title.firstOrNull()?.let { it in BRAILLE } == true

    val isClaude: Boolean get() = working || title.startsWith("✳") || command == "claude"

    val isShell: Boolean get() = command in SHELLS

    private companion object {
        val SHELLS = setOf("bash", "zsh", "sh", "fish", "dash", "ksh")
        const val MARKS = "✳✻✽✶✢·*●"
        val BRAILLE = '\u2801'..'\u28FF'
    }
}

/** One pane of the open window, in cells. */
data class TmuxPane(val id: String, val left: Int, val top: Int, val width: Int, val height: Int)

/** A line between panes: column (upright) or row [at], running [from]..[to]; all counted from 0. */
data class PaneBorder(val upright: Boolean, val at: Int, val from: Int, val to: Int)

/** Pieces of one line are joined, so that it shows and moves as one. */
fun bordersOf(panes: List<TmuxPane>): List<PaneBorder> {
    val pieces = panes.filter { it.left > 0 }.map { PaneBorder(true, it.left - 1, it.top, it.top + it.height - 1) } +
        // A pane title line lies over the topmost panes too; that one cannot move.
        panes.filter { it.top > 1 }.map { PaneBorder(false, it.top - 1, it.left, it.left + it.width - 1) }
    return pieces.groupBy { it.upright to it.at }.flatMap { (_, line) ->
        line.sortedBy { it.from }.fold(listOf<PaneBorder>()) { done, piece ->
            val last = done.lastOrNull()
            if (last != null && piece.from <= last.to + 2) done.dropLast(1) + last.copy(to = maxOf(last.to, piece.to)) else done + piece
        }
    }
}

/** What the server said before the terminal opens. */
data class TmuxState(
    val version: Double?, val sessions: List<TmuxSession>, val now: Long, val upSeconds: Long? = null,
    /** The server said that it has none. */
    val missing: Boolean = false,
) {
    val installed: Boolean get() = version != null
}

/** The person's sessions with their windows; [all] also has the phones' own ones. */
data class Overview(val sessions: List<Pair<TmuxSession, List<TmuxWindow>>>, val all: List<TmuxSession>, val now: Long)

/** How the terminal gets to the person's windows. */
sealed interface AttachPlan {
    /** Run beside the terminal first; may be empty. */
    val prepare: String

    /** The command the terminal runs. */
    val command: String

    data class Tmux(val session: String, override val prepare: String, override val command: String) : AttachPlan
    data class PlainShell(override val prepare: String, override val command: String) : AttachPlan
}

/**
 * The phone joins the person's own tmux session through a session of its own in the same group:
 * same windows, but its own current window and no status line. Its session leaves with it.
 */
class Tmux(private val phoneTag: String, val place: TmuxPlace? = null) {

    /** Before every command; with a [place], `tmux` means the one there. */
    private val env = if (place == null) ENV else ENV + "\n" + Elsewhere.prelude(place)

    fun at(place: TmuxPlace?) = if (place == this.place) this else Tmux(phoneTag, place)

    /** Any commands, in which `tmux` means the one of this place. */
    fun script(commands: String) = "$env\n$commands"

    fun parseLook(output: String): Look? = Elsewhere.parse(output) { where, lines, now -> at(where).run { ownSessions(TmuxState(99.0, lines.mapNotNull(::parseSession), now)) } }

    private fun phoneName(base: String) = "$base-phone-$phoneTag"

    private fun probe() = "$env; command -v tmux >/dev/null 2>&1 || { echo none; exit 0; }; tmux -V; date +%s; " +
        "tmux -u list-sessions -F '$SESSION_FORMAT' 2>/dev/null; echo \"up \$(cut -d. -f1 /proc/uptime 2>/dev/null)\""

    /** In one line, so that it can go openly. */
    fun probeScript(): String = probe() + "; exit 0"

    fun parseProbe(output: String): TmuxState {
        val lines = output.lines().filter { it.isNotBlank() }
        val first = lines.indexOfFirst { it.startsWith("tmux ") }
        if (first < 0) return TmuxState(null, emptyList(), 0, missing = lines.any { it.trim() == "none" })
        // "tmux 3.6", "tmux 3.3a", "tmux next-3.7", "tmux master"
        val version = Regex("""(\d+\.\d+)""").find(lines[first])?.value?.toDoubleOrNull() ?: 99.0
        val now = lines.getOrNull(first + 1)?.trim()?.toLongOrNull() ?: 0
        val up = lines.lastOrNull { it.startsWith("up ") }?.drop(3)?.trim()?.toLongOrNull()
        return TmuxState(version, lines.drop(first + 2).mapNotNull(::parseSession), now, up)
    }

    fun parseSession(line: String): TmuxSession? {
        val f = line.split('\t')
        if (f.size < 7 || !ID.matches(f[0]) || f[0][0] != '$') return null
        return TmuxSession(f[0], f[1], f[2].toLongOrNull() ?: 0, f[3], f[4].toIntOrNull() ?: 0, f[5].toIntOrNull() ?: 0, f[6], place)
    }

    /** The person's own sessions, most recently used first. */
    fun ownSessions(state: TmuxState): List<TmuxSession> =
        state.sessions.filter { !it.isPhone || orphaned(it, state) }
            .map { if (it.isPhone) it.copy(name = it.joined) else it }
            .sortedByDescending { it.activity }

    private fun siblings(s: TmuxSession, state: TmuxState) =
        if (s.group.isEmpty()) emptyList() else state.sessions.filter { it.group == s.group && it.id != s.id && !it.isPhone }

    /** The session it joined was ended while the phone was in it, so it now carries the windows alone. */
    private fun orphaned(s: TmuxSession, state: TmuxState) = s.isPhone && siblings(s, state).isEmpty()

    /**
     * @param wanted session asked for by name, or null for the most recently used one
     * @param last session used from this phone and when (server clock): work done from the phone
     *   does not count as activity of the joined session, so the phone has to remember it
     * @param windowId window to return to after a drop
     * @param text typed into a session that has to be made; only [run] presses Enter
     */
    fun plan(
        state: TmuxState,
        wanted: String?,
        last: Pair<String, Long>?,
        windowId: String?,
        folder: String,
        text: String? = null,
        run: Boolean = false,
    ): AttachPlan {
        if (!state.installed) {
            val cd = if (folder.isBlank()) "cd" else "cd ${folderArg(folder)} 2>/dev/null || cd"
            return AttachPlan.PlainShell("", terminalCommand("$cd; exec \"\${SHELL:-sh}\" -l"))
        }
        val version = state.version!!
        val prepare = StringBuilder(env).append('\n')
        val own = ownSessions(state)

        for (stray in state.sessions.filter { orphaned(it, state) }) {
            if (state.sessions.any { it.name == stray.joined }) continue
            val target = shellQuote("${stray.id}:")
            prepare.append("tmux rename-session -t ${shellQuote(stray.id)} ${literal(stray.joined)}\n")
            for (option in listOf("status", "mouse", "destroy-unattached", "@sshpal")) {
                prepare.append("tmux set-option -u -t $target $option 2>/dev/null\n")
            }
        }

        val remembered = last?.let { (name, at) -> own.firstOrNull { it.name == name }?.takeIf { at >= (own.first().activity) } }
        val base = when {
            wanted != null -> own.firstOrNull { it.name == wanted }
            else -> remembered ?: own.firstOrNull()
        }
        val baseName = base?.name ?: wanted ?: "main"
        if (base == null) {
            prepare.append("tmux -u new-session -d -s ${literal(baseName)}")
            if (folder.isNotBlank()) prepare.append(" -c ${folderArg(plain(folder))}")
            prepare.append(" || exit 1\n")
            if (text != null) prepare.append(typed(shellQuote("=$baseName:"), text, run))
        }

        val phone = phoneName(baseName)
        val mine = state.sessions.filter { it.isPhone && it.name.endsWith("-phone-$phoneTag") && !orphaned(it, state) }
        // Left by a connection the server has not given up yet; the windows stay with their own session.
        mine.filter { it.name != phone }.forEach { prepare.append("tmux kill-session -t ${shellQuote(it.id)} 2>/dev/null\n") }

        // -T: an older tmux stops reading the list at a word it does not know.
        // -N: one that ended a moment ago is not started again, empty, in the place of what the person knows.
        val features = (if (version >= 3.4) " -T RGB,hyperlinks" else if (version >= 3.2) " -T RGB" else "") + if (version >= 3.3 && base != null) " -N" else ""
        val command = if (base != null && mine.any { it.name == phone }) {
            "tmux -u$features attach-session -d -t ${shellQuote("=$phone")}"
        } else {
            val target = shellQuote("=$phone:")
            buildString {
                append("set -- new-session -t ${shellQuote(base?.id ?: "=$baseName")} -s ${literal(phone)}")
                append(" \\; set-option -t $target @sshpal ${shellQuote(baseName)}")
                append(" \\; set-option -t $target status off")
                append(" \\; set-option -t $target mouse on")
                // Older versions cannot do this; there the phone's session waits for the next visit.
                if (version >= 3.4) append(" \\; set-option -t $target destroy-unattached keep-last")
                // A window closed meanwhile would end the whole chain, and the terminal with it.
                if (windowId != null && base != null) {
                    append("; tmux list-windows -t ${shellQuote(base.id)} -F '#{window_id}' | grep -qxF '$windowId' && set -- \"\$@\" \\; select-window -t ${shellQuote("=$phone:$windowId")}")
                }
                append("; tmux -u$features \"\$@\"")
            }
        }
        // The shell outlives the terminal for a moment, also when the connection is cut, and tidies up after it.
        // A session that ended a moment ago would come back empty; a terminal has no time limit.
        val run = "tmux has-session -t ${shellQuote(base?.id ?: "=$baseName")} 2>/dev/null || exit 1; " + if (place == null) command else "K=\$T; T=; $command; T=\$K"
        // Every step beside the terminal is a wait. Whether another tmux is still there has to be asked, though.
        val steps = if (place == null && prepare.length == env.length + 1) "" else prepare.toString()
        return AttachPlan.Tmux(baseName, steps, terminalCommand("$env; trap : HUP; $run; ${endScrolled(baseName)}"))
    }

    /** @param wait for the phone's session, which its terminal is just making */
    fun windowsScript(base: String, wait: Boolean = false): String =
        "$env; " + (if (wait) "n=0; until tmux has-session -t ${shellQuote("=${phoneName(base)}")} 2>/dev/null || [ \$n = 20 ]; do n=\$((n+1)); sleep 0.1; done; " else "") + "tmux -u list-windows -t ${shellQuote("=${phoneName(base)}:")} -F '$WINDOW_FORMAT'; " +
            "tmux list-panes -t ${shellQuote("=${phoneName(base)}:")} -F '#{pane_id}\t#{pane_left}\t#{pane_top}\t#{pane_width}\t#{pane_height}'"

    /** Panes of the open window, from the same answer as the windows. */
    fun parsePanes(output: String): List<TmuxPane> = output.lines().filter { it.startsWith("%") }.mapNotNull { line ->
        val f = line.split('\t')
        if (!ID.matches(f[0])) return@mapNotNull null
        f.drop(1).mapNotNull { it.toIntOrNull() }.takeIf { it.size == 4 }?.let { TmuxPane(f[0], it[0], it[1], it[2], it[3]) }
    }

    fun parseWindows(output: String): List<TmuxWindow> = output.lines().mapNotNull { line ->
        val f = line.split('\t')
        if (f.size < 10 || !ID.matches(f[0]) || f[0][0] != '@') return@mapNotNull null
        TmuxWindow(f[0], f[1].toIntOrNull() ?: 0, f[2], f[3] == "1", f[4], f[5] == "1", f[6] == "1", f[7], f[8], f[9], (f.getOrNull(10)?.toIntOrNull() ?: 0) > 0, f.getOrNull(11)?.toIntOrNull() ?: 1, f.getOrNull(12) == "1", place)
    }

    /** Every session with every window in it. */
    fun overviewScript(): String = probe() + "\necho '$WINDOWS_FOLLOW'\ntmux -u list-windows -a -F '#{session_id}\t$WINDOW_FORMAT' 2>/dev/null\nexit 0"

    fun parseOverview(output: String): Overview {
        val state = parseProbe(output.substringBefore(WINDOWS_FOLLOW))
        val windows = output.substringAfter(WINDOWS_FOLLOW, "").lines().filter { '\t' in it }.groupBy({ it.substringBefore('\t') }, { it.substringAfter('\t') })
        return Overview(ownSessions(state).map { it to parseWindows(windows[it.id].orEmpty().joinToString("\n")) }, state.sessions, state.now)
    }

    /** Remembers that this phone, and nobody at the computer, scrolled the pane back. */
    fun markScrolled(base: String): String {
        val pane = shellQuote("=${phoneName(base)}:")
        return "$env; tmux if-shell -F -t $pane '#{pane_in_mode}' ${shellQuote("set-option -p @sshpal_scrolled 1")}"
    }

    /** Ends the views this phone scrolled back; a person reading back at the computer keeps the place. */
    private fun endScrolled(base: String): String =
        "tmux list-panes -s -t ${shellQuote("=$base:")} -F '#{pane_id} #{pane_in_mode}#{@sshpal_scrolled}' 2>/dev/null | while read -r p m; do " +
            "[ \"\$m\" = 11 ] && tmux send-keys -t \"\$p\" -X cancel; case \$m in ?1) tmux set-option -pu -t \"\$p\" @sshpal_scrolled;; esac; done 2>/dev/null; :"

    /** @param onlyIfWatched leaves everything as it is when no computer is attached */
    fun leaveScrolled(base: String, onlyIfWatched: Boolean): String =
        "$env; " + (if (onlyIfWatched) "[ \"\$(tmux display-message -p -t ${shellQuote("=$base:")} '#{session_attached}')\" = 0 ] || { ${endScrolled(base)}; }" else endScrolled(base)) + "; :"

    fun selectWindow(base: String, windowId: String, leaving: Boolean = false) =
        "$env; ${if (leaving) endScrolled(base) + "; " else ""}tmux select-window -t ${shellQuote("=${phoneName(base)}:$windowId")}"

    /**
     * Opens a window for the phone only; the computer stays where it is. [text] is typed as if by
     * hand, and only [run] presses Enter.
     */
    fun newWindow(base: String, folder: String, text: String?, run: Boolean, name: String? = null): String = buildString {
        append("$env\n")
        append("w=\$(tmux -u new-window -P -F '#{window_id}' -t ${shellQuote("=${phoneName(base)}:")}")
        if (name != null) append(" -n ${literal(name)}")
        if (folder.isNotBlank()) append(" -c ${folderArg(plain(folder))}")
        append(") || exit 1\n")
        if (text != null) append(typed("\"\$w\"", text, run))
    }

    private fun typed(target: String, text: String, run: Boolean) = buildString {
        // Let the shell print its prompt first, or the text appears twice.
        append("sleep 0.6\n")
        append("tmux send-keys -l -t $target -- ${shellQuote(singleLine(text))}\n")
        if (run) append("tmux send-keys -t $target Enter\n")
    }

    /** Leaves the scrolled-back view, if it is in one. */
    fun backToLive(base: String): String {
        val pane = shellQuote("=${phoneName(base)}:")
        return "$env; tmux if-shell -F -t $pane '#{pane_in_mode}' ${shellQuote("send-keys -X cancel")}"
    }

    fun renameWindow(windowId: String, name: String) =
        if (name.isBlank()) "$env; tmux set-option -w -t $windowId automatic-rename on"
        else "$env; tmux rename-window -t $windowId ${literal(name)}"

    /** tmux calls panes beside each other a horizontal split; people call the line between them vertical. */
    fun split(windowId: String, beside: Boolean) =
        "$env; tmux split-window ${if (beside) "-h" else "-v"} -c '#{pane_current_path}' -t $windowId"

    /** Ends the newest pane, never the only one: ids only grow, so the highest is the last split. */
    fun closeLastSplit(windowId: String): String =
        "$env; p=\$(tmux list-panes -t $windowId -F '#{pane_id}' | tr -d % | sort -n | sed 1d | tail -n 1); " +
            "[ -n \"\$p\" ] || { echo 'no split here'; exit 1; }; tmux kill-pane -t \"%\$p\""

    fun toggleZoom(windowId: String) = "$env; tmux resize-pane -Z -t $windowId"
    fun nextPane(windowId: String) = "$env; tmux select-pane -t $windowId.+"

    fun selectPane(paneId: String) = "$env; tmux select-pane -t '$paneId'"

    fun closeWindow(windowId: String) = "$env; tmux kill-window -t $windowId"

    fun renameSession(base: String, name: String) = buildString {
        append("$env; tmux rename-session -t ${shellQuote("=$base")} ${literal(name)} || exit 1\n")
        append("tmux set-option -t ${shellQuote("=${phoneName(base)}:")} @sshpal ${shellQuote(name)} 2>/dev/null\n")
        append("tmux rename-session -t ${shellQuote("=${phoneName(base)}")} ${literal(phoneName(name))} 2>/dev/null\n:")
    }

    /** Ends the session with its programs: every phone session shares its windows and has to go too. */
    fun endSession(session: TmuxSession, all: List<TmuxSession>): String {
        val ids = all.filter { it.group.isNotEmpty() && it.group == session.group && it.isPhone }.map { it.id } + session.id
        return "$env\n" + ids.distinct().joinToString("\n") { "tmux kill-session -t ${shellQuote(it)}" }
    }

    /** The window's text with wrapped lines joined, for reading and copying. */
    fun history(base: String, lines: Int = 3000) =
        "$env; tmux -u capture-pane -p -J -S -$lines -t ${shellQuote("=${phoneName(base)}:")}"

    /** The same with the pane's width before it, and whether its program keeps no history. */
    fun paneText(base: String, lines: Int = 1500) =
        "$env; tmux display-message -p -t ${shellQuote("=${phoneName(base)}:")} '#{pane_width} #{alternate_on}' || exit 1; tmux -u capture-pane -p -J -S -$lines -t ${shellQuote("=${phoneName(base)}:")}"

    companion object {
        private const val WINDOWS_FOLLOW = "## windows"

        /** Ids go into commands, and the answer may come from another user's tmux: nothing but a number may follow the sign. */
        private val ID = Regex("[$@%][0-9]{1,9}")

        /** What tmux answers to somebody who types tmux inside tmux. */
        private const val NESTED = "sessionsshouldbenestedwithcare"
        private val DRAWING = Regex("\u001b(\\[[0-9;?]*[ -/]*[@-~]|[()][0-9A-Za-z])|[\\s\u0000-\u001f]")

        /** Reads through line breaks and cursor moves: in a narrow pane the sentence stands on several lines. */
        fun refusesNesting(output: String): Boolean = NESTED in DRAWING.replace(output, "")

        private val ANSWER = Regex("\u001b\\[[48];[0-9;]*t|\u001b\\[\\?[0-9;]*\\\$y|\u001b\\[0n|\u001bP[01]\\\$r[^\u001b]*\u001b\\\\|\u001b\\[[?>][0-9;]*c|\u001bP>\\|[^\u001b]*\u001b\\\\")

        /** The answers of a terminal to what it is and how large, when [bytes] are nothing else. A key never looks like one. */
        fun answers(bytes: ByteArray): List<String>? {
            if (bytes.size < 4 || bytes[0] != 0x1b.toByte()) return null
            val text = String(bytes, Charsets.ISO_8859_1)
            return ANSWER.findAll(text).map { it.value }.toList().takeIf { all -> all.isNotEmpty() && all.sumOf { it.length } == text.length }
        }

        /** Turned into underscores by tmux itself; the app has to know the resulting name. */
        fun sessionName(text: String) = text.trim().replace(Regex("[.:]"), "_")

        /** A name for a session nobody named: its folder, or "main", with a number when taken. */
        fun freeName(folder: String, taken: Collection<String>): String {
            val base = sessionName(folder.trim().trimEnd('/').substringAfterLast('/')).takeUnless { it.isEmpty() || it == "~" } ?: "main"
            return unused(base, taken)
        }

        fun unused(name: String, taken: Collection<String>) = generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name-$it" }.first { it !in taken }

        /** A command shell without a profile misses the usual places on some systems, and a language: without one, shells mangle diacritics. */
        const val ENV = "PATH=\"\$PATH:/usr/local/bin:/opt/homebrew/bin:\$HOME/.local/bin\"; export PATH; unset TMUX; " +
            "[ -n \"\$LC_ALL\$LC_CTYPE\$LANG\" ] || export LANG=C.UTF-8"

        const val SESSION_FORMAT =
            "#{session_id}\t#{session_name}\t#{session_activity}\t#{session_group}\t#{session_attached}\t#{session_windows}\t#{@sshpal}"
        private const val WINDOW_FORMAT =
            "#{window_id}\t#{window_index}\t#{window_name}\t#{automatic-rename}\t#{pane_title}\t#{window_active}\t" +
                "#{window_bell_flag}\t#{pane_current_command}\t#{pane_current_path}\t#{host}\t#{pane_in_mode}\t" +
                "#{window_panes}\t#{window_zoomed_flag}"

        /** tmux expands names and folders it is given, and `#(…)` in them runs a command. A doubled # is only a sign. */
        private fun plain(text: String) = text.replace("#", "##")
        private fun literal(name: String) = shellQuote(plain(name))

        /** Quoted, with a leading ~ left to the shell. */
        fun folderArg(folder: String): String = when {
            folder == "~" -> "\"\$HOME\""
            folder.startsWith("~/") -> "\"\$HOME\"/" + shellQuote(folder.drop(2))
            else -> shellQuote(folder)
        }

        /** A line break would run the command. */
        fun singleLine(text: String) = harmless(text).replace(Regex("\\n+"), " ").trim()

        private fun terminalCommand(script: String) =
            "exec env COLORTERM=truecolor sh -c ${shellQuote(script)}"
    }
}
