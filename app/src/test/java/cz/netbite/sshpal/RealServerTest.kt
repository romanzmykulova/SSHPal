package cz.netbite.sshpal

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.guide.Agent
import cz.netbite.sshpal.guide.FirstVisit
import cz.netbite.sshpal.guide.Rights
import cz.netbite.sshpal.guide.Setup
import cz.netbite.sshpal.guide.SetupStep
import cz.netbite.sshpal.guide.Started
import cz.netbite.sshpal.guide.VisitResult
import cz.netbite.sshpal.ssh.SshConnector
import cz.netbite.sshpal.term.ServerConnection
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * The guide on a server that is rented for this and thrown away: SSHPAL_REAL names a folder with `host`, `id_ed25519`,
 * `id_ed25519.pub` and, unless it was ordered with that key, `password`, the one its maker sent. On a new one run `a_` or `c_` first. Skipped without it. It changes that server for good.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class RealServerTest {
    private val real = File(System.getenv("SSHPAL_REAL").orEmpty())
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private fun file(name: String) = File(real, name).readText().trim()
    private val entry get() = WorkspaceEntity(name = "Real", host = file("host"), port = 22, username = "root", defaultCwd = "", knownHostKeyFingerprint = File(real, "identity").takeIf { it.exists() }?.readText()?.trim())

    @Before fun setUp() {
        assumeTrue(System.getenv("SSHPAL_REAL").orEmpty().isNotEmpty())
        java.security.Security.removeProvider("BC")
        java.security.Security.insertProviderAt(org.bouncycastle.jce.provider.BouncyCastleProvider(), 1)
    }

    @After fun tearDown() { if (System.getenv("SSHPAL_REAL").orEmpty().isNotEmpty()) app.connections.disconnectAll() }

    private fun said(what: String) = println("REAL $what")

    private fun until(what: String, c: ServerConnection, seconds: Int = 60, condition: () -> Boolean) {
        val from = System.currentTimeMillis()
        while (System.currentTimeMillis() - from < seconds * 1000) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return said("$what after ${(System.currentTimeMillis() - from) / 1000} s")
            Thread.sleep(50)
        }
        throw AssertionError("not in time: $what; ${c.state.value}\n${c.emulator.text()}")
    }

    private fun <T> live(c: ServerConnection, block: suspend () -> T): T {
        val answer = java.util.concurrent.CompletableFuture<T>()
        kotlin.concurrent.thread { runCatching { runBlocking { block() } }.fold(answer::complete, answer::completeExceptionally) }
        val end = System.currentTimeMillis() + 90_000
        while (!answer.isDone) {
            check(System.currentTimeMillis() < end) { "no answer; ${c.state.value}\n${c.emulator.text()}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        return answer.get()
    }

    @Test fun a_firstVisitWithThePasswordFromTheMail() = runBlocking {
        assumeTrue("done before, or ordered with a key", !File(real, "identity").exists() && File(real, "password").exists())
        val visit = FirstVisit({ s, pem, pass, t, q -> SshConnector().connect(s, pem, null, t, pass, q) }, { said("identity $it"); true }, { q, _ -> said("asked: $q"); null }, { said("step $it") })
        val pem = File(real, "id_ed25519").readText()
        val line = file("id_ed25519.pub")
        val first = visit.go(entry, pem, line, null)
        said("without a password: $first")
        assertTrue(first is VisitResult.PasswordWanted)
        val second = visit.go(entry, pem, line, file("password"))
        said("with the one from the mail: $second")
        assertTrue(second is VisitResult.NewPasswordWanted)
        // Never a weak one to see it refused: Ubuntu lets root take any, and this server stands on the internet.
        val new = File(real, "new-password")
        if (!new.exists()) new.writeText(List(24) { ('a'..'z').random(kotlin.random.Random(java.security.SecureRandom().nextLong())) }.joinToString(""))
        val done = visit.go(entry, pem, line, file("password"), new.readText().trim())
        said("a good new one: ${done::class.simpleName} ${(done as? VisitResult.NewPasswordWanted)?.refused.orEmpty()}")
        assertTrue(done is VisitResult.Done)
        File(real, "identity").writeText((done as VisitResult.Done).server.knownHostKeyFingerprint!!)
    }

    /** Ordered with the key: no password was ever sent, and none may be asked for. */
    @Test fun c_theKeyWasGivenWithTheOrder() = runBlocking {
        val visit = FirstVisit({ s, pem, pass, t, q -> SshConnector().connect(s, pem, null, t, pass, q) }, { true }, { q, _ -> error("asked: $q") }, { said("step $it") })
        val out = visit.go(entry.copy(knownHostKeyFingerprint = null), File(real, "id_ed25519").readText(), file("id_ed25519.pub"), null)
        said("with the key alone: ${out::class.simpleName}")
        assertTrue(out is VisitResult.Done)
        File(real, "identity").writeText((out as VisitResult.Done).server.knownHostKeyFingerprint!!)
    }

    /** Ordered with somebody else's key, or given to the provider too late. */
    @Test fun d_anotherKeyIsNotTaken() = runBlocking {
        val other = cz.netbite.sshpal.ssh.KeyPairGenerator.generateEd25519("other")
        val visit = FirstVisit({ s, pem, pass, t, q -> SshConnector().connect(s, pem, null, t, pass, q) }, { true }, { q, _ -> error("asked: $q") })
        val out = visit.go(entry, other.privatePem, other.publicSshLine, null)
        said("with a key the server does not know: $out")
        assertTrue(out == VisitResult.PasswordWanted(wrong = false))
        val wrong = visit.go(entry, other.privatePem, other.publicSshLine, "not the password")
        said("and a wrong password: $wrong")
        assertTrue(wrong == VisitResult.PasswordWanted(wrong = true))
    }

    /** Before it, on the server: `chage -d 0 root`, and `PermitRootLogin prohibit-password` for sshd. */
    @Test fun e_theKeyOpensAndThePasswordHasRunOut() = runBlocking {
        val newer = File(real, "newer-password").takeIf { it.exists() }?.readText()?.trim()
        assumeTrue("the server has to be prepared for it", newer != null)
        val visit = FirstVisit({ s, pem, pass, t, q -> SshConnector().connect(s, pem, null, t, pass, q) }, { true }, { q, _ -> error("asked: $q") }, { said("step $it") })
        val pem = File(real, "id_ed25519").readText()
        for ((old, new) in listOf(null to null, file("new-password") to null, file("new-password") to newer)) {
            val out = visit.go(entry, pem, file("id_ed25519.pub"), old, new)
            said("old ${old != null}, new ${new != null}: ${(out as? VisitResult.Done)?.let { "Done" } ?: out}")
            assertEquals(new != null, out is VisitResult.Done)
        }
    }

    @Test fun b_theGuideFromRootToTheAgentsOwnUser() {
        val id = runBlocking {
            app.repository.save(entry).also {
                app.repository.keys.savePrivateKey(it, File(real, "id_ed25519").readText(), null)
                app.repository.keys.savePublicKey(it, file("id_ed25519.pub"))
            }
        }
        val root = app.connections.open(id)
        until("root is connected", root) { root.state.value.hasLink }
        val look = live(root) { app.setups.look(id) }!!
        said("look: $look")
        assertTrue(look.canSetUp)
        val setup = Setup.plan(look, Agent.Claude, true, live(root) { app.setups.publicLine(id) })
        assertTrue(live(root) { app.setups.begin(id, setup, look) })
        var next: Long? = null
        var step: Any? = null
        until("the administrator's part and the hand-over", root, 900) {
            next = live(root) { app.setups.check(id) }
            app.setups.state(id).value.let { s ->
                if (s.progress != step) { step = s.progress; said("root: ${s.progress} ${s.trouble.orEmpty()}") }
                check(s.progress?.stop == null) { "stopped: ${s.progress}\n${root.emulator.text()}" }
            }
            next != null
        }
        val agents = next!!
        val c = app.connections.get(agents)
        assertEquals("buddy", runBlocking { app.repository.byId(agents) }!!.username)
        until("the agent's user is connected", c) { c.state.value.hasLink }
        until("the page to sign in", c, 600) {
            live(c) { app.setups.check(agents) }
            app.setups.state(agents).value.let { s ->
                if (s.progress != step) { step = s.progress; said("agent: ${s.progress} ${s.trouble.orEmpty()}") }
                s.signIn?.page != null
            }
        }
        said("page: ${app.setups.state(agents).value.signIn!!.page!!.take(60)}")
        assertEquals(SetupStep.SignIn, app.setups.state(agents).value.progress?.step)

        // What the agent may do, changed from the phone and taken back.
        assertEquals(false, live(c) { app.requests.mayAll(agents) })
        for (all in listOf(true, false)) {
            assertEquals(Started.At(id), live(c) { app.requests.change(agents, Rights.script("buddy", all)) })
            until("rights $all", root) { live(root) { app.requests.check(id) }; app.requests.errand(id).value?.ended == true }
            assertEquals(root.emulator.text(), 0, app.requests.errand(id).value!!.exit)
            app.requests.done(id)
            assertEquals(all, live(c) { app.requests.mayAll(agents) })
        }

        // The agent asks, the person says yes, root does it, the agent hears of it.
        live(c) { c.exec("mkdir -p ~/for-admin && printf '# Installs a small program that draws trees.\\napt-get update -q && apt-get install -y tree\\nid -un\\n' > ~/for-admin/tree.sh") }
        live(c) { app.requests.look(agents) }
        val request = app.requests.waiting(agents).value.single()
        assertEquals(Started.At(id), live(c) { app.requests.agree(agents, request) })
        until("the request ended", root, 180) { live(root) { app.requests.check(id) }; app.requests.errand(id).value?.told == true }
        val result = live(c) { c.exec("cat ~/for-admin/tree.result; command -v tree; id -un") }!!.output
        said("result: ${result.lines().first()} … ${result.lines().takeLast(3)}")
        assertTrue(result, "exit code 0" in result && "/usr/bin/tree" in result && result.lines().last() == "buddy")
        assertFalse(live(c) { app.requests.look(agents); app.requests.waiting(agents).value.isNotEmpty() })
        assertNotNull(live(root) { root.exec("getent passwd buddy") })
    }
}
