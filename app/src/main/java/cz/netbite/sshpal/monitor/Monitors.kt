package cz.netbite.sshpal.monitor

import android.os.SystemClock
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
)

/** Last known readings per server; they stay when the screen closes and are refreshed only while it is open. */
class Monitors(
    private val repository: WorkspaceRepository,
    private val connections: Connections,
) {
    private val all = HashMap<Long, Monitor>()
    fun get(serverId: Long): Monitor = all.getOrPut(serverId) { Monitor(serverId, repository, connections) }
}

class Monitor(
    private val serverId: Long,
    private val repository: WorkspaceRepository,
    private val connections: Connections,
) {
    private val _state = MutableStateFlow(MonitorState())
    val state: StateFlow<MonitorState> = _state.asStateFlow()

    /** Runs until cancelled; call it only from a visible screen. */
    suspend fun watch() = coroutineScope {
        val connection = connections.get(serverId)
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
        runChecks(force = false)
    }

    suspend fun refresh() {
        readMachine()
        runChecks(force = true)
    }

    private suspend fun readMachine() {
        val connection = connections.get(serverId)
        val services = repository.byId(serverId)?.serviceList ?: return
        val result = connection.exec(Machine.script(services)) ?: return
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
                    history = History.add(old.history, machine, System.currentTimeMillis(), now),
                )
            }
        }
    }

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
        const val CHECK_TIMEOUT = 45_000L
    }
}
