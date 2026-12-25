package cz.netbite.sshpal.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.monitor.Container
import cz.netbite.sshpal.monitor.Containers
import cz.netbite.sshpal.monitor.Health
import cz.netbite.sshpal.monitor.History
import cz.netbite.sshpal.monitor.Level
import cz.netbite.sshpal.monitor.Machine
import cz.netbite.sshpal.monitor.MonitorState
import cz.netbite.sshpal.monitor.Refusal
import cz.netbite.sshpal.monitor.Usage
import cz.netbite.sshpal.monitor.UsageSample
import cz.netbite.sshpal.monitor.amount
import cz.netbite.sshpal.monitor.short
import cz.netbite.sshpal.ui.theme.MonoSmall
import cz.netbite.sshpal.ui.theme.status
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private const val KEY = "containers"

/** Lets the engine be asked for processor and memory only while its section can be seen. */
@Composable
internal fun WhileContainersShow(list: LazyListState, actions: MonitorActions) {
    val current by rememberUpdatedState(actions)
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.any { (it.key as? String)?.startsWith(KEY) == true } }
            .distinctUntilChanged().collectLatest { if (it) current.watchUsage() }
    }
}

internal fun LazyListScope.containerSection(state: MonitorState, actions: MonitorActions) {
    // Not before the machine: alone at the top the section would be seen, and the engine asked, for nothing.
    val containers = state.containers?.takeIf { it.engines.isNotEmpty() && (state.machine != null || state.unsupported) } ?: return
    item(KEY) { SectionTitle(stringResource(R.string.containers), Modifier.testTag(KEY)) }
    val notes = containers.refused.isNotEmpty() || containers.all.isEmpty()
    if (notes) item("$KEY-notes") { Notes(containers) }
    if (containers.all.isEmpty()) return
    // Old numbers would pass for those of now.
    val usage = state.usage.lastOrNull()?.takeIf { android.os.SystemClock.elapsedRealtime() - it.at < 2 * History.PAUSE }
    if (containers.all.count { it.running } > 1) item("$KEY-all") { AllContainers(usage, state.usage, state.machine) }
    val projects = containers.all.groupBy { it.project }.toSortedMap(compareBy<String> { it.isEmpty() }.thenBy { it.lowercase() }.thenBy { it })
    projects.forEach { (project, all) ->
        item("$KEY:$project") {
            Column(Modifier.padding(top = 8.dp)) {
                if (projects.size > 1 || project.isNotEmpty()) Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
                    Text(project.ifEmpty { stringResource(R.string.without_project) }, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.of_running, all.count { it.state == "running" }, all.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Panel { all.forEachIndexed { i, c -> if (i > 0) Divider(); androidx.compose.runtime.key(c.id) { ContainerRow(c, usage?.used?.get(c.short), state.usage, actions) } } }
            }
        }
    }
}

@Composable
private fun Notes(containers: Containers) = Column(Modifier.padding(start = 4.dp, bottom = 4.dp)) {
    val lines = containers.refused.map { (engine, why) ->
        stringResource(
            when (why) {
                Refusal.NotAllowed -> R.string.engine_not_allowed
                Refusal.NotRunning -> R.string.engine_not_running
                Refusal.NoAnswer -> R.string.engine_no_answer
            }, engine.replaceFirstChar { it.uppercase() },
        )
    }.ifEmpty { listOfNotNull(stringResource(R.string.no_containers), if ("podman" in containers.engines) stringResource(R.string.podman_own_only) else null) }
    lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

private fun percent(v: Double?) = v?.let { "%.1f %%".format(it) } ?: "…"

private val Shares = Scale({ "%.1f %%".format(it) }, { all -> listOf(10.0, 20.0, 50.0, 100.0).first { it >= minOf(all.max(), 100.0) }.let { listOf(0.0, it / 2, it) } }, { "%.0f".format(it) })
private val Memory = Scale.amounts(::amount)

@Composable
private fun AllContainers(now: UsageSample?, history: List<UsageSample>, machine: Machine?) = Panel {
    val cpu = now?.used?.values?.sumOf { it.cpu }
    val memory = now?.used?.values?.sumOf { it.memory }
    Column(Modifier.padding(vertical = 6.dp)) {
        Measure("containers-cpu", { Gauge(stringResource(R.string.processor), cpu?.toInt(), percent(cpu), stringResource(R.string.all_together), Level.Fine) }) {
            HistoryChart(history, { s -> s.used.values.sumOf { it.cpu } }, stringResource(R.string.busiest_then), { s -> s.busiest().map { it.first to percent(it.second) } }, scale = Shares)
        }
        val whole = machine?.memTotalKb?.times(1024.0)?.takeIf { it > 0 }
        Measure("containers-memory", { Gauge(stringResource(R.string.memory), if (memory != null && whole != null) (memory * 100 / whole).toInt() else null, memory?.let(::amount) ?: "…", stringResource(R.string.all_together), Level.Fine) }) {
            HistoryChart(history, { s -> s.used.values.sumOf { it.memory } }, stringResource(R.string.largest_then), { s -> s.largest().map { it.first to amount(it.second) } }, scale = Memory)
        }
    }
}

@Composable
private fun stateOf(c: Container): String = when (c.state) {
    "running" -> stringResource(
        when (c.health) {
            Health.Bad -> R.string.state_unhealthy
            Health.Starting -> R.string.state_starting
            Health.Good -> R.string.state_healthy
            Health.None -> R.string.state_running
        },
    )
    "restarting" -> stringResource(R.string.state_restarting)
    "paused" -> stringResource(R.string.state_paused)
    "created", "configured", "initialized" -> stringResource(R.string.state_created)
    "dead" -> stringResource(R.string.state_dead)
    "exited" -> when {
        c.outOfMemory -> stringResource(R.string.state_stopped_memory)
        // How a program ends when it is told to: no error.
        c.exitCode == 0 || c.exitCode == 137 || c.exitCode == 143 -> stringResource(R.string.state_stopped)
        else -> stringResource(R.string.state_stopped_code, c.exitCode)
    }
    else -> c.state
}

@Composable
private fun ContainerRow(c: Container, usage: Usage?, history: List<UsageSample>, actions: MonitorActions) {
    var open by rememberSaveable(c.id) { mutableStateOf(false) }
    val state = stateOf(c)
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.testTag("container:${c.name}").padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Dot(
                when {
                    c.level >= Level.Warn -> levelColor(c.level)
                    c.state == "running" -> MaterialTheme.status.fine
                    c.state == "restarting" || c.state == "paused" -> MaterialTheme.status.warn
                    else -> MaterialTheme.status.quiet
                }, modifier = Modifier.padding(top = 7.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(c.name, style = MaterialTheme.typography.bodyLarge, maxLines = if (open) 4 else 1, overflow = TextOverflow.Ellipsis)
                Text(
                    c.seconds?.let { stringResource(R.string.state_for, state, duration(LocalContext.current, it)) } ?: state,
                    style = MaterialTheme.typography.bodyMedium, color = if (c.level >= Level.Warn) levelColor(c.level) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (c.state == "running") Column(horizontalAlignment = Alignment.End) {
                Text(percent(usage?.cpu), style = MonoSmall)
                Text(usage?.memory?.let(::amount) ?: "…", style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(open) { ContainerDetail(c, usage, history, actions) }
    }
}

@Composable
private fun ContainerDetail(c: Container, usage: Usage?, history: List<UsageSample>, actions: MonitorActions) = Column(Modifier.padding(bottom = 10.dp)) {
    if (c.running) {
        Measure("cpu ${c.id}", { Gauge(stringResource(R.string.processor), usage?.cpu?.toInt(), percent(usage?.cpu), "", Level.Fine) }) {
            HistoryChart(history, { it.used[c.short]?.cpu }, null, { emptyList() }, scale = Shares)
        }
        Measure("memory ${c.id}", {
            Gauge(stringResource(R.string.memory), usage?.limit?.let { (usage.memory * 100 / it).toInt() }, usage?.memory?.let(::amount) ?: "…", usage?.limit?.let { stringResource(R.string.amount_of, amount(it)) }.orEmpty(), Level.Fine)
        }) { HistoryChart(history, { it.used[c.short]?.memory }, null, { emptyList() }, scale = Memory) }
    }
    Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Fact(stringResource(R.string.image), c.image)
        if (c.ports.isNotEmpty()) Fact(stringResource(R.string.ports), c.ports.replace(", ", "\n"))
        if (c.restarts > 0) Fact(stringResource(R.string.restarted_times), "${c.restarts}")
    }
    ContainerActions(c, actions)
    LastLines(c, actions)
}

@Composable
private fun Fact(name: String, value: String) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(name, Modifier.weight(0.3f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    SelectionContainer(Modifier.weight(0.7f)) { Text(value, style = MonoSmall) }
}

/** Typed into the terminal and not run. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ContainerActions(c: Container, actions: MonitorActions) = FlowRow(Modifier.padding(start = 2.dp)) {
    @Composable fun act(text: Int, command: String) = TextButton({ actions.type(command) }) { Text(stringResource(text)) }
    if (c.running) {
        act(R.string.container_restart, c.command("restart"))
        act(R.string.container_stop, c.command("stop"))
    } else act(R.string.container_start, c.command("start"))
    act(R.string.container_follow, c.command("logs --tail 100 -f"))
    // Every image with a shell at all has this one.
    if (c.state == "running") act(R.string.container_shell, c.command("exec -it") + " sh")
}

@Composable
private fun LastLines(c: Container, actions: MonitorActions) {
    val scope = rememberCoroutineScope()
    var reading by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            { scope.launch { reading = true; try { text = actions.containerLog(c) } finally { reading = false; asked = true } } },
            Modifier.padding(start = 2.dp).testTag("container-log"), enabled = !reading,
        ) { Text(stringResource(if (asked) R.string.container_log_again else R.string.container_log)) }
        if (reading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
    }
    if (asked) {
        val shown = text
        if (shown.isNullOrEmpty()) Text(
            stringResource(if (shown == null) R.string.container_log_failed else R.string.container_log_empty),
            Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        ) else Surface(Modifier.fillMaxWidth().padding(horizontal = 14.dp), Rounded, MaterialTheme.colorScheme.surfaceContainerLowest) {
            SelectionContainer { Text(shown, Modifier.horizontalScroll(rememberScrollState()).padding(10.dp).testTag("log-lines"), style = MonoSmall, softWrap = false) }
        }
    }
}
