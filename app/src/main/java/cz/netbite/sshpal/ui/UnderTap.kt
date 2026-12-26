package cz.netbite.sshpal.ui

import org.connectbot.terminal.TerminalEmulator

/** Cells of one row, [to] not included. */
data class Span(val row: Int, val from: Int, val to: Int) {
    operator fun contains(cell: Cell) = cell.row == row && cell.column in from until to
}

/** What lies in the terminal under a finger and can be acted on. The next kind joins here and in [underTap]. */
sealed interface Under {
    val spans: List<Span>
}

/** The one place that says what a tap at [cell] means; null leaves the tap to the terminal. */
fun underTap(emulator: TerminalEmulator, cell: Cell): Under? = linkAt(ScreenText.links(emulator, false), cell)
