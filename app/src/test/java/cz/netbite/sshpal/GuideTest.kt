package cz.netbite.sshpal

import android.app.Application
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.guide.AuthorizedKeys
import cz.netbite.sshpal.guide.FirstVisit
import cz.netbite.sshpal.guide.PasswordDialog
import cz.netbite.sshpal.guide.Typed
import cz.netbite.sshpal.guide.VisitResult
import cz.netbite.sshpal.ssh.KeyPairGenerator
import cz.netbite.sshpal.ssh.Reach
import cz.netbite.sshpal.ssh.SshConnector
import kotlinx.coroutines.runBlocking
import net.i2p.crypto.eddsa.EdDSASecurityProvider
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.Security
import kotlin.concurrent.thread

/** The key that is made first, and the one visit with a password that brings it to a server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GuideTest {
    private val home = Files.createTempDirectory("guide-home").toFile()
    private val keys = File(home, ".ssh/authorized_keys")
    private val made by lazy { KeyPairGenerator.generateEd25519("vpsbuddy-test phone") }
    private var server: SshServer? = null

    @Before fun providers() {
        Security.addProvider(EdDSASecurityProvider())
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
    }

    @After fun clean() {
        server?.stop(true)
        home.deleteRecursively()
    }

    // --- the line in authorized_keys, with a real shell -------------------------------------------

    private fun sh(script: String, vararg shell: String = arrayOf("sh")): String {
        val p = ProcessBuilder(*shell, "-s").redirectErrorStream(true).apply { environment()["HOME"] = home.path }.start()
        p.outputStream.use { it.write("{\n$script\n} </dev/null 2>&1\n".toByteArray()) }
        return p.inputStream.bufferedReader().readText().also { p.waitFor() }
    }

    private fun put(vararg shell: String = arrayOf("sh")) = AuthorizedKeys.read(sh(AuthorizedKeys.script(made.publicSshLine), *shell))
    private fun mode(file: File) = PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath()))

    @Test fun putsTheKeyOnceAndKeepsWhatIsThere() {
        assertEquals(AuthorizedKeys.Said.Added, put())
        assertEquals(made.publicSshLine + "\n", keys.readText())
        assertEquals("rwx------" to "rw-------", mode(keys.parentFile!!) to mode(keys))
        assertEquals(AuthorizedKeys.Said.There, put())
        assertEquals("never twice", 1, keys.readLines().size)

        val others = "# ${made.publicSshLine}\ncommand=\"echo 'no'\" ssh-rsa AAAAB3NzaC1 somebody\nssh-ed25519 AAAAother without-line-break"
        keys.writeText(others)
        assertEquals("a line switched off does not count", AuthorizedKeys.Said.Added, put())
        assertEquals("the last line of somebody else stays whole", others + "\n" + made.publicSshLine + "\n", keys.readText())
    }

    @Test fun takesAwayWritingForOthersAndNothingElse() {
        keys.parentFile!!.mkdirs()
        keys.writeText("ssh-ed25519 AAAAother x\n")
        Files.setPosixFilePermissions(keys.toPath(), PosixFilePermissions.fromString("rw-rw-r--"))
        Files.setPosixFilePermissions(keys.parentFile!!.toPath(), PosixFilePermissions.fromString("rwxrwxr-x"))
        assertEquals(AuthorizedKeys.Said.Added, put())
        assertEquals("rwxr-xr-x" to "rw-r--r--", mode(keys.parentFile!!) to mode(keys))
    }

    @Test fun worksInBusyBoxToo() {
        if (runCatching { ProcessBuilder("busybox", "true").start().waitFor() }.getOrNull() != 0) return println("no busybox here")
        assertEquals(AuthorizedKeys.Said.Added, put("busybox", "sh"))
        assertEquals(AuthorizedKeys.Said.There, put("busybox", "sh"))
        assertEquals(made.publicSshLine + "\n", keys.readText())
    }

    @Test fun saysWhenItCannotWrite() {
        File(home, ".ssh").writeText("a file where the folder should be")
        val said = put()
        assertTrue("$said", said is AuthorizedKeys.Said.Failed && said.words.isNotBlank())
    }

    @Test fun refusesWhatIsNotOneKey() {
        for (bad in listOf("", "hello", "ssh-ed25519 AAAA x\nssh-rsa BBBB y", "command=\"x\" ssh-rsa AAAA", "ssh-rsa AAAA'; x\u0007")) {
            assertTrue(bad, runCatching { AuthorizedKeys.script(bad) }.isFailure)
        }
        assertEquals("quotes stay text", AuthorizedKeys.Said.Added, AuthorizedKeys.read(sh(AuthorizedKeys.script("ssh-rsa AAAAB3 it's \$(touch $home/ran)"))))
        assertFalse(File(home, "ran").exists())
    }

    @Test fun theServersWordsCannotDraw() {
        assertEquals("[31m red now", AuthorizedKeys.words("\u001b[31m red\r\n\u202e now \u0007"))
        assertTrue(AuthorizedKeys.expired("WARNING: Your password has expired.\nPassword change required but no TTY available."))
    }

    // --- what people paste as an address ----------------------------------------------------------

    @Test fun readsAnAddressAsPeopleCopyIt() {
        assertEquals(Typed("203.0.113.7", null, 22), Typed.read(" 203.0.113.7 "))
        assertEquals(Typed("203.0.113.7", "root", 22), Typed.read("ssh root@203.0.113.7"))
        assertEquals(Typed("server.example.com", "ubuntu", 2222), Typed.read("ssh ubuntu@server.example.com -p 2222"))
        assertEquals(Typed("server.example.com", "demo", 2222), Typed.read("ssh://demo@server.example.com:2222/"))
        assertEquals(Typed("2001:db8::7", null, 22), Typed.read("2001:db8::7"))
        assertEquals(Typed("2001:db8::7", "root", 2200), Typed.read("root@[2001:db8::7]:2200"))
        assertEquals(Typed("", null, 22), Typed.read("  "))
        assertEquals(65535, Typed.read("a:99999").port)
    }

    // --- changing a password that ran out ---------------------------------------------------------

    @Test fun answersThePasswordQuestions() {
        val d = PasswordDialog("old one", "new one")
        assertNull(d.hear("You are required to change your password immediately (administrator enforced).\r\n"))
        assertNull(d.hear("Changing password for root.\r\nCurrent pass"))
        assertEquals("old one", d.hear("word: "))
        assertEquals("new one", d.hear("\r\nNew password: "))
        assertEquals("new one", d.hear("\r\nRetype new password: "))
        assertEquals("it did not like it: stop", "", d.hear("\r\nBAD PASSWORD: too simple\r\nNew password: "))
        assertEquals("root is not asked for the old one", "b", PasswordDialog("a", "b").hear("New password: "))
    }

    // --- the whole visit, against a server inside this test -----------------------------------------

    private var password = "from the e-mail"
    private var expired = false
    private var takesKeys = true
    private var takesPasswords = true
    private val attempts = mutableListOf<String>()
    private var trusts = 0

    private fun start(): WorkspaceEntity {
        val s = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(Files.createTempDirectory("host").resolve("key")).apply { algorithm = "RSA" }
            setPasswordAuthenticator { _, given, _ -> attempts += "password"; takesPasswords && given == password }
            setPublickeyAuthenticator { _, key, _ ->
                attempts += "key"
                takesKeys && keys.exists() && keys.readLines().any { it.startsWith(PublicKeyEntry.toString(key)) }
            }
            setCommandFactory { _, command -> Shell(command) }
            start()
        }
        server = s
        return WorkspaceEntity(name = "t", host = "127.0.0.1", port = s.port, username = "root", defaultCwd = "")
    }

    /** Runs what the app sends with the test's home folder, or behaves like sshd while the password has run out. */
    private inner class Shell(private val command: String) : Command {
        private lateinit var input: InputStream
        private lateinit var output: OutputStream
        private lateinit var beside: OutputStream
        private lateinit var exit: ExitCallback
        private var code = 0
        override fun setInputStream(s: InputStream) { input = s }
        override fun setOutputStream(s: OutputStream) { output = s }
        override fun setErrorStream(s: OutputStream) { beside = s }
        override fun setExitCallback(c: ExitCallback) { exit = c }
        override fun destroy(channel: ChannelSession) = Unit
        override fun start(channel: ChannelSession, env: Environment) { thread(isDaemon = true) { runCatching { serve(env) }; exit.onExit(code) } }

        private fun say(text: String) { output.write(text.toByteArray()); output.flush() }
        private fun line() = buildString { while (true) { val c = input.read(); if (c < 0 || c == 10) break; append(c.toChar()) } }

        private fun serve(env: Environment) {
            if (!expired) return say(sh(input.bufferedReader().readText().substringAfter("{\n").substringBeforeLast("\n} </dev/null")))
            if ("TERM" !in env.env) {
                // Beside the output, as a real sshd does: seen on a new server of Hetzner's.
                beside.write("You are required to change your password immediately (administrator enforced).\nWARNING: Your password has expired.\nPassword change required but no TTY available.\n".toByteArray())
                beside.flush()
                code = 1
                return
            }
            say("Changing password for root.\r\nCurrent password: ")
            if (line() != password) return say("\r\npasswd: Authentication token manipulation error\r\n")
            say("\r\nNew password: ")
            val new = line()
            if (new.length < 6) return say("\r\nBAD PASSWORD: The password is a palindrome\r\nNew password: ").also { line() }
            say("\r\nRetype new password: ")
            if (line() == new) { password = new; expired = false }
        }
    }

    private fun visit(to: WorkspaceEntity, password: String?, new: String? = null, with: FirstVisit = visitor()) = runBlocking { with.go(to, made.privatePem, made.publicSshLine, password, new) }
    private fun visitor(trust: Boolean = true) = FirstVisit({ s, pem, pass, t, q -> SshConnector().connect(s, pem, null, t, pass, q) }, { trusts++; trust }, { _, _ -> null })

    @Test fun bringsTheKeyWithAPasswordAndThenNeedsNone() {
        val to = start()
        val done = visit(to, password)
        assertTrue("$done", done is VisitResult.Done)
        assertTrue("the trusted identity is kept", (done as VisitResult.Done).server.knownHostKeyFingerprint!!.startsWith("SHA256:"))
        assertEquals("asked once", 1, trusts)
        attempts.clear()
        assertTrue(visit(done.server, null) is VisitResult.Done)
        assertFalse("the key alone opens it", "password" in attempts)
        assertEquals(1, keys.readLines().size)
    }

    @Test fun asksForThePasswordWhenTheKeyWasNeverPasted() {
        val to = start()
        val visitor = visitor()
        assertEquals(VisitResult.PasswordWanted(wrong = false), visit(to, null, with = visitor))
        assertEquals(VisitResult.PasswordWanted(wrong = true), visit(to, "mistyped", with = visitor))
        assertTrue(visit(to, password, with = visitor) is VisitResult.Done)
        assertEquals("the same server is not asked about again", 1, trusts)
    }

    @Test fun changesAPasswordThatRanOut() {
        expired = true
        val to = start()
        val visitor = visitor()
        assertEquals(VisitResult.NewPasswordWanted(null), visit(to, password, with = visitor))
        assertFalse(keys.exists())
        val refused = visit(to, password, "short", visitor)
        assertTrue("$refused", refused is VisitResult.NewPasswordWanted && "palindrome" in refused.refused.orEmpty())
        val done = visit(to, password, "a much better one", visitor)
        assertTrue("$done", done is VisitResult.Done)
        assertEquals("a much better one", password)
    }

    /** Ordered with the key, and still the password that came with it has to be changed. */
    @Test fun saysThatTheKeyOpenedWhenOnlyThePasswordIsMissing() {
        val server = start()
        assertTrue(visit(server, password) is VisitResult.Done)
        expired = true
        assertEquals(VisitResult.PasswordWanted(wrong = false, keyOpened = true), visit(server, null))
    }

    /** Like `PermitRootLogin prohibit-password`: the password counts only where the new one is asked for. */
    @Test fun changesThePasswordBehindTheKeyWhereTheDoorTakesNone() {
        val server = start()
        val visitor = visitor()
        assertTrue(visit(server, password, with = visitor) is VisitResult.Done)
        expired = true
        takesPasswords = false
        assertTrue(visit(server, null, with = visitor) is VisitResult.PasswordWanted)
        assertEquals(VisitResult.NewPasswordWanted(null), visit(server, password, with = visitor))
        val done = visit(server, password, "a much better one", visitor)
        assertTrue("$done", done is VisitResult.Done)
        assertEquals("a much better one", password)
    }

    @Test fun neverClaimsAKeyThatDoesNotOpen() {
        takesKeys = false
        assertEquals(VisitResult.KeyIgnored, visit(start(), password))
    }

    @Test fun sendsNothingToAServerNobodyTrusts() {
        assertEquals(VisitResult.NotTrusted, visit(start(), password, with = visitor(trust = false)))
        assertEquals(listOf<String>(), attempts)
    }

    @Test fun anotherMachineAtTheSameAddressGetsNoPassword() {
        val to = start()
        val visitor = visitor()
        visit(to, "mistyped", with = visitor)
        server!!.stop(true)
        attempts.clear()
        val other = start()
        // The same address and port as before, another identity.
        val port = server!!.port
        server!!.stop(true)
        val again = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"; this.port = to.port
            keyPairProvider = SimpleGeneratorHostKeyProvider(Files.createTempDirectory("host").resolve("key")).apply { algorithm = "RSA" }
            setPasswordAuthenticator { _, _, _ -> attempts += "password"; true }
            start()
        }
        server = again
        assertTrue(other.port == port)
        assertEquals(VisitResult.OtherIdentity, visit(to, password, with = visitor))
        assertEquals(listOf<String>(), attempts)
    }

    @Test fun saysWhenNobodyAnswers() {
        val to = start()
        server!!.stop(true)
        assertEquals(Reach.PortClosed, (visit(to, password) as VisitResult.Unreachable).why)
    }
}
