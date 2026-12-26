package cz.netbite.sshpal

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.guide.Admin
import cz.netbite.sshpal.guide.Agent
import cz.netbite.sshpal.guide.Request
import cz.netbite.sshpal.guide.Run
import cz.netbite.sshpal.guide.Setup
import cz.netbite.sshpal.guide.SetupStep
import cz.netbite.sshpal.guide.Started
import cz.netbite.sshpal.guide.Stop
import cz.netbite.sshpal.guide.runAsMyself
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.TmuxPlace
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The guide over the app's own connection to a real sshd and tmux. The maker and his installer are stand-ins. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class SetupLabTest {
    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val home get() = File(lab, "home")
    private val made get() = listOf(".local/bin/claude", ".vpsbuddy", ".bashrc.guide", "guide-bin", "for-admin", "in", "did").map { File(home, it) }

    private fun sh(vararg command: String) = ProcessBuilder(*command).redirectErrorStream(true).apply {
        environment()["TMUX_TMPDIR"] = "$lab/tmux"; environment()["HOME"] = home.path; environment()["SHELL"] = "/bin/bash"; environment().remove("TMUX")
    }.start().let { p -> p.inputStream.bufferedReader().readText().trim().also { p.waitFor() } }
    private fun tmux(vararg args: String) = sh("tmux", "-u", *args)

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty())
        sh("bash", File("../tools/lab-sshd.sh").path, "start", lab, "$port")
        tmux("kill-server")
        made.forEach { it.deleteRecursively() }
    }

    @After fun tearDown() {
        if (lab.isEmpty()) return
        app.connections.disconnectAll()
        Thread.sleep(300)
        tmux("kill-server")
        made.forEach { it.deleteRecursively() }
    }

    private fun until(what: String, c: ServerConnection, seconds: Int = 25, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(50)
        }
        throw AssertionError("not in time: $what; ${c.state.value}\n${c.emulator.text()}")
    }

    /** Runs a suspending call while the main thread goes on, as in the app. */
    private fun <T> live(c: ServerConnection, block: suspend () -> T): T {
        val answer = java.util.concurrent.CompletableFuture<T>()
        kotlin.concurrent.thread { runCatching { runBlocking { block() } }.fold(answer::complete, answer::completeExceptionally) }
        until("an answer", c, 60) { answer.isDone }
        return answer.get()
    }

    private fun connect(): Pair<Long, ServerConnection> {
        val id = runBlocking {
            app.repository.save(WorkspaceEntity(name = "Studio", host = "127.0.0.1", port = port, username = System.getProperty("user.name")!!, defaultCwd = "")).also {
                app.repository.keys.savePrivateKey(it, File(lab, "client").readText(), null)
                app.repository.keys.savePublicKey(it, File(lab, "client.pub").readText().trim())
            }
        }
        val c = app.connections.open(id)
        until("trust", c) { c.state.value is ConnState.AskTrust }
        c.answerTrust(true)
        until("connected", c) { c.state.value.hasLink }
        return id to c
    }

    /** `curl` in the lab's own shell brings an installer that puts a stand-in for the agent into the lab's home. */
    private fun maker(installs: Boolean) {
        val bin = File(home, "guide-bin").apply { mkdirs() }
        File(bin, "curl").apply {
            writeText(
                if (!installs) "#!/bin/sh\necho 'curl: (6) Could not resolve host'; exit 6\n" else """#!/bin/sh
while [ ${'$'}# -gt 0 ]; do [ "${'$'}1" = -o ] && o=${'$'}2; shift; done
cat > "${'$'}o" <<'I'
mkdir -p ~/.local/bin; cat > ~/.local/bin/claude <<'P'
#!/bin/sh
case "${'$'}*" in
  "auth status") [ -e ~/in ];;
  "auth login") echo "Use the url below to sign in"; echo; echo "https://claude.ai/oauth/authorize?code=true&client_id=EXAMPLE&state=${"s".repeat(90)}"; echo
    printf "Paste code here if prompted > "; read -r c; echo "${'$'}c" > ~/in;;
  *) echo "Welcome in ${'$'}(pwd)"; sleep 100;;
esac
P
chmod +x ~/.local/bin/claude
I
""",
            )
            setExecutable(true)
        }
        // The lab's windows read this file; it is written anew at every start of the lab.
        File(home, ".bashrc").appendText("\nPATH=\$HOME/guide-bin:\$PATH\n")
    }

    @Test fun installsSignsInAndOffersTheFirstJobs() {
        maker(installs = false)
        val (id, c) = connect()
        val look = live(c) { app.setups.look(id) }!!.copy(agents = setOf(), tmux = true, curl = true, admin = Admin.None, sessions = 0)
        assertNull("looking makes nothing", File(home, ".vpsbuddy").takeIf { it.exists() })
        val setup = Setup.plan(look, Agent.Claude, false, "ssh-ed25519 AAAA x")
        assertTrue(live(c) { app.setups.begin(id, setup, look) })
        val state = app.setups.state(id)
        until("it stops at the download", c) { live(c) { app.setups.check(id) }; state.value.progress?.stop == Stop.Download }

        maker(installs = true)
        assertTrue(live(c) { app.setups.again(id) })
        until("the page to sign in", c) { live(c) { app.setups.check(id) }; state.value.signIn?.page != null }
        assertEquals(SetupStep.SignIn, state.value.progress?.step)
        assertEquals("whole, though it is wider than the phone", "https://claude.ai/oauth/authorize?code=true&client_id=EXAMPLE&state=" + "s".repeat(90), state.value.signIn!!.page)

        assertTrue(live(c) { app.setups.giveCode(id, "abc#def") })
        until("ready", c) { live(c) { app.setups.check(id) }; state.value.run?.phase == Run.Phase.Jobs }
        assertEquals("abc#def", File(home, "in").readText().trim())
        until("the agent runs", c) { "Welcome in" in c.emulator.text() }
        assertFalse("nobody waits for a code now", live(c) { app.setups.giveCode(id, "later#code") })
        assertFalse("later#code" in c.emulator.text())
        assertEquals("~/.local/bin/claude", runBlocking { app.repository.byId(id) }!!.startCommand)
    }

    @Test fun aClosedWindowIsNoticed() {
        maker(installs = true)
        val (id, c) = connect()
        val look = live(c) { app.setups.look(id) }!!.copy(agents = setOf(), tmux = true, curl = true, admin = Admin.None)
        live(c) { app.setups.begin(id, Setup.plan(look, Agent.Claude, false, "ssh-ed25519 AAAA x"), look) }
        until("the page", c) { live(c) { app.setups.check(id) }; app.setups.state(id).value.signIn?.page != null }
        tmux("kill-server")
        until("interrupted", c) { live(c) { app.setups.check(id) }; app.setups.state(id).value.progress?.stop == Stop.Interrupted }
    }

    /**
     * From the yes on the phone to the result in the agent's folder, over two connections as with a real server. Here both
     * are one user in one tmux, where the second pushes the first out: only one step can be followed to its end.
     */
    @Test fun aRequestRunsOnceAndItsEndComesBack() {
        val bin = File(home, "guide-bin").apply { mkdirs() }
        File(bin, "sudo").apply { writeText("#!/bin/sh\nexec \"\$@\"\n"); setExecutable(true) }
        File(home, ".bashrc").appendText("\nPATH=\$HOME/guide-bin:\$PATH\n")
        val (agent, c) = connect()
        val admin = runBlocking {
            app.repository.save(app.repository.byId(agent)!!.copy(id = 0, name = "Studio (administrator)")).also { app.repository.keys.copy(agent, it) }
        }
        app.getSharedPreferences("setups", android.content.Context.MODE_PRIVATE).edit().putLong("admin:$agent", admin).commit()
        val folder = File(home, "for-admin").apply { mkdirs() }
        File(folder, "one.sh").writeText("# The first\nsleep 4\necho once >> ~/did\nprintf 'ended without a line'\n")
        File(folder, "two.sh").writeText("# The second\nexit 3\n")
        live(c) { app.requests.look(agent) }
        val (one, two) = app.requests.waiting(agent).value.sortedBy { it.name }
        assertEquals(Started.At(admin), live(c) { app.requests.agree(agent, one) })
        val result = File(folder, "one.result")
        assertTrue("marked before anything else can happen", "it was started" in result.readText())
        assertEquals("nobody is asked for it again", listOf("two.sh"), app.requests.waiting(agent).value.map { it.name })
        assertEquals("a second yes to the same", Started.Busy, live(c) { app.requests.agree(agent, one) })
        assertEquals("one at a time", Started.Busy, live(c) { app.requests.agree(agent, two) })
        assertFalse(File(folder, "two.result").exists())
        // The person is back at the agent; the end is noticed from there too.
        until("the end is known", c) { live(c) { app.requests.checkFor(agent) }; app.requests.errand(admin).value?.told == true }
        assertEquals(0, app.requests.errand(admin).value!!.exit)
        assertTrue(result.readText(), "exit code 0" in result.readText() && result.readText().trim().endsWith("ended without a line"))
        assertEquals("once", listOf("once"), File(home, "did").readLines())
        app.requests.done(admin)
        assertNull(app.requests.errand(admin).value)
    }

    /** The administrator may be looking at the agent's tmux: his command must not be typed there. */
    @Test fun theAdministratorsLineNeverLandsInAnotherTmux() {
        val box = java.nio.file.Files.createTempDirectory("guide-other").toFile()
        val socket = "$box/o.sock"
        try {
            tmux("-S", socket, "new-session", "-d", "-s", "work", "-x", "90", "-y", "30")
            val (_, c) = connect()
            until("found", c) { c.look.value?.places.orEmpty().any { it.place?.socket == socket } }
            val place: TmuxPlace? = c.look.value!!.places.first { it.place?.socket == socket }.place
            c.switchSession("work", place = place)
            until("there", c) { c.state.value == ConnState.Connected && c.place == place }
            val request = Request("hello.sh", "echo ran-\$((40+2))")
            assertTrue("brought" in live(c) { c.exec(Setup.bring(request.text)) }!!.output)
            c.runAsMyself(Request.line(request.text, sudo = false))
            until("in the own tmux", c) { c.place == null && "ran-42" in c.emulator.text() }
            val there = tmux("-S", socket, "capture-pane", "-p", "-t", "=work:") + tmux("-S", socket, "list-windows", "-t", "=work")
            assertFalse(there, "ran-" in there || ".vpsbuddy" in there)
            until("its end is known", c) { Request.read(live(c) { c.exec(Request.ask(request.text)) }!!.output, cz.netbite.sshpal.guide.Errand(1, request))?.let { it.first.exit to it.second } == (0 to "ran-42") }
        } finally {
            tmux("-S", socket, "kill-server")
            box.deleteRecursively()
        }
    }
}
