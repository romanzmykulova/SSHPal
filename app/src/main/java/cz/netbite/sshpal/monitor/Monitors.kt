package cz.netbite.sshpal.monitor

import android.os.SystemClock
import cz.netbite.sshpal.Settings
import cz.netbite.sshpal.data.CheckEntity
import cz.netbite.sshpal.data.WorkspaceRepository
import cz.netbite.sshpal.term.Connections
import cz.netbite.sshpal.term.TmuxSession
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CheckResult(val rows: List<Row>, val at: Long) {
    val worst: Level get() = rows.maxOfOrNull { it.level } ?: Level.Unknown
}

data class MonitorState(
    val machine: Machine? = null,
    val unsupported: Boolean = false,
    val sessions: List<TmuxSession> = emptyList(),
    val results: Map<Long, CheckResult> = emptyMap(),
    val running: Set<Long> = emptySet(),
    val readAt: Long = 0,
    /** Every reading while the monitor was open, oldest first. */
    val history: List<Sample> = emptyList(),
    /** Null until read. */
    val containers: Containers? = null,
    /** What each container used, while their section was on the screen. */
    val usage: List<UsageSample> = emptyList(),
    /** Services that probably matter here and nobody has decided about yet; their state stands in [machine]. */
    val suggested: List<Found> = emptyList(),
)

/** Last known readings per server; they stay when the screen closes and are refreshed only while it is open. */
class Monitors(
    private val repository: WorkspaceRepository,
    private val connections: Connections,
    private val settings: Settings,
) {
    private val all = HashMap<Long, Monitor>()
    fun get(serverId: Long): Monitor = all.getOrPut(serverId) { Monitor(serverId, repository, connections, settings) }
}

