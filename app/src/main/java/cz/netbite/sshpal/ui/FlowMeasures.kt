package cz.netbite.sshpal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.monitor.Flow
import cz.netbite.sshpal.monitor.Level
import cz.netbite.sshpal.monitor.Machine
import cz.netbite.sshpal.monitor.Sample
import cz.netbite.sshpal.monitor.amount
import cz.netbite.sshpal.monitor.hottest
import cz.netbite.sshpal.monitor.total
import cz.netbite.sshpal.ui.theme.MonoBody

/** Disk activity, network and temperature under the gauges; what a machine does not have has no row. */
@Composable
internal fun FlowMeasures(m: Machine, history: List<Sample>) {
    m.diskActivity.total()?.let { all ->
        Measure("disk-activity", {
            Speeds(stringResource(R.string.disk_activity), all, "R", "W", R.string.read_and_written)
        }) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                FlowCharts(history, { it.diskActivity }, stringResource(R.string.read), stringResource(R.string.written), stringResource(R.string.by_disk_then))
                FlowList(stringResource(R.string.disks), m.diskActivity, all, "R", "W", R.string.read_and_written)
            }
        }
    }
    m.network.total()?.let { all ->
        Measure("network", {
            Speeds(stringResource(R.string.network), all, "↓", "↑", R.string.received_and_sent)
        }) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                FlowCharts(history, { it.network }, stringResource(R.string.received), stringResource(R.string.sent), stringResource(R.string.by_interface_then))
                FlowList(stringResource(R.string.interfaces), m.network, all, "↓", "↑", R.string.received_and_sent)
            }
        }
    }
    m.hottest?.let { hot ->
        Measure("temperature", {
            Figure(stringResource(R.string.temperature), hot.name, "%.0f °C".format(hot.celsius), hot.level)
        }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HistoryChart(history, { it.heat }, stringResource(if (m.ownOnly) R.string.busiest_then_own else R.string.busiest_then), { s -> s.busiest.map { it.name to "%.1f %%".format(it.amount) } }, scale = Scale.Degrees)
                if (m.sensors.size > 1) {
                    Small(stringResource(R.string.all_sensors))
                    m.sensors.forEach { Signal(it.name, "%.0f °C".format(it.celsius), it.level) }
                }
            }
        }
    }
}

@Composable
private fun perSecond(rate: Double?) = rate?.let { stringResource(R.string.per_second, amount(it)) } ?: "…"

private fun perSecondScale() = Scale.amounts { amount(it) + "/s" }

@Composable
private fun Small(text: String) = Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** A gauge without its bar: there is no full to compare with. */
@Composable
private fun Figure(name: String, detail: String, value: String, level: Level) = Column {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MonoBody, color = if (level >= Level.Warn) levelColor(level) else MaterialTheme.colorScheme.onSurface)
    }
    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Speeds(name: String, flow: Flow, into: String, out: String, spoken: Int) {
    val a = perSecond(flow.inRate)
    val b = perSecond(flow.outRate)
    val said = stringResource(spoken, a, b)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, style = MaterialTheme.typography.bodyMedium)
        FlowRow(Modifier.clearAndSetSemantics { contentDescription = said }, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("$into $a", style = MonoBody)
            Text("$out $b", style = MonoBody)
        }
    }
}

/** Two charts, each with its own axis: a server often sends a hundred times what it receives. */
@Composable
private fun FlowCharts(history: List<Sample>, flows: (Sample) -> List<Flow>, into: String, out: String, behind: String) {
    val several = history.lastOrNull()?.let { flows(it).size > 1 } == true
    for ((title, rate) in listOf<Pair<String, (Flow) -> Double?>>(into to { it.inRate }, out to { it.outRate })) Column {
        Small(title)
        HistoryChart(
            history, { s -> flows(s).total()?.let(rate) }, if (several) behind else null,
            { s -> flows(s).sortedByDescending { rate(it) ?: 0.0 }.take(3).map { it.name to amount(rate(it) ?: 0.0) + "/s" } }, scale = perSecondScale(),
        )
    }
}

@Composable
private fun FlowList(title: String, flows: List<Flow>, all: Flow, into: String, out: String, spoken: Int) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (flows.size > 1) {
        Small(title)
        flows.sortedByDescending { it.counts }.forEach { Speeds(it.name, it, into, out, spoken) }
        val stacked = flows.filter { !it.counts }
        if (stacked.isNotEmpty()) Text(stringResource(R.string.not_counted, stacked.joinToString { it.name }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Small(stringResource(R.string.since_start))
    Text(stringResource(spoken, amount(all.inBytes.toDouble()), amount(all.outBytes.toDouble())), style = MaterialTheme.typography.bodyMedium)
}
