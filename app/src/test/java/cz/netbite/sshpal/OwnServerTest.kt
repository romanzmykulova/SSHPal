package cz.netbite.sshpal

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cz.netbite.sshpal.data.KeyVault
import cz.netbite.sshpal.data.WorkspaceEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An agent, its administrator and their keys belong to one server, whatever is edited in between. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class OwnServerTest {
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()

    private fun entry(user: String, host: String = "203.0.113.7") = runBlocking {
        app.repository.byId(app.repository.save(WorkspaceEntity(name = "Studio $user", host = host, username = user, defaultCwd = "")))!!
    }

    /** Red when the two are tied by their numbers alone: a script of one machine's agent then runs as root on another. */
    @Test fun theAdministratorOfAnotherMachineIsNone() = runBlocking {
        val admin = entry("root")
        val agent = entry("buddy")
        app.getSharedPreferences("setups", Context.MODE_PRIVATE).edit().putLong("admin:${agent.id}", admin.id).commit()
        assertEquals(admin.id, app.setups.administratorOf(agent.id))
        assertEquals(listOf("Studio buddy"), app.setups.administeredBy(admin.id).map { it.name })
        app.repository.save(admin.copy(host = "203.0.113.8"))
        assertNull("the administrator moved to a new server", app.setups.administratorOf(agent.id))
        app.repository.save(admin)
        assertEquals(admin.id, app.setups.administratorOf(agent.id))
        app.repository.save(agent.copy(port = 2222))
        assertNull("the agent did", app.setups.administratorOf(agent.id))
        app.repository.save(agent)
        app.repository.delete(admin)
        assertNull("nobody is left", app.setups.administratorOf(agent.id))
    }

    /** Red with one spare key for all: whoever finishes first takes it from the other. */
    @Test fun setupsThatOverlapHaveKeysOfTheirOwn() = runBlocking {
        val lines = listOf(app.setups.publicLine(1), app.setups.publicLine(2), app.repository.keys.keep(KeyVault.SPARE), app.repository.keys.keep(KeyVault.WAITING))
        assertEquals(4, lines.toSet().size)
        assertEquals("the same one every time", lines[0], app.setups.publicLine(1))
        assertEquals("a key that is not there is said, not passed over", true, runCatching { app.repository.keys.move(77, 78) }.isFailure)
    }
}
