package cz.netbite.sshpal.drawer

/** The parts of Markdown that agents write. Everything else stays as the text it is. */
sealed interface Part {
    data class Heading(val level: Int, val text: List<Bit>) : Part
    data class Paragraph(val text: List<Bit>) : Part
    /** [mark] is a dot, a number or a box. */
    data class Item(val depth: Int, val mark: String, val text: List<Bit>) : Part
    data class Quote(val text: List<Bit>) : Part
    data class Code(val lines: List<String>) : Part
    data class Table(val rows: List<List<List<Bit>>>) : Part
    data object Rule : Part
}

data class Bit(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false, val struck: Boolean = false, val link: String? = null)

object Markdown {
    private val HEADING = Regex("""^ {0,3}(#{1,6})\s+(.*?)\s*#*$""")
    private val ITEM = Regex("""^(\s*)([-*+]|\d{1,9}[.)])\s+(.*)$""")
    private val BOX = Regex("""^\[([ xX])]\s+(.*)$""")
    private val FENCE = Regex("""^\s*(`{3,}|~{3,})(.*)$""")
    private val DASHES = Regex("""^:?-+:?$""")
    private val BITS = Regex(
        """\\([\\`*_{}\[\]()#+.!|~>-])|(`+)(.+?)\2(?!`)|!\[([^\]]{0,500})]\(([^)\s]{0,2000})[^)]{0,500}\)|\[([^\]]{1,500})]\(<?([^)>\s]{0,2000})>?(?:\s+"[^"]{0,500}")?\)|<(https?://[^>\s]{1,2000})>|(https?://[^\s<>)\]]{1,2000})|\*\*(?=\S)([^*]{1,2000}?)\*\*|(?<!\w)__(?=\S)([^_]{1,2000}?)__(?!\w)|\*(?=\S)([^*]{1,2000}?)\*|(?<!\w)_(?=\S)([^_]{1,2000}?)_(?!\w)|~~(?=\S)([^~]{1,2000}?)~~""",
    )

    fun parts(lines: List<String>): List<Part> {
        val out = mutableListOf<Part>()
        val open = mutableListOf<String>()
        fun close() { if (open.isNotEmpty()) out += Part.Paragraph(bits(open.joinToString(" "))); open.clear() }
        var i = 0
        // Settings at the top of a file are not text.
        if (lines.firstOrNull()?.trim() == "---") lines.drop(1).take(60).indexOfFirst { it.trim() == "---" }.let { if (it >= 0) i = it + 2 }
        while (i < lines.size) {
            val line = lines[i]
            val fence = FENCE.find(line)
            val heading = HEADING.find(line)
            val item = ITEM.find(line)
            when {
                fence != null -> {
                    close()
                    val sign = fence.groupValues[1]
                    val code = mutableListOf<String>()
                    while (++i < lines.size && !lines[i].trim().let { it.startsWith(sign) && it.all { c -> c == sign[0] } }) code += lines[i]
                    out += Part.Code(code)
                }
                line.isBlank() -> close()
                heading != null -> { close(); out += Part.Heading(heading.groupValues[1].length, bits(heading.groupValues[2])) }
                rule(line) -> { close(); out += Part.Rule }
                line.trimStart().startsWith(">") -> {
                    close()
                    val quote = mutableListOf<String>()
                    while (i < lines.size && lines[i].trimStart().startsWith(">")) quote += lines[i++].trimStart().drop(1).trim()
                    out += Part.Quote(bits(quote.joinToString(" ").trim()))
                    continue
                }
                '|' in line && lines.getOrNull(i + 1)?.let { '|' in it && cells(it).all(DASHES::matches) } == true -> {
                    close()
                    val rows = mutableListOf(cells(line))
                    i += 2
                    while (i < lines.size && '|' in lines[i] && rows.size < 500) rows += cells(lines[i++])
                    val wide = rows.maxOf { it.size }.coerceAtMost(30)
                    out += Part.Table(rows.map { row -> List(wide) { bits(row.getOrElse(it) { "" }) } })
                    continue
                }
                item != null -> {
                    close()
                    val (space, sign, rest) = item.destructured
                    var text = rest
                    // Lines that go on without a sign belong to it.
                    while (i + 1 < lines.size && lines[i + 1].let { it.isNotBlank() && it.startsWith(" ") && ITEM.find(it) == null && FENCE.find(it) == null }) text += " " + lines[++i].trim()
                    val box = BOX.find(text)
                    out += Part.Item(space.replace("\t", "    ").length.div(2).coerceAtMost(5), if (box != null) (if (box.groupValues[1].isBlank()) "☐" else "☑") else if (sign[0].isDigit()) sign else "•", bits(box?.groupValues?.get(2) ?: text))
                }
                else -> open += line.trim()
            }
            i++
        }
        close()
        return out
    }

    // No pattern with a group that repeats: on a line made for it, it would exhaust the stack.
    private fun rule(line: String) = line.filterNot { it.isWhitespace() }.let { it.length >= 3 && it[0] in "-*_" && it.all { c -> c == it[0] } }

    private fun cells(line: String) = line.trim().removePrefix("|").removeSuffix("|").split(Regex("""(?<!\\)\|""")).map { it.trim().replace("\\|", "|") }

    fun bits(text: String, like: Bit = Bit(""), depth: Int = 0): List<Bit> {
        val out = mutableListOf<Bit>()
        var at = 0
        for (m in BITS.findAll(text)) {
            if (m.range.first > at) out += like.copy(text = text.substring(at, m.range.first))
            at = m.range.last + 1
            val g = m.groupValues
            fun inside(s: String, how: Bit) = if (depth < 4) bits(s, how, depth + 1) else listOf(how.copy(text = s))
            when {
                g[1].isNotEmpty() -> out += like.copy(text = g[1])
                g[2].isNotEmpty() -> out += like.copy(text = g[3].trim(), code = true)
                // A picture is named, never fetched.
                m.value.startsWith("![") -> out += like.copy(text = "🖼 " + g[4].ifBlank { g[5].substringAfterLast('/') }, italic = true)
                g[6].isNotEmpty() -> out += like.copy(text = g[6], link = g[7])
                g[8].isNotEmpty() -> out += like.copy(text = g[8], link = g[8])
                g[9].isNotEmpty() -> g[9].trimEnd('.', ',', ';', ':', '!').let { out += like.copy(text = it, link = it); if (it.length < g[9].length) out += like.copy(text = g[9].drop(it.length)) }
                g[10].isNotEmpty() -> out += inside(g[10], like.copy(bold = true))
                g[11].isNotEmpty() -> out += inside(g[11], like.copy(bold = true))
                g[12].isNotEmpty() -> out += inside(g[12], like.copy(italic = true))
                g[13].isNotEmpty() -> out += inside(g[13], like.copy(italic = true))
                g[14].isNotEmpty() -> out += inside(g[14], like.copy(struck = true))
                else -> out += like.copy(text = m.value)
            }
        }
        if (at < text.length) out += like.copy(text = text.substring(at))
        return out
    }
}
