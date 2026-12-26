package cz.netbite.sshpal.ui

import android.content.Context
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.data.CheckEntity
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.monitor.CheckResult
import cz.netbite.sshpal.monitor.Container
import cz.netbite.sshpal.monitor.Found
import cz.netbite.sshpal.monitor.Level
import cz.netbite.sshpal.monitor.Machine
import cz.netbite.sshpal.monitor.Manager
import cz.netbite.sshpal.monitor.MonitorState
import cz.netbite.sshpal.monitor.Problem
import cz.netbite.sshpal.monitor.Purpose
import cz.netbite.sshpal.monitor.Row as CheckRow
import cz.netbite.sshpal.monitor.Sample
import cz.netbite.sshpal.monitor.ServiceState
import cz.netbite.sshpal.monitor.Services
import cz.netbite.sshpal.monitor.Templates
import cz.netbite.sshpal.monitor.Used
import cz.netbite.sshpal.monitor.detailText
import cz.netbite.sshpal.monitor.hottest
import cz.netbite.sshpal.monitor.problemsOf
import cz.netbite.sshpal.monitor.shortCommand
import cz.netbite.sshpal.monitor.size
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.TmuxSession
import cz.netbite.sshpal.term.shellQuote
import cz.netbite.sshpal.ui.festive.HealthLights
import cz.netbite.sshpal.ui.festive.LocalSeason
import cz.netbite.sshpal.ui.festive.Season
import cz.netbite.sshpal.ui.festive.snowCap
import cz.netbite.sshpal.ui.theme.MonoBody
import cz.netbite.sshpal.ui.theme.MonoSmall
import cz.netbite.sshpal.ui.theme.status
import kotlinx.coroutines.launch

/** What the monitor's rows can ask for. Commands are only typed into the terminal, never run from here. */
interface MonitorActions {
    fun type(command: String)
    fun openTerminal(session: TmuxSession?)
    fun checkNow()
    fun addCheck()
    fun editCheck(id: Long)
    fun editServices()
    /** Watches these as well. */
    fun watchServices(units: List<String>) = Unit
    fun leaveOutService(unit: String) = Unit
    fun addWebsiteCheck() = Unit
    /** Runs while the containers are on the screen. */
    suspend fun watchUsage() = Unit
    suspend fun containerLog(container: Container): String? = null
}

