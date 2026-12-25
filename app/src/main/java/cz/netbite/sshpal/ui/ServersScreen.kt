package cz.netbite.sshpal.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.ui.festive.Festive
import cz.netbite.sshpal.ui.festive.Light
import cz.netbite.sshpal.ui.festive.LocalSeason
import cz.netbite.sshpal.ui.festive.Season
import cz.netbite.sshpal.ui.festive.Village
import cz.netbite.sshpal.ui.festive.snowCap
import cz.netbite.sshpal.ui.theme.MonoSmall
import cz.netbite.sshpal.ui.theme.status
import java.time.LocalDate

@Composable
fun ServersScreen(app: SshPalApp, nav: Navigator) {
    val servers by app.repository.observeAll().collectAsStateWithLifecycle(null)
    val states by app.connections.states.collectAsStateWithLifecycle(emptyMap())
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val transfer = rememberTransfer(app)
    ServersView(
        servers, states,
        onOpen = { nav.show(Route.Terminal(it.id)) },
        onMonitor = { nav.show(Route.Monitor(it.id)) },
        onEdit = { nav.open(Route.EditServer(it?.id)) },
        onSettings = { nav.open(Route.Settings) },
        askBattery = !settings.batteryAsked && !unrestricted(context),
        onBattery = { allow ->
            app.settings.update { it.copy(batteryAsked = true) }
            if (allow) askForBattery(context)
        },
        onBring = transfer.bring,
        about = { AgentLine(app, it.id) },
    )
    WatchAgents(app)
}

@Composable
fun ServersView(
    servers: List<WorkspaceEntity>?,
    states: Map<Long, ConnState>,
    onOpen: (WorkspaceEntity) -> Unit,
    onMonitor: (WorkspaceEntity) -> Unit,
    onEdit: (WorkspaceEntity?) -> Unit,
    onSettings: () -> Unit,
    askBattery: Boolean = false,
    onBattery: (Boolean) -> Unit = {},
    onBring: () -> Unit = {},
    /** More about a server that is connected. */
    about: @Composable (WorkspaceEntity) -> Unit = {},
) {
    val season = LocalSeason.current
    if (season != Season.None && servers != null) {
        FestiveServers(season, servers, states, onOpen, onMonitor, onEdit, onSettings, askBattery, onBattery, onBring, about)
        return
    }
    Page(
        title = stringResource(R.string.app_name),
        onBack = null,
        actions = { IconButton(onSettings) { Icon(Icons.Outlined.Settings, stringResource(R.string.settings)) } },
        floating = {
            if (!servers.isNullOrEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { onEdit(null) },
                    // The label is hidden from accessibility by the component; the icon has to speak.
                    icon = { Icon(Icons.Default.Add, stringResource(R.string.add_server)) },
                    text = { Text(stringResource(R.string.add_server)) },
                )
            }
        },
    ) { padding ->
        when {
            servers == null -> Unit
            servers.isEmpty() -> Column(
                Modifier.fillMaxSize().padding(padding).padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.no_servers), style = MaterialTheme.typography.titleLarge)
                Text(
                    stringResource(R.string.no_servers_text),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(max = 340.dp),
                )
                Button({ onEdit(null) }, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.add_server)) }
                TextButton(onBring) { Text(stringResource(R.string.transfer_bring)) }
            }
            else -> LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (askBattery) item { BatteryHint(onBattery) }
                items(servers, key = { it.id }) { ServerCard(it, states[it.id] ?: ConnState.Idle, onOpen, onMonitor, onEdit, about) }
            }
        }
    }
}

@Composable
private fun BatteryHint(onBattery: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(R.string.battery), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onBackground)
        Text(stringResource(R.string.battery_about), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row {
            TextButton({ onBattery(true) }) { Text(stringResource(R.string.battery_allow)) }
            TextButton({ onBattery(false) }) { Text(stringResource(R.string.not_now)) }
        }
    }
}

