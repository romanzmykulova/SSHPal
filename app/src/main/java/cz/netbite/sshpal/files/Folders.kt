package cz.netbite.sshpal.files

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cz.netbite.sshpal.Settings
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.Tmux
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The folders of one server as far as they are known, for every field where a path is typed. What the server answered
 * stays in memory; only folders used before are kept on the phone. Without a [connection] those are all there is.
 */
class Folders(
    private val serverId: Long?, private val settings: Settings, private val scope: CoroutineScope,
    private val connection: ServerConnection? = null, val files: ServerFiles? = null,
) {
    val state: StateFlow<ConnState> = connection?.state ?: MutableStateFlow(ConnState.Idle)

    var home by mutableStateOf<String?>(null)
        private set

    /** What one reading of the whole server found, shallow folders first. */
    var all by mutableStateOf<List<String>>(emptyList())
        private set

    var looking by mutableStateOf(false)
        private set

    /** Names of the folders in the folders somebody typed so far. */
    private val inside = mutableStateMapOf<String, List<String>>()
    private val askedAt = HashMap<String, Long>()
    private var readAt: Long? = null

    /** Used here before, then where windows are open, then where Claude was used. */
    fun known(): List<String> {
        val open = connection?.let { c -> c.windows.value.sortedByDescending { it.active } + c.sessionsSeen.value?.sessions.orEmpty().flatMap { it.second } }.orEmpty().map { it.path }
        val talks = connection?.look?.value?.talks.orEmpty().map { it.folder }
        return (serverId?.let(settings::usedFolders).orEmpty() + open + talks).filter { it.startsWith("/") && FolderSearch.usable(it) }.distinct()
    }

    /** Reads the server's folders unless that was done lately. On its own: it goes on when the field closes. */
    fun refresh() {
        val c = connection ?: return
        if (looking || !c.state.value.hasLink || readAt?.let { SystemClock.elapsedRealtime() - it < FRESH } == true) return
        looking = true
        scope.launch {
            try {
                val said = c.exec(FolderSearch.script(), FolderSearch.SECONDS * 1000L + 8_000)
                if (said != null) {
                    val found = withContext(Dispatchers.Default) { FolderSearch.parse(said.output) }
                    if (found.home != null) home = found.home
                    if (found.folders.isNotEmpty()) all = found.folders
                    readAt = SystemClock.elapsedRealtime()
                }
            } finally {
                looking = false
            }
            if (c.look.value == null) c.lookAround()
        }
    }

    /** Asks for the folders that could complete [text], once for each folder on the way and not for each letter. */
    fun want(text: String) {
        if (!FolderSearch.isPath(text)) return
        ask(FolderSearch.above(text))
        if (!text.endsWith("/")) FolderSearch.absolute(text, home)?.let { if (exists(it)) ask(it) }
    }

    private fun exists(path: String) = Paths.parent(path)?.let { inside[it] }?.contains(Paths.name(path)) == true

    /** Whether the server named the folder [text] means; false also when nobody knows. */
    fun isThere(text: String): Boolean {
        if (!FolderSearch.isPath(text)) return false
        val path = FolderSearch.absolute(text, home)?.trimEnd('/')?.ifEmpty { "/" } ?: return false
        return path == "/" || path == home || exists(path) || path in all
    }

    private fun ask(folder: String) {
        val from = files ?: return
        val now = SystemClock.elapsedRealtime()
        if (!state.value.hasLink || askedAt[folder]?.let { now - it < FRESH_NAMES } == true) return
        askedAt[folder] = now
        scope.launch {
            try {
                if (home == null && folder.startsWith("~")) home = from.home()
                val path = FolderSearch.absolute(folder, home) ?: return@launch
                inside[path.trimEnd('/').ifEmpty { "/" }] = from.list(path).filter { it.kind == Kind.Folder }.map { it.name }
            } catch (e: CancellationException) {
                throw e
            } catch (e: FileException) {
                // Nothing to offer there. A lost connection says nothing about the folder.
                if (e.why == FileTrouble.NotConnected || e.why == FileTrouble.Slow) askedAt.remove(folder)
            }
        }
    }

    private fun namesIn(folder: String, all: List<String>): List<String> {
        val path = FolderSearch.absolute(folder, home)?.trimEnd('/')?.ifEmpty { "/" } ?: return emptyList()
        return inside[path] ?: all.filter { it.length > path.length && Paths.parent(it) == path }.map(Paths::name)
    }

    /** Changes whenever [suggest] may answer something else. */
    val version: Any get() = listOf(all, home, inside.toMap())

    /** What the person may mean by [text]; [also] are folders seen on the screen that asks. */
    suspend fun suggest(text: String, limit: Int, also: List<String> = emptyList()): List<String> {
        val known = known()
        val server = all
        return withContext(Dispatchers.Default) {
            val everywhere = also + server
            if (!FolderSearch.isPath(text)) FolderSearch.find(text, known, everywhere, limit)
            else FolderSearch.complete(text, { namesIn(it, server) }, limit).ifEmpty {
                if (text.trim('/', '~').isEmpty()) emptyList() else FolderSearch.find(text.removePrefix("~"), known, everywhere, limit).filter { it != text.trimEnd('/') }
            }
        }
    }

    /** Remembers [folder] for the next time, when it is one. */
    fun use(folder: String) {
        val c = connection ?: return
        val id = serverId ?: return
        if (folder.isBlank() || folder == "~") return
        scope.launch {
            val said = c.exec("unset CDPATH; cd -- ${Tmux.folderArg(folder)} 2>/dev/null && pwd") ?: return@launch
            if (said.exit == 0 && said.output.startsWith("/") && FolderSearch.usable(said.output)) settings.useFolder(id, said.output)
        }
    }

    private companion object {
        const val FRESH = 10 * 60_000L
        const val FRESH_NAMES = 60_000L
    }
}
