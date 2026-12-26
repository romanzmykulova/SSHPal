package cz.netbite.sshpal.files

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import cz.netbite.sshpal.Settings
import cz.netbite.sshpal.term.Connections
import cz.netbite.sshpal.term.ServerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Files, git and transfers of one server. */
class Desk(context: Context, val connection: ServerConnection, settings: Settings, scope: CoroutineScope) {
    val files = ServerFiles(connection, scope)
    val git = Git { script, timeout -> connection.exec(script, timeout) }
    val transfers = Transfers(context, files, scope)
    val folders = Folders(connection.serverId, settings, scope, connection, files)

    val sizes = Sizes(connection)

    var showHidden by mutableStateOf(false)
    var largestFirst by mutableStateOf(false)
    var wrap by mutableStateOf(true)
}

class Desks(private val context: Context, private val connections: Connections, private val settings: Settings) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val all = HashMap<Long, Desk>()

    /** A server that was deleted and added again has a new connection. */
    fun get(serverId: Long): Desk {
        val connection = connections.get(serverId)
        return all[serverId]?.takeIf { it.connection === connection } ?: Desk(context, connection, settings, scope).also { all[serverId] = it }
    }

    /** Also for a server that was not opened yet, or is only being added. */
    fun folders(serverId: Long?): Folders = if (serverId != null && connections.known(serverId) != null) get(serverId).folders else Folders(serverId, settings, scope)
}

/** One thing looked at, with what was read of it: going back shows it at once and where it was. */
sealed class Place {
    val list = LazyListState()
    var error by mutableStateOf<Throwable?>(null)
    var loading by mutableStateOf(false)

    /** [path] is null for wherever the person starts on this server. */
    class Folder(path: String?) : Place() {
        var path by mutableStateOf(path)
        var entries by mutableStateOf<List<Entry>?>(null)
        var inRepository by mutableStateOf(false)
        val selected = mutableStateListOf<String>()
    }

    class View(val path: String) : Place() {
        var content by mutableStateOf<Content?>(null)
        var end by mutableStateOf(false)
    }

    class Changes(val folder: String) : Place() {
        var seen by mutableStateOf<Overview?>(null)
        var commits by mutableStateOf<List<Commit>>(emptyList())
        var allRead by mutableStateOf(false)
        var allFiles by mutableStateOf(false)
    }

    /** [top] is where the files lie; null when they lie nowhere, in a repository that is bare. */
    class OneCommit(val folder: String, val commit: Commit, val top: String?) : Place() {
        var seen by mutableStateOf<CommitFiles?>(null)
    }

    /** [commit] is null for what is not committed yet. */
    class Diff(val folder: String, val commit: Commit?, val files: List<ChangedFile>, index: Int) : Place() {
        var index by mutableStateOf(index)
        var part by mutableStateOf<DiffPart?>(null)
        var lines by mutableStateOf<List<DiffLine>>(emptyList())
        var changedMeanwhile by mutableStateOf(false)
    }
}

/** The way through files and changes; it lives in the route, so it survives a trip to Android's file dialog. */
class Places(first: Place) {
    val stack = listOf(first).toMutableStateList()
}

sealed interface Content {
    val size: Long

    data class Text(val lines: List<String>, override val size: Long, val whole: Boolean, val end: Boolean, val utf8: Boolean) : Content
    data class Picture(val bitmap: Bitmap, override val size: Long) : Content
    data class Other(val what: What, override val size: Long) : Content
}

enum class What { Pdf, Archive, Program, Database, Media, Binary, PictureLarge, PictureBroken }
