package cz.netbite.sshpal

import android.content.Context
import androidx.core.content.edit
import cz.netbite.sshpal.term.TmuxPlace
import cz.netbite.sshpal.ui.festive.FestiveMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class SettingsState(
    val lock: Boolean,
    val blockScreenshots: Boolean,
    /** Keeps the processor awake so the connection survives a dark screen. */
    val stayAwake: Boolean,
    val fontSize: Float,
    /** The person has decided about battery limits; do not ask again. */
    val batteryAsked: Boolean = false,
    val festive: FestiveMode = FestiveMode.Auto,
    /** Other running tmux sessions stand beside the windows of the open one. */
    val sessionTabs: Boolean = true,
    /** On a tablet, an unfolded phone or a monitor; null until somebody chose one there. */
    val fontSizeLarge: Float? = null,
    /** A notification when an agent stops or a window rings. */
    val alerts: Boolean = false,
    /** The second row of keys as [cz.netbite.sshpal.ui.RowKeys] writes it; null for the standard one. */
    val rowKeys: String? = null,
    /** Tabs whose agent waits or has finished stand before the others. */
    val tabsFirst: Boolean = true,
) {
    fun textSize(large: Boolean): Float = if (large) fontSizeLarge ?: maxOf(fontSize, 14f) else fontSize
    fun withTextSize(large: Boolean, size: Float) = if (large) copy(fontSizeLarge = size) else copy(fontSize = size)
}

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        SettingsState(
            lock = prefs.getBoolean("lock", true),
            blockScreenshots = prefs.getBoolean("blockScreenshots", false),
            stayAwake = prefs.getBoolean("stayAwake", true),
            fontSize = prefs.getFloat("fontSize", 11f),
            batteryAsked = prefs.getBoolean("batteryAsked", false),
            festive = FestiveMode.entries.firstOrNull { it.name == prefs.getString("festive", null) } ?: FestiveMode.Auto,
            sessionTabs = prefs.getBoolean("sessionTabs", true),
            rowKeys = prefs.getString("rowKeys", null),
            tabsFirst = prefs.getBoolean("tabsFirst", true),
            alerts = prefs.getBoolean("alerts", false),
            fontSizeLarge = prefs.getFloat("fontSizeLarge", 0f).takeIf { it > 0f },
        ),
    )
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    fun update(change: (SettingsState) -> SettingsState) {
        val new = change(_state.value)
        _state.value = new
        prefs.edit {
            putBoolean("lock", new.lock)
            putBoolean("blockScreenshots", new.blockScreenshots)
            putBoolean("stayAwake", new.stayAwake)
            putFloat("fontSize", new.fontSize)
            putBoolean("batteryAsked", new.batteryAsked)
            putString("festive", new.festive.name)
            putBoolean("sessionTabs", new.sessionTabs)
            putString("rowKeys", new.rowKeys)
            putBoolean("tabsFirst", new.tabsFirst)
            putBoolean("alerts", new.alerts)
            putFloat("fontSizeLarge", new.fontSizeLarge ?: 0f)
        }
    }

    /** Tells this phone's tmux session from another phone's. */
    val phoneTag: String = prefs.getString("phoneTag", null)
        ?: UUID.randomUUID().toString().take(4).also { prefs.edit { putString("phoneTag", it) } }

    /** The server to return to when Android ended the app in the middle of work. */
    var openServer: Long?
        get() = prefs.getLong("openServer", 0).takeIf { it != 0L }
        set(value) = prefs.edit { putLong("openServer", value ?: 0) }

    fun lastSession(server: Long): Pair<String, Long>? =
        prefs.getString("session:$server", null)?.let { it to prefs.getLong("sessionAt:$server", 0) }

    /** The session this phone always opens first, whatever the computer uses. */
    fun pinnedSession(server: Long): String? = prefs.getString("pinned:$server", null)
    fun pinnedPlace(server: Long): TmuxPlace? = place("pinnedPlace:$server")
    fun pinSession(server: Long, name: String?, place: TmuxPlace?) = prefs.edit {
        putString("pinned:$server", name)
        putString("pinnedPlace:$server", place?.takeIf { name != null }?.let(::written))
    }

    /** Sessions without a tab on this phone; they run on. */
    fun hiddenSessions(server: Long): Set<String> = prefs.getStringSet("hidden:$server", null).orEmpty().toSet()
    fun hideSession(server: Long, name: String, hide: Boolean) = prefs.edit {
        putStringSet("hidden:$server", if (hide) hiddenSessions(server) + name else hiddenSessions(server) - name)
    }

    fun rememberSession(server: Long, name: String, at: Long) = prefs.edit {
        putString("session:$server", name)
        putLong("sessionAt:$server", at)
    }

    private fun written(place: TmuxPlace) = "${place.socket}\t${place.uid}\t${place.user.orEmpty()}"
    private fun place(key: String): TmuxPlace? = prefs.getString(key, null)?.split('\t')?.takeIf { it.size == 3 }?.let { (socket, uid, user) ->
        uid.toIntOrNull()?.let { TmuxPlace(socket, it, user.ifEmpty { null }) }
    }
    fun lastPlace(server: Long): TmuxPlace? = place("place:$server")
    fun rememberPlace(server: Long, place: TmuxPlace?) = prefs.edit { putString("place:$server", place?.let(::written)) }

    /** Names and addresses in the drawer, as [cz.netbite.sshpal.drawer.Drawer] writes them. */
    fun drawer(server: Long): String? = prefs.getString("drawer:$server", null)
    fun saveDrawer(server: Long, text: String) = prefs.edit { putString("drawer:$server", text) }

    fun draft(server: Long): String = prefs.getString("draft:$server", "").orEmpty()
    fun saveDraft(server: Long, text: String) = prefs.edit { putString("draft:$server", text) }

    /** Somebody read where swiping and autocorrection work. */
    var typingTipSeen: Boolean
        get() = prefs.getBoolean("typingTip", false)
        set(value) = prefs.edit { putBoolean("typingTip", value) }

    var composerOpen: Boolean
        get() = prefs.getBoolean("composer", false)
        set(value) = prefs.edit { putBoolean("composer", value) }

    /** Folders something was started in on this server, the latest first. */
    fun usedFolders(server: Long): List<String> = prefs.getString("folders:$server", null)?.lines().orEmpty().filter { it.isNotBlank() }
    fun useFolder(server: Long, path: String) = prefs.edit { putString("folders:$server", (listOf(path) + (usedFolders(server) - path)).take(20).joinToString("\n")) }

    /** Services somebody does not want to watch here; they are not suggested again. */
    fun leftOut(server: Long): Set<String> = prefs.getStringSet("leftOut:$server", null).orEmpty().toSet()
    fun leaveOut(server: Long, units: Set<String>) = prefs.edit { putStringSet("leftOut:$server", units) }

    fun forget(server: Long) = prefs.edit {
        listOf("leftOut", "folders", "drawer", "place", "pinnedPlace", "session", "sessionAt", "draft", "pinned", "hidden").forEach { remove("$it:$server") }
        if (openServer == server) remove("openServer")
    }
}
