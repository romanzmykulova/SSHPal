package cz.netbite.sshpal.drawer

import java.net.URLDecoder

/** What one pane shows, as `capture-pane -e -J` prints it. */
data class Seen(val text: String, val width: Int, val folder: String, val home: String, val shell: Boolean)

/** How a path was named: an agent wrote the file, spoke of it, or only looked at it or changed it. */
enum class Named { Made, Said, Looked }

/** [files] may or may not exist: the server decides. [edited] were changed in place, so they are sources. */
data class Hints(val files: Map<String, Named>, val links: List<String>, val edited: Set<String>)

/**
 * Finds what an agent names on the screen. The text is whatever somebody made the agent print, so nothing here is
 * believed: a path is only a question to the server.
 */
object Finder {
    private const val LIMIT = 150
    private const val LONGEST = 2000

    private data class Mark(val from: Int, val to: Int, val target: String)
    private class Line(val text: String, val marks: List<Mark>)
    private enum class Block { Speech, Person, Wrote, Edited, Looked, Content }

    private val ESCAPE = Regex("\u001b(?:\\]([^\u0007\u001b]*)(?:\u0007|\u001b\\\\)|\\[[0-9;:?]*[ -/]*[@-~]|[()][0-9A-Za-z]|.)")
    private val TOOL = Regex("""^\s{0,2}[●•⏺∷]\s+(?:([A-Z][A-Za-z_-]*|mcp__\S+)\(|(Added|Edited|Deleted|Ran|Explored|Updated Plan|Viewed Image)\b)""")
    private val SPEECH = Regex("""^\s{0,2}[●•⏺∷✻✽✶✢]\s""")
    private val PERSON = Regex("""^\s?[❯›>]\s""")
    private val WROTE = Regex("""^\s*[⎿└]\s+(?:Wrote|Created)\b""")
    private val RESULT = Regex("""^\s*[⎿└]""")
    private val NUMBERED = Regex("""^\s*\d+\s+[+-]?(\s|$)|^\s*[+-]\s?\S.*$|^\s*\d+\s*[│|]""")
    private const val PART = """[^\s"'`<>|*?()\[\]{},;:…=/]"""
    private const val BEFORE = """(?<![^\s"'`<>|*?()\[\]{},;:=])"""
    private val AFTER = """\.(?:${Sort.ENDINGS})(?![\p{L}\p{N}_/-])"""
    private val PATH = Regex("$BEFORE(?:$PART|/)*?$PART$AFTER", RegexOption.IGNORE_CASE)
    private val SPACED = Regex("$BEFORE$PART*/(?:$PART|/)*(?: $PART+){1,5}$AFTER", RegexOption.IGNORE_CASE)
    private val WEB = Regex("""https?://[^\s"'`<>|\\^{}…]+""", RegexOption.IGNORE_CASE)

    /** Notes every repository has; an agent that changes one makes nothing for the person. */
    private val HOUSEKEEPING = Regex("""^(readme|changelog|changes|claude(\.local)?|agents|gemini|license|licence|contributing|security|code_of_conduct|skill|memory)\.(md|markdown)$""", RegexOption.IGNORE_CASE)

    fun find(seen: Seen): Hints {
        val lines = seen.text.lines().takeLast(400).map { read(it.take(LONGEST)) }
        val files = LinkedHashMap<String, Named>()
        val links = LinkedHashSet<String>()
        val edited = LinkedHashSet<String>()

        fun file(raw: String, how: Block) {
            val path = absolute(raw, seen) ?: return
            if (how == Block.Edited) { edited += path; return }
            val named = when (how) {
                Block.Wrote -> Named.Made
                Block.Speech -> Named.Said
                else -> Named.Looked
            }
            val sort = Sort.of(path)
            if (sort == Sort.Other || Off.limits(path)) return
            if (named == Named.Looked && (sort.alsoSource || sort == Sort.Archive)) return
            if (sort == Sort.Text && named != Named.Made && HOUSEKEEPING.matches(path.substringAfterLast('/'))) return
            // A listing in a shell names everything there is; a program that made something says where.
            if (seen.shell && '/' !in raw) return
            files[path] = files[path]?.let { minOf(it, named) } ?: named
        }

        var block = Block.Speech
        var tool = false
        val blocks = lines.map { line ->
            val t = line.text
            val head = if (seen.shell) null else TOOL.find(t)
            when {
                seen.shell -> Unit
                head != null -> {
                    tool = true
                    block = when (head.groupValues[1] + head.groupValues[2]) {
                        "Write", "Added" -> Block.Wrote
                        "Update", "Edit", "MultiEdit", "Edited", "Deleted", "NotebookEdit" -> Block.Edited
                        else -> Block.Looked
                    }
                }
                WROTE.containsMatchIn(t) -> block = Block.Wrote
                RESULT.containsMatchIn(t) -> block = Block.Content
                PERSON.containsMatchIn(t) -> { block = Block.Person; tool = false }
                SPEECH.containsMatchIn(t) -> { block = Block.Speech; tool = false }
                t.isBlank() -> if (!tool) block = Block.Speech
                // What a tool printed is indented deeper than what an agent says.
                tool && NUMBERED.containsMatchIn(t) -> block = Block.Content
                tool && indent(t) <= 2 -> { block = Block.Speech; tool = false }
                block == Block.Person && indent(t) == 0 -> block = Block.Speech
            }
            block
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val how = blocks[i]
            if (how == Block.Person || how == Block.Content) { i++; continue }
            for (mark in line.marks) {
                val target = mark.target
                if (target.startsWith("file://", true)) decoded(target)?.let { file(it, how) }
                else if (how == Block.Speech && !seen.shell) web(target)?.let(links::add)
            }
            // A marked text says itself where it leads.
            val own = line.text.blank(line.marks)
            for ((n, joined) in joins(lines, blocks, i, seen.width).withIndex()) {
                val text = if (n == 0) own else joined
                val plain = WEB.replace(text) { " ".repeat(it.value.length) }
                PATH.findAll(plain).forEach { file(it.value, how) }
                SPACED.findAll(plain).forEach { file(it.value, how) }
            }
            if (how == Block.Speech && !seen.shell) WEB.findAll(own).forEach { m ->
                val next = lines.getOrNull(i + 1)?.text?.trimStart()?.takeWhile { !it.isWhitespace() }.orEmpty()
                val atEdge = m.range.last == own.trimEnd().lastIndex && own.trimEnd().length >= seen.width - 1 && next.isNotEmpty()
                // Whether the next word belongs to it nobody can say; a wrong address is worse than a missed one.
                if (!atEdge) web(m.value)?.let(links::add)
                else if (next.any { it in "/?=&%#" || it.isDigit() }) web(m.value + next)?.let(links::add)
            }
            i++
        }
        val made = files.filterValues { it == Named.Made }.keys
        return Hints(files.entries.take(LIMIT).associate { it.key to it.value }, links.take(30), edited - made)
    }