@Composable
fun MonitorScreen(app: SshPalApp, nav: Navigator, serverId: Long) {
    val connection = remember(serverId) { app.connections.get(serverId) }
    val monitor = remember(serverId) { app.monitors.get(serverId) }
    val server by app.repository.dao.observe(serverId).collectAsStateWithLifecycle(null)
    val checks by app.repository.dao.observeChecks(serverId).collectAsStateWithLifecycle(emptyList())
    val commands by app.repository.dao.observeCommands(serverId).collectAsStateWithLifecycle(emptyList())
    val state by connection.state.collectAsStateWithLifecycle()
    val readings by monitor.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var editingServices by remember { mutableStateOf(false) }

    LaunchedEffect(serverId) {
        if (connection.state.value == ConnState.Idle) app.connections.open(serverId)
        app.settings.openServer = serverId
    }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(serverId) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { monitor.watch() } }

    fun refresh() {
        scope.launch {
            refreshing = true
            try { monitor.refresh() } finally { refreshing = false }
        }
    }

    val actions = object : MonitorActions {
        override fun type(command: String) {
            val root = server?.username == "root"
            val needsRoot = command.startsWith("systemctl restart") || command.startsWith("journalctl") || command.startsWith("rc-service")
            // A saved command that restarts the same service is the person's own, better way.
            val own = command.takeIf { it.startsWith("systemctl restart ") }?.let { c -> commands.firstOrNull { c.removeSuffix(".service") in it.command }?.command }
            connection.newWindow(server?.defaultCwd.orEmpty(), own ?: if (needsRoot && !root) "sudo $command" else command, place = connection.place)
            app.typedNotice.value = true
            nav.show(Route.Terminal(serverId))
        }
        override fun openTerminal(session: TmuxSession?) {
            if (session != null) connection.switchSession(session.name, place = session.place)
            nav.show(Route.Terminal(serverId))
        }
        override fun checkNow() = refresh()
        override fun addCheck() = nav.open(Route.AddCheck(serverId))
        override fun editCheck(id: Long) = nav.open(Route.EditCheck(serverId, id))
        override fun editServices() { editingServices = true }
        override fun watchServices(units: List<String>) { scope.launch { monitor.watchToo(units) } }
        override fun leaveOutService(unit: String) = monitor.leaveOut(unit)
        override fun addWebsiteCheck() = nav.open(Route.AddCheck(serverId, Templates.website))
        override suspend fun watchUsage() = lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { monitor.watchUsage() }
        override suspend fun containerLog(container: Container) = monitor.containerLog(container)
    }

    Page(
        title = server?.name.orEmpty(),
        onBack = nav::back,
        subtitle = readings.machine?.let { stringResource(R.string.up_for, duration(LocalContext.current, it.uptimeSeconds)) },
        actions = {
            if (refreshing) CircularProgressIndicator(Modifier.padding(12.dp).size(22.dp), strokeWidth = 2.dp)
            else IconButton(::refresh, enabled = state.hasLink) { Icon(Icons.Outlined.Refresh, stringResource(R.string.refresh)) }
            IconButton({ nav.show(Route.Terminal(serverId)) }) {
                Icon(Icons.Outlined.Terminal, stringResource(R.string.terminal), tint = MaterialTheme.colorScheme.primary)
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            StateStrip(state, connection::checkNow)
            if (state is ConnState.Failed || state is ConnState.AskTrust || state is ConnState.AskSecret || (state == ConnState.Ended && readings.machine == null)) {
                // The terminal explains what happened and asks what has to be asked.
                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.monitor_not_connected), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button({ nav.show(Route.Terminal(serverId)) }) { Text(stringResource(R.string.open_terminal)) }
                }
            } else {
                MonitorView(readings, checks, server?.serviceList.orEmpty(), actions, connected = state.hasLink)
            }
        }
    }

    if (editingServices) {
        var units by remember { mutableStateOf<List<String>?>(null) }
        LaunchedEffect(Unit) {
            units = connection.exec(if (readings.machine?.manager == Manager.OpenRc) "cd /etc/init.d && for f in *; do echo \"\$f.service\"; done" else "systemctl list-unit-files --type=service --state=enabled --no-legend --no-pager | awk '{print \$1}'")
                ?.output?.lines()?.filter { it.endsWith(".service") && !it.endsWith("@.service") }?.map { it.removeSuffix(".service") }.orEmpty()
        }
        ServicePicker(server?.serviceList.orEmpty(), units, { editingServices = false }) { chosen ->
            scope.launch { monitor.choose(chosen) }
        }
    }
}

