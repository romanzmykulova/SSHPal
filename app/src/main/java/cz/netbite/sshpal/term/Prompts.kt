package cz.netbite.sshpal.term

/** One choice as the agent offers it. [more] is what stands under it: the rest of a broken line, or an explanation. */
data class Choice(val number: Int, val text: String, val more: String = "")

/**
 * A question that waits in a pane. Two are the same only when everything around them is the same too: agents ask
 * "Do you want to proceed?" about one command after another.
 */
data class Question(
    val pane: String,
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
data class Asking(val question: Question?, val selected: Int, /** Empty rows under the question. */ val below: Int)

/** Finds the questions of Claude Code and Codex. Whatever is not surely one is none. */
object Prompts {
    private val CHOICE = Regex("""^\s{0,4}(?:([❯›])\s*)?(\d{1,2})\.\s+(\S.*)$""")
    private val MARKED = Regex("""^\s{0,4}[❯›]\s+\S.*$""")
    private val RULE = Regex("""^\s*[╭╰]?[─━╌┄═▔▁]{8,}[╮╯]?\s*$""")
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
        val start = body.subList(0, first).indexOfLast(::isRule) + 1
        val title = body.subList(start, first).dropLastWhile { it.isBlank() }.takeLastWhile { it.isNotBlank() }.takeLast(4)
        if (title.isEmpty()) return null
        return Asking(
            Question(
                pane, shown(title.joinToString(" ") { it.trim() }), choices.map { Choice(it.number, shown(it.text), shown(it.more)) },
                asked = lines.subList(start, lines.size).map { l -> CHOICE.matchEntire(l)?.let { l.replaceFirst(Regex("[❯›]"), " ") } ?: l },
                above = lines.subList(0, start).filterNot(::ticks),
                place = place,
            ),
            selected, below,
        )
    }

    /** A narrow pane breaks the help line too. */
    private fun helpFrom(lines: List<String>): Int? = (minOf(5, lines.size) downTo 1).map { lines.size - it }.firstOrNull { from ->
        val part = lines.subList(from, lines.size)
        part.all { it.isNotBlank() } && part.joinToString(" ") { it.trim() }.replace(Regex("\\s+"), " ").let { text -> HELP.any { it.matches(text) } }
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

    /** For a button: nothing that hides, reverses or breaks the text. */
    fun shown(text: String) = buildString {
        text.codePoints().forEach { c ->
            when (Character.getType(c).toByte()) {
                Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> append(' ')
                Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED -> append('\uFFFD')
                else -> appendCodePoint(c)
            }
        }
    }.replace(Regex(" {2,}"), " ").trim()
}
