package cz.netbite.sshpal

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.files.FileException
import cz.netbite.sshpal.files.FileTrouble
import cz.netbite.sshpal.files.Git
import cz.netbite.sshpal.files.Kind
import cz.netbite.sshpal.files.Moved
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.files.ServerFiles
import cz.netbite.sshpal.files.Transfers
import cz.netbite.sshpal.files.Viewer
import cz.netbite.sshpal.files.What
import cz.netbite.sshpal.ui.rowsOf
import cz.netbite.sshpal.ssh.ConnectOutcome
import cz.netbite.sshpal.ssh.SshConnector
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.ConnectionHost
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.Tmux
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.i2p.crypto.eddsa.EdDSASecurityProvider
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.Security
import java.util.concurrent.TimeUnit

/** File transfer against the lab's real sshd; see [LabTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FilesTest {

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val box = File(lab, "files")
    private val open = mutableListOf<ServerConnection>()
    private var second: Process? = null

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty())
        Security.addProvider(EdDSASecurityProvider())
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
        lab("start")
        clean()
        box.mkdirs()
    }

    @After fun tearDown() {
        if (lab.isEmpty()) return
        open.forEach { it.disconnect() }
        second?.destroy()
        clean()
    }

    private fun clean() = run("chmod -R u+rwx '$box' 2>/dev/null; rm -rf '$box'")
    private fun lab(action: String) = run("bash ../tools/lab-sshd.sh $action $lab $port")

    private fun run(script: String): String {
        val p = ProcessBuilder("bash", "-c", script).redirectErrorStream(true).apply { if (box.isDirectory) environment()["BOX"] = box.path }.start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(20, TimeUnit.SECONDS)
        return out.trim()
    }

    private fun connect(port: Int = this.port): ServerConnection {
        val host = object : ConnectionHost {
            override suspend fun server(id: Long) = WorkspaceEntity(1, "lab", "127.0.0.1", port, System.getProperty("user.name")!!, "")
            override suspend fun connect(server: WorkspaceEntity, password: String?, onUnknownHost: suspend (String) -> Boolean, onQuestion: suspend (String, Boolean) -> String?): ConnectOutcome =
                SshConnector().connect(server, File(lab, "client").readText(), null, { true }, password, onQuestion)
            override suspend fun trustHostKey(id: Long, fingerprint: String) = Unit
            override fun isOnline() = true
            override fun lastSession(id: Long) = null
            override fun rememberSession(id: Long, name: String, at: Long) = Unit
            override fun copyFromServer(text: String) = Unit
        }
        val c = ServerConnection(1, Tmux("files"), host, scope).also { open += it }
        c.connect()
        until("connected") { c.state.value.hasLink || c.state.value is ConnState.Failed }
        assertTrue("${c.state.value}", c.state.value.hasLink)
        return c
    }

    private fun until(what: String, seconds: Int = 20, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(30)
        }
        throw AssertionError("not in time: $what; ${open.lastOrNull()?.state?.value}")
    }

    private fun files() = ServerFiles(connect(), scope)
    private fun trouble(work: suspend () -> Unit) = (runCatching { runBlocking { work() } }.exceptionOrNull() as? FileException)?.why

    @Test fun listsWhatIsThereInOrder() {
        run("""cd "${'$'}BOX"; mkdir B 'a b' .git; touch -- 'Zed' 'alpha' "${'$'}(printf 'two\nlines')" "it's" .hidden '-rf'; head -c 1234 /dev/zero > alpha; ln -s B link; ln -s nowhere dead; ln -s alpha short; mkfifo pipe; touch -d @1700000000 Zed""")
        val f = files()
        val list = runBlocking { f.list(box.path) }
        assertEquals(listOf(".git", "a b", "B", "link", "-rf", ".hidden", "alpha", "dead", "it's", "pipe", "short", "two\nlines", "Zed"), list.map { it.name })
        val by = list.associateBy { it.name }
        assertEquals(Kind.Folder to true, by["link"]!!.let { it.kind to it.link })
        assertEquals(Kind.LostLink, by["dead"]!!.kind)
        assertEquals(1234L, by["short"]!!.size)
        assertEquals(Kind.Special, by["pipe"]!!.kind)
        assertEquals(1_700_000_000L, by["Zed"]!!.changed)
        assertTrue(runBlocking { f.inRepository("$box/a b") })
        assertFalse(runBlocking { f.inRepository("/usr") })
        assertEquals(FileTrouble.Special, trouble { f.read("$box/pipe", 100) })
        assertEquals(FileTrouble.NotThere, trouble { f.read("$box/dead", 100) })
        assertEquals(FileTrouble.IsAFolder, trouble { f.read("$box/B", 100) })
        assertTrue("still works after refusals", runBlocking { f.home() }.startsWith("/"))
    }

    @Test fun fiveThousandEntries() {
        run("cd \"\$BOX\"; seq 1 5000 | xargs touch; for i in \$(seq 1 300); do ln -s \$i l\$i; done")
        val f = files()
        val from = System.nanoTime()
        assertEquals(5300, runBlocking { f.list(box.path) }.size)
        println("5300 entries in ${(System.nanoTime() - from) / 1_000_000} ms")
    }

    @Test fun readsPiecesAndRefusesPlainly() {
        run("cd \"\$BOX\"; seq 1 500000 > long; echo secret > no; chmod 000 no; mkdir closed; chmod 000 closed; echo short > short")
        val f = files()
        val whole = File(box, "long").readBytes()
        val start = runBlocking { f.read("$box/long", 1_000_000) }
        assertArrayEquals(whole.copyOf(1_000_000), start.bytes)
        assertFalse(start.whole)
        val end = runBlocking { f.read("$box/long", 1_000_000, end = true) }
        assertArrayEquals(whole.copyOfRange(whole.size - 1_000_000, whole.size), end.bytes)
        assertTrue(runBlocking { f.read("$box/short", 1_000_000) }.whole)
        assertTrue("a file that claims to be empty", runBlocking { f.read("/proc/self/status", 10_000) }.bytes.size > 100)
        if (System.getProperty("user.name") != "root") {
            assertEquals(FileTrouble.NotAllowed, trouble { f.read("$box/no", 100) })
            assertEquals(FileTrouble.NotAllowed, trouble { f.list("$box/closed") })
        }
        val out = ByteArrayOutputStream()
        runBlocking { f.download("$box/long", out) {} }
        assertArrayEquals(whole, out.toByteArray())
    }

    @Test fun anUploadTakesAFreeNameAndNeverOverwrites() {
        run("cd \"\$BOX\"; echo old > photo.png; ln -s nowhere 'photo (2).png'")
        val f = files()
        val bytes = ByteArray(700_000) { (it * 7).toByte() }
        assertEquals("photo (3).png", runBlocking { f.upload(box.path, "photo.png", ByteArrayInputStream(bytes)) {} })
        assertArrayEquals(bytes, File(box, "photo (3).png").readBytes())
        assertEquals("old\n", File(box, "photo.png").readText())
        // Somebody takes the name while the file is on its way.
        val slow = object : InputStream() {
            var given = false
            override fun read() = -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (given) { File(box, "late.txt").writeText("theirs"); return -1 }
                given = true
                b[off] = 'x'.code.toByte()
                return 1
            }
        }
        assertEquals("late (2).txt", runBlocking { f.upload(box.path, "late.txt", slow) {} })
        assertEquals("theirs", File(box, "late.txt").readText())
        assertEquals("no half file stays", emptyList<String>(), box.list()!!.filter { it.startsWith(".sshpal") })
        run("mkdir \"\$BOX/ro\"; chmod 555 \"\$BOX/ro\"")
        if (System.getProperty("user.name") != "root") assertEquals(FileTrouble.NotAllowed, trouble { f.upload("$box/ro", "a", ByteArrayInputStream(bytes)) {} })
    }

    private fun endless(onFirst: () -> Unit = {}) = object : InputStream() {
        var n = 0
        override fun read() = 0
        override fun read(b: ByteArray, off: Int, len: Int): Int { if (n++ == 20) onFirst(); Thread.sleep(5); return len }
    }

    @Test fun aCancelledOrCutUploadLeavesNothingUnderTheRealName() {
        val f = files()
        val job = scope.launch { f.upload(box.path, "big.bin", endless()) {} }
        until("begun") { box.list()!!.isNotEmpty() }
        assertTrue("half a file never has the real name", box.list()!!.all { it.startsWith(".sshpal-upload-") })
        job.cancel()
        until("tidied") { box.list()!!.isEmpty() }

        var said: Throwable? = null
        scope.launch { said = runCatching { f.upload(box.path, "cut.bin", endless { lab("cut") }) {} }.exceptionOrNull() }
        until("noticed", 40) { said != null }
        assertEquals(FileTrouble.NotConnected, (said as FileException).why)
        assertFalse(File(box, "cut.bin").exists())
        until("reconnected", 40) { open.last().state.value.hasLink && runCatching { runBlocking { f.home() } }.isSuccess }
        until("the rest is removed on the next occasion") { box.list()!!.isEmpty() }
    }

    @Test fun aFileForTheAgentGoesIntoAPrivateFolder() {
        val c = connect()
        val f = ServerFiles(c, scope)
        val folder = runBlocking { f.privateFolder() }
        val made = File(folder)
        try {
            assertEquals("700", run("stat -c %a '$folder'"))
            assertEquals(folder, runBlocking { f.privateFolder() })
            val source = File(box, "Screenshot 1 (ž).png").apply { writeBytes(ByteArray(50_000) { 3 }) }
            val t = Transfers(ApplicationProvider.getApplicationContext(), f, CoroutineScope(SupervisorJob() + Dispatchers.Main))
            val uri = Uri.fromFile(source)
            t.upload(listOf(uri, uri), null)
            until("sent") { t.ended.value != null }
            val up = t.ended.value as Moved.Up
            assertEquals(folder, up.folder)
            val (first, again) = up.names
            assertTrue("$first needs no quotes", Paths.typed(Paths.join(folder, first)) == "$folder/$first" && ' ' !in first)
            assertTrue(first != again)
            assertEquals(50_000L, File(folder, again).length())
            up.names.forEach { File(folder, it).delete() }
        } finally {
            if (made.list()?.isEmpty() == true) made.delete()
        }
        // A folder somebody else prepared: here a link of that name.
        val trap = File(box, "tmp").apply { mkdirs() }
        run("ln -s /etc '$trap/sshpal-${run("id -u")}'")
        val said = runBlocking { c.exec("TMPDIR='$trap'; export TMPDIR\n" + privateFolderScript()) }!!.output
        assertTrue(said, Regex("sshpal-folder:$trap/sshpal-\\d+-\\w{6}").containsMatchIn(said))
    }

    private fun privateFolderScript(): String =
        ServerFiles::class.java.getDeclaredField("PRIVATE_FOLDER").apply { isAccessible = true }.get(null) as String

    /** A second sshd whose file transfer goes through the account's shell, as on ordinary servers, or is missing. */
    private fun other(subsystem: String, rc: String): Int {
        val p = port + 100
        File(box, "home").mkdirs()
        File(box, "home/.bashrc").writeText(rc)
        val config = File(lab, "sshd_config").readLines().filterNot { it.startsWith("Port ") || it.startsWith("PidFile") || it.startsWith("Subsystem") || it.startsWith("SetEnv") } +
            listOf("Port $p", "PidFile none", subsystem, "SetEnv HOME=$box/home TMUX_TMPDIR=$lab/tmux SHELL=/bin/bash", "ForceCommand if [ -n \"\$SSH_ORIGINAL_COMMAND\" ]; then . $box/home/.bashrc; eval \"\$SSH_ORIGINAL_COMMAND\"; fi")
        File(box, "sshd_config").writeText(config.filter { it.isNotEmpty() }.joinToString("\n") + "\n")
        second = ProcessBuilder("/usr/sbin/sshd", "-D", "-e", "-f", "$box/sshd_config").redirectErrorStream(true).redirectOutput(File(box, "sshd.log")).start()
        until("second sshd") { runCatching { java.net.Socket("127.0.0.1", p).close() }.isSuccess }
        return p
    }

    private val sftpServer = listOf("/usr/lib/openssh/sftp-server", "/usr/libexec/openssh/sftp-server", "/usr/lib/ssh/sftp-server").firstOrNull { File(it).exists() }

    @Test fun aShellThatPrintsIsNamedAsTheCause() {
        assumeTrue(sftpServer != null)
        val c = connect(other("Subsystem sftp $sftpServer", "echo 'Welcome to the shop'\n"))
        val error = runCatching { runBlocking { ServerFiles(c, scope).home() } }.exceptionOrNull() as FileException
        assertEquals(FileTrouble.ShellPrints to "Welcome to the shop", error.why to error.detail)
        // git does not mind.
        run("cd \"\$BOX\"; git init -q r; echo a > r/a")
        assertEquals(listOf("a"), runBlocking { Git { s, t -> c.exec(s, t) }.overview("$box/r") }.files.map { it.path })
        File(box, "home/.bashrc").writeText("")
        assertTrue("and once it is silent it works", runBlocking { ServerFiles(c, scope).home() }.isNotEmpty())
    }

    @Test fun aServerWithoutFileTransferSaysSo() {
        assertEquals(FileTrouble.NoSftp, trouble { ServerFiles(connect(other("", "")), scope).home() })
        second?.destroy()
        second?.waitFor()
        assertEquals("named but not installed", FileTrouble.NoSftp, trouble { ServerFiles(connect(other("Subsystem sftp /nowhere/sftp-server", "")), scope).home() })
    }

    @Test fun aReadingThatWasLeftIsNoTrouble() = runBlocking {
        val troubles = mutableListOf<Exception>()
        val left = launch(Dispatchers.Default) {
            // The connection answers a cancelled command with an error of its own.
            cz.netbite.sshpal.ui.reading({ troubles += it }) { try { kotlinx.coroutines.delay(60_000) } catch (e: Exception) { throw java.io.IOException("closed", e) } }
        }
        kotlinx.coroutines.delay(100)
        left.cancel()
        left.join()
        assertEquals(emptyList<Exception>(), troubles)
        cz.netbite.sshpal.ui.reading({ troubles += it }) { throw java.io.IOException("real") }
        assertEquals(1, troubles.size)
    }

    @Test fun decidesFromTheContentWhatAFileIs() {
        assertEquals("ž\n" to true, Viewer.text("ž\n".toByteArray()))
        assertEquals("a letter cut at the edge", "ab" to true, Viewer.text("abž".toByteArray().copyOf(3), cutEnd = true))
        assertEquals("b" to true, Viewer.text("žb".toByteArray().drop(1).toByteArray(), cutStart = true))
        assertEquals("a whole letter stays", "abž" to true, Viewer.text("abž".toByteArray() + "ř".toByteArray().copyOf(1), cutEnd = true))
        assertEquals("p\u00e9" to false, Viewer.text(byteArrayOf(0x70, 0xE9.toByte())))
        assertEquals("hi" to true, Viewer.text(byteArrayOf(-1, -2, 0x68, 0, 0x69, 0)))
        assertEquals(null, Viewer.text(byteArrayOf(1, 0, 2)))
        assertEquals("" to true, Viewer.text(ByteArray(0)))
        assertTrue(Viewer.isPicture(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)))
        assertEquals(What.Pdf, Viewer.binary("%PDF-1.7".toByteArray()))
        assertEquals(listOf(1000, 1000, 5), rowsOf("x".repeat(2005)).map { it.length })
        assertTrue("no letter is cut in two", rowsOf("x".repeat(999) + "😀".repeat(3)).none { it.last().isHighSurrogate() })
    }

    @Test fun namesAndPaths() {
        assertEquals(listOf("/", "/srv", "/srv/it's here"), Paths.steps("/srv/it's here/"))
        assertEquals("/srv/shop-1.2/ž.txt", Paths.typed("/srv/shop-1.2/ž.txt"))
        assertEquals("'/a b'", Paths.typed("/a b"))
        val nasty = "/x/it's\n\u001b[201~rm \\ž"
        val typed = Paths.typed(nasty)
        assertTrue("nothing in it acts as a key", typed.none { it.isISOControl() })
        assertEquals("the shell reads the same name", nasty, run("printf %s $typed"))
        assertEquals("a␊b\ufffdc", Paths.shown("a\nb\u202ec"))
        assertEquals("a (2).tar", Paths.numbered("a.tar", 2))
        assertEquals(".env (2)", Paths.numbered(".env", 2))
        assertEquals("passwd", Paths.fileName("../../etc/passwd"))
        assertEquals("file", Paths.fileName(".."))
        assertEquals("rf-x.png", Paths.fileName("-rf x.png", plain = true))
        assertTrue(Paths.fileName("ž".repeat(300) + ".jpeg").let { it.endsWith(".jpeg") && it.toByteArray().size <= 200 })
    }
}