@Composable
fun MonitorView(
    state: MonitorState,
    checks: List<CheckEntity>,
    services: List<String>,
    actions: MonitorActions,
    connected: Boolean = true,
) {
    val context = LocalContext.current
    val machine = state.machine
    val problems = problemsOf(context, state, checks)
    val list = rememberLazyListState()
    WhileContainersShow(list, actions)
    LazyColumn(
        Modifier.fillMaxSize().testTag("monitor"),
        list,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 40.dp),
    ) {
        item { FestiveLights(state) }
        item { Headline(problems, machine != null || state.results.isNotEmpty(), state.running.isNotEmpty()) }
        if (problems.isNotEmpty()) {
            item { Panel { problems.forEachIndexed { i, p -> if (i > 0) Divider(); ProblemRow(p, actions, machine?.manager ?: Manager.Systemd) } } }
        }

        item {
            Heading(stringResource(R.string.checks)) {
                TextButton(actions::addCheck, Modifier.testTag("add-check")) { Text(stringResource(R.string.add)) }
            }
        }
        if (checks.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.no_checks), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                )
            }
        } else {
            item {
                Panel {
                    // Worst first, otherwise in the person's order.
                    checks.sortedByDescending { state.results[it.id]?.worst?.takeIf { l -> l >= Level.Unknown } ?: Level.Fine }.forEachIndexed { i, c ->
                        if (i > 0) Divider()
                        CheckGroup(c, state.results[c.id], c.id in state.running) { actions.editCheck(c.id) }
                    }
                }
            }
        }

        if (machine != null) {
            item { SectionTitle(stringResource(R.string.machine)) }
            item { MachinePanel(machine, state.history) }
            item { SectionTitle(stringResource(R.string.performance)) }
            item { PerformancePanel(machine, actions) }
        } else if (state.unsupported) {
            item { Text(stringResource(R.string.machine_unsupported), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp)) }
        }

        if (machine != null && machine.manager == Manager.None) {
            item { SectionTitle(stringResource(R.string.services)) }
            item { Text(stringResource(R.string.services_unknown), Modifier.padding(start = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else if (machine != null) {
            val states = machine.services.associateBy { it.unit }
            val suggested = state.suggested.filter { it.unit in states }
            val watched = machine.services.filter { s -> suggested.none { it.unit == s.unit } }
            item {
                Heading(stringResource(R.string.services)) {
                    TextButton(actions::editServices, enabled = connected) { Text(stringResource(R.string.choose)) }
                }
            }
            if (suggested.isNotEmpty()) item { FoundPanel(suggested, states, machine.manager, checks.isEmpty(), actions) }
            if (services.isEmpty() && suggested.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.no_services), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                    )
                }
            } else if (watched.isNotEmpty()) {
                item { Panel { watched.forEachIndexed { i, s -> if (i > 0) Divider(); ServiceRow(s, Services.purposeOf(s.unit), machine.manager, actions) } } }
            }
        }

        containerSection(state, actions)

        if (state.sessions.isNotEmpty() || !machine?.claudes.isNullOrEmpty()) {
            item { SectionTitle(stringResource(R.string.work)) }
            item { WorkPanel(state.sessions, machine, actions) }
        }
        if (machine != null && machine.processes.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.processes)) }
            item { ProcessPanel(machine) }
        }
    }
}

/** One bulb each for load, memory, disk speed, the database, each disk, each chosen service and each row of the checks. */
@Composable
private fun FestiveLights(state: MonitorState) {
    if (LocalSeason.current == Season.None) return
    val levels = buildList {
        state.machine?.let { m ->
            add(maxOf(m.loadLevel, m.memLevel))
            val p = m.pressure
            add(maxOf(Machine.memoryPressureLevel(p.memory), Machine.swapInLevel(p.swapInKbPerSecond)))
            add(Machine.ioPressureLevel(p.io))
            m.database?.let { add(maxOf(Machine.databaseSwapLevel(it.swapKb), Machine.longQueryLevel(it.longestSeconds))) }
            m.disks.forEach { add(Machine.diskLevel(it)) }
            m.services.forEach { add(if (it.ok) Level.Fine else Level.Bad) }
            m.failedUnits?.forEach { _ -> add(Level.Bad) }
        }
        state.machine?.hottest?.let { add(it.level) }
        state.containers?.all?.filter { it.running }?.forEach { add(it.level) }
        state.results.values.forEach { r -> r.rows.forEach { if (it.level != Level.Info) add(it.level) } }
    }
    if (levels.isEmpty()) return
    // Too many to hang: every bad one, then as many fine ones as fit.
    val shown = if (levels.size <= 20) levels else levels.filter { it >= Level.Unknown }.take(20).let { bad -> (bad + List(20 - bad.size) { Level.Fine }).shuffled(kotlin.random.Random(levels.size)) }
    HealthLights(shown.map { levelColor(it) }, shown.map { it >= Level.Unknown }, MaterialTheme.colorScheme.outline, Modifier.fillMaxWidth().height(52.dp))
}

@Composable
internal fun Heading(text: String, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action()
    }
}

@Composable
internal fun Panel(content: @Composable () -> Unit) =
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = Rounded, modifier = Modifier.snowCap(LocalSeason.current != Season.None, currentCompositeKeyHash.let { (it and 0xff) }).fillMaxWidth()) { Column { content() } }