class Monitor(
    private val serverId: Long,
    private val repository: WorkspaceRepository,
    private val connections: Connections,
    private val settings: Settings,
) {
    private val _state = MutableStateFlow(MonitorState())
    val state: StateFlow<MonitorState> = _state.asStateFlow()

    private var found: List<Found> = emptyList()
    private var foundAt: Long? = null

    /** Asked when the monitor opens; services are not installed every minute. */
    private suspend fun findServices() {
        if (foundAt?.let { SystemClock.elapsedRealtime() - it < FIND_EVERY } == true) return
        found = connections.get(serverId).exec(Services.script(), FIND_TIMEOUT)?.takeIf { !it.timedOut }?.let { Services.parse(it.output) } ?: return
        foundAt = SystemClock.elapsedRealtime()
        readMachine()
    }

    private fun undecided(chosen: List<String>): List<Found> {
        val left = settings.leftOut(serverId)
        return found.filter { f -> chosen.none { c -> f.names.any { Services.same(it, c) } } && f.unit !in left }
    }

    /** The person watches [units] from now on and leaves the others alone: what was taken off the list is not suggested again. */
    suspend fun choose(units: List<String>) {
        val before = repository.byId(serverId)?.serviceList ?: return
        settings.leaveOut(serverId, settings.leftOut(serverId) + (before - units.toSet()) - units.toSet())
        repository.dao.setServices(serverId, units.joinToString(" "))
        _state.update { it.copy(suggested = undecided(units)) }
        readMachine()
    }

    suspend fun watchToo(units: List<String>) = choose((repository.byId(serverId)?.serviceList.orEmpty() + units).distinct())

    /** Gone at once, together with what it complained about. */
    fun leaveOut(unit: String) {
        settings.leaveOut(serverId, settings.leftOut(serverId) + unit)
        _state.update { s -> s.copy(suggested = s.suggested.filter { it.unit != unit }, machine = s.machine?.let { m -> m.copy(services = m.services.filter { it.unit != unit }) }) }
    }

    /** Runs until cancelled; call it only from a visible screen. */
    suspend fun watch() = coroutineScope {
        val connection = connections.get(serverId)
        launch {
            while (true) {
                connection.state.first { it.hasLink }
                readContainers()
                delay(CONTAINERS_EVERY)
            }
        }
        launch {
            connection.state.first { it.hasLink }
            findServices()
        }
        while (true) {
            connection.state.first { it.hasLink }
            readMachine()
            // Beside the reading of the machine, which must not wait for a slow check.
            launch { runChecks(force = false) }
            // The processor's share needs a second reading soon.
            delay(if (_state.value.machine?.cpuPercent == null) 1_500 else EVERY)
        }
    }

    /** One reading, with only the checks whose time has come. */
    suspend fun once() {
        readMachine()
        readContainers()
        runChecks(force = false)
    }

    suspend fun refresh() {
        readMachine()
        readContainers()
        runChecks(force = true)
    }

    private suspend fun readMachine() {
        val connection = connections.get(serverId)
        val chosen = repository.byId(serverId)?.serviceList ?: return
        val asked = undecided(chosen)
        val result = connection.exec(Machine.script(chosen + asked.map { it.unit })) ?: return
        val reading = Machine.parse(result.output)
        val sessions = connection.sessions().first
        _state.update { old ->
            if (reading == null) old.copy(unsupported = result.output.contains("## unsupported"), sessions = sessions)
            else {
                val now = SystemClock.elapsedRealtime()
                // An average over a long pause is not what happens now.
                val before = old.machine?.takeIf { now - old.readAt <= History.PAUSE }
                val machine = before?.let { Machine.compare(it, reading, (now - old.readAt) / 1000.0) } ?: reading
                old.copy(
                    machine = machine, unsupported = false, sessions = sessions, readAt = now,
                    suggested = asked.filter { it.unit !in settings.leftOut(serverId) },
                    history = History.add(old.history, machine, System.currentTimeMillis(), now),
                )
            }
        }
    }

    private suspend fun readContainers() {
        val result = connections.get(serverId).exec(ContainerReader.STATES, CONTAINERS_TIMEOUT) ?: return
        val read = ContainerReader.parse(result.output) ?: return
        _state.update { it.copy(containers = read) }
    }

    /** Runs until cancelled, only while the containers are on the screen: the engine takes seconds and some work to answer. */
    suspend fun watchUsage() {
        val connection = connections.get(serverId)
        while (true) {
            connection.state.first { it.hasLink }
            val known = state.first { s -> s.containers?.all?.any { it.running } == true }.containers!!
            val began = SystemClock.elapsedRealtime()
            val used = connection.exec(ContainerReader.USAGE, CONTAINERS_TIMEOUT)?.let { ContainerReader.parseUsage(it.output, known.cores) }.orEmpty()
            val now = SystemClock.elapsedRealtime()
            if (used.isNotEmpty()) _state.update { s ->
                val names = s.containers?.all.orEmpty().associate { it.short to it.name }
                s.copy(usage = s.usage.takeLast(History.KEPT - 1) + UsageSample(System.currentTimeMillis(), now, names, used))
            }
            // A server that needs long for the answer is asked less often.
            delay(((now - began) * 2).coerceIn(EVERY, 20_000))
        }
    }

    /** The last lines a container wrote; null when the server did not answer. They are not kept. */
    suspend fun containerLog(container: Container): String? =
        connections.get(serverId).exec(ContainerReader.log(container))?.takeIf { !it.timedOut }?.let { ContainerReader.cleanLog(it.output) }

    suspend fun runChecks(force: Boolean) = coroutineScope {
        val checks = repository.dao.observeChecks(serverId).first()
        val now = SystemClock.elapsedRealtime()
        val due = checks.filter { c ->
            val result = _state.value.results[c.id]
            c.id !in _state.value.running && (force || result == null || now - result.at >= c.everySeconds * 1000L)
        }
        _state.update { s -> s.copy(results = s.results.filterKeys { id -> checks.any { it.id == id } }) }
        due.map { async { run(it) } }.awaitAll()
        Unit
    }

    /** An edited check must not keep the answer of its old command. */
    fun forget(checkId: Long) = _state.update { it.copy(results = it.results - checkId) }

    private suspend fun run(check: CheckEntity) {
        _state.update { it.copy(running = it.running + check.id) }
        try {
            val result = connections.get(serverId).exec(check.command, CHECK_TIMEOUT) ?: return
            val rows = Checks.read(check, result)
            _state.update { it.copy(results = it.results + (check.id to CheckResult(rows, SystemClock.elapsedRealtime()))) }
        } finally {
            _state.update { it.copy(running = it.running - check.id) }
        }
    }

    private companion object {
        const val EVERY = 5_000L
        const val FIND_EVERY = 10 * 60_000L
        const val FIND_TIMEOUT = 25_000L
        const val CONTAINERS_EVERY = 15_000L
        const val CONTAINERS_TIMEOUT = 45_000L
        const val CHECK_TIMEOUT = 45_000L
    }
}
