package cz.netbite.sshpal.guide

import android.content.Context
import androidx.core.content.edit
import cz.netbite.sshpal.data.KeyVault
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.data.WorkspaceRepository
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.Connections
import cz.netbite.sshpal.term.ServerConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** A setup the person said yes to, as far as the phone knows. */
data class Run(val agent: Agent, val phase: Phase, val admin: String?, val asAgent: String, val user: String, val ownUser: Boolean, val sudo: Boolean) {
    /** The administrator's part, the agent's part, and what to ask of it first. */
    enum class Phase { Admin, Agent, Jobs }

    val script: String get() = if (phase == Phase.Admin) admin!! else asAgent
    val line: String get() = Setup.line(script, sudo && phase == Phase.Admin)

    fun write() = JSONObject().put("agent", agent.name).put("phase", phase.name).put("admin", admin).put("asAgent", asAgent).put("user", user).put("own", ownUser).put("sudo", sudo).toString()

    companion object {
        fun read(text: String): Run? = runCatching {
            JSONObject(text).run {
                Run(Agent.valueOf(getString("agent")), Phase.valueOf(getString("phase")), if (isNull("admin")) null else getString("admin"), getString("asAgent"), getString("user"), getBoolean("own"), getBoolean("sudo"))
            }
        }.getOrNull()
    }
}

/** What the panel under a terminal needs to know. */
data class SetupState(
    val run: Run? = null,
    val progress: Progress? = null,
    val signIn: SignIn? = null,
    /** A server saved a moment ago with neither sessions nor agents: offer to put one there. */
    val offer: Boolean = false,
    /** The phone could not even begin; in the server's words. */
    val trouble: String? = null,
)

/**
 * Runs [line] as the user who signed in. The open tmux may be another user's: what is typed there runs as him, and he
 * reads it, so then it gets a session in the own tmux.
 */
fun ServerConnection.runAsMyself(line: String) =
    if (place == null) newWindow("", line, run = true, place = null) else newSession("vpsbuddy-${System.currentTimeMillis() / 1000 % 100_000}", "", line, run = true, place = null)

/** Puts agents on servers. The work goes on there by itself; the phone only starts it and looks how far it is. */
class Setups(context: Context, private val repository: WorkspaceRepository, private val connections: Connections) {
    private val prefs = context.getSharedPreferences("setups", Context.MODE_PRIVATE)
    private val states = HashMap<Long, MutableStateFlow<SetupState>>()
    private val looks = HashMap<Long, ServerLook>()
    private val step = Mutex()

    private fun flow(id: Long) = states.getOrPut(id) { MutableStateFlow(SetupState(prefs.getString("run:$id", null)?.let(Run::read))) }
    fun state(serverId: Long): StateFlow<SetupState> = flow(serverId).asStateFlow()

    // --- looking ------------------------------------------------------------------------------------

    /** Only servers added from now on are ever offered anything: the others have a history. */
    fun added(serverId: Long) = prefs.edit { putBoolean("offer:$serverId", true) }

    fun dismiss(serverId: Long) {
        prefs.edit { remove("offer:$serverId"); remove("run:$serverId") }
        flow(serverId).value = SetupState()
    }

    fun forget(serverId: Long) {
        dismiss(serverId)
        prefs.edit { remove("admin:$serverId") }
    }

    /** With the server its spare key goes too, if a setup never came to use it. */
    suspend fun forgetKeys(serverId: Long) = withContext(Dispatchers.IO) { runCatching { repository.keys.clear(KeyVault.spareOf(serverId)) } }

    fun seen(serverId: Long): ServerLook? = looks[serverId]

    /** Reads; null without a connection. */
    suspend fun look(serverId: Long): ServerLook? =
        connections.get(serverId).exec(ServerLook.script())?.let { ServerLook.read(it.output) }?.also { looks[serverId] = it }

    /** Once after the first sign-in to a new server, and never again after an answer. */
    suspend fun mayOffer(serverId: Long) {
        if (!prefs.getBoolean("offer:$serverId", false) || flow(serverId).value.run != null) return
        val look = look(serverId) ?: return
        if (look.fresh && look.canSetUp) flow(serverId).update { it.copy(offer = true) } else prefs.edit { remove("offer:$serverId") }
    }

    // --- setting up -----------------------------------------------------------------------------------

    /** The key that will open the agent's own user: the server's own, or a new one when it is entered with a password. */
    suspend fun publicLine(serverId: Long): String = withContext(Dispatchers.IO) {
        repository.keys.loadPublicKey(serverId)?.takeIf { it.isNotBlank() && repository.keys.hasKey(serverId) } ?: repository.keys.keep(KeyVault.spareOf(serverId))
    }

    /** After the person's yes. True when the first window runs. */
    suspend fun begin(serverId: Long, setup: Setup, look: ServerLook): Boolean = step.withLock {
        prefs.edit { remove("offer:$serverId") }
        launch(serverId, Run(setup.agent, if (setup.admin != null) Run.Phase.Admin else Run.Phase.Agent, setup.admin, setup.asAgent, setup.user, setup.ownUser, look.admin == Admin.Sudo))
    }

    /** The same lines again, in a window of their own. */
    suspend fun again(serverId: Long): Boolean = step.withLock { flow(serverId).value.run?.let { launch(serverId, it) } ?: false }

