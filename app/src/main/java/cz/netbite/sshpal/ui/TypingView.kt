package cz.netbite.sshpal.ui

import android.content.Context
import android.text.Selection
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import java.text.Normalizer

/**
 * Holds the focus while a person types straight into the terminal. The library has such a view too, but it loses
 * text that a keyboard composes and then only finishes, types a composed letter twice, and appends a corrected
 * word instead of replacing it.
 */
class TypingView(context: Context) : View(context) {

    var typist: Typist? = null
        set(value) {
            if (field === value) return
            field?.onAside = {}
            field = value
            value?.onAside = ::forget
        }
    var onPaste: () -> Unit = {}

    /** Looks at a hardware key first; true keeps it from the program. */
    var before: (KeyEvent) -> Boolean = { false }

    private val keyboards = context.getSystemService(InputMethodManager::class.java)
    private var line: Line? = null
    private var wanted = false
    private val pressed = HashSet<Int>()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val show = Runnable {
        if (wanted && hasWindowFocus() && hasFocus()) {
            wanted = false
            // Tells the keyboard's manager about the focus before the keyboard is asked for.
            keyboards.isActive(this)
            windowInsetsController?.show(WindowInsets.Type.ime())
        }
    }

    fun showKeyboard() {
        wanted = true
        tryToShow()
    }

    fun hideKeyboard() {
        wanted = false
        removeCallbacks(show)
        if (hasFocus()) windowInsetsController?.hide(WindowInsets.Type.ime())
    }

