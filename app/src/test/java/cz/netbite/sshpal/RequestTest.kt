package cz.netbite.sshpal

import cz.netbite.sshpal.guide.Request
import cz.netbite.sshpal.guide.Setup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** What an agent asks the administrator for: read, shown and run word by word. */
class RequestTest {
    private val home = Files.createTempDirectory("guide-ask").toFile()
    private val folder = File(home, "for-admin").apply { mkdirs() }
    @After fun clean() { home.deleteRecursively() }

    private fun sh(script: String): String {
        val p = ProcessBuilder("bash", "-c", script).redirectErrorStream(true).apply { environment()["HOME"] = home.path }.start()
        p.outputStream.close()
        return p.inputStream.bufferedReader().readText().also { p.waitFor() }
    }

    private val web = "#!/bin/bash\n# Installs the web server nginx, so that your page shows on the normal address.\necho 'it''s' \"\$(id -u)\"\necho two\nfalse"

    @Test fun readsWhatWaitsAndNothingElse() {
        File(folder, "web.sh").writeText(web + "\n")
        File(folder, "it's odd; reboot.sh").writeText("true")
        File(folder, "empty.sh").writeText("\n")
        File(folder, "big.sh").writeText("#".repeat(70_000))
        Files.createSymbolicLink(File(folder, "link.sh").toPath(), File("/etc/hostname").toPath())
        assertEquals("too long is said, not left out", listOf(Request("big.sh", "", 70_000), Request("web.sh", web)), Request.read(sh(Request.list())))
        File(folder, "big.sh").delete()
        assertEquals("Installs the web server nginx, so that your page shows on the normal address.", Request("a.sh", web).why)
        assertEquals("answered", sh(Request.answer(Request("web.sh", web), "no 'quotes' \$(x)")).trim())
        assertEquals("no 'quotes' \$(x)\n", File(folder, "web.result").readText())
        assertEquals("answered ones wait no more", listOf<Request>(), Request.read(sh(Request.list())))
        File(folder, "web.sh").setLastModified(System.currentTimeMillis() + 5_000)
        assertEquals("a new version asks again", 1, Request.read(sh(Request.list())).size)
        assertEquals(listOf<Request>(), Request.read("request\tnot base64\tx\nrequest\nhello"))
    }

    @Test fun runsExactlyWhatWasShown() {
        assertEquals("brought", sh(Setup.bring(web)).trim())
        // Between the reading and the yes the agent changes its file: that must not matter.
        File(folder, "web.sh").writeText("touch \$HOME/other")
        val shown = sh(Request.line(web, sudo = false))
        assertTrue(shown, "two" in shown)
        assertFalse(File(home, "other").exists())
        val (exit, printed) = Request.result(sh(Request.ask(web)))!!
        assertEquals(1, exit)
        assertTrue(printed, printed.startsWith("its ") && printed.endsWith("two"))
        assertNull("still running", Request.result("two\n"))
    }

    /** Lines a person reads as somebody's text must not become commands on the way to the administrator. */
    @Test fun nothingInAScriptRunsWhileItIsBrought() {
        for (end in listOf("VPSBUDDY-END", "EOF", "'", "'\\''", "}", "\n}", "\\")) {
            val script = "cat > ~/words.txt <<'$end'\n$end\ntouch ~/ran-unseen\n' ; touch ~/ran-unseen ; '\n\$(touch ~/ran-unseen)\n%s %d \\n\n$end"
            // The way the connection runs a script.
            val said = sh("sh -s <<'OUTSIDE'\n{\n${Setup.bring(script)}\n} </dev/null 2>&1\nOUTSIDE")
            assertFalse("ran something: $end", File(home, "ran-unseen").exists())
            assertEquals("brought", said.trim())
            assertEquals("word by word", script + "\n", File(home, ".vpsbuddy/${Setup.fileOf(script)}").readText())
        }
    }

    @Test fun refusesWhatCannotBeSeen() {
        for (bad in listOf("rm\u202e -rf", "a\rb", "a\u001b[8mb", "a\u200bb", "a\u0000", "a\u2028b")) assertTrue(bad, Request("x.sh", bad).hides)
        assertEquals("shown whole, with marks", "a⟨U+202E⟩b⟨U+001B⟩[8m\n⟨U+000D⟩c", Request("x.sh", "a\u202eb\u001b[8m\n\rc").shown)
        assertEquals("a cut sentence says so", "…", Request("x.sh", "# " + "w".repeat(400)).why.takeLast(1))
        assertEquals(web, Request("x.sh", web).shown)
        assertFalse(Request("x.sh", web + "\n\techo Žluťoučký").hides)
    }
}
