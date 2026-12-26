package cz.netbite.sshpal.guide

import android.content.Context
import androidx.core.content.edit
import cz.netbite.sshpal.data.KeyVault
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.data.WorkspaceRepository
import cz.netbite.sshpal.ssh.SshConnector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An address as people copy it: `ssh root@203.0.113.7 -p 2222`, `root@host:2222` or just the host. */
data class Typed(val host: String, val user: String?, val port: Int) {
    companion object {
        fun read(text: String): Typed {
            var rest = text.trim().removePrefix("ssh://").removePrefix("ssh ").trim()
            var port = 22
            Regex("\\s+-p\\s*(\\d{1,5})\\b").find(rest)?.let { port = number(it.groupValues[1]); rest = rest.removeRange(it.range) }
            rest = rest.trim().substringBefore(' ').trimEnd('/')
            val user = rest.substringBeforeLast('@', "").ifEmpty { null }
            rest = rest.substringAfterLast('@')
            val v6 = Regex("\\[([0-9A-Fa-f:.]+)](?::(\\d{1,5}))?").matchEntire(rest)
            if (v6 != null) {
                rest = v6.groupValues[1]
                v6.groupValues[2].takeIf { it.isNotEmpty() }?.let { port = number(it) }
            } else if (rest.count { it == ':' } == 1) {
                rest.substringAfter(':').toIntOrNull()?.let { port = number("$it") }
                rest = rest.substringBefore(':')
            }
            return Typed(rest, user, port)
        }

        private fun number(text: String) = text.toInt().coerceIn(1, 65535)
    }
}

/** A question of the server or about it; the visit waits for the answer. */
sealed interface Asked {
    data class Trust(val fingerprint: String) : Asked
    data class Secret(val question: String, val visible: Boolean) : Asked
}

data class VisitState(
    val address: String = "",
    val user: String = "root",
    /** The key goes there now, with a password; false: it was given to the provider before. */
    val withPassword: Boolean = false,
    val step: VisitStep? = null,
    val asked: Asked? = null,
    val result: VisitResult? = null,
    /** The saved server, once everything worked. */
    val done: Long? = null,
)

/** The way of a beginner to a first server. Lives with the app: the lock and other apps may come in between. */
class Guide(context: Context, private val repository: WorkspaceRepository, private val scope: CoroutineScope, private val connector: SshConnector = SshConnector()) {
    private val prefs = context.getSharedPreferences("guide", Context.MODE_PRIVATE)
    private val _visit = MutableStateFlow(VisitState(address = prefs.getString("address", "").orEmpty(), user = prefs.getString("user", "root").orEmpty()))
    val visit: StateFlow<VisitState> = _visit.asStateFlow()

    private var job: Job? = null
    private var trust: CompletableDeferred<Boolean>? = null
    private var secret: CompletableDeferred<String?>? = null
    private var first: FirstVisit? = null

    var provider: String?
        get() = prefs.getString("provider", null)
        set(value) = prefs.edit { putString("provider", value) }

    /** The key that waits for a server; made on the first call and the same one until a server took it. */
    suspend fun waitingKey(): String = withContext(Dispatchers.IO) { repository.keys.keep(KeyVault.WAITING) }

    suspend fun keyWaits(): Boolean = withContext(Dispatchers.IO) { repository.keys.hasKey(KeyVault.WAITING) }

    fun begin(withPassword: Boolean) {
        if (job?.isActive == true) return
        _visit.update { it.copy(withPassword = withPassword, result = null, done = null) }
    }

    fun type(address: String = _visit.value.address, user: String = _visit.value.user) {
        _visit.update { it.copy(address = address, user = user, result = it.result?.takeIf { r -> r is VisitResult.PasswordWanted || r is VisitResult.NewPasswordWanted }) }
        prefs.edit { putString("address", address); putString("user", user) }
    }

    /** The passwords live only in this call. */
    fun go(password: String?, newPassword: String?) {
        if (job?.isActive == true) return
        val now = _visit.value
        val typed = Typed.read(now.address)
        val server = WorkspaceEntity(name = typed.host, host = typed.host, port = typed.port, username = typed.user ?: now.user.trim(), defaultCwd = "")
        // A key given to a provider belongs to the server that comes from there; any other server gets its own.
        val slot = if (now.withPassword) KeyVault.SPARE else KeyVault.WAITING
        _visit.update { it.copy(result = null, step = VisitStep.Reaching) }
        job = scope.launch {
            val result = try {
                val visit = first ?: FirstVisit({ s, pem, pass, t, q -> connector.connect(s, pem, null, t, pass, q) }, ::askTrust, ::askSecret, { step -> _visit.update { it.copy(step = step) } }).also { first = it }
                val (line, pem) = withContext(Dispatchers.IO) { repository.keys.keep(slot) to repository.keys.loadPrivateKey(slot)!! }
                visit.go(server, pem, line, password, newPassword)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The phone's keystore can refuse to open the vault, for example after its lock was reset.
                VisitResult.NoKey
            } finally {
                _visit.update { it.copy(step = null, asked = null) }
            }
            val id = if (result is VisitResult.Done) try {
                keep(result.server, slot)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } else null
            _visit.update { it.copy(result = if (result is VisitResult.Done && id == null) VisitResult.NoKey else result, done = id) }
        }
    }

    private suspend fun keep(server: WorkspaceEntity, slot: Long): Long {
        val id = repository.save(server)
        try {
            withContext(Dispatchers.IO) { repository.keys.move(slot, id) }
        } catch (e: Exception) {
            // Without its key the entry is of no use, and the next attempt makes another.
            repository.byId(id)?.let { repository.dao.delete(it) }
            throw e
        }
        prefs.edit { remove("address"); remove("user") }
        first = null
        return id
    }

    /** The screen went on to the server. */
    fun finish() {
        _visit.value = VisitState()
    }

    fun stop() {
        job?.cancel()
        trust?.complete(false)
        secret?.complete(null)
        _visit.update { it.copy(step = null, asked = null) }
    }

    fun answerTrust(yes: Boolean) { trust?.complete(yes) }
    fun answerSecret(text: String?) { secret?.complete(text) }

    private suspend fun askTrust(fingerprint: String): Boolean {
        val answer = CompletableDeferred<Boolean>().also { trust = it }
        _visit.update { it.copy(asked = Asked.Trust(fingerprint)) }
        return answer.await().also { _visit.update { v -> v.copy(asked = null) } }
    }

    private suspend fun askSecret(question: String, visible: Boolean): String? {
        val answer = CompletableDeferred<String?>().also { secret = it }
        _visit.update { it.copy(asked = Asked.Secret(question, visible)) }
        return answer.await().also { _visit.update { v -> v.copy(asked = null) } }
    }
}