    private fun tryToShow() {
        removeCallbacks(show)
        if (wanted && isAttachedToWindow && width > 0 && hasWindowFocus() && requestFocus()) post(show)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = tryToShow()
    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused) tryToShow()
    }

    override fun onDetachedFromWindow() {
        hideKeyboard()
        super.onDetachedFromWindow()
    }

    override fun onKeyDown(code: Int, event: KeyEvent): Boolean {
        val taken = before(event) || typist?.down(event) == true
        if (taken) pressed += code
        return taken || super.onKeyDown(code, event)
    }

    override fun onKeyUp(code: Int, event: KeyEvent): Boolean = pressed.remove(code) || super.onKeyUp(code, event)

    @Suppress("DEPRECATION")
    override fun onKeyMultiple(code: Int, count: Int, event: KeyEvent): Boolean {
        val text = event.characters ?: return super.onKeyMultiple(code, count, event)
        typist?.type(text)
        return true
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_ENTER_ACTION or EditorInfo.IME_ACTION_NONE or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        // Letters and numbers without suggestions: a command is not a sentence, and passwords are typed here too.
        info.inputType = EditorInfo.TYPE_TEXT_VARIATION_PASSWORD or EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or EditorInfo.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        info.initialSelStart = 0
        info.initialSelEnd = 0
        return Line().also { line = it }
    }

    /** The cursor went elsewhere: the next text begins anew. */
    fun forget() {
        line?.forget()
    }

    /**
     * What the soft keyboard believes to be the text before the cursor. Android's own class edits it; every
     * difference is then repeated in the terminal with the keys a person would press.
     */
    private inner class Line : BaseInputConnection(this@TypingView, true) {
        private var sent = ""
        private var cursor = 0
        private var depth = 0
        private var watching = -1
        private var asCommand: String? = null
        private val text get() = editable!!

        fun forget() {
            val composing = getComposingSpanStart(text) >= 0
            if (sent.isEmpty() && text.isEmpty()) return
            clear()
            report()
            // It would go on with a word that is no longer there.
            if (composing) keyboards.restartInput(this@TypingView)
        }

        private fun clear() {
            text.clear()
            removeComposingSpans(text)
            sent = ""
            cursor = 0
        }

        private inline fun edit(change: () -> Boolean): Boolean {
            asCommand = null
            val result = change()
            repeatInTerminal()
            if (depth == 0) report()
            return result
        }

        private fun repeatInTerminal() {
            val keys = typist ?: return
            val now = nfc(text.toString())
            val from = Selection.getSelectionStart(text).coerceAtLeast(0)
            val to = Selection.getSelectionEnd(text).coerceAtLeast(0)
            if (now != sent) {
                // The end first: then an edit at the cursor never has to move it.
                var tail = 0
                while (tail < sent.length - cursor && tail < now.length && sent[sent.length - 1 - tail] == now[now.length - 1 - tail]) tail++
                if (tail > 0 && Character.isLowSurrogate(sent[sent.length - tail])) tail--
                var head = 0
                while (head < sent.length - tail && head < now.length - tail && sent[head] == now[head]) head++
                if (head > 0 && Character.isHighSurrogate(sent[head - 1])) head--
                move(sent.length - tail)
                keys.backspace(sent.codePointCount(head, sent.length - tail))
                val added = now.substring(head, now.length - tail)
                sent = now
                cursor = now.length - tail
                if (keys.type(added)) {
                    // Ctrl+B is no letter: the keyboard must not build a word on it.
                    clear()
                    report()
                    keyboards.restartInput(this@TypingView)
                    asCommand = added
                    return
                }
                if ('\n' in added || (now.length > LONGEST && getComposingSpanStart(text) < 0)) return clear()
            }
            if (from == to) move(nfc(text.substring(0, to)).length)
        }

        private fun move(to: Int) {
            if (to == cursor) return
            typist?.move(if (to > cursor) sent.codePointCount(cursor, to) else -sent.codePointCount(to, cursor))
            cursor = to
        }

        private fun report() {
            keyboards.updateSelection(
                this@TypingView, Selection.getSelectionStart(text).coerceAtLeast(0), Selection.getSelectionEnd(text).coerceAtLeast(0),
                getComposingSpanStart(text), getComposingSpanEnd(text),
            )
            if (watching >= 0) keyboards.updateExtractedText(this@TypingView, watching, extracted())
        }

        private fun extracted() = ExtractedText().also {
            it.text = text.toString()
            it.partialStartOffset = -1
            it.partialEndOffset = -1
            it.selectionStart = Selection.getSelectionStart(text).coerceAtLeast(0)
            it.selectionEnd = Selection.getSelectionEnd(text).coerceAtLeast(0)
        }

        override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText {
            if (request != null && flags and InputConnection.GET_EXTRACTED_TEXT_MONITOR != 0) watching = request.token
            return extracted()
        }

        override fun beginBatchEdit(): Boolean {
            depth++
            return true
        }

        override fun endBatchEdit(): Boolean {
            if (depth > 0 && --depth == 0) report()
            return depth > 0
        }

        override fun setComposingText(new: CharSequence, position: Int) = edit { super.setComposingText(new, position) }
        override fun setComposingRegion(start: Int, end: Int) = edit { super.setComposingRegion(start, end) }
        override fun finishComposingText() = edit { super.finishComposingText() }
        override fun setSelection(start: Int, end: Int) = edit { super.setSelection(start, end) }

        override fun commitText(new: CharSequence, position: Int): Boolean {
            // Some keyboards compose a letter and then commit the same one.
            if (asCommand == new.toString()) {
                asCommand = null
                return true
            }
            return edit { super.commitText(new, position) }
        }

        override fun deleteSurroundingText(before: Int, after: Int): Boolean {
            // Some keyboards mean their backspace by nothing at all.
            val wanted = if (before == 0 && after == 0) 1 else before
            return delete(wanted, after, Selection.getSelectionStart(text).coerceAtLeast(0), text.length) { b, a -> super.deleteSurroundingText(b, a) }
        }

        override fun deleteSurroundingTextInCodePoints(before: Int, after: Int): Boolean {
            val at = Selection.getSelectionStart(text).coerceAtLeast(0)
            return delete(before, after, Character.codePointCount(text, 0, at), Character.codePointCount(text, 0, text.length)) { b, a -> super.deleteSurroundingTextInCodePoints(b, a) }
        }

        /** What was typed earlier is unknown here and still can be deleted. */
        private fun delete(before: Int, after: Int, at: Int, length: Int, known: (Int, Int) -> Boolean): Boolean = edit {
            known(before.coerceIn(0, at), after.coerceIn(0, length - at)).also {
                repeatInTerminal()
                typist?.backspace((before - at).coerceIn(0, FURTHEST))
                typist?.forwardDelete((after - (length - at)).coerceIn(0, FURTHEST))
            }
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            @Suppress("DEPRECATION") val several = event.characters
            if (event.action == KeyEvent.ACTION_MULTIPLE && several != null) return commitText(several, 1)
            if (event.action != KeyEvent.ACTION_DOWN) return true
            val c = event.unicodeChar
            when {
                event.keyCode == KeyEvent.KEYCODE_DEL && event.hasNoModifiers() && typist?.modifiers?.held() == 0 -> deleteSurroundingText(1, 0)
                c > ' '.code && c and android.view.KeyCharacterMap.COMBINING_ACCENT == 0 && !event.isCtrlPressed && !event.isAltPressed -> {
                    finishComposingText()
                    commitText(String(Character.toChars(c)), 1)
                }
                !before(event) -> typist?.down(event)
            }
            return true
        }

        override fun performEditorAction(action: Int): Boolean {
            typist?.key(org.connectbot.terminal.VTermKey.ENTER)
            return true
        }

        override fun performContextMenuAction(id: Int): Boolean {
            if (id != android.R.id.paste && id != android.R.id.pasteAsPlainText) return super.performContextMenuAction(id)
            onPaste()
            return true
        }

        override fun getCursorCapsMode(modes: Int) = 0
    }

    private companion object {
        const val LONGEST = 1_000
        const val FURTHEST = 256

        /** Programs count a letter with its accent as one. */
        fun nfc(s: String): String = if (Normalizer.isNormalized(s, Normalizer.Form.NFC)) s else Normalizer.normalize(s, Normalizer.Form.NFC)
    }
}
