package cz.netbite.sshpal.term

/** One choice as the agent offers it. [more] is what stands under it: the rest of a broken line, or an explanation. */
data class Choice(val number: Int, val text: String, val more: String = "")

/**
 * A question that waits in a pane. Two are the same only when everything around them is the same too: agents ask
 * "Do you want to proceed?" about one command after another.
 */
data class Question(
    val pane: String,
    /** Empty when nobody can tell the program's own words from what stands in the command. */
    val title: String,
    val choices: List<Choice>,
    /** The question's own lines, without the mark that shows which choice is selected. */
    val asked: List<String>,
    /** What stands over it, without lines that only count seconds. */
    val above: List<String>,
    /** The tmux in which [pane] is. */
    val place: TmuxPlace? = null,
)

/** What the visible lines of a pane say. [question] is null when it asks in a way a single digit cannot answer. */
data class Asking(
    val question: Question?, val selected: Int,
    /** Empty rows under the question. */
    val below: Int,
    /** How many cells the lines over it fill at least; null when its beginning is not on the screen, as far as anybody can tell. */
    val over: List<Int>? = null,
)

/** Finds the questions of Claude Code and Codex. Whatever is not surely one is none. */
object Prompts {
    private val CHOICE = Regex("""^\s{0,4}(?:([❯›])\s*)?(\d{1,2})\.\s+(\S.*)$""")
    private val MARKED = Regex("""^\s{0,4}[❯›]\s+\S.*$""")
    private val RULE = Regex("""^\s*[╭╰]?[─━╌┄═▔▁]{8,}[╮╯]?\s*$""")

    /** Over a whole question. Dashed ones stand inside of it, around the command; what is set in belongs to the command. */
    private val TOP = Regex("""^[╭╰]?[─━▔▁]{8,}[╮╯]?\s*$""")
    private val TICKS = Regex("""^\s*(?:[·✢✳✶✻✽∗*•◦\u2801-\u28FF]\s.*|⎿\s+Running…\s*)\((?:\d+h )?(?:\d+m )?\d+s\b.*$""")
    private val SEVERAL = Regex("""^(?:\[.?]|[☐☑☒◯◉◻◼]).*""")

    /** A digit would be typed into the field that is open there. */
    private val TYPES = Regex("""^(?:Type something|.*\band tell Claude what to do next\b).*""")

    /** A key and what it does. No other signs: a pager's or a shell's line under the question must not pass for a part of it. */
    private const val KEY = "[A-Za-z0-9←→↑↓/+ -]{1,60}"

    /** The help line that ends every question; nothing may stand under it. */
    private val HELP = listOf(
        Regex("""Esc to cancel(?: · $KEY)*"""),
        Regex("""Enter to (?:select|confirm)(?: · $KEY)* · Esc to (?:cancel|exit)(?: · $KEY)*"""),
        Regex("""ctrl[-+]g to edit in $KEY(?: · [~/][^·]{1,200})?"""),
        Regex("""Press enter to confirm or esc to cancel(?: or \S+ to open thread)?"""),
        Regex("""(?:option \d+/\d+ \| )?tab to add notes \| enter to submit (?:answer|all)(?: \| $KEY)*"""),
    )

    /** In the place of lines the program had no room for: what is asked cannot be read, here or in the terminal. */
    private val LEFT_OUT = Regex(""".*(?:\[\s*(?:…|\.\.\.)\s*\+?\d+ (?:more )?lines?\b|(?:…|\.\.\.)\s*\+?\d+ (?:more )?lines?\b).*""")

    /** Codex asks whether something may run, and shows it between its own words and the choices. */
    private val CONFIRMS = HELP[3]
    private val CODEX_ASKS = Regex("""Would you like to (?:run the following command|make the following edits|grant these permissions)\?|Do you want to approve network access to "[^" ]{1,100}"\?""")

    fun isRule(line: String) = RULE.matches(line)
    fun ticks(line: String) = TICKS.matches(line)

