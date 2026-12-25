package cz.netbite.sshpal

import androidx.test.core.app.ApplicationProvider
import cz.netbite.sshpal.term.TmuxPlace
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class PlaceTest {
    @Test fun aPinnedSessionOpensFirstWhereverThePhoneWasLast() {
        val app = ApplicationProvider.getApplicationContext<TestApp>()
        val shop = TmuxPlace("/tmp/tmux-7/default", 7, "shop")
        val own = TmuxPlace("/srv/o.sock", 0, null)
        app.connections.rememberPlace(5, shop)
        assertEquals("written down and read again", shop, app.connections.lastPlace(5))
        app.settings.pinSession(5, "main", null)
        assertEquals("the usual tmux has it", null, app.connections.lastPlace(5))
        app.settings.pinSession(5, "main", own)
        app.connections.sessionRenamed(5, "main", "work")
        assertEquals("work" to own, app.connections.lastSession(5)!!.first to app.connections.lastPlace(5))
        app.settings.pinSession(5, null, own)
        assertEquals(shop, app.connections.lastPlace(5))
        app.settings.forget(5)
        assertEquals(null, app.connections.lastPlace(5))
    }
}
