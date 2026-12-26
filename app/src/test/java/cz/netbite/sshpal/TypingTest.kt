package cz.netbite.sshpal

import android.os.Looper
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.ComponentActivity
import cz.netbite.sshpal.ui.Sticky
import cz.netbite.sshpal.ui.StickyModifiers
import cz.netbite.sshpal.ui.Typist
import cz.netbite.sshpal.ui.TypingView
import org.connectbot.terminal.TerminalEmulatorFactory
import org.connectbot.terminal.VTermKey
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.random.Random

/** Soft keyboards as they really talk (composing, replacing, deleting), against what arrives at the program. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class TypingTest {
    private val out = StringBuilder()
    private val modifiers = StickyModifiers()
    private lateinit var typist: Typist
    private lateinit var view: TypingView

    @Before fun setUp() {
        assumeTrue(System.getenv("SSHPAL_HOST_JNI").orEmpty().isNotEmpty())
        val emulator = TerminalEmulatorFactory.create(initialRows = 20, initialCols = 80, onKeyboardInput = { out.append(String(it)) })
        typist = Typist(emulator, modifiers)
        view = TypingView(Robolectric.buildActivity(ComponentActivity::class.java).setup().get()).also { it.typist = typist }
    }

    private fun arrived(): String {
        // A mark at the end says that everything before it came through.
        typist.character(0x2603)
        val end = System.currentTimeMillis() + 5_000
        while (!out.endsWith("☃") && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(2) }
        return out.toString().removeSuffix("☃").also { out.clear() }
    }

    /** What a shell's line would show: letters, backspace, arrows. */
    private fun line(sent: String): String {
        val text = mutableListOf<Int>()
        var at = 0
        var i = 0
        while (i < sent.length) {
            val c = sent.codePointAt(i)
            when {
                sent.startsWith("\u001b[D", i) || sent.startsWith("\u001bOD", i) -> { if (at > 0) at--; i += 3; continue }
                sent.startsWith("\u001b[C", i) || sent.startsWith("\u001bOC", i) -> { if (at < text.size) at++; i += 3; continue }
                sent.startsWith("\u001b[3~", i) -> { if (at < text.size) text.removeAt(at); i += 4; continue }
                c == 0x7f -> if (at > 0) text.removeAt(--at)
                else -> text.add(at++, c)
            }
            i += Character.charCount(c)
        }
        return text.joinToString("") { String(Character.toChars(it)) }
    }

    private fun keyboard(use: InputConnection.() -> Unit): String {
        view.onCreateInputConnection(EditorInfo()).use()
        return arrived()
    }

    @Test fun lettersOneByOne() = assertEquals("ls -la", keyboard { for (c in "ls -la") commitText("$c", 1) })

    @Test fun aComposedWordArrivesOnceHoweverItEnds() {
        fun InputConnection.compose(word: String) = word.indices.forEach { setComposingText(word.take(it + 1), 1) }
        assertEquals("hello", keyboard { compose("hello"); finishComposingText() })
        assertEquals("hello ", keyboard { compose("hello"); commitText("hello ", 1) })
        assertEquals("a", keyboard { setComposingText("a", 1); commitText("a", 1); finishComposingText() })
        assertEquals("hello world", keyboard { compose("hello"); finishComposingText(); commitText(" ", 1); compose("world"); finishComposingText() })
    }

    @Test fun aCorrectionReplacesTheWord() {
        assertEquals("the ", line(keyboard { setComposingText("teh", 1); commitText("the ", 1) }))
        assertEquals("git status", line(keyboard { commitText("git statsu", 1); setComposingRegion(4, 10); setComposingText("status", 1); finishComposingText() }))
        assertEquals("git status now", line(keyboard { commitText("gti status now", 1); setComposingRegion(0, 3); commitText("git", 1) }))
    }

    @Test fun dictationRewritesWhatItHeard() = assertEquals(
        "Oprav prosím ten import. ",
        line(keyboard { setComposingText("oprav", 1); setComposingText("Oprav prosí", 1); setComposingText("Oprav prosím ten import", 1); commitText("Oprav prosím ten import. ", 1) }),
    )

    @Test fun czechLettersArriveWhole() {
        assertEquals("žluťoučký kůň", keyboard { for (c in "žluťoučký kůň") commitText("$c", 1) })
        assertEquals("é", line(keyboard { setComposingText("e", 1); setComposingText("e\u0301", 1); finishComposingText() }))
        assertEquals("ů", line(keyboard { setComposingText("´", 1); commitText("ů", 1) }))
    }

    @Test fun wordsAndUnknownTextAreDeleted() {
        assertEquals("git ", line(keyboard { commitText("git status", 1); deleteSurroundingText(6, 0) }))
        assertEquals("git ", line(keyboard { commitText("git status", 1); setSelection(4, 10); commitText("", 1) }))
        assertEquals("\u007f\u007f\u007f", keyboard { deleteSurroundingText(3, 0) })
        assertEquals("\u007f", keyboard { deleteSurroundingText(0, 0) })
        assertEquals("a", line(keyboard { commitText("a😀", 1); deleteSurroundingTextInCodePoints(1, 0) }))
    }

    @Test fun backspaceAsAKeyKeepsTheKeyboardAndTheProgramTogether() = assertEquals(
        "helo", line(keyboard { setComposingText("hell", 1); sendKeyEvent(KeyEvent(0, KeyEvent.KEYCODE_DEL)); sendKeyEvent(KeyEvent(1, KeyEvent.KEYCODE_DEL)); setComposingText("hel", 1); setComposingText("helo", 1); finishComposingText() }),
    )

    @Test fun numbersSentAsKeysArriveOnce() = assertEquals(
        "v5", keyboard { setComposingText("v", 1); sendKeyEvent(KeyEvent(0, KeyEvent.KEYCODE_5)); sendKeyEvent(KeyEvent(1, KeyEvent.KEYCODE_5)); finishComposingText() },
    )

    @Test fun theSpaceBarMovesTheCursor() = assertEquals("maXke", line(keyboard { commitText("make", 1); setSelection(2, 2); commitText("X", 1) }))

    @Test fun heldCtrlMakesACommandOnceAndIsForgotten() {
        modifiers.ctrl = Sticky.Once
        assertEquals("\u0002x", keyboard { setComposingText("b", 1); commitText("b", 1); commitText("x", 1) })
        modifiers.ctrl = Sticky.Once
        assertEquals("\u0003", keyboard { commitText("c", 1) })
        assertEquals(Sticky.Off, modifiers.ctrl)
    }

    @Test fun aKeyOfTheRowEndsTheWord() {
        val sent = keyboard { setComposingText("ls", 1); typist.key(VTermKey.UP); commitText("x", 1) }
        assertEquals("ls\u001b[Ax", sent.replace("\u001bOA", "\u001b[A"))
    }

    @Test fun aCorrectionNeverTouchesWhatWasPastedMeanwhile() = assertEquals(
        "cat fle/tmp/photo.png file",
        line(keyboard { commitText("cat ", 1); setComposingText("fle", 1); typist.insert("/tmp/photo.png "); commitText("file", 1) }),
    )

    @Test fun linesFromTheKeyboardsClipboardAreNotEntered() {
        assertEquals("ls\r", keyboard { commitText("ls\n", 1) })
        val pasted = keyboard { commitText("rm one\nrm two", 1) }
        // Without a program that asked for bracketed paste the emulator can only pass the text on.
        assertEquals("rm one rm two", pasted.replace("\u001b[200~", "").replace("\u001b[201~", "").replace(Regex("[\r\n]+"), " "))
    }

    @Test fun controlCharactersInTextNeverArrive() {
        assertEquals("ab\tc", keyboard { commitText("a\u001b\u0003b\tc\u009b", 1) })
        assertEquals("a[201~b\tc", keyboard { typist.insert("a\u001b[201~b\tc\u0000\u007f\u009b") })
    }

    /** Whatever a keyboard does, the program's line is what the keyboard believes. */
    @Test fun anyEditingLeavesBothWithTheSameText() {
        val words = listOf("a", "ls", "Příliš", "kůň", "e\u0301", "😀", " ", "git", "st")
        for (seed in 1..150) {
            val r = Random(seed)
            val steps = StringBuilder()
            var believes = ""
            val sent = keyboard {
                repeat(12) {
                    val text = getExtractedText(null, 0).text
                    val a = r.nextInt(text.length + 1); val b = r.nextInt(text.length + 1); val w = words.random(r)
                    fun whole(i: Int) = i == 0 || i == text.length || !(Character.isLowSurrogate(text[i]) || text[i] == '\u0301')
                    when (r.nextInt(7)) {
                        0, 1 -> { steps.append("compose $w; "); setComposingText(w, 1) }
                        2 -> { steps.append("commit $w; "); commitText(w, 1) }
                        3 -> { steps.append("finish; "); finishComposingText() }
                        4 -> if (whole(a) && whole(b)) { steps.append("region $a $b; "); setComposingRegion(a, b) }
                        5 -> if (whole(a) && whole(b)) { steps.append("select $a $b; "); setSelection(a, b) }
                        6 -> if (text.isNotEmpty() && text.all { it.code < 128 }) {
                            val s = getExtractedText(null, 0).selectionStart
                            if (s > 0) { steps.append("delete; "); deleteSurroundingText(1, 0) }
                        }
                    }
                }
                believes = getExtractedText(null, 0).text.toString()
            }
            assertEquals("seed $seed: $steps", java.text.Normalizer.normalize(believes, java.text.Normalizer.Form.NFC), line(sent))
        }
    }

    // --- hardware keys --------------------------------------------------------------------------

    private fun press(code: Int, meta: Int = 0): String {
        view.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0))
        view.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0))
        return arrived()
    }

    @Test fun hardwareKeysSendWhatTerminalsSend() {
        val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val alt = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        val expected = listOf(
            Triple(KeyEvent.KEYCODE_A, 0, "a"), Triple(KeyEvent.KEYCODE_A, shift, "A"), Triple(KeyEvent.KEYCODE_C, ctrl, "\u0003"),
            Triple(KeyEvent.KEYCODE_C, ctrl or KeyEvent.META_CAPS_LOCK_ON, "\u0003"), Triple(KeyEvent.KEYCODE_J, ctrl, "\n"),
            Triple(KeyEvent.KEYCODE_LEFT_BRACKET, ctrl, "\u001b"), Triple(KeyEvent.KEYCODE_SPACE, ctrl, "\u0000"), Triple(KeyEvent.KEYCODE_SLASH, ctrl, "\u001f"),
            Triple(KeyEvent.KEYCODE_MINUS, ctrl or shift, "\u001f"),
            Triple(KeyEvent.KEYCODE_F, alt, "\u001bf"), Triple(KeyEvent.KEYCODE_F, alt or shift, "\u001bF"), Triple(KeyEvent.KEYCODE_D, ctrl or alt, "\u001b\u0004"),
            Triple(KeyEvent.KEYCODE_TAB, 0, "\t"), Triple(KeyEvent.KEYCODE_TAB, shift, "\u001b[Z"), Triple(KeyEvent.KEYCODE_ESCAPE, 0, "\u001b"), Triple(KeyEvent.KEYCODE_ESCAPE, shift, "\u001b"),
            Triple(KeyEvent.KEYCODE_ENTER, 0, "\r"), Triple(KeyEvent.KEYCODE_ENTER, shift, "\n"), Triple(KeyEvent.KEYCODE_ENTER, alt, "\u001b\r"), Triple(KeyEvent.KEYCODE_ENTER, ctrl, "\r"),
            Triple(KeyEvent.KEYCODE_DEL, 0, "\u007f"), Triple(KeyEvent.KEYCODE_DEL, shift, "\u007f"), Triple(KeyEvent.KEYCODE_DEL, ctrl, "\u001b\u007f"), Triple(KeyEvent.KEYCODE_DEL, alt, "\u001b\u007f"),
            Triple(KeyEvent.KEYCODE_FORWARD_DEL, 0, "\u001b[3~"), Triple(KeyEvent.KEYCODE_DPAD_UP, 0, "\u001b[A"), Triple(KeyEvent.KEYCODE_DPAD_RIGHT, ctrl, "\u001b[1;5C"), Triple(KeyEvent.KEYCODE_DPAD_LEFT, shift, "\u001b[1;2D"),
            Triple(KeyEvent.KEYCODE_MOVE_HOME, 0, "\u001b[H"), Triple(KeyEvent.KEYCODE_MOVE_END, 0, "\u001b[F"), Triple(KeyEvent.KEYCODE_PAGE_UP, 0, "\u001b[5~"), Triple(KeyEvent.KEYCODE_PAGE_DOWN, 0, "\u001b[6~"),
            Triple(KeyEvent.KEYCODE_F1, 0, "\u001bOP"), Triple(KeyEvent.KEYCODE_F12, 0, "\u001b[24~"), Triple(KeyEvent.KEYCODE_F5, shift, "\u001b[15;2~"),
            Triple(KeyEvent.KEYCODE_NUMPAD_7, KeyEvent.META_NUM_LOCK_ON, "7"), Triple(KeyEvent.KEYCODE_NUMPAD_7, 0, "\u001b[H"), Triple(KeyEvent.KEYCODE_NUMPAD_ENTER, 0, "\r"),
        )
        val wrong = expected.mapNotNull { (code, meta, want) -> press(code, meta).takeIf { it != want }?.let { "${KeyEvent.keyCodeToString(code)} meta=$meta: ${show(it)} instead of ${show(want)}" } }
        assertEquals("", wrong.joinToString("\n"))
    }

    private fun show(s: String) = s.map { if (it < ' ' || it == '\u007f') "<%02x>".format(it.code) else "$it" }.joinToString("")

    @Test fun androidKeepsItsOwnKeys() {
        assertEquals("", press(KeyEvent.KEYCODE_L, KeyEvent.META_META_ON))
        assertEquals("", press(KeyEvent.KEYCODE_VOLUME_UP))
        assertEquals("", press(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.META_CTRL_ON))
    }
}
