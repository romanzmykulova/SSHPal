package cz.netbite.sshpal.ui

import cz.netbite.sshpal.drawer.Thing
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.term.TmuxPane
import org.connectbot.terminal.TerminalEmulator

/** Cells of one row, [to] not included. */
data class Span(val row: Int, val from: Int, val to: Int) {
    operator fun contains(cell: Cell) = cell.row == row && cell.column in from until to
}

/** What lies in the terminal under a finger and can be acted on. The next kind joins here and in [underTap]. */
sealed interface Under {
    val spans: List<Span>
}

/** The name of a file that lies in the drawer: only the server can say that a word is one, and for those it did. */
data class Made(val thing: Thing, override val spans: List<Span>) : Under

/** The one place that says what a tap at [cell] means; null leaves the tap to the terminal. */
fun underTap(emulator: TerminalEmulator, cell: Cell, panes: List<TmuxPane>, things: List<Thing>): Under? {
    val link = linkAt(ScreenText.links(emulator, false), cell)
    if (link != null && link.way != Link.Way.Never) return link
    if (things.isEmpty()) return link
    val pane = panes.firstOrNull { cell.column in it.left until it.left + it.width && cell.row in it.top until it.top + it.height }
    val size = emulator.dimensions
    val rows = if (pane == null) 0 until size.rows else pane.top until pane.top + pane.height
    val from = pane?.left ?: 0
    return madeAt(rows.associateWith { ScreenText.columns(emulator, it) }, from, from + (pane?.width ?: size.columns), cell, things) ?: link
}

/** Between these stands a path in a sentence. */
private const val AROUND = "\"'`<>|*?()[]{},;:…=│┃"

/** A path is seldom longer than so many rows. */
private const val ROWS = 3

/** @param rows the text of every row of the pane, one character for each cell; the pane reaches from [from] to [to] */
internal fun madeAt(rows: Map<Int, String>, from: Int, to: Int, cell: Cell, things: List<Thing>): Made? {
    fun row(n: Int) = rows[n]?.padEnd(to)?.substring(from, to)?.replace('\u0000', ' ')?.trimEnd()
    // Programs break a long name near the edge and say nothing about it.
    fun goesOn(n: Int) = (row(n)?.length ?: 0) >= (to - from) * 3 / 4 && row(n + 1) != null
    var first = cell.row
    while (first > cell.row - ROWS && goesOn(first - 1)) first--
    var last = cell.row
    while (last < cell.row + ROWS && goesOn(last)) last++
    // Broken in the middle of a word, or between two.
    for (between in listOf("", " ")) {
        val text = StringBuilder()
        val cells = mutableListOf<Cell?>()
        for (n in first..last) {
            val whole = row(n) ?: return null
            val margin = if (n == first) 0 else whole.length - whole.trimStart().length
            if (n > first) { text.append(between); repeat(between.length) { cells += null } }
            for (i in margin until whole.length) { text.append(whole[i]); cells += Cell(from + i, n) }
        }
        val hits = things.filter { !it.gone && !it.isLink }.mapNotNull { thing ->
            namedAt(text.toString(), thing).firstOrNull { part -> part.any { cells[it] == cell } }?.let { it to thing }
        }
        val longest = hits.maxOfOrNull { (part, _) -> part.count() } ?: continue
        // Two files of one name: nobody can tell which is meant.
        val (part, thing) = hits.filter { it.first.count() == longest }.singleOrNull() ?: return null
        return Made(thing, part.mapNotNull { cells[it] }.groupBy { it.row }.map { (n, all) -> Span(n, all.first().column, all.last().column + 1) })
    }
    return null
}

/** Where [text] names the file, with whatever of its path stands before the name; that has to fit. */
private fun namedAt(text: String, thing: Thing): List<IntRange> = listOfNotNull(thing.target, thing.named).flatMap { path ->
    val name = Paths.name(path)
    generateSequence(text.indexOf(name)) { text.indexOf(name, it + 1) }.takeWhile { it >= 0 }.mapNotNull { at ->
        val end = at + name.length
        val next = text.getOrNull(end)
        if (next != null && (next.isLetterOrDigit() || next in "_-/" || next == '.' && text.getOrNull(end + 1)?.isLetterOrDigit() == true)) return@mapNotNull null
        var begin = at
        while (begin > 0 && !text[begin - 1].isWhitespace() && text[begin - 1] !in AROUND) begin--
        (begin until end).takeIf { fits(text.substring(begin, end), path) }
    }.toList()
}

/** Whether [said] can mean [path]: from its beginning, or the last steps of it. */
private fun fits(said: String, path: String): Boolean = when {
    said.startsWith("/") -> "/" + said.trimStart('/') == path
    said.startsWith("~/") -> path.endsWith(said.drop(1))
    else -> {
        var rest = said
        while (rest.startsWith("./") || rest.startsWith("../")) rest = rest.substringAfter('/')
        // A folder with a space in its name was cut there.
        path.endsWith(rest) && path.getOrNull(path.length - rest.length - 1)?.let { it == '/' || it == ' ' } == true
    }
}