    private suspend fun launch(serverId: Long, run: Run): Boolean {
        val connection = connections.get(serverId)
        keep(serverId, run)
        val said = connection.exec(Setup.bring(run.script))
        if (said == null || "brought" !in said.output.lines()) {
            flow(serverId).update { it.copy(trouble = AuthorizedKeys.words(said?.output.orEmpty())) }
            return false
        }
        // What an earlier run said must not be read as this one's word.
        connection.exec("rm -f \"\$HOME/${Setup.FOLDER}/${Setup.fileOf(run.script)}.state\"")
        connection.runAsMyself(run.line)
        return true
    }

    private fun keep(serverId: Long, run: Run) {
        prefs.edit { putString("run:$serverId", run.write()) }
        flow(serverId).value = SetupState(run)
    }

    /**
     * Asks the server how far it is. Called while the terminal shows, never in the background.
     * @return the server to go on with, when that is another entry than this one
     */
    suspend fun check(serverId: Long): Long? {
        val connection = connections.get(serverId)
        val state = flow(serverId)
        val run = state.value.run?.takeIf { it.phase != Run.Phase.Jobs } ?: return null
        val progress = Progress.read(connection.exec(Setup.ask(run.script))?.output ?: return null)
        if (state.value.run != run) return null
        if (progress?.done == true) return step.withLock { if (flow(serverId).value.run == run) advance(serverId, run) else null }
        val signIn = if (progress?.step == SetupStep.SignIn && progress.stop == null) connection.history()?.let { SignIn.read(run.agent, it, connection.emulator.dimensions.columns) } else null
        state.update { it.copy(progress = progress, signIn = signIn) }
        return null
    }

    private suspend fun advance(serverId: Long, run: Run): Long? {
        if (run.phase == Run.Phase.Agent) {
            keep(serverId, run.copy(phase = Run.Phase.Jobs))
            repository.byId(serverId)?.let { repository.dao.update(it.copy(startCommand = "~/" + run.agent.path)) }
            return null
        }
        val next = run.copy(phase = Run.Phase.Agent)
        val target = if (run.ownUser) try {
            agentsEntry(serverId, run) ?: return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The phone's keystore can refuse to open the vault, for example after its lock was reset.
            flow(serverId).update { it.copy(trouble = e.message.orEmpty()) }
            return null
        } else serverId
        // Without tmux until now, the connection holds a plain shell; the next one finds it.
        if (target == serverId && !connections.get(serverId).hasTmux.value) connections.disconnect(serverId)
        connections.open(target)
        val there = withTimeoutOrNull(45_000) { connections.get(target).state.first { it.hasLink || it is ConnState.Failed } }
        if (there?.hasLink != true) {
            // The panel under that terminal goes on from here once it is reached.
            keep(target, next)
        } else launch(target, next)
        if (target != serverId) {
            prefs.edit { remove("run:$serverId") }
            flow(serverId).value = SetupState()
        }
        return target.takeIf { it != serverId }
    }

    /** The agent's user gets an entry of its own with the same key; the administrator's stays and says what it is. */
    private suspend fun agentsEntry(adminId: Long, run: Run): Long? {
        val admin = repository.byId(adminId) ?: return null
        val known = repository.observeAll().first().firstOrNull { it.host == admin.host && it.port == admin.port && it.username == run.user }
        val id = known?.id ?: repository.save(
            WorkspaceEntity(name = admin.name, host = admin.host, port = admin.port, username = run.user, defaultCwd = "", knownHostKeyFingerprint = admin.knownHostKeyFingerprint, startCommand = "~/" + run.agent.path),
        )
        withContext(Dispatchers.IO) {
            // The one whose line was put there: the server's own, or the spare one when there was none.
            fun put(slot: Long) = repository.keys.loadPublicKey(slot)?.split(' ')?.getOrNull(1)?.let { it in run.admin.orEmpty() } == true
            if (put(adminId)) repository.keys.copy(adminId, id) else if (!put(id)) repository.keys.move(KeyVault.spareOf(adminId), id)
        }
        if (known == null && !admin.name.endsWith(ADMINISTRATOR)) repository.dao.update(admin.copy(name = admin.name + ADMINISTRATOR))
        prefs.edit { putLong("admin:$id", adminId) }
        return id
    }

    /**
     * The entry that signs in as administrator to the server of this one; null when the app did not make it, or when one
     * of the two leads to another machine by now: what one server's agent asks for must never run on another.
     */
    suspend fun administratorOf(serverId: Long): Long? {
        val admin = repository.byId(prefs.getLong("admin:$serverId", 0)) ?: return null
        val agents = repository.byId(serverId) ?: return null
        return admin.id.takeIf { admin.host.equals(agents.host, ignoreCase = true) && admin.port == agents.port }
    }

    /** The agents' entries that need this one for everything an administrator does. */
    suspend fun administeredBy(serverId: Long): List<WorkspaceEntity> = repository.observeAll().first().filter { administratorOf(it.id) == serverId }

    // --- signing in -------------------------------------------------------------------------------------

    /** Types the code where the agent waits for it, and nowhere else: false when it waits no more. */
    suspend fun giveCode(serverId: Long, code: String): Boolean {
        val connection: ServerConnection = connections.get(serverId)
        val run = flow(serverId).value.run ?: return false
        val now = Progress.read(connection.exec(Setup.ask(run.script))?.output ?: return false)
        if (now?.step != SetupStep.SignIn || now.stop != null || SignIn.heading(run.agent) !in connection.history().orEmpty()) return false
        connection.paste(code)
        delay(200)
        connection.send("\r".toByteArray())
        return true
    }

    private companion object {
        const val ADMINISTRATOR = " (administrator)"
    }
}