    fun read(pane: String, screen: String, place: TmuxPlace? = null): Asking? {
        val all = screen.lines().map { it.replace('\u00A0', ' ').trimEnd() }
        val lines = all.dropLastWhile { it.isEmpty() }
        val help = helpFrom(lines) ?: return null
        val body = lines.subList(0, help).dropLastWhile { it.isEmpty() }
        val first = body.indexOfLast { CHOICE.matchEntire(it)?.groupValues?.get(2) == "1" }
        val below = all.size - lines.size
        val found = if (first < 0) null else choices(body.subList(first, body.size))
        // Not to be answered by a digit, but somebody has to: a list with marks to set, or one that scrolls.
        if (found == null) return if (body.takeLast(40).any(MARKED::matches)) Asking(null, 0, below) else null
        val (choices, selected) = found
        val chosen = choices.firstOrNull { it.number == selected } ?: return null
        if (TYPES.matches(chosen.text) || choices.size !in 2..9 || choices.any { SEVERAL.matches(it.text) }) return Asking(null, selected, below)
        val rule = body.subList(0, first).indexOfLast(TOP::matches)
        // The first such words count: the command under them may hold the same ones again.
        val codex = CONFIRMS.matches(joined(lines.subList(help, lines.size)))
        val head = if (codex) (rule + 1 until first).firstOrNull { i -> body[i].isNotBlank() && (i == 0 || body[i - 1].isBlank()) && CODEX_ASKS.matches(joined(paragraph(body, i, first))) } else null
        val start = head ?: (rule + 1)
        val title = if (codex) head?.let { paragraph(body, it, first) }.orEmpty() else body.subList(start, first).dropLastWhile { it.isBlank() }.takeLastWhile { it.isNotBlank() && !isRule(it) }.takeLast(4)
        if (title.isEmpty() && !codex) return null
        if (body.subList(start, body.size).any(LEFT_OUT::matches)) return Asking(null, selected, below)
        return Asking(
            Question(
                pane, shown(joined(title)), choices.map { Choice(it.number, shown(it.text), shown(it.more)) },
                asked = lines.subList(start, lines.size).map { l -> CHOICE.matchEntire(l)?.let { l.replaceFirst(Regex("[❯›]"), " ") } ?: l },
                above = lines.subList(0, start).filterNot(::ticks),
                place = place,
            ),
            selected, below, lines.subList(0, start).map(::cells).takeIf { head != null || !codex && rule >= 0 },
        )
    }

    /** Signs that stand on another one take no cell; wide ones are counted as one, which only errs on the careful side. */
    fun cells(line: String) = line.codePoints().filter { Character.getType(it).toByte() !in listOf(Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT) }.count().toInt()

    private fun joined(lines: List<String>) = lines.joinToString(" ") { it.trim() }.replace(Regex("\\s+"), " ")
    private fun paragraph(lines: List<String>, from: Int, to: Int) = lines.subList(from, to).takeWhile { it.isNotBlank() }

    /** A narrow pane breaks the help line too. */
    private fun helpFrom(lines: List<String>): Int? = (minOf(5, lines.size) downTo 1).map { lines.size - it }.firstOrNull { from ->
        val part = lines.subList(from, lines.size)
        part.all { it.isNotBlank() } && joined(part).let { text -> HELP.any { it.matches(text) } }
    }

    /** All choices numbered from 1 and the selected one; null when anything among them does not belong there. */
    private fun choices(lines: List<String>): Pair<List<Choice>, Int>? {
        val found = mutableListOf<Choice>()
        var selected = 0
        for (line in lines) {
            val m = CHOICE.matchEntire(line)
            when {
                m != null && m.groupValues[2].toInt() == found.size + 1 -> {
                    if (m.groupValues[1].isNotEmpty()) { if (selected != 0) return null; selected = found.size + 1 }
                    // Codex sets the explanation beside the choice.
                    val parts = m.groupValues[3].split(Regex("\\s{2,}"), 2)
                    found += Choice(found.size + 1, parts[0], parts.getOrElse(1) { "" })
                }
                line.isBlank() || isRule(line) -> Unit
                line.startsWith("  ") -> found[found.lastIndex] = found.last().let { it.copy(more = (it.more + " " + line.trim()).trim()) }
                else -> return null
            }
        }
        return if (selected == 0) null else found to selected
    }

    /** One line as it stands, without what would hide or turn a part of it. */
    fun plain(line: String) = line.takeWhile { it == ' ' } + shownAll(line.trimStart(' '))

    /** For a button: nothing that hides, reverses or breaks the text. */
    fun shown(text: String) = shownAll(text).replace(Regex(" {2,}"), " ").trim()

    private fun shownAll(text: String) = buildString {
        text.codePoints().forEach { c ->
            when (Character.getType(c).toByte()) {
                Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> append(' ')
                Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED -> append('\uFFFD')
                else -> appendCodePoint(c)
            }
        }
    }
}
