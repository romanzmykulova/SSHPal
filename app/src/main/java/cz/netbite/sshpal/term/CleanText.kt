package cz.netbite.sshpal.term

/** A stretch of an agent's output: flowing sentences, or lines that must stay as they are. */
data class Passage(val text: String, val code: Boolean)

/**
 * The output of an agent without what only draws the screen. Lines it broke itself are joined where the next word would
 * not have fitted; whatever could be code, a table or a tool's output keeps its lines.
 */
object CleanText {
    private val EDGE = Regex("""^\s*[╭╰┌└][─━╌]*.*[╮╯┐┘]?$""")
    private val TABLE = Regex("""[┬┼┴├┤]|│.*│.*│""")
    private val SPEAKS = Regex("""^[⏺●•] (.*)$""")
    private val TOOL = Regex("""^[A-Z]\w*(?: \w+)?\(.*""")
    private val PERSON = Regex("""^[❯›>] (.*)$""")
    private val ITEM = Regex("""^(\s*)(?:[-*•]|\d{1,3}[.)])\s+\S.*$""")
    private val CODE = Regex("""^\s{6,}\S.*|.*[;{}]\s*$|^\s*(?:\$ |#!|//|/\*|<[/!a-zA-Z]|\d+ [ +-] ?).*|^\s*[\w.\[\]$>-]+\s*(?:=|:=|\+=)\s.*""")

    fun of(raw: String, width: Int): List<Passage> {
        val found = mutableListOf<Passage>()
        val code = mutableListOf<String>()
        var prose = StringBuilder()
        var last = ""
        var column = 0
        /** A tool's name was the last thing said, so what is set in under it is its output. */
        var tool = false

        fun endProse() { if (prose.isNotBlank()) found += Passage(prose.toString().trim(), false); prose = StringBuilder(); last = "" }
        fun endCode() {
            val lines = code.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
            val by = lines.filter { it.isNotBlank() }.minOfOrNull { l -> l.length - l.trimStart().length } ?: 0
            if (lines.isNotEmpty()) found += Passage(lines.joinToString("\n") { it.drop(by) }, true)
            code.clear()
        }
        fun keep(line: String) { endProse(); code += line }

        for (line in withoutInput(raw.lines().map { it.replace('\u00A0', ' ').trimEnd() })) {
            if (Prompts.ticks(line)) continue
            if (line.isBlank() || Prompts.isRule(line)) {
                if (code.isNotEmpty()) code += "" else endProse()
                continue
            }
            if (TABLE.containsMatchIn(line)) { keep(line); continue }
            if (EDGE.matches(line)) continue
            val speaks = SPEAKS.matchEntire(line)
            val person = PERSON.matchEntire(line)
            if (speaks != null || person != null) {
                endCode(); endProse()
                val text = (speaks ?: person)!!.groupValues[1]
                tool = speaks != null && TOOL.matches(text)
                if (tool) code += text else { if (person != null) prose.append("❯ "); prose.append(text); last = line; column = 2 }
                continue
            }
            val set = line.length - line.trimStart().length
            if (set == 0) tool = false
            if (tool || line.trimStart().startsWith("⎿") || line.trimStart().startsWith("│") || CODE.matches(line)) {
                keep(line.replaceFirst('⎿', ' ').replaceFirst('│', ' '))
                continue
            }
            endCode()
            val item = ITEM.matchEntire(line)
            val broken = last.isNotEmpty() && item == null && set == column && last.length + 1 + line.trim().substringBefore(' ').length > width - 4
            if (broken) prose.append(' ').append(line.trim()) else {
                if (last.isNotEmpty() && prose.isNotEmpty()) prose.append('\n')
                if (item != null) prose.append(" ".repeat((set - 2).coerceIn(0, 8)))
                prose.append(line.trim())
                column = if (item == null) set else line.indexOf(' ', set) + 1
            }
            last = line
        }
        endCode(); endProse()
        return found
    }

    /** The field for the next message at the end, between two rules, is no output. */
    private fun withoutInput(lines: List<String>): List<String> {
        val all = lines.dropLastWhile { it.isBlank() }
        val rules = all.indices.filter { it >= all.size - 14 && Prompts.isRule(all[it]) }.takeLast(2)
        return if (rules.size == 2 && all.size - rules[1] <= 6 && all.getOrNull(rules[0] + 1)?.matches(Regex("""^[│ ]*[❯>›].*""")) == true) all.subList(0, rules[0]) else all
    }
}
