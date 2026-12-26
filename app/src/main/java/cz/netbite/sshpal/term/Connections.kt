package cz.netbite.sshpal.term

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.PersistableBundle
import cz.netbite.sshpal.Settings
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.data.WorkspaceRepository
import cz.netbite.sshpal.ssh.ConnectOutcome
import cz.netbite.sshpal.ssh.SshConnector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Terminal text may hold secrets: Android 13+ then hides it in the "copied" preview. */
fun copyPrivately(context: Context, text: CharSequence) {
    val clip = ClipData.newPlainText("VPSBuddy", text)
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

/** All servers' connections; lives as long as the process, held up by [ConnectionService]. */
class Connections(
    private val context: Context,
    private val repository: WorkspaceRepository,
    private val connector: SshConnector,
    private val settings: Settings,
    private val scope: CoroutineScope,
) : ConnectionHost {

    private val tmux = Tmux(settings.phoneTag)
    private val all = MutableStateFlow<Map<Long, ServerConnection>>(emptyMap())
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    @Volatile private var online = connectivity.activeNetwork != null

    /** State of every server that was opened since the app started. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val states: Flow<Map<Long, ConnState>> = all.flatMapLatest { map ->
        if (map.isEmpty()) flowOf(emptyMap())
        else combine(map.map { (id, c) -> c.state.let { f -> combine(f, flowOf(id)) { s, i -> i to s } } }) { it.toMap() }
    }

    init {
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var addresses: String? = null

            override fun onAvailable(network: Network) {
                online = true
                addresses = null
                checkAll()
            }

            override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
                val now = "$network ${link.linkAddresses}"
                if (addresses != null && addresses != now) checkAll()
                addresses = now
            }

            override fun onLost(network: Network) {
                online = false
                checkAll()
            }
        })
    }

    fun get(serverId: Long): ServerConnection = all.value[serverId]
        ?: ServerConnection(serverId, tmux, this, scope).also { all.value += serverId to it }

    fun known(serverId: Long): ServerConnection? = all.value[serverId]

    fun open(serverId: Long): ServerConnection = get(serverId).also {
        it.connect()
        ConnectionService.start(context)
    }

    fun disconnect(serverId: Long) {
        all.value[serverId]?.disconnect()
        if (settings.openServer == serverId) settings.openServer = null
    }

    fun disconnectAll() = all.value.keys.forEach(::disconnect)

    fun outOfSight() = all.value.values.forEach { it.outOfSight() }

    fun checkAll() = all.value.values.forEach { it.checkNow() }

    fun forget(serverId: Long) {
        disconnect(serverId)
        all.value[serverId]?.close()
        all.value -= serverId
        settings.forget(serverId)
    }

    // --- ConnectionHost ---

    override suspend fun server(id: Long): WorkspaceEntity? = repository.byId(id)

    override suspend fun connect(
        server: WorkspaceEntity, password: String?, onUnknownHost: suspend (String) -> Boolean, onQuestion: suspend (String, Boolean) -> String?,
    ): ConnectOutcome {
        val (key, passphrase) = withContext(Dispatchers.IO) {
            repository.keys.loadPrivateKey(server.id) to repository.keys.loadPassphrase(server.id)
        }
        return connector.connect(server, key, passphrase, onUnknownHost, password, onQuestion)
    }

    override suspend fun trustHostKey(id: Long, fingerprint: String) = repository.dao.setHostKey(id, fingerprint)
    override fun isOnline(): Boolean = online
    /** A pinned session wins over any newer work; when it is gone, the most recently used one opens. */
    override fun lastSession(id: Long) = settings.pinnedSession(id)?.let { it to Long.MAX_VALUE } ?: settings.lastSession(id)
    override fun sessionRenamed(id: Long, from: String, to: String) {
        if (settings.pinnedSession(id) == from) settings.pinSession(id, to, settings.pinnedPlace(id))
        for (place in listOf(null, settings.lastPlace(id)).distinct()) if (from in settings.openTabs(id, place)) {
            settings.closeTab(id, place, from)
            settings.openTab(id, place, to)
        }
    }
    override fun rememberSession(id: Long, name: String, at: Long) = settings.rememberSession(id, name, at)
    override fun lastPlace(id: Long) = if (settings.pinnedSession(id) != null) settings.pinnedPlace(id) else settings.lastPlace(id)
    override fun rememberPlace(id: Long, place: TmuxPlace?) = settings.rememberPlace(id, place)
    override fun copyFromServer(text: String) {
        scope.launch { copyPrivately(context, text) }
    }
}
