package cz.netbite.sshpal

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import cz.netbite.sshpal.data.KeyVault
import cz.netbite.sshpal.guide.Admin
import cz.netbite.sshpal.guide.Agent
import cz.netbite.sshpal.guide.Asked
import cz.netbite.sshpal.guide.Errand
import cz.netbite.sshpal.guide.Progress
import cz.netbite.sshpal.guide.Request
import cz.netbite.sshpal.guide.Run
import cz.netbite.sshpal.guide.ServerLook
import cz.netbite.sshpal.guide.Setup
import cz.netbite.sshpal.guide.SetupState
import cz.netbite.sshpal.guide.SetupStep
import cz.netbite.sshpal.guide.SignIn
import cz.netbite.sshpal.guide.Stop
import cz.netbite.sshpal.guide.VisitResult
import cz.netbite.sshpal.guide.VisitState
import cz.netbite.sshpal.guide.VisitStep
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.ui.AddressPage
import cz.netbite.sshpal.ui.AppRoot
import cz.netbite.sshpal.ui.ChoosePage
import cz.netbite.sshpal.ui.ErrandPanel
import cz.netbite.sshpal.ui.FoundPage
import cz.netbite.sshpal.ui.GuideRoute
import cz.netbite.sshpal.ui.KeyPage
import cz.netbite.sshpal.ui.Navigator
import cz.netbite.sshpal.ui.PlanPage
import cz.netbite.sshpal.ui.Provider
import cz.netbite.sshpal.ui.RequestPage
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.ui.EditServerForm
import cz.netbite.sshpal.ui.RightsPage
import cz.netbite.sshpal.ui.SetupPanel
import cz.netbite.sshpal.ui.WaitingPanel
import cz.netbite.sshpal.ui.festive.Season
import cz.netbite.sshpal.ui.theme.SshPalTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The pages of the guide as pictures. Example data only. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w384dp-h832dp-night-xhdpi")
class GuideShotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val out = System.getenv("SSHPAL_SHOTS").orEmpty()
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()

    @Before fun setUp() {
        assumeTrue(out.isNotEmpty())
        // The database outlives a test, and with a server in it nobody is shown the way to a first one.
        runBlocking { app.repository.observeAll().first().forEach { app.repository.delete(it) } }
    }

    private fun settle(ms: Long = 500) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.mainClock.advanceTimeBy(50)
            Thread.sleep(20)
        }
    }

    private fun draw(name: String, season: Season = Season.None, content: @Composable () -> Unit) {
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(season) { content() } } }
        settle()
        captureScreenRoboImage("$out/$name.png")
    }

    private val key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIEXAMPLEexampleEXAMPLEexampleEXAMPLE1234 vpsbuddy-Pixel-8"

    @Test fun dark() = pages("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun light() = pages("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun bigText() = pages("bigtext")
    @Test @Config(qualifiers = "w832dp-h384dp-night-xhdpi") fun sideways() = draw("g01-start-sideways") { AppRoot(app, Navigator()) }
    @Test fun christmas() { rule.mainClock.autoAdvance = false; draw("g01-start-christmas", Season.Christmas) { AppRoot(app, Navigator()) } }

    private fun pages(theme: String) {
        rule.mainClock.autoAdvance = false
        draw("g01-start-$theme") { AppRoot(app, Navigator()) }
        draw("g02-key-$theme") { KeyPage(Result.success(key), Provider.Hetzner, {}, {}, {}, {}, {}, {}) }
        fun address(name: String, state: VisitState) = draw("$name-$theme") { AddressPage(state, {}, {}, { _, _ -> }, {}, {}, {}) }
        val at = VisitState("203.0.113.7")
        address("g03-address", VisitState())
        address("g04-password", at.copy(withPassword = true, step = VisitStep.PuttingKey))
        address("g05-key-unknown", at.copy(result = VisitResult.PasswordWanted(wrong = false)))
        address("g05b-key-opened", at.copy(result = VisitResult.PasswordWanted(wrong = false, keyOpened = true)))
        address("g06-new-password", at.copy(withPassword = true, result = VisitResult.NewPasswordWanted("BAD PASSWORD: The password is too simple")))
        address("g07-trust", at.copy(step = VisitStep.Reaching, asked = Asked.Trust("SHA256:EXAMPLEexampleEXAMPLEexampleEXAMPLEexample12")))
    }

    @Test fun setupDark() = setup("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun setupLight() = setup("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun setupBigText() = setup("bigtext")

    private fun setup(theme: String) {
        rule.mainClock.autoAdvance = false
        val look = ServerLook("root", "/root", Admin.Root, "Ubuntu 24.04.3 LTS", true, false, "x86_64", 4_010_000, 74_000_000, false, true, 0, setOf(), "buddy", false)
        fun plan(l: ServerLook, a: Agent, own: Boolean = true) = Setup.plan(l, a, own, key)
        draw("g10-found-$theme") { FoundPage(look, false, "203.0.113.7", {}, {}, {}, {}) }
        draw("g11-found-agent-$theme") { FoundPage(look.copy(agents = setOf(Agent.Claude), sessions = 1), false, "203.0.113.7", {}, {}, {}, {}) }
        val alpine = look.copy(system = "Alpine Linux v3.22", apt = false, musl = true, memoryKb = 960_000)
        draw("g12-found-alpine-$theme") { FoundPage(alpine, false, "203.0.113.7", {}, {}, {}, {}) }
        draw("g13-choose-$theme") { ChoosePage(look, {}) {} }
        draw("g14-choose-alpine-$theme") { ChoosePage(alpine, {}) {} }
        draw("g15-plan-$theme") { PlanPage(look, plan(look, Agent.Claude), true, {}, false, null, {}) {} }
        val small = look.copy(memoryKb = 1_980_000)
        draw("g16-plan-small-root-$theme") { PlanPage(small, plan(small, Agent.Codex, false), false, {}, false, null, {}) {} }
        draw("g17-plan-commands-$theme") { PlanPage(look, plan(look, Agent.Claude), true, {}, false, null, {}, showCommands = true) {} }

        draw("g18-plan-all-$theme") { PlanPage(look, Setup.plan(look, Agent.Claude, true, key, all = true), true, {}, false, null, {}, all = true) {} }
        draw("g36-rights-give-$theme") { RightsPage(false, "buddy", "Studio box", null, false, {}) {} }
        draw("g37-rights-take-$theme") { RightsPage(true, "buddy", "Studio box", null, false, {}) {} }
        draw("g38-rights-unknown-$theme") { RightsPage(null, "buddy", "Studio box", R.string.rights_unknown, false, {}) {} }
        draw("g39-server-agent-$theme") { EditServerForm(WorkspaceEntity(id = 1, name = "Studio box", host = "203.0.113.7", username = "buddy", defaultCwd = ""), true, null, onRights = {}) { _, _, _, _ -> } }

        val run = Run(Agent.Claude, Run.Phase.Agent, null, "x", "buddy", true, false)
        fun under(name: String, content: @Composable () -> Unit) = draw("$name-$theme") {
            Column(Modifier.fillMaxSize()) {
                Text("$ sh ~/.vpsbuddy/setup-0a1b2c.sh", Modifier.weight(1f).fillMaxWidth().background(ServerConnection.TERMINAL_BACKGROUND).padding(12.dp), color = ServerConnection.TERMINAL_FOREGROUND)
                content()
            }
        }
        fun panel(name: String, state: SetupState, said: Int? = null) = under(name) { SetupPanel(state, said, {}, {}, {}, {}, {}, {}, {}) }
        panel("g20-offer", SetupState(offer = true))
        panel("g21-installing", SetupState(run, Progress(SetupStep.Install, null, false)))
        panel("g22-stopped", SetupState(run, Progress(SetupStep.Install, Stop.Download, false)))
        panel("g23-sign-in", SetupState(run, Progress(SetupStep.SignIn, null, false), SignIn("https://claude.ai/oauth/authorize", null)), R.string.sign_in_no_code)
        panel("g24-sign-in-code", SetupState(run.copy(agent = Agent.Codex), Progress(SetupStep.SignIn, null, false), SignIn("https://auth.openai.com/codex/device", "K7QM-2XRDT")))
        panel("g24-sign-in-choose", SetupState(run.copy(agent = Agent.Grok), Progress(SetupStep.SignIn, null, false), SignIn(null, null, choose = true)))
        panel("g25-jobs", SetupState(run.copy(phase = Run.Phase.Jobs)))
        val ask = Request("web-server.sh", "# Installs the web server nginx, so that your page shows on the normal address.\napt-get update\napt-get install -y nginx\ninstall -d -o buddy /var/www/buddy")
        under("g30-waiting") { WaitingPanel(ask) {} }
        draw("g31-request-$theme") { RequestPage(ask, false, false, {}, {}, {}, server = "Studio box, 203.0.113.7") }
        draw("g32-request-hides-$theme") { RequestPage(ask.copy(text = ask.text + "\u202e"), false, false, {}, {}, {}) }
        under("g33-errand-done") { ErrandPanel(Errand(1, ask, begun = true, ended = true, exit = 0, told = true)) {} }
        under("g33-errand-runs") { ErrandPanel(Errand(1, ask, begun = true)) {} }
        under("g33-errand-cut") { ErrandPanel(Errand(1, ask, begun = true, ended = true)) {} }
    }

    /** With large text the script begins below the edge: the yes comes only after its last line was on the screen. */
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun nobodyAgreesUnread() {
        rule.mainClock.autoAdvance = false
        val long = Request("long.sh", "# Does a lot\n" + (1..80).joinToString("\n") { "echo step $it" } + "\nrm -rf /srv/old")
        draw("g34-request-unread") { RequestPage(long, false, false, {}, {}, {}) }
        rule.onNodeWithTag("request-yes").assertDoesNotExist()
        for (i in 1..40) {
            if (runCatching { rule.onNodeWithTag("request-yes").assertExists() }.isSuccess) break
            rule.onNodeWithTag("request-read-on").performClick()
            settle(500)
        }
        rule.onNodeWithTag("request-yes").assertExists()
        captureScreenRoboImage("$out/g35-request-read.png")
    }

    /** The key outlives everything until a server took it, and nobody else's key is touched. */
    @Test fun theKeyWaits() {
        val nav = Navigator()
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(Season.None) { AppRoot(app, nav) } } }
        // The list of servers comes from the disk.
        for (i in 1..40) if (runCatching { rule.onNodeWithTag("guide-rent").assertExists() }.isSuccess) break else settle(250)
        rule.onNodeWithTag("guide-rent").performClick()
        settle()
        assertEquals(GuideRoute.Key, nav.stack.last())
        // Made beside the main thread; how long it takes is up to the machine.
        for (i in 1..40) if (app.repository.keys.hasKey(KeyVault.WAITING)) break else settle(500)
        val line = app.repository.keys.loadPublicKey(KeyVault.WAITING)!!
        assertTrue(line.startsWith("ssh-ed25519 "))
        assertEquals("the same key every time", line, runBlocking { app.guide.waitingKey() })
        val spare = app.repository.keys.keep(KeyVault.SPARE)
        app.repository.keys.move(KeyVault.WAITING, 7)
        assertEquals(line, app.repository.keys.loadPublicKey(7))
        assertTrue(app.repository.keys.loadPrivateKey(7)!!.startsWith("-----BEGIN OPENSSH"))
        assertFalse(app.repository.keys.hasKey(KeyVault.WAITING))
        assertEquals(spare, app.repository.keys.loadPublicKey(KeyVault.SPARE))
    }
}
