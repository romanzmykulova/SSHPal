package cz.netbite.sshpal

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import cz.netbite.sshpal.term.Alerts
import cz.netbite.sshpal.ui.AppRoot
import cz.netbite.sshpal.ui.LockScreen
import cz.netbite.sshpal.ui.Navigator
import cz.netbite.sshpal.ui.Route
import cz.netbite.sshpal.ui.festive.Festive
import cz.netbite.sshpal.ui.shortcutGroup
import cz.netbite.sshpal.ui.theme.SshPalTheme
import kotlinx.coroutines.launch
import java.time.LocalDate

class MainActivity : FragmentActivity() {

    /** Looked at again on every return, so the season begins and ends without a restart. */
    private var today by mutableStateOf(LocalDate.now())

    private val app get() = application as SshPalApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The app switcher must not show a terminal; screenshots made on purpose stay possible.
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        lifecycleScope.launch {
            app.settings.state.collect {
                val secure = WindowManager.LayoutParams.FLAG_SECURE
                if (it.blockScreenshots) window.addFlags(secure) else window.clearFlags(secure)
            }
        }
        val asked = if (savedInstanceState == null) Alerts.target(app, intent) else null
        if (asked != null) nav.show(Route.Terminal(asked))
        else if (nav.stack.size == 1) app.settings.openServer?.let { id ->
            lifecycleScope.launch { if (app.repository.byId(id) != null) nav.show(Route.Terminal(id)) }
        }
        setContent {
            val settings by app.settings.state.collectAsStateWithLifecycle()
            SshPalTheme(Festive.season(settings.festive, today)) {
                val locked by app.lock.locked.collectAsStateWithLifecycle()
                if (locked) {
                    LaunchedEffect(Unit) { unlock() }
                    LockScreen(::unlock)
                } else AppRoot(app, nav)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Alerts.target(app, intent)?.let { nav.show(Route.Terminal(it)) }
    }

    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>, menu: Menu?, deviceId: Int) {
        data += shortcutGroup(this)
    }

    private fun unlock() = app.lock.unlock(this, getString(R.string.unlock_title))

    // Older Androids photograph the screen for the app switcher unless it is secured in time.
    override fun onPause() {
        if (Build.VERSION.SDK_INT < 33) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT < 33 && !app.settings.state.value.blockScreenshots) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onStart() {
        super.onStart()
        today = LocalDate.now()
        app.lock.onReturn()
        app.visible.value = true
        app.connections.checkAll()
    }

    override fun onStop() {
        app.lock.onLeave()
        app.visible.value = false
        app.connections.outOfSight()
        super.onStop()
    }

    private companion object {
        /** Survives a recreated activity; a new process starts at the list or the server that was open. */
        val nav = Navigator()
    }
}
