package cz.netbite.sshpal

import cz.netbite.sshpal.files.FolderSize
import cz.netbite.sshpal.files.Sizes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** The real script with du of this machine, with BusyBox's, and with ones that are slow or complain. */
class SizesTest {
    private val box: File = Files.createTempDirectory("sshpal-sizes").toFile().canonicalFile

    @After fun tearDown() { run("chmod -R u+rwx .; cd /; rm -rf '$box'") }

    private fun run(script: String, first: String = ""): String {
        val p = ProcessBuilder("/bin/sh", "-s").directory(box).redirectErrorStream(true).apply { environment()["PATH"] = first + "/usr/bin:/bin" }.start()
        p.outputStream.use { it.write("{\n$script\n} </dev/null 2>&1\n".toByteArray()) }
        val out = p.inputStream.bufferedReader().readText().trimEnd('\n')
        assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        return out
    }

    private fun size(folder: String, first: String = "") = Sizes.parse(run(Sizes.script("$box/$folder"), first))
    private fun fill() = run("""n=${'$'}(printf "it's\ntwo"); mkdir -p "${'$'}n/deep/er" empty; head -c 3000000 /dev/zero > "${'$'}n/deep/a"; head -c 500000 /dev/zero > "${'$'}n/deep/er/b" """)
    private fun near(expected: Long, size: FolderSize) = assertTrue("$size", size is FolderSize.Exact && size.bytes in expected..expected + 100_000)

    private fun tool(name: String, text: String): String {
        File(box, "tools").mkdirs()
        File(box, "tools/$name").apply { writeText("#!/bin/sh\n$text\n"); setExecutable(true) }
        return "$box/tools:"
    }

    @Test fun countsAFolderWithEverythingInIt() {
        fill()
        near(3_500_000, size("it's\ntwo"))
        near(0, size("empty"))
        assertEquals(FolderSize.Unknown, size("not there"))
    }

    @Test fun busyBoxCountsTheSame() {
        assumeTrue(run("command -v busybox").isNotEmpty())
        fill()
        near(3_500_000, size("it's\ntwo", tool("du", "exec busybox du \"$@\"")))
    }

    @Test fun apartOfTheTruthIsNoSize() {
        assumeTrue("root may read everything", run("id -u") != "0")
        fill()
        run("mkdir shut; mkdir shut/in; chmod 000 shut/in; head -c 900000 /dev/zero > shut/seen")
        assertEquals(FolderSize.Unknown, size("shut"))
        // A file that was deleted while du walked says nothing about rights.
        assertEquals(FolderSize.Exact(812 * 1024), size("x", tool("du", "echo \"du: cannot access '/x/y': No such file or directory\"; printf '812\\t/x/\\n'; exit 1")))
    }

    @Test fun whatTakesTooLongIsALowerLimitOrNothing() {
        val began = System.nanoTime()
        // 1.5 GB and 1 GB are finished, and /x/b/c, one of the parts of /x/b, stands in no sum above it yet.
        val lines = listOf("1000000\t/x/a/one", "1500000\t/x/a", "1000000\t/x/b/c")
        fun slow(lines: List<String>) = tool("du", lines.joinToString("\n") { "printf '%s\\n' '$it'" } + "\nexec sleep 100")
        assertEquals(FolderSize.Over(2_500_000L * 1024), size("x", slow(lines)))
        assertEquals("a few megabytes of who knows how much are not worth a word", FolderSize.Unknown, size("x", slow(listOf("5000\t/x/a"))))
        assertTrue((System.nanoTime() - began) / 1_000_000_000 < 2 * Sizes.SECONDS + 4)
    }

    @Test fun onlyFoldersOnADiskAreCounted() {
        for (path in listOf("/proc", "/proc/1", "/sys/class", "/dev/shm", "/run/user")) assertFalse(path, Sizes.countable(path))
        for (path in listOf("/", "/srv", "/home/eva/proc", "/processes")) assertTrue(path, Sizes.countable(path))
    }
}