    private fun indent(t: String) = t.length - t.trimStart().length

    private fun String.blank(marks: List<Mark>): String {
        if (marks.isEmpty()) return this
        val out = StringBuilder(this)
        for (m in marks) for (at in m.from until minOf(m.to, length)) out[at] = ' '
        return out.toString()
    }

    /** The line, and with what follows when it ends near the edge: programs break names there without a sign. */
    private fun joins(lines: List<Line>, blocks: List<Block>, at: Int, width: Int): List<String> {
        val out = mutableListOf(lines[at].text)
        var text = lines[at].text
        var last = text
        for (n in at + 1..minOf(at + 3, lines.lastIndex)) {
            if (last.trimEnd().length < width * 3 / 4 || blocks[n] != blocks[at] || SPEECH.containsMatchIn(lines[n].text)) break
            last = lines[n].text
            val next = last.trimStart()
            if (next.isEmpty()) break
            out += text.trimEnd() + " " + next
            text = text.trimEnd() + next
            out += text
        }
        return out
    }

    private fun read(raw: String): Line {
        val text = StringBuilder()
        val marks = mutableListOf<Mark>()
        var target: String? = null
        var from = 0
        var at = 0
        fun end() { target?.let { if (text.length > from) marks += Mark(from, text.length, it) }; target = null }
        for (m in ESCAPE.findAll(raw)) {
            text.append(raw, at, m.range.first)
            at = m.range.last + 1
            val said = m.groupValues[1]
            if (!said.startsWith("8;")) continue
            end()
            target = said.split(';', limit = 3).getOrNull(2)?.ifEmpty { null }
            from = text.length
        }
        text.append(raw, at, raw.length)
        end()
        return Line(text.toString().filterNot { it.isISOControl() && it != '\t' }, marks)
    }

    private fun decoded(target: String): String? = runCatching {
        val path = target.drop("file://".length).let { "/" + it.substringAfter('/', "") }.substringBefore('#')
        URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
    }.getOrNull()

    private fun web(raw: String): String? {
        var u = raw.trimEnd('.', ',', ';', ':', '!', '\'', '*', '_')
        while (u.endsWith(")") && u.count { it == ')' } > u.count { it == '(' }) u = u.dropLast(1).trimEnd('.', ',')
        while (u.endsWith("]") && u.count { it == ']' } > u.count { it == '[' }) u = u.dropLast(1)
        return Links.real(u)?.takeUnless(Links::secret)
    }

    private fun absolute(raw: String, seen: Seen): String? {
        if (raw.length > 1000 || raw.any { it.isISOControl() || it == '\ufffd' }) return null
        val path = when {
            raw.startsWith("/") -> raw
            raw.startsWith("~/") -> seen.home.trimEnd('/') + raw.drop(1)
            raw.startsWith("~") || seen.folder.isEmpty() -> return null
            else -> seen.folder.trimEnd('/') + "/" + raw
        }
        val steps = ArrayDeque<String>()
        for (s in path.split('/')) when (s) {
            "", "." -> Unit
            ".." -> steps.removeLastOrNull()
            else -> steps.addLast(s)
        }
        return ("/" + steps.joinToString("/")).takeIf { steps.isNotEmpty() }
    }
}