@Composable
internal fun Divider() = HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun Headline(problems: List<Problem>, known: Boolean, running: Boolean) {
    val bad = problems.count { it.level == Level.Bad }
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, bottom = 14.dp).testTag("headline"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!known) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.reading), style = MaterialTheme.typography.titleLarge)
        } else {
            Dot(if (bad > 0) MaterialTheme.status.bad else if (problems.isNotEmpty()) MaterialTheme.status.warn else MaterialTheme.status.fine, 14.dp)
            Text(
                if (problems.isEmpty()) stringResource(if (running) R.string.fine_so_far else if (LocalSeason.current == Season.None) R.string.all_fine else R.string.all_calm)
                else pluralStringResource(R.plurals.needs_attention, problems.size, problems.size),
                style = MaterialTheme.typography.titleLarge,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProblemRow(problem: Problem, actions: MonitorActions, manager: Manager) {
    var open by remember(problem.title) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { if (problem.check != null) actions.editCheck(problem.check) else open = !open }.padding(horizontal = 14.dp, vertical = 11.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Dot(levelColor(problem.level), modifier = Modifier.padding(top = 6.dp))
            Column(Modifier.weight(1f)) {
                Text(problem.title, style = MaterialTheme.typography.bodyLarge)
                Text(problem.detail, style = MaterialTheme.typography.bodyMedium, color = levelColor(problem.level), maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            if (problem.check == null) Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(open) {
            if (problem.container != null) ContainerActions(problem.container, actions)
            else if (problem.unit != null) UnitActions(problem.unit, actions, manager)
            else if (problem.command != null) FlowRow { TextButton({ actions.type(problem.command) }) { Text(stringResource(R.string.look_in_terminal)) } }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UnitActions(unit: String, actions: MonitorActions, manager: Manager = Manager.Systemd) {
    val name = if (unit.all { it.isLetterOrDigit() || it in "._-@:" }) unit else shellQuote(unit)
    FlowRow(Modifier.padding(start = 8.dp)) {
        if (manager == Manager.OpenRc) {
            TextButton({ actions.type("rc-service $name status") }) { Text(stringResource(R.string.unit_status)) }
            TextButton({ actions.type("rc-service $name restart") }) { Text(stringResource(R.string.unit_restart)) }
            return@FlowRow
        }
        TextButton({ actions.type("systemctl status --no-pager $name") }) { Text(stringResource(R.string.unit_status)) }
        TextButton({ actions.type("journalctl -u $name -n 100 -f") }) { Text(stringResource(R.string.unit_log)) }
        TextButton({ actions.type("systemctl restart $name") }) { Text(stringResource(R.string.unit_restart)) }
    }
}

/** systemd's own words for the common states mean little to most people. */
@Composable
private fun stateWord(sub: String): String = when (sub) {
    "running", "started" -> stringResource(R.string.service_now_running)
    "exited" -> stringResource(R.string.service_now_active)
    "dead", "stopped" -> stringResource(R.string.service_now_not_running)
    "auto-restart" -> stringResource(R.string.service_now_keeps_failing)
    "failed" -> stringResource(R.string.unit_failed)
    "crashed" -> stringResource(R.string.service_now_crashed)
    else -> sub
}

@Composable
private fun ServiceRow(s: ServiceState, purpose: Purpose?, manager: Manager, actions: MonitorActions, onLeaveOut: (() -> Unit)? = null) {
    var open by remember(s.unit) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(start = 14.dp, end = if (onLeaveOut == null) 14.dp else 2.dp).testTag("service:${s.unit}")) {
        Row(Modifier.heightIn(min = 48.dp).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Dot(levelColor(if (!s.ok) Level.Bad else if (s.rest != null) Level.Info else Level.Fine))
            Column(Modifier.weight(1f)) {
                Text(s.unit, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                if (purpose != null) Text(stringResource(purpose.label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val about = when (s.rest) {
                ServiceState.Rest.Waits -> stringResource(R.string.rest_waits)
                ServiceState.Rest.Done -> stringResource(R.string.rest_done)
                ServiceState.Rest.Off -> stringResource(R.string.rest_off)
                ServiceState.Rest.NotNeeded -> stringResource(R.string.rest_not_needed)
                null -> if (s.installed) stateWord(s.sub) else stringResource(R.string.service_missing)
            }
            Text(about, style = MaterialTheme.typography.bodyMedium, color = if (s.ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.status.bad)
            if (onLeaveOut != null) IconButton(onLeaveOut, Modifier.testTag("leave-out:${s.unit}")) { Icon(Icons.Outlined.Close, stringResource(R.string.leave_out, s.unit), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        AnimatedVisibility(open) { UnitActions(s.unit, actions, manager) }
    }
}

/** What was recognised and nobody has decided about yet. */
@Composable
private fun FoundPanel(found: List<Found>, states: Map<String, ServiceState>, manager: Manager, offerCheck: Boolean, actions: MonitorActions) = Column(Modifier.padding(bottom = 10.dp).testTag("found-services")) {
    Panel {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(stringResource(R.string.found_services), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.found_services_about), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button({ actions.watchServices(found.map { it.unit }) }, Modifier.padding(top = 8.dp).testTag("watch-all")) { Text(pluralStringResource(R.plurals.watch_all, found.size, found.size)) }
        }
        found.forEach { f ->
            Divider()
            states[f.unit]?.let { s -> ServiceRow(s, f.purpose, manager, actions) { actions.leaveOutService(f.unit) } }
        }
        if (offerCheck && found.any { it.purpose == Purpose.Web }) {
            Divider()
            TextButton(actions::addWebsiteCheck, Modifier.padding(horizontal = 4.dp).testTag("offer-website")) { Text(stringResource(R.string.offer_website)) }
        }
    }
}

@Composable
private fun MachinePanel(m: Machine, history: List<Sample>) = Panel {
    fun kb(all: List<Used>) = all.map { it.name to size(it.amount.toLong()) }
    Column(Modifier.padding(vertical = 6.dp)) {
        Measure("cpu", {
            Gauge(stringResource(R.string.processor), m.cpuPercent, m.cpuPercent?.let { "$it %" } ?: "…", stringResource(R.string.load_short, "%.1f".format(m.load.first), m.cores), m.loadLevel)
        }) { HistoryChart(history, { it.cpu }, stringResource(if (m.ownOnly) R.string.busiest_then_own else R.string.busiest_then), { s -> s.busiest.map { it.name to "%.1f %%".format(it.amount) } }) }
        Measure("memory", {
            Gauge(stringResource(R.string.memory), m.memPercent, "${m.memPercent} %", stringResource(R.string.free_of, size(m.memAvailableKb), size(m.memTotalKb)), m.memLevel)
        }) { HistoryChart(history, { it.memory }, stringResource(R.string.largest_then), { kb(it.largest) }) }
        if (m.swapTotalKb > 0) Measure("swap", {
            Gauge(stringResource(R.string.swap), m.swapPercent, "${m.swapPercent} %", stringResource(R.string.free_of, size(m.swapFreeKb), size(m.swapTotalKb)), Level.Fine)
        }) { HistoryChart(history, { it.swap }, stringResource(R.string.in_swap), { kb(it.swapped) }) }
        m.disks.forEach { d ->
            Measure("disk ${d.mount}", {
                Gauge(stringResource(R.string.disk_name, d.mount), d.percent, "${d.percent} %", stringResource(R.string.free_of, size(d.totalKb - d.usedKb), size(d.totalKb)), Machine.diskLevel(d))
            }) { HistoryChart(history, { it.disks[d.mount] }, null, { emptyList() }) }
        }
        FlowMeasures(m, history)
    }
}

/** A gauge that opens the chart of its past. */
@Composable
internal fun Measure(name: String, gauge: @Composable () -> Unit, chart: @Composable () -> Unit) {
    var open by rememberSaveable(name) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.show_history)) { open = !open }.testTag("measure:$name").padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.weight(1f)) { gauge() }
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(open) { Box(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) { chart() } }
    }
}

/** The numbers behind "it feels slow". Judged ones turn amber or red; the rest are there to be compared. */
@Composable
private fun PerformancePanel(m: Machine, actions: MonitorActions) = Panel {
    val p = m.pressure
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        fun percent(v: Double?) = v?.let { "%.1f %%".format(it) } ?: "–"
        Signal(stringResource(R.string.wait_cpu), percent(p.cpu), Level.Fine)
        Signal(stringResource(R.string.wait_disk), percent(p.io), Machine.ioPressureLevel(p.io))
        Signal(stringResource(R.string.wait_memory), percent(p.memory), Machine.memoryPressureLevel(p.memory))
        Signal(stringResource(R.string.swap_reads), p.swapInKbPerSecond?.let { stringResource(R.string.per_second, size(it)) } ?: "…", Machine.swapInLevel(p.swapInKbPerSecond))
        Signal(stringResource(R.string.stuck), "${p.stuck}", Level.Fine)
        Signal(stringResource(R.string.steal), p.stealPercent?.let { "$it %" } ?: "…", Machine.stealLevel(p.stealPercent))
        if (p.swapped.isNotEmpty()) {
            Text(stringResource(R.string.in_swap), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            p.swapped.forEach { Signal(it.name, size(it.kb), Level.Fine) }
        }
    }
    m.database?.let { db ->
        Divider()
        Column(Modifier.fillMaxWidth().clickable { open = !open }.testTag("database").padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("MariaDB".takeIf { db.unit.startsWith("maria") } ?: "MySQL", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Signal(stringResource(R.string.swap), size(db.swapKb), Machine.databaseSwapLevel(db.swapKb))
            Signal(stringResource(R.string.memory), size(db.residentKb), Level.Fine)
            if (db.running == null) {
                Text(stringResource(R.string.database_closed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Signal(stringResource(R.string.queries_running), "${db.running}", Level.Fine)
                Signal(stringResource(R.string.longest_query), stringResource(R.string.seconds, (db.longestSeconds ?: 0).toLong()), Machine.longQueryLevel(db.longestSeconds))
                Signal(stringResource(R.string.connections), "${db.connections} / ${db.maxConnections}", Machine.level((db.connections ?: 0).toDouble() / (db.maxConnections ?: 1).coerceAtLeast(1), 0.8, 0.95))
                db.cacheHitPercent?.let { Signal(stringResource(R.string.from_memory), "%.2f %%".format(it), Level.Fine) }
            }
            AnimatedVisibility(open) { UnitActions(db.unit, actions) }
        }
    }
}

@Composable
internal fun Signal(name: String, value: String, level: Level) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    Text(value, style = MonoSmall, color = if (level >= Level.Warn) levelColor(level) else MaterialTheme.colorScheme.onSurface)
}

@Composable
internal fun Gauge(name: String, percent: Int?, value: String, detail: String, level: Level) {
    val color = if (level >= Level.Warn) levelColor(level) else MaterialTheme.colorScheme.primary
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 190.dp))
            Text(
                detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f),
            )
            Text(value, style = MonoBody, color = if (level >= Level.Warn) color else MaterialTheme.colorScheme.onSurface)
        }
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            Box(Modifier.fillMaxWidth((percent ?: 0).coerceIn(0, 100) / 100f).fillMaxHeight().clip(CircleShape).background(color))
        }
    }
}

/** A fine check is one line. Tens of organizations stay readable: only what is not fine is listed until opened. */
@Composable
private fun CheckGroup(check: CheckEntity, result: CheckResult?, running: Boolean, onEdit: () -> Unit) {
    val context = LocalContext.current
    var open by remember(check.id) { mutableStateOf(false) }
    val rows = result?.rows.orEmpty()
    val single = rows.size == 1 && rows[0].name == check.name
    val wrong = rows.filter { it.level >= Level.Unknown }
    val summary = when {
        result == null -> if (running) stringResource(R.string.reading) else stringResource(R.string.not_read_yet)
        single -> detailText(context, rows[0].detail)
        wrong.isEmpty() -> rows.filter { it.level == Level.Fine }.let { fine ->
            if (rows.size <= 8) rows.filter { it.detail.isNotBlank() }.take(2).joinToString(" · ") { it.detail }
            else pluralStringResource(R.plurals.rows_fine, fine.size, fine.size)
        }
        else -> pluralStringResource(R.plurals.rows_wrong, wrong.size, wrong.size, rows.size)
    }
    Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 11.dp).testTag("check:${check.name}")) {
        Row(Modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Dot(if (result == null) MaterialTheme.status.quiet else levelColor(result.worst.let { if (it == Level.Info) Level.Fine else it }), modifier = Modifier.padding(top = 7.dp))
            Column(Modifier.weight(1f)) {
                Text(check.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (summary.isNotBlank()) Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (open) 6 else 1, overflow = TextOverflow.Ellipsis)
            }
            if (running) CircularProgressIndicator(Modifier.padding(top = 4.dp).size(16.dp), strokeWidth = 2.dp)
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val shown = if (open) (if (single) emptyList() else rows.sortedByDescending { if (it.level >= Level.Unknown) it.level else Level.Fine }) else if (single) emptyList() else wrong
        if (shown.isNotEmpty()) Column(Modifier.padding(start = 33.dp, end = 14.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            shown.forEach { CheckLine(it) }
        }
        if (open) Row(Modifier.padding(start = 25.dp, end = 14.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onEdit) { Text(stringResource(R.string.edit)) }
            if (result != null) Text(
                stringResource(R.string.read_ago, duration(context, (SystemClock.elapsedRealtime() - result.at) / 1000)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CheckLine(row: CheckRow) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Dot(levelColor(row.level), 7.dp, Modifier.padding(top = 6.dp))
    Text(row.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.5f))
    Text(
        detailText(LocalContext.current, row.detail), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.5f),
        color = if (row.level >= Level.Unknown) levelColor(row.level) else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 5, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun WorkPanel(sessions: List<TmuxSession>, machine: Machine?, actions: MonitorActions) = Panel {
    val context = LocalContext.current
    sessions.forEachIndexed { i, s ->
        if (i > 0) Divider()
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.open_terminal)) { actions.openTerminal(s) }.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Outlined.Terminal, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Text("tmux  ${s.name}", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(pluralStringResource(R.plurals.windows, s.windows, s.windows), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    val claudes = machine?.claudes.orEmpty()
    if (claudes.isNotEmpty()) {
        var open by remember { mutableStateOf(false) }
        if (sessions.isNotEmpty()) Divider()
        Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 14.dp, vertical = 11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(pluralStringResource(R.plurals.agents, claudes.size, claudes.size), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Text(size(claudes.sumOf { it.memKb }), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AnimatedVisibility(open) {
                Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    claudes.sortedByDescending { it.cpu }.forEach {
                        ProcessLine("${it.pid}  ${it.user}", "${it.cpu.toInt()} %", size(it.memKb), duration(context, it.seconds))
                    }
                }
            }
        }
    }
}

@Composable
private fun ProcessPanel(m: Machine) = Panel {
    Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        ProcessLine(stringResource(R.string.process), stringResource(R.string.processor_short), stringResource(R.string.memory), null)
        m.processes.sortedByDescending { it.cpu }.take(8).forEach { ProcessLine(shortCommand(it.command), "%.0f %%".format(it.cpu), size(it.memKb), null) }
        if (m.ownOnly) Text(stringResource(R.string.own_processes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun ProcessLine(name: String, cpu: String, mem: String, time: String?) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    @Composable fun RowScope.cell(text: String, weight: Float) = Text(
        text, style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(weight),
        textAlign = androidx.compose.ui.text.style.TextAlign.End, maxLines = 1,
    )
    Text(name, style = MonoSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    cell(cpu, 0.28f)
    cell(mem, 0.34f)
    if (time != null) cell(time, 0.34f)
}

@Composable
private fun ServicePicker(chosen: List<String>, units: List<String>?, onDismiss: () -> Unit, onSave: (List<String>) -> Unit) {
    var picked by remember { mutableStateOf(chosen.toSet()) }
    var filter by remember { mutableStateOf("") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.services)) },
        text = {
            Column {
                PlainField(filter, { filter = it }, stringResource(R.string.search))
                if (units == null) CircularProgressIndicator(Modifier.padding(16.dp).size(22.dp))
                LazyColumn(Modifier.height(320.dp)) {
                    val typed = filter.trim().takeIf { it.isNotEmpty() && units?.contains(it) == false }
                    items((picked + units.orEmpty() + listOfNotNull(typed)).distinct().filter { it.contains(filter.trim(), ignoreCase = true) }) { unit ->
                        Row(
                            Modifier.fillMaxWidth().clickable { picked = if (unit in picked) picked - unit else picked + unit },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Checkbox(unit in picked, null, Modifier.padding(12.dp))
                            Text(unit, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { Button({ onDismiss(); onSave(picked.sorted()) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

fun duration(context: Context, seconds: Long): String = when {
    seconds < 60 -> context.getString(R.string.seconds, seconds.coerceAtLeast(0))
    seconds < 3600 -> context.getString(R.string.minutes, seconds / 60)
    seconds < 48 * 3600 -> context.getString(R.string.hours, seconds / 3600)
    else -> context.getString(R.string.days, seconds / 86400)
}
