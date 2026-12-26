package cz.netbite.sshpal

import android.app.Application
import cz.netbite.sshpal.guide.Admin
import cz.netbite.sshpal.guide.Agent
import cz.netbite.sshpal.guide.AuthorizedKeys
import cz.netbite.sshpal.guide.Progress
import cz.netbite.sshpal.guide.Rights
import cz.netbite.sshpal.guide.Run
import cz.netbite.sshpal.guide.ServerLook
import cz.netbite.sshpal.guide.Setup
import cz.netbite.sshpal.guide.SetupStep
import cz.netbite.sshpal.guide.SignIn
import cz.netbite.sshpal.guide.Stop
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** What setup would do on a server. Commands that change one are stand-ins here; `tools/real-setup.sh` runs the real ones on CI. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SetupTest {
    private val box = Files.createTempDirectory("guide-setup").toFile()
    private val bin = File(box, "bin").apply { mkdirs() }
    private val home = File(box, "home").apply { mkdirs() }
    private val key = System.getenv("SSHPAL_REAL_KEY")?.takeIf { it.isNotBlank() } ?: "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIEXAMPLE vpsbuddy-test"

    @After fun clean() { box.deleteRecursively() }

    private fun stand(name: String, script: String) = File(bin, name).apply { writeText("#!/bin/sh\n$script\n"); setExecutable(true) }
    private fun sh(script: String, dir: File = home): String {
        val p = ProcessBuilder("sh", "-s").redirectErrorStream(true).directory(dir).apply {
            environment()["HOME"] = home.path
            environment()["PATH"] = bin.path + ":/usr/bin:/bin"
        }.start()
        p.outputStream.use { it.write("{\n$script\n} </dev/null 2>&1\n".toByteArray()) }
        return p.inputStream.bufferedReader().readText().also { p.waitFor() }
    }

    private val fresh = ServerLook("root", "/root", Admin.Root, "Ubuntu 24.04.3 LTS", true, false, "x86_64", 4_000_000, 70_000_000, true, true, 0, setOf(), "buddy", false)

    // --- looking ------------------------------------------------------------------------------------

    @Test fun readsAFreshServer() {
        val look = ServerLook.read("user\troot\nhome\t/root\nadmin\troot\nsystem\tDebian GNU/Linux 12 (bookworm)\napt\tyes\nprocessor\taarch64\nmemory\t1973256\nfree\t38123456\ncurl\tyes\nname\tbuddy2\n")!!
        assertEquals(Admin.Root to "buddy2", look.admin to look.ownUser)
        assertTrue(look.fresh && look.canSetUp && !look.tmux && !look.ownUserThere)
        assertTrue("half of what is asked for", look.small(Agent.Claude) && !look.small(Agent.Grok))
        assertFalse("4 GB as providers count it", fresh.small(Agent.Claude))
    }

    @Test fun believesNothingOddAServerSays() {
        assertNull(ServerLook.read("sh: not found"))
        val look = ServerLook.read("user\troot\nadmin\troot\nsystem\t\u001b[2JUbuntu\u202e\nmemory\tlots\nsessions\t-\nagent\trm\nagent\tclaude\nmine\tx; reboot\nname\t\$(reboot)\n")!!
        assertEquals("[2JUbuntu", look.system)
        assertNull(look.memoryKb)
        assertEquals(setOf(Agent.Claude), look.agents)
        assertEquals("a name goes into a script, so only a name counts", "buddy" to false, look.ownUser to look.ownUserThere)
    }

    @Test fun saysBeforehandWhatDoesNotFit() {
        val alpine = fresh.copy(musl = true, apt = false, system = "Alpine Linux v3.22")
        assertEquals(listOf(null, ServerLook.Hindrance.Alpine, ServerLook.Hindrance.Alpine, ServerLook.Hindrance.Alpine), Agent.entries.map { alpine.hindrance(it) })
        assertFalse(alpine.canSetUp)
        assertEquals(ServerLook.Hindrance.Processor, fresh.copy(processor = "armv7l").hindrance(Agent.Claude))
        assertFalse("tmux is missing and nobody may install it", fresh.copy(admin = Admin.None, tmux = false).canSetUp)
        assertTrue(fresh.copy(admin = Admin.None).canSetUp)
    }

    @Test fun looksAtThisMachineAndChangesNothing() {
        File(home, ".local/bin").mkdirs()
        File(home, ".local/bin/codex").apply { writeText("#!/bin/sh\necho ran > \$HOME/ran\n"); setExecutable(true) }
        val before = home.walk().map { it.path }.toList()
        val look = ServerLook.read(sh(ServerLook.script()))!!
        assertEquals(System.getProperty("user.name"), look.user)
        assertTrue("$look", Agent.Codex in look.agents && look.memoryKb!! > 100_000 && look.freeKb!! > 0 && look.processor.isNotEmpty())
        assertEquals("only looked", before, home.walk().map { it.path }.toList())
    }

    // --- the scripts ----------------------------------------------------------------------------------

    @Test fun showsEveryStepAndNothingElse() {
        assertEquals(listOf(SetupStep.User, SetupStep.KeepRunning, SetupStep.Install, SetupStep.Note, SetupStep.SignIn), Setup.plan(fresh, Agent.Claude, true, key).steps)
        assertEquals(listOf(SetupStep.Install, SetupStep.SignIn), Setup.plan(fresh, Agent.Claude, false, key).steps)
        assertNull(Setup.plan(fresh, Agent.Claude, false, key).admin)
        val bare = Setup.plan(fresh.copy(tmux = false), Agent.Claude, false, key)
        assertEquals(SetupStep.Tools, bare.steps.first())
        assertFalse("no user is made that was not asked for", "useradd" in bare.admin!!)
        assertEquals("nobody without the right is promised a user", false to "demo", Setup.plan(fresh.copy(user = "demo", admin = Admin.None), Agent.Claude, true, key).let { it.ownUser to it.user })
        for (a in Agent.entries) for (own in listOf(true, false)) {
            val setup = Setup.plan(fresh.copy(tmux = false), a, own, key)
            for (step in setup.steps) assertTrue("$a $step", "at $step " in setup.shown)
            assertFalse("the maker's installer never runs as administrator", a.installer in setup.admin!!)
            assertTrue(a.installer in setup.asAgent)
            for (script in listOfNotNull(setup.admin, setup.asAgent)) {
                File(box, "s.sh").writeText(script)
                assertEquals("$a: no shell complains", "", sh("sh -n $box/s.sh; ! command -v bash >/dev/null || bash -n $box/s.sh"))
            }
        }
    }

    private fun admin(): Pair<File, String> {
        val setup = Setup.plan(fresh.copy(tmux = false), Agent.Claude, true, key)
        sh(Setup.bring(setup.admin!!))
        val file = File(home, "${Setup.FOLDER}/${Setup.fileOf(setup.admin!!)}")
        assertEquals("what was shown is what lies there", setup.admin + "\n", file.readText())
        return file to setup.admin!!
    }

    /** `useradd` and the rest write down what they were asked and behave as if. */
    private fun standIns(passwd: String = "") {
        File(box, "passwd").writeText(passwd)
        stand("getent", "grep \"^\$2:\" $box/passwd")
        stand("useradd", "echo useradd \"\$@\" >> $box/did; for u; do :; done; mkdir -p $box/agent; echo \"\$u:x:1001:1001:${ServerLook.MARK}:$box/agent:/bin/bash\" >> $box/passwd")
        stand("runuser", "echo runuser \"\$1 \$2\" >> $box/did; shift 3; exec \"\$@\"")
        stand("loginctl", "echo loginctl \"\$@\" >> $box/did")
        stand("apt-get", "echo apt-get \"\$@\" >> $box/did")
        stand("sleep", "exit 0")
    }

    @Test fun preparesAServerOnceHoweverOftenItRuns() {
        standIns()
        val (file, script) = admin()
        val out = sh("sh $file")
        assertEquals(out, "done", sh(Setup.ask(script)).lines().first())
        assertTrue("the person sees it", "== Making the user buddy" in out && "The server is prepared." in out)
        val keys = File(box, "agent/.ssh/authorized_keys")
        assertEquals(key + "\n", keys.readText())
        sh("sh $file")
        val did = File(box, "did").readLines()
        assertEquals("one user", 1, did.count { it.startsWith("useradd") })
        assertEquals("one key", key + "\n", keys.readText())
        assertTrue(did.contains("loginctl enable-linger buddy"))
    }

    /** The scripts as they are, but writing into the box instead of /etc. */
    private fun rights(all: Boolean) = sh(Rights.script("buddy", all).also { File(box, "r.sh").writeText(it) }.replace("/etc/sudoers.d", "$box/sudoers.d") + "\n").trim()

    private fun mayAll() = File(box, "sudoers.d/vpsbuddy-buddy").exists() to sh("HOME=$box/agent; " + Rights.ASK).trim()

    @Test fun givesAllRightsAndTakesThemBack() {
        standIns("buddy:x:1001:1001:${ServerLook.MARK}:$box/agent:/bin/bash\n")
        File(box, "sudoers.d").mkdirs(); File(box, "agent").mkdirs()
        stand("runuser", "shift 3; exec \"\$@\"")
        // env -i hides the stand-ins, so this one is told where they are.
        stand("env", "[ \"\$1\" = -i ] && shift; for v; do case \$v in PATH=*) shift;; *=*) export \"\$v\"; shift;; *) break;; esac; done; exec \"\$@\"")
        stand("visudo", "for f; do :; done; grep -qx 'buddy ALL=(ALL:ALL) NOPASSWD: ALL' \"\$f\"")
        stand("install", "[ \"\$1 \$2\" = '-m 440' ] && rm -f \"\$4\" && cp \"\$3\" \"\$4\" && chmod 440 \"\$4\"")
        stand("sudo", "[ -e $box/sudoers.d/vpsbuddy-buddy ]")
        stand("id", "echo buddy")
        assertEquals("From now on buddy may do everything on this server.", rights(true))
        assertEquals(true to "all", mayAll())
        assertTrue("again without harm", rights(true).startsWith("From now on"))
        assertTrue(rights(false).startsWith("buddy is an ordinary user again."))
        assertEquals(false to "asks", mayAll())
        File(box, "agent/${Setup.FOLDER}/all-rights").writeText("")
        assertEquals("the mark alone is no right", false to "asks", mayAll())
        File(box, "agent/${Setup.FOLDER}/all-rights").delete()
        assertTrue(rights(true).startsWith("From now on")); File(box, "agent/${Setup.FOLDER}/all-rights").delete()
        assertEquals("nor does its absence hide one", true to "all", mayAll())
        rights(false)

        stand("id", "echo buddy docker")
        assertEquals("buddy can still become administrator, as a member of: docker", rights(false))
        stand("visudo", "exit 1")
        assertEquals("The right could not be written down.", rights(true))
        assertEquals(false to "asks", mayAll())
        stand("visudo", "exit 0"); stand("sudo", "exit 1")
        assertEquals("what does not work is not left lying there", "This server does not let buddy become administrator.", rights(true))
        assertEquals(false to "asks", mayAll())
        for (script in listOf(true, false)) { rights(script); assertEquals("no shell complains", "", sh("sh -n $box/r.sh; bash -n $box/r.sh")) }
    }

    @Test fun givesNobodyElseAllRights() {
        standIns("buddy:x:1000:1000:Buddy Holly,,,:$box/holly:/bin/bash\n")
        File(box, "sudoers.d").mkdirs()
        for (all in listOf(true, false)) assertEquals("The user buddy is not the agent's.", rights(all))
        assertEquals(emptyList<String>(), File(box, "sudoers.d").list()!!.toList())
        assertTrue(runCatching { Rights.script("x; reboot", true) }.isFailure)
        assertEquals("asked for with the setup", listOf(SetupStep.User, SetupStep.KeepRunning, SetupStep.Rights, SetupStep.Install), Setup.plan(fresh, Agent.Claude, true, key, all = true).steps.take(4))
        assertFalse("off at the start", "NOPASSWD" in Setup.plan(fresh, Agent.Claude, true, key).shown)
        assertTrue("and what an earlier one had goes", "rm -f \"/etc/sudoers.d/vpsbuddy-\$u\"" in Setup.plan(fresh.copy(ownUserThere = true), Agent.Claude, true, key).admin!!)
        assertFalse("and never for a user somebody signs in as", "sudoers" in Setup.plan(fresh.copy(tmux = false), Agent.Claude, false, key, all = true).shown)
        val setup = Setup.plan(fresh, Agent.Claude, true, key, all = true).admin!!
        File(box, "s.sh").writeText(setup)
        assertEquals("", sh("sh -n $box/s.sh; bash -n $box/s.sh"))
        assertTrue("at Rights " in setup)
    }

    @Test fun neverTakesSomebodyElsesUser() {
        standIns("buddy:x:1000:1000:Buddy Holly,,,:$box/holly:/bin/bash\n")
        val (file, script) = admin()
        val out = sh("sh $file")
        assertEquals(out, Progress(SetupStep.User, Stop.User, false), Progress.read(sh(Setup.ask(script))))
        assertFalse(File(box, "holly").exists())
        assertFalse(File(box, "did").readText().contains("runuser"))
    }

    @Test fun stopsWhereItFailsAndSaysWhy() {
        standIns()
        stand("apt-get", "case \"\$*\" in *install*) echo 'E: Could not get lock'; exit 100;; esac")
        val (file, script) = admin()
        val out = sh("sh $file")
        assertEquals(Progress(SetupStep.Tools, Stop.Packages, false), Progress.read(sh(Setup.ask(script))))
        assertTrue(out, "E: Could not get lock" in out && "!! The packages could not be installed." in out)
        assertFalse("nothing after it", File(box, "passwd").readText().contains("buddy"))
    }

    private fun agent(a: Agent): String {
        val script = Setup.plan(fresh, a, true, key).asAgent
        sh(Setup.bring(script))
        val out = sh("sh ~/${Setup.FOLDER}/${Setup.fileOf(script)}")
        return out + "\n##" + sh(Setup.ask(script)).lines().first()
    }

    /** An installer that behaves like the makers': puts one program into the home folder. */
    private fun maker(a: Agent, program: String, exit: Int = 0) = stand(
        "curl",
        "while [ \$# -gt 0 ]; do [ \"\$1\" = -o ] && o=\$2; u=\$1; shift; done; echo \"\$u\" >> $box/fetched\ncat > \"\$o\" <<'I'\n" +
            "mkdir -p \$HOME/\$(dirname ${a.path}); cat > \$HOME/${a.path} <<'P'\n#!/bin/sh\n$program\nP\nchmod +x \$HOME/${a.path}\nexit $exit\nI",
    )

    @Test fun installsSignsInAndStarts() {
        for (a in Agent.entries) {
            home.deleteRecursively(); home.mkdirs(); File(box, "fetched").delete()
            maker(a, "case \"\$*\" in '${a.signedIn.ifEmpty { "never" }}') [ -e \$HOME/in ];; '${a.login}') echo please sign in; touch \$HOME/in;; '') echo started in \$(pwd);; esac")
            val out = agent(a)
            assertTrue("$a\n$out", "please sign in" in out && "started in ${home.path}" in out && out.endsWith("##done"))
            assertEquals(a.installer, File(box, "fetched").readText().trim())
            val note = File(home, a.rules)
            assertEquals("$a finds the note", Setup.NOTE + "\n", note.readText())
            note.appendText("My own rule.\n")
            if (a.signedIn.isEmpty()) File(home, ".${a.program}").apply { mkdirs() }.resolve("auth.json").writeText("{}")
            val again = agent(a)
            assertTrue(again, "It is here already." in again && "please sign in" !in again && again.endsWith("##done"))
            assertTrue("a changed note stays", note.readText().endsWith("My own rule.\n"))
            assertEquals("not fetched twice", 1, File(box, "fetched").readLines().size)
        }
    }

    @Test fun tellsTheFailuresOfAnInstallerApart() {
        maker(Agent.Claude, "exit 1")
        assertTrue(agent(Agent.Claude).endsWith("##stopped SignIn SignIn"))
        home.deleteRecursively(); home.mkdirs()
        maker(Agent.Claude, "", exit = 137)
        assertTrue(agent(Agent.Claude).endsWith("##stopped Install Memory"))
        home.deleteRecursively(); home.mkdirs()
        maker(Agent.Claude, "", exit = 1)
        assertTrue(agent(Agent.Claude).endsWith("##stopped Install Installer"))
        home.deleteRecursively(); home.mkdirs()
        stand("curl", "exit 22")
        assertTrue(agent(Agent.Claude).endsWith("##stopped Install Download"))
        stand("curl", "for u; do [ \"\$p\" = -o ] && echo true > \"\$u\"; p=\$u; done")
        assertTrue(agent(Agent.Claude).endsWith("##stopped Install Missing"))
    }

    @Test fun readsHowFarItIs() {
        assertNull(Progress.read(""))
        assertEquals(Progress(SetupStep.Install, null, false), Progress.read("at Install\n"))
        assertEquals(Progress(SetupStep.Install, Stop.Interrupted, false), Progress.read("at Install\nidle"))
        assertEquals(Progress(null, null, true), Progress.read("done\nidle"))
        assertNull(Progress.read("at Reboot"))
        assertNull(Progress.read("rm -rf / now please"))
    }

    @Test fun rememberedAcrossARestartOfTheApp() {
        val run = Run(Agent.Codex, Run.Phase.Admin, "a\n'b'", "c", "buddy", true, true)
        assertEquals(run, Run.read(run.write()))
        assertEquals(run.copy(admin = null, phase = Run.Phase.Agent), Run.read(run.copy(admin = null, phase = Run.Phase.Agent).write()))
        assertNull(Run.read("{}"))
    }

    // --- signing in -------------------------------------------------------------------------------------

    private fun seen(a: Agent, text: String, width: Int = 48) = SignIn.read(a, SignIn.heading(a) + ", with your own account\n" + text, width)

    @Test fun findsThePageAndTheCode() {
        val claude = "https://claude.ai/oauth/authorize?code=true&client_id=EXAMPLE&state=abc"
        assertEquals(SignIn(claude, null), seen(Agent.Claude, "Browser didn't open? Use the url below to sign in\n\n$claude\n\nPaste code here if prompted > "))
        assertEquals(SignIn("https://auth.openai.com/codex/device", "K7QM-2XRDT"), seen(Agent.Codex, "1. Open this link in your browser\n   https://auth.openai.com/codex/device\n2. Enter this one-time code\n   K7QM-2XRDT\n"))
        assertEquals("a code inside an address is no code", null, seen(Agent.Grok, "https://accounts.x.ai/device?user_code=ABCD-EFGH").code)
        assertEquals("before the heading nothing counts", SignIn(null, null), SignIn.read(Agent.Claude, "$claude\n", 48))
        assertEquals("nor what an earlier attempt printed", null, SignIn.read(Agent.Claude, SignIn.heading(Agent.Claude) + "\n$claude\n" + SignIn.heading(Agent.Claude) + "\n", 48).page)
    }

    /** What Grok Build really printed on the throwaway machine, December 2026. */
    @Test fun saysWhenAWayHasToBeChosenFirst() {
        val ways = "Choose a sign-in method\n▶ Sign in with Grok Build\n  Sign in with Grok\nSelect ↑/↓ | Continue Enter | Cancel Esc\n"
        assertEquals(SignIn(null, null, choose = true), seen(Agent.Grok, ways))
        assertEquals("then its page counts", SignIn("https://accounts.x.ai/device", "ABCD-EFGH"), seen(Agent.Grok, ways + "https://accounts.x.ai/device\nCode: ABCD-EFGH\n"))
        assertFalse(seen(Agent.Claude, "Opening browser to sign in…\n").choose)
        val chosen = "https://cursor.com/api/auth/login?redirect_uri=%2FloginDeepControl%3Fchallenge%3DEXAMPLE%26mode%3Dlogin%26surface%3Dgrok-build&force_authkit=1"
        assertEquals(chosen, seen(Agent.Grok, "✓ Sign in with Grok Build\nOpen this URL in a browser to sign in:\n  $chosen\nWaiting for the sign-in to finish...\n", 400).page)
        for (bad in listOf(
            "https://cursor.com/api/auth/login?redirect_uri=https%3A%2F%2Fevil.example%2F", "https://cursor.com/api/auth/login?redirect_uri=%2F%2Fevil.example%2FloginDeepControl%3F", "https://cursor.com/api/auth/login",
            "https://cursor.com/dashboard", "$chosen&redirect_uri=%2Fother", "https://cursor.com.evil.example/api/auth/login?redirect_uri=%2FloginDeepControl%3F",
        )) assertNull(bad, seen(Agent.Grok, "$bad\n", 400).page)
        assertNull("only for Grok Build", seen(Agent.Claude, "$chosen\n", 400).page)
    }

    @Test fun joinsAnAddressTheProgramBrokeItself() {
        val whole = "https://claude.ai/oauth/authorize?code=true&client_id=EXAMPLE&response_type=code&state=" + "x".repeat(40)
        assertEquals(whole, seen(Agent.Claude, whole.chunked(48).joinToString("\n") + "\n\nPaste code here").page)
        assertEquals("the next words are not part of it", "https://claude.ai/login", seen(Agent.Claude, "https://claude.ai/login\nnext").page)
    }

    @Test fun aHostileServerGetsNoButton() {
        for (bad in listOf(
            "http://claude.ai/login", "https://claude.ai.example.com/login", "https://claude.ai@example.com/", "https://example.com/claude.ai", "https://claude.ai:8443/login",
            "https://xn--claude-ai.example/", "https://сlaude.ai/login", "https://example.com#https://claude.ai/", "https://example.com\\@claude.ai/", "intent://claude.ai/#Intent;end", "https://support.claude.ai/x",
            "https://platform.claude.com/other",
        )) assertNull(bad, seen(Agent.Claude, "$bad\n").page)
        val google = "https://accounts.google.com/o/oauth2/auth?client_id=1&redirect_uri="
        assertNotNull(seen(Agent.Antigravity, google + "https%3A%2F%2Fantigravity.google%2Foauth-callback\n").page)
        for (bad in listOf("https%3A%2F%2Fevil.example%2F", "https%3A%2F%2Fantigravity.google%40evil.example", "http%3A%2F%2Fantigravity.google", "https%3A%2F%2Fantigravity.google&redirect_uri=https%3A%2F%2Fevil.example")) {
            assertNull(bad, seen(Agent.Antigravity, google + bad + "\n").page)
        }
        assertNull("another maker's page", seen(Agent.Codex, "https://claude.ai/login\n").page)
    }

    @Test fun takesOnlyACodeFromTheClipboard() {
        assertEquals("abc123#def456", SignIn.codeFrom(" abc123#def456\n"))
        for (no in listOf(null, "", "abc", "two words", "a\nreboot now", "https://claude.ai/oauth", "code\u001b[A123")) assertNull(no, SignIn.codeFrom(no))
    }

    // --- for the real machine on CI ---------------------------------------------------------------------

    @Test fun writesTheScriptsForARealMachine() {
        val out = System.getenv("SSHPAL_REAL_SCRIPTS").orEmpty()
        assumeTrue(out.isNotEmpty())
        File(out).mkdirs()
        val look = fresh.copy(user = "runner", admin = Admin.Sudo, tmux = false)
        for (a in Agent.entries) File(out, "$a.sh").writeText(Setup.plan(look, a, true, key).asAgent + "\n")
        File(out, "admin.sh").writeText(Setup.plan(look, Agent.Claude, true, key).admin + "\n")
        for (all in listOf(true, false)) File(out, if (all) "rights-give.sh" else "rights-take.sh").writeText(Rights.script("buddy", all) + "\n")
        AuthorizedKeys.script(key)
    }

    /** What the real agents really printed, read as the app reads it. */
    @Test fun readsTheRealSignInScreens() {
        val from = System.getenv("SSHPAL_REAL_SCREENS").orEmpty()
        assumeTrue(from.isNotEmpty())
        for (a in Agent.entries) for (round in 1..2) {
            val seen = SignIn.read(a, File(from, "$a-$round.txt").readText(), 60)
            assertNotNull("$a, round $round: no page of the maker", seen.page)
            // The page for accounts that were Cursor's needs none: the terminal waits until somebody signed in there.
            if (!a.codeComesBack && "://cursor.com/" !in seen.page!!) assertNotNull("$a, round $round: no code", seen.code)
        }
    }
}