/** The list under a winter village in which every server has its cottage. */
@Composable
private fun FestiveServers(
    season: Season,
    servers: List<WorkspaceEntity>,
    states: Map<Long, ConnState>,
    onOpen: (WorkspaceEntity) -> Unit,
    onMonitor: (WorkspaceEntity) -> Unit,
    onEdit: (WorkspaceEntity?) -> Unit,
    onSettings: () -> Unit,
    askBattery: Boolean,
    onBattery: (Boolean) -> Unit,
    onBring: () -> Unit,
    about: @Composable (WorkspaceEntity) -> Unit,
) = Scaffold(
    contentWindowInsets = WindowInsets.navigationBars,
    floatingActionButton = {
        if (servers.isNotEmpty()) ExtendedFloatingActionButton(
            onClick = { onEdit(null) }, icon = { Icon(Icons.Default.Add, stringResource(R.string.add_server)) }, text = { Text(stringResource(R.string.add_server)) },
        )
    },
) { padding ->
    val year = remember { Festive.newYear(LocalDate.now()) }
    val low = LocalConfiguration.current.screenHeightDp < 480
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp + padding.calculateBottomPadding()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Box(Modifier.fillMaxWidth().height(if (low) 200.dp else 330.dp)) {
                Village(
                    season,
                    servers.map {
                        when (states[it.id]) {
                            ConnState.Connected, is ConnState.NoSession -> Light.Lit
                            null, ConnState.Idle, ConnState.Ended -> Light.Dark
                            else -> Light.Trouble
                        }
                    },
                    MaterialTheme.colorScheme.background, year, Modifier.fillMaxSize(),
                )
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, color = Color.White)
                        Text(
                            stringResource(if (season == Season.NewYear) R.string.happy_new_year else R.string.merry_christmas),
                            style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFFE9B8),
                        )
                    }
                    IconButton(onSettings) { Icon(Icons.Outlined.Settings, stringResource(R.string.settings), tint = Color.White) }
                }
            }
        }
        if (askBattery && servers.isNotEmpty()) item { Box(Modifier.padding(horizontal = 16.dp)) { BatteryHint(onBattery) } }
        if (servers.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(32.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.no_servers), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
                Text(stringResource(R.string.no_servers_text), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(max = 340.dp))
                Button({ onEdit(null) }) { Text(stringResource(R.string.add_server)) }
                TextButton(onBring) { Text(stringResource(R.string.transfer_bring)) }
            }
        }
        items(servers, key = { it.id }) {
            Box(Modifier.padding(horizontal = 16.dp).snowCap(true, it.id.toInt())) { ServerCard(it, states[it.id] ?: ConnState.Idle, onOpen, onMonitor, onEdit, about) }
        }
    }
}

@Composable
private fun ServerCard(
    server: WorkspaceEntity,
    state: ConnState,
    onOpen: (WorkspaceEntity) -> Unit,
    onMonitor: (WorkspaceEntity) -> Unit,
    onEdit: (WorkspaceEntity) -> Unit,
    about: @Composable (WorkspaceEntity) -> Unit,
) {
    val (label, color) = when (state) {
        ConnState.Connected, is ConnState.NoSession -> stringResource(R.string.state_connected) to MaterialTheme.status.fine
        is ConnState.Reconnecting -> stringResource(R.string.state_reconnecting) to MaterialTheme.status.warn
        ConnState.Connecting, is ConnState.AskTrust, is ConnState.AskSecret -> stringResource(R.string.state_connecting) to MaterialTheme.status.warn
        is ConnState.Failed -> stringResource(R.string.state_failed) to MaterialTheme.status.bad
        else -> null to MaterialTheme.status.quiet
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = Rounded,
        modifier = Modifier.fillMaxWidth().clip(Rounded).clickable { onOpen(server) }.testTag("server"),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(server.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    server.address, style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (label != null) {
                    Row(
                        Modifier.padding(top = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Dot(color, 7.dp)
                        Text(label, style = MaterialTheme.typography.labelMedium, color = color)
                    }
                }
                about(server)
            }
            IconButton({ onMonitor(server) }) {
                Icon(Icons.Outlined.MonitorHeart, stringResource(R.string.monitor), tint = MaterialTheme.colorScheme.primary)
            }
            IconButton({ onEdit(server) }) {
                Icon(Icons.Outlined.Edit, stringResource(R.string.edit), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
