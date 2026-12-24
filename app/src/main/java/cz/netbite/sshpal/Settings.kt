package cz.netbite.sshpal

import android.content.Context
import androidx.core.content.edit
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
)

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

    fun rememberSession(server: Long, name: String, at: Long) = prefs.edit {
        putString("session:$server", name)
        putLong("sessionAt:$server", at)
    }

    fun draft(server: Long): String = prefs.getString("draft:$server", "").orEmpty()
    fun saveDraft(server: Long, text: String) = prefs.edit { putString("draft:$server", text) }

    var composerOpen: Boolean
        get() = prefs.getBoolean("composer", false)
        set(value) = prefs.edit { putBoolean("composer", value) }

    fun forget(server: Long) = prefs.edit {
        listOf("session", "sessionAt", "draft").forEach { remove("$it:$server") }
        if (openServer == server) remove("openServer")
    }
}
