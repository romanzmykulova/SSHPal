package cz.netbite.sshpal

import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.term.Alert
import cz.netbite.sshpal.term.AlertWatch
import cz.netbite.sshpal.term.Alerts
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.Overview
import cz.netbite.sshpal.term.TmuxSession
import cz.netbite.sshpal.term.TmuxWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class AlertsTest {

    private fun window(id: Int, title: String, bell: Boolean = false) = TmuxWindow("@$id", id, "", true, title, false, bell, "claude", "/", "host")
    private fun seen(vararg windows: TmuxWindow) = Overview(listOf(TmuxSession("$0", "work", 0, "", 0, windows.size, "") to windows.toList()), emptyList(), 0)
    private val busy = "⠂ Fix it"
    private val done = "✳ Fix it"

    @Test fun saysAStopOnceAndOnlyWhenItLasts() {
        val watch = AlertWatch(seen(window(1, busy), window(2, done)))
        assertEquals(emptyList<Alert>(), watch.look(seen(window(1, done), window(2, done))))
        assertEquals("looks again soon", true, watch.unsure)
        assertEquals(listOf(Alert(false, "work", window(1, done))), watch.look(seen(window(1, done), window(2, done))))
        assertEquals("once", emptyList<Alert>(), watch.look(seen(window(1, done), window(2, done))))
        watch.look(seen(window(1, busy), window(2, done)))
        watch.look(seen(window(1, done), window(2, done)))
        assertEquals("a pause between two steps", emptyList<Alert>(), watch.look(seen(window(1, busy), window(2, done))))
        watch.look(seen(window(1, done), window(2, done)))
        assertEquals("a closed window", emptyList<Alert>(), watch.look(seen(window(2, done))))
    }

    @Test fun aBellCountsOnceAndMayBelongToTheOpenWindow() {
        val watch = AlertWatch(seen(window(1, done), window(2, busy)))
        assertEquals(listOf(Alert(true, "work", window(2, done, true))), watch.look(seen(window(1, done), window(2, done, true)), rang = true, open = "work" to "@1"))
        assertEquals("neither again nor as a stop", emptyList<Alert>(), watch.look(seen(window(1, done), window(2, done, true))))
        assertEquals("not known which", listOf(Alert(true, "work", null)), watch.look(seen(window(1, done), window(2, done, true)), rang = true, open = "work" to "@1"))
        watch.look(seen(window(1, done), window(2, done)))
        assertEquals(listOf(Alert(true, "work", window(1, done))), watch.look(seen(window(1, done), window(2, done)), rang = true, open = "work" to "@1"))
    }

    @Test fun knowsNothingBeforeItsFirstLook() = assertEquals(emptyList<Alert>(), AlertWatch(null).look(seen(window(1, done, true))))

    // --- with the lab server --------------------------------------------------------------------

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val shown get() = app.getSystemService(NotificationManager::class.java).activeNotifications.toList()

    private fun run(vararg command: String) = ProcessBuilder(*command).redirectErrorStream(true).apply {
        environment()["TMUX_TMPDIR"] = "$lab/tmux"
        environment()["HOME"] = "$lab/home"
        environment()["SHELL"] = "/bin/bash"
        environment()["LANG"] = "C.UTF-8"
        environment().remove("TMUX")
    }.start().let { p -> p.inputStream.bufferedReader().readText().also { p.waitFor() } }

    private fun until(what: String, seconds: Int = 40, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            // The watch waits on Android's clock, which only moves here.
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("not in time: $what; shown: $shown")
    }

    @Test fun notifiesOutOfSightAndATapOpensTheWindow() {
        assumeTrue(lab.isNotEmpty())
        run("bash", "../tools/lab-sshd.sh", "stop", lab, "$port")
        run("bash", "../tools/lab-sshd.sh", "start", lab, "$port")
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        run("tmux", "-u", "new-session", "-d", "-s", "work", "-n", "secret-project")
        run("tmux", "-u", "new-window", "-d", "-t", "=work:")
        run("tmux", "-u", "new-session", "-d", "-s", "other")
        run("tmux", "-u", "select-pane", "-t", "=other:", "-T", busy)
        val id = runBlocking { app.repository.save(WorkspaceEntity(name = "Studio box", host = "127.0.0.1", port = port, username = System.getProperty("user.name")!!, defaultCwd = "")).also { app.repository.keys.savePrivateKey(it, File(lab, "client").readText(), null) } }
        app.settings.rememberSession(id, "work", Long.MAX_VALUE)
        app.visible.value = true
        val c = app.connections.open(id)
        until("trust") { c.state.value is ConnState.AskTrust }
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.size == 2 }
        runBlocking(Dispatchers.IO) { c.refreshOverview() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope.launch { Alerts(app, app).watch() }
        try {
            // Off, which is how everybody begins: nothing asks and nothing is said.
            app.visible.value = false
            run("tmux", "-u", "select-pane", "-t", "=other:", "-T", done)
            // A minute of Android's time, with real moments in which an answer could arrive.
            repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1)); Thread.sleep(40) }
            assertEquals("asked while switched off", true, c.sessionsSeen.value!!.sessions.first { it.first.name == "other" }.second.single().working)
            assertEquals(0, shown.size)

            app.settings.update { it.copy(alerts = true) }
            until("said") { shown.size == 1 }
            val said = shown.single().notification
            val text = said.extras.getCharSequence("android.title").toString() + " / " + said.extras.getCharSequence("android.text")
            assertEquals("An agent stopped working / Studio box, window 0", text)
            assertEquals("An agent stopped working", said.publicVersion.extras.getCharSequence("android.title").toString())
            assertNull("the locked screen names no server", said.publicVersion.extras.getCharSequence("android.text"))
            assertFalse(said.extras.toString().contains("Fix"))

            val tapped = shadowOf(said.contentIntent).savedIntent
            assertNull("somebody else's intent", Alerts.target(app, Intent("cz.netbite.sshpal.OPEN_WINDOW").putExtra("server", 99L)))
            assertEquals(id, Alerts.target(app, tapped))
            until("there") { c.state.value == ConnState.Connected && c.session.value == "other" }

            app.visible.value = true
            until("gone when looked at") { shown.isEmpty() }
            app.visible.value = false
            until("a bell of the open window comes at once") { run("tmux", "-u", "send-keys", "-t", "=other:", "printf '\\a'", "Enter"); Thread.sleep(300); shown.isNotEmpty() }
            assertEquals("A window rings", shown.single().notification.extras.getCharSequence("android.title").toString())
        } finally {
            scope.cancel()
            app.connections.disconnectAll()
        }
    }
}
