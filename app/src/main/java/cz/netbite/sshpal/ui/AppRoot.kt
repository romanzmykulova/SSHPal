package cz.netbite.sshpal.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.files.Place
import cz.netbite.sshpal.files.Places
import cz.netbite.sshpal.monitor.Template
import cz.netbite.sshpal.ui.festive.Festive
import cz.netbite.sshpal.ui.festive.Light
import cz.netbite.sshpal.ui.festive.LocalSeason
import cz.netbite.sshpal.ui.festive.Season
import cz.netbite.sshpal.ui.festive.Village
import java.time.LocalDate

sealed interface Route {
    data object Servers : Route
    data object Settings : Route
    data object Keys : Route
    data class Read(val what: Reading) : Route
    data class Terminal(val server: Long) : Route
    data class Monitor(val server: Long) : Route
    data class EditServer(val server: Long?) : Route
    class Files(val server: Long, first: Place) : Route { val places = Places(first) }
    data class Drawer(val server: Long) : Route
    data class AddCheck(val server: Long, val template: Template? = null) : Route
    data class EditCheck(val server: Long, val check: Long?) : Route
}

class Navigator {
    val stack = mutableStateListOf<Route>(Route.Servers)

    fun open(route: Route) {
        stack.add(route)
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    /** From files and the drawer, however deep. */
    fun toTerminal() {
        val at = stack.indexOfLast { it is Route.Terminal }
        if (at < 0) back() else while (stack.size > at + 1) stack.removeAt(stack.lastIndex)
    }

    /** Terminal and monitor of a server are two sides of one place: going back leaves both. */
    fun show(route: Route) {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        stack.add(route)
    }
}

@Composable
fun AppRoot(app: SshPalApp, nav: Navigator) {
    BackHandler(nav.stack.size > 1) { nav.back() }
    // Test tags become resource ids, so a script can drive the real app from outside.
    Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }.background(MaterialTheme.colorScheme.background)) {
        val route = nav.stack.last()
        key(route) {
            when (route) {
                Route.Servers -> ServersScreen(app, nav)
                Route.Settings -> SettingsScreen(app, nav)
                is GuideRoute -> GuideScreens(app, nav, route)
                is SetupRoute -> SetupScreens(app, nav, route)
                is RequestRoute -> RequestScreen(app, nav, route)
                is RightsRoute -> RightsScreen(app, nav, route)
                Route.Keys -> KeysScreen(app.settings.state.collectAsStateWithLifecycle().value.rowKeys, nav::back) { keys -> app.settings.update { it.copy(rowKeys = keys) } }
                is Route.Read -> ReadingScreen(route.what, nav::back)
                is Route.Terminal -> WithAgents(app, route.server) { TerminalScreen(app, nav, route.server) }
                is Route.Monitor -> MonitorScreen(app, nav, route.server)
                is Route.EditServer -> EditServerScreen(app, nav, route.server)
                is Route.Files -> FilesScreen(app, nav, route.server, route.places)
                is Route.Drawer -> DrawerScreen(app, nav, route.server)
                is Route.AddCheck -> AddCheckScreen(app, nav, route.server, route.template)
                is Route.EditCheck -> EditCheckScreen(app, nav, route.server, route.check)
            }
        }
    }
}

@Composable
fun LockScreen(onUnlock: () -> Unit) = Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    val season = LocalSeason.current
    if (season != Season.None) {
        Village(season, listOf(Light.Dark, Light.Dark, Light.Dark), MaterialTheme.colorScheme.background, Festive.newYear(LocalDate.now()), Modifier.fillMaxWidth().fillMaxHeight(0.62f))
    }
    Column(
        if (season == Season.None) Modifier.fillMaxSize().padding(32.dp)
        else Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.38f).padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.Lock, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.locked), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        Button(onUnlock) { Text(stringResource(R.string.unlock)) }
    }
}
