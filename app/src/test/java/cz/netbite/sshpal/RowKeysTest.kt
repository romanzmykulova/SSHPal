package cz.netbite.sshpal

import cz.netbite.sshpal.ui.Press
import cz.netbite.sshpal.ui.RowKey
import cz.netbite.sshpal.ui.RowKeys
import cz.netbite.sshpal.ui.parseKeys
import org.connectbot.terminal.VTermKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RowKeysTest {
    @Test fun readsCombinations() {
        assertEquals(listOf(Press(4, null, 'b'.code)), parseKeys("Ctrl+B"))
        assertEquals(listOf(Press(4, null, 'b'.code), Press(0, VTermKey.PAGEUP)), parseKeys("  ctrl+b   PageUp "))
        assertEquals(listOf(Press(6, null, 'x'.code)), parseKeys("Alt+Ctrl+X"))
        assertEquals(listOf(Press(3, null, 'F'.code)), parseKeys("Alt+Shift+f"))
        assertEquals(listOf(Press(1, VTermKey.TAB)), parseKeys("Shift+Tab"))
        assertEquals(listOf(Press(4, null, '+'.code)), parseKeys("Ctrl++"))
        assertEquals(listOf(Press(0, null, '+'.code)), parseKeys("+"))
        assertEquals(listOf(Press(4, null, ' '.code)), parseKeys("Ctrl+Space"))
        assertEquals(listOf(Press(0, VTermKey.FUNCTION_12)), parseKeys("F12"))
        assertEquals(listOf(Press(0, null, 'B'.code)), parseKeys("B"))
        for (wrong in listOf("", "Ctrl+", "Ctrl", "Ctrl+Foo", "F13", "Ctrl+B Foo", "ls -la")) assertNull(wrong, parseKeys(wrong))
    }

    @Test fun keepsWhatWasChosen() {
        assertEquals("the order everybody has now", listOf("^C", "⏎", "⇧⏎", "/", "|", "~", "-", "⌫", "home", "end", "pgup", "pgdn"), RowKeys.read(null).map { it.label })
        val mine = listOf(RowKeys.standard[3], RowKey("tmux up", keys = "Ctrl+B PageUp"), RowKey("go", text = "git  status", enter = true), RowKey("=", text = "=k\\x 'ž'"), RowKeys.more.first())
        assertEquals(mine, RowKeys.read(RowKeys.write(mine)))
        assertEquals("no keys are a choice too", emptyList<RowKey>(), RowKeys.read(RowKeys.write(emptyList())))
        assertEquals("a line of a newer version is left out", listOf(RowKeys.standard[1]), RowKeys.read("=Enter\n=Teleport\nk\tx\tCtrl+Foo\nz\ta\tb\nt"))
    }

    @Test fun everyKeyOnOfferWorks() = (RowKeys.standard + RowKeys.more).filter { it.keys.isNotEmpty() }.forEach { assertNotNull(it.keys, parseKeys(it.keys)) }
}
