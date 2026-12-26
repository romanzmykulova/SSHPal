package cz.netbite.sshpal.term

import android.icu.lang.UCharacter
import android.icu.lang.UProperty

/**
 * Keeps marked links (OSC 8) alive on their way to the terminal library.
 *
 * The library forgets a mark that ends in another row than it began, and tmux begins every one before it moves to the
 * row of its text. Here a mark is opened only when its first letter comes, closed before the cursor goes anywhere, and
 * opened again for the text after that, so that every row has a mark of its own. Everything else passes unchanged.
 */
class MarkedRows(private val columns: () -> Int) {
    private enum class State { Text, Escape, Charset, Control, Osc, Mark, Skip }

    var bytes = ByteArray(40 * 1024)
        private set
    var size = 0
        private set

    private var state = State.Text
    private val held = java.io.ByteArrayOutputStream()
    private var escaped = false

    /** Parameters and address of the mark the server has open; [open] when the library knows it. */
    private var mark: ByteArray? = null
    // The library may still have one open from a connection that broke.
    private var open = true

    /** Where the next letter goes, -1 when nobody knows; needed because a full row wraps without a word. */
    private var column = -1
    private var point = 0
    private var more = 0

    /** What to write is then in [bytes], [size] long. */
    fun pass(data: ByteArray, length: Int) {
        size = 0
        for (i in 0 until length) take(data[i])
    }

    private fun put(b: Byte) {
        if (size == bytes.size) bytes = bytes.copyOf(size * 2)
        bytes[size++] = b
    }
    private fun put(all: ByteArray) = all.forEach(::put)

    private fun close() {
        if (open) put(END)
        open = false
    }

    private fun release() {
        put(held.toByteArray())
        held.reset()
    }

    private fun take(b: Byte) {
        val c = b.toInt() and 0xff
        when (state) {
            State.Text -> when {
                c == ESC -> { held.write(c); state = State.Escape }
                c < 0x20 || c == 0x7f -> {
                    if (c in 0x08..0x0d) close()
                    when (c) {
                        0x08 -> if (column > 0) column--
                        0x09 -> if (column >= 0) column = (column / 8 + 1) * 8
                        0x0d -> column = 0
                    }
                    put(b)
                }
                else -> letter(b, c)
            }
            State.Escape -> {
                held.write(c)
                when (c) {
                    '['.code -> state = State.Control
                    ']'.code -> { state = State.Osc; escaped = false }
                    'P'.code, '_'.code, '^'.code, 'X'.code -> { release(); state = State.Skip; escaped = false }
                    '('.code, ')'.code, '*'.code, '+'.code, '#'.code -> state = State.Charset
                    else -> {
                        if (c != '\\'.code) close()
                        when (c.toChar()) { '8' -> column = -1; 'c', 'E' -> column = 0 }
                        release()
                        state = State.Text
                    }
                }
            }
            State.Charset -> { held.write(c); release(); state = State.Text }
            State.Control -> {
                held.write(c)
                if (c in 0x40..0x7e || held.size() > 256) {
                    control(c.toChar())
                    release()
                    state = State.Text
                }
            }
            State.Osc -> {
                held.write(c)
                if (held.size() == 4) {
                    if (held.toByteArray().contentEquals(MARK)) { held.reset(); state = State.Mark } else { release(); state = State.Skip }
                }
                if (state != State.Mark && ends(c)) { release(); state = State.Text }
            }
            // Pictures, the clipboard, titles: only their end matters.
            State.Skip -> { put(b); if (ends(c)) state = State.Text }
            State.Mark -> if (ends(c)) {
                val all = held.toByteArray().let { if (c == BELL) it else it.copyOf(it.size - 1) }
                held.reset()
                close()
                // Longer than any address: nobody could read where it leads.
                mark = all.takeIf { it.size in 1..LONGEST && it.last() != ';'.code.toByte() }
                state = State.Text
            } else if (held.size() <= LONGEST + 1) held.write(c)
        }
    }

    private fun ends(c: Int): Boolean {
        val done = c == BELL || escaped && c == '\\'.code
        escaped = c == ESC
        return done
    }

    private fun letter(b: Byte, c: Int) {
        if (more > 0 && c and 0xc0 == 0x80) {
            point = point shl 6 or (c and 0x3f)
            held.write(c)
            if (--more > 0) return
        } else {
            // A torn character is not worth more than its bytes.
            if (more > 0) release()
            more = 0
            when {
                c >= 0xf0 -> { more = 3; point = c and 0x07 }
                c >= 0xe0 -> { more = 2; point = c and 0x0f }
                c >= 0xc0 -> { more = 1; point = c and 0x1f }
                else -> point = c
            }
            held.write(c)
            if (more > 0) return
        }
        val wide = width(point)
        if (column >= 0 && wide > 0 && column + wide > columns()) {
            close()
            column = 0
            // The cursor goes to the next row only with the letter: written once, gone back over, and written again in its mark.
            if (mark != null) {
                put(held.toByteArray())
                repeat(wide) { put(0x08) }
            }
        }
        mark?.let { if (!open) { put(MARK); put(it); put(TERMINATOR); open = true } }
        release()
        if (column >= 0) column += wide
    }

    private fun control(last: Char) {
        if (last == 'm') return
        close()
        val text = String(held.toByteArray(), 2, held.size() - 3, Charsets.ISO_8859_1)
        val numbers = text.split(';').map { it.toIntOrNull() }
        fun n(i: Int) = (numbers.getOrNull(i) ?: 1).coerceAtLeast(1)
        when (last) {
            'H', 'f' -> column = n(1) - 1
            'G', '`' -> column = n(0) - 1
            'C', 'a', 'b' -> if (column >= 0) column += n(0)
            'D' -> if (column >= 0) column = (minOf(column, columns() - 1) - n(0)).coerceAtLeast(0)
            'E', 'F', 'r' -> column = 0
            'u', 'h', 'l' -> if (last == 'u' || "1049" in text) column = -1
        }
    }

    private fun width(c: Int): Int = when {
        c < 0x300 -> 1
        Character.getType(c).toByte() in NARROW -> 0
        UCharacter.getIntPropertyValue(c, UProperty.EAST_ASIAN_WIDTH).let { it == UCharacter.EastAsianWidth.WIDE || it == UCharacter.EastAsianWidth.FULLWIDTH } -> 2
        else -> 1
    }

    private companion object {
        const val ESC = 0x1b
        const val BELL = 0x07
        const val LONGEST = 4096
        val MARK = "\u001b]8;".toByteArray()
        val TERMINATOR = "\u001b\\".toByteArray()
        val END = "\u001b]8;;\u001b\\".toByteArray()
        val NARROW = setOf(Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT)
    }
}
