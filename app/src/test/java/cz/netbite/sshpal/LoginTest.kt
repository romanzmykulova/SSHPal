package cz.netbite.sshpal

import android.app.Application
import cz.netbite.sshpal.data.CheckEntity
import cz.netbite.sshpal.data.Parcel
import cz.netbite.sshpal.data.SavedCommandEntity
import cz.netbite.sshpal.data.Transfer
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.monitor.Reader
import cz.netbite.sshpal.ssh.ConnectOutcome
import cz.netbite.sshpal.ssh.KeyPairGenerator
import cz.netbite.sshpal.ssh.Reach
import cz.netbite.sshpal.ssh.SshConnector
import kotlinx.coroutines.runBlocking
import net.i2p.crypto.eddsa.EdDSASecurityProvider
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.keyboard.InteractiveChallenge
import org.apache.sshd.server.auth.keyboard.KeyboardInteractiveAuthenticator
import org.apache.sshd.server.auth.keyboard.UserAuthKeyboardInteractiveFactory
import org.apache.sshd.server.auth.password.UserAuthPasswordFactory
import org.apache.sshd.server.auth.pubkey.UserAuthPublicKeyFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.session.ServerSession
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.nio.file.Files
import java.security.Security
import kotlin.concurrent.thread

/** Signing in with a password, against a server inside this test, and the file that carries keys to another phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LoginTest {
    private val tried = mutableListOf<String>()
    private var server: SshServer? = null

    @Before fun providers() {
        Security.addProvider(EdDSASecurityProvider())
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
    }

    @After fun stop() { server?.stop(true) }

    private fun start(vararg ways: String): WorkspaceEntity {
        val s = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(Files.createTempDirectory("host").resolve("key")).apply { algorithm = "RSA" }
            userAuthFactories = ways.map {
                when (it) {
                    "password" -> UserAuthPasswordFactory.INSTANCE
                    "questions" -> UserAuthKeyboardInteractiveFactory.INSTANCE
                    else -> UserAuthPublicKeyFactory.INSTANCE
                }
            }
            setPasswordAuthenticator { _, password, _ -> tried += password; password == "right horse" }
            setPublickeyAuthenticator { _, _, _ -> false }
            keyboardInteractiveAuthenticator = object : KeyboardInteractiveAuthenticator {
                override fun generateChallenge(session: ServerSession, username: String, lang: String?, subMethods: String?) = InteractiveChallenge().apply {
                    interactionName = "login"
                    interactionInstruction = ""
                    languageTag = ""
                    addPrompt("Password: ", false)
                    addPrompt("Verification code: ", true)
                }
                override fun authenticate(session: ServerSession, username: String, responses: List<String>): Boolean {
                    tried += responses
                    return responses == listOf("right horse", "123456")
                }
            }
            start()
        }
        server = s
        return WorkspaceEntity(1, "t", "127.0.0.1", s.port, "demo", "")
    }

    private fun connect(to: WorkspaceEntity, key: String? = null, password: String? = null, trust: Boolean = true, answer: (String) -> String? = { null }) =
        runBlocking { SshConnector().connect(to, key, null, { trust }, password) { q, visible -> tried += "asked:$q:$visible"; answer(q) } }

    @Test fun asksForAPasswordAndTakesTheRightOne() {
        val to = start("password")
        assertEquals(ConnectOutcome.PasswordWanted(wrong = false, keyRefused = false), connect(to))
        assertEquals("nothing is sent before the person typed something", listOf<String>(), tried)
        assertEquals(ConnectOutcome.PasswordWanted(wrong = true, keyRefused = false), connect(to, password = "wrong"))
        val ok = connect(to, password = "right horse")
        assertTrue("$ok", ok is ConnectOutcome.Success)
        (ok as ConnectOutcome.Success).link.close()
    }

    @Test fun offersThePasswordWhenTheKeyIsUnknownThere() {
        val key = KeyPairGenerator.generateEd25519("x").privatePem
        assertEquals(ConnectOutcome.PasswordWanted(wrong = false, keyRefused = true), connect(start("publickey", "password"), key))
        server!!.stop(true)
        assertEquals("a server without passwords stays a refusal", ConnectOutcome.KeyRefused, connect(start("publickey"), key))
        assertTrue(tried.isEmpty())
    }

    @Test fun passesAOneTimeCodeOnToThePerson() {
        val to = start("questions")
        val ok = connect(to, password = "right horse") { if ("code" in it) "123456" else null }
        assertTrue("$ok $tried", ok is ConnectOutcome.Success)
        assertEquals(listOf("asked:Verification code::true", "right horse", "123456"), tried)
        (ok as ConnectOutcome.Success).link.close()
    }

    @Test fun neverShowsThePasswordToAStranger() {
        val to = start("password", "questions").copy(knownHostKeyFingerprint = "SHA256:" + "A".repeat(43))
        assertTrue(connect(to, password = "right horse") is ConnectOutcome.HostKeyMismatch)
        assertEquals(ConnectOutcome.HostKeyRejected, connect(to.copy(knownHostKeyFingerprint = null), password = "right horse", trust = false))
        assertEquals(listOf<String>(), tried)
    }

    @Test fun saysWhyAServerCannotBeReached() {
        fun why(host: String, port: Int) = (connect(WorkspaceEntity(1, "t", host, port, "demo", "")) as ConnectOutcome.Failure).let { println("OUT $host:$port ${it.cause} ${it.message}"); it.cause }
        val closed = ServerSocket(0).use { it.localPort }
        assertEquals(Reach.PortClosed, why("127.0.0.1", closed))
        assertEquals(Reach.NoSuchName, why("no-such-server.invalid", 22))
        ServerSocket(0).use { web ->
            thread(isDaemon = true) { runCatching { while (true) web.accept().use { it.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray()) } } }
            assertEquals(Reach.NotSsh, why("127.0.0.1", web.localPort))
        }
    }

    private val parcels = listOf(
        Parcel(
            WorkspaceEntity(7, "Žluťoučký", "a.example.com", 2222, "root", "/srv", "SHA256:x", "codex", "nginx php-fpm"), "-----BEGIN KEY-----\nabc\n", "tajné", "ssh-ed25519 AAA",
            listOf(SavedCommandEntity(3, 7, "Free", "df -h")), listOf(CheckEntity(4, 7, "A", "echo 1", Reader.Number.name, 80.0, 95.0, "%", "", 120)),
        ),
        Parcel(WorkspaceEntity(8, "b", "b.example.com", 22, "demo", ""), null, null, null, emptyList(), emptyList()),
    )

    private fun Parcel.bare() = copy(server = server.copy(id = 0), commands = commands.map { it.copy(id = 0, workspaceId = 0) }, checks = checks.map { it.copy(id = 0, workspaceId = 0) })

    @Test fun carriesServersToAnotherPhone() {
        val file = Transfer.seal(parcels, "correct horse battery", 2_000)
        val text = String(file)
        for (secret in listOf("BEGIN", "example.com", "root", "df -h")) assertFalse("$secret lies open in the file", secret in text)
        val back = (Transfer.open(file, "correct horse battery") as Transfer.Opened.Servers).parcels
        assertEquals(parcels.map { it.bare() }, back.map { it.bare() })
        assertEquals(Transfer.Opened.WrongPassword, Transfer.open(file, "correct horse batterz"))
        assertEquals("the same content never looks the same", false, file.contentEquals(Transfer.seal(parcels, "correct horse battery", 2_000)))
    }

    /** Written by the code of SSHPal 1.6.0, the last version under the old name: the way people move over. */
    @Test fun opensAFileSavedUnderTheOldName() {
        val file = javaClass.getResourceAsStream("/servers-1.6.0.sshpal")!!.readBytes()
        assertEquals(parcels.map { it.bare() }, (Transfer.open(file, "correct horse battery") as Transfer.Opened.Servers).parcels.map { it.bare() })
    }

    @Test fun refusesFilesThatAreNotOursOrWereChanged() {
        val text = String(Transfer.seal(parcels, "correct horse battery", 2_000))
        for (bad in listOf("", "hello", "{}", text.take(text.length / 2), text.replace("\"rounds\":2000", "\"rounds\":999999999"))) {
            assertEquals(bad.take(30), Transfer.Opened.NotOurs, Transfer.open(bad.toByteArray(), "correct horse battery"))
        }
        assertEquals("weaker settings cannot be slipped in", Transfer.Opened.WrongPassword, Transfer.open(text.replace("\"rounds\":2000", "\"rounds\":1000").toByteArray(), "correct horse battery"))
    }
}
