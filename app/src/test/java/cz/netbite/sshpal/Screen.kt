package cz.netbite.sshpal

import kotlinx.coroutines.flow.StateFlow
import org.connectbot.terminal.TerminalEmulator

/** The visible screen as text. The library keeps its snapshot internal, so tests reach for it by name. */
fun TerminalEmulator.text(): String {
    val flow = javaClass.methods.first { it.name.startsWith("getSnapshot") }.invoke(this) as StateFlow<*>
    val snapshot = flow.value!!
    val lines = snapshot.javaClass.methods.first { it.name.startsWith("getLines") }.invoke(snapshot) as List<*>
    return lines.joinToString("\n") { line -> (line!!.javaClass.methods.first { it.name.startsWith("getText") }.invoke(line) as String).trimEnd() }
}
