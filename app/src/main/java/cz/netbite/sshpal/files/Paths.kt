package cz.netbite.sshpal.files

import cz.netbite.sshpal.term.shellQuote

/** Names and paths on the server are untrusted: anything but '/' and NUL may be in them. */
object Paths {

    fun join(folder: String, name: String) = if (folder.endsWith("/")) folder + name else "$folder/$name"

    fun name(path: String) = path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }

    fun parent(path: String): String? = path.trimEnd('/').takeIf { it.isNotEmpty() }?.substringBeforeLast('/')?.ifEmpty { "/" }

    /** Every folder from the root down to [path], the last one being [path] itself. */
    fun steps(path: String): List<String> = generateSequence(path.trimEnd('/').ifEmpty { "/" }) { parent(it) }.toList().reversed()

    /** For the screen: control characters are drawn, and nothing can turn the direction of the text around. */
    fun shown(text: String): String = if (text.none(::hides)) text else buildString {
        for (c in text) append(if (c < ' ') '\u2400' + c.code else if (c == '\u007f') '\u2421' else if (hides(c)) '\ufffd' else c)
    }

    private fun hides(c: Char) = c < ' ' || c in '\u007f'..'\u009f' || c in '\u200e'..'\u200f' || c in '\u2028'..'\u202e' || c in '\u2066'..'\u2069'

    /** The server's name is not UTF-8, so the original bytes are gone and the file cannot be asked for. */
    fun unreadable(name: String) = '\ufffd' in name

    /** A path as one would type it: plain when it can be, quoted when it must be, and never with a byte that acts as a key. */
    fun typed(path: String): String = when {
        path.isNotEmpty() && path.all { it.isLetterOrDigit() || it in "/._-+@%,:=" } && !path.startsWith("-") -> path
        path.none { it.isISOControl() } -> shellQuote(path)
        else -> "$'" + buildString {
            for (c in path) when {
                c == '\'' || c == '\\' -> append('\\').append(c)
                c.isISOControl() -> c.toString().toByteArray().forEach { append("\\%03o".format(it.toInt() and 0xff)) }
                else -> append(c)
            }
        } + "'"
    }

    /**
     * What a copied name or path puts into the clipboard: itself, unless it holds a byte that would act as a key where it
     * is pasted. A line break would run what stands before it, so such a one is copied as [typed] writes it.
     */
    fun copied(text: String): String = if (text.none { it.isISOControl() }) text else typed(text)

    /** The [n]th name to try when the earlier ones are taken: "photo.png", "photo (2).png", … */
    fun numbered(name: String, n: Int, space: Boolean = true): String {
        if (n <= 1) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        return name.take(dot) + (if (space) " ($n)" else "-$n") + name.drop(dot)
    }

    /** A name from another app, safe as one name in a folder; [plain] also makes it need no quotes anywhere. */
    fun fileName(given: String?, plain: Boolean = false): String {
        var name = given.orEmpty().substringAfterLast('/').filterNot(::hides).trim()
        if (plain) name = name.map { if (it.isLetterOrDigit() || it in "._-") it else '-' }.joinToString("").trimStart('-')
        if (name.trim('.').isEmpty()) name = "file"
        val dot = name.lastIndexOf('.').takeIf { it > 0 && name.length - it <= 12 } ?: name.length
        val end = name.drop(dot)
        var start = name.take(dot)
        // Servers allow 255 bytes; room is left for a number.
        while ((start + end).toByteArray().size > 200) start = start.dropLast(if (start.last().isLowSurrogate()) 2 else 1)
        return start + end
    }
}
