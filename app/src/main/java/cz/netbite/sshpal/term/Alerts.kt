package cz.netbite.sshpal.term

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import cz.netbite.sshpal.MainActivity
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One window that wants the person; [window] is null when only the ringing was heard. */
data class Alert(val rings: Boolean, val session: String, val window: TmuxWindow?)

/** Compares what tmux says now with what it said before. */
class AlertWatch(before: Overview?) {
    private var known = before?.let(::windows)

    /** Stopped at the last look; a title also changes between two steps of the same work. */
    private var stopping = emptySet<String>()
    val unsure get() = stopping.isNotEmpty()

    private fun windows(seen: Overview) = seen.sessions.flatMap { (s, inside) -> inside.map { it.id to (s.name to it) } }.reversed().toMap()

    /** @param rang the terminal rang since the last look; tmux passes a bell on, but does not mark the window that is open */
    fun look(seen: Overview, rang: Boolean = false, open: Pair<String, String?>? = null): List<Alert> {
        val now = windows(seen)
        val before = known
        known = now
        if (before == null) return emptyList()
        val ringing = now.filter { (id, w) -> w.second.bell && before[id]?.second?.bell == false }
        val stopped = now.filter { (id, w) -> !w.second.working && id in stopping && id !in ringing }
        stopping = now.filter { (id, w) -> !w.second.working && before[id]?.second?.working == true && id !in ringing }.keys
        val alerts = ringing.values.map { Alert(true, it.first, it.second) } + stopped.values.map { Alert(false, it.first, it.second) }
        if (!rang || ringing.isNotEmpty() || open == null) return alerts
        // An older mark may be the one that rang again: then nobody knows which window it was.
        return alerts + Alert(true, open.first, now[open.second]?.second?.takeIf { now.values.none { w -> w.second.bell } })
    }
}

/**
 * Says that an agent stopped or a window rang while the app is out of sight. Asks tmux over the connection that is
 * open anyway, and does nothing at all while it is switched off. Lives here, in one line of [ConnectionService], in
 * the switch in the settings and where [MainActivity] opens the window.
 */
class Alerts(private val context: Context, private val app: SshPalApp) {
    private val watches = HashMap<Long, AlertWatch>()
    private val manager = context.getSystemService(NotificationManager::class.java)

    suspend fun watch() = combine(app.settings.state.map { it.alerts }, app.visible) { wanted, visible -> wanted && !visible }.distinctUntilChanged().collectLatest { on ->
        watches.clear()
        if (!on) return@collectLatest clear()
        app.connections.states.map { all -> all.filterValues { it == ConnState.Connected }.keys }.distinctUntilChanged().collectLatest { ids ->
            coroutineScope { ids.forEach { launch { watch(app.connections.get(it)) } } }
        }
    }

    private suspend fun watch(connection: ServerConnection) = coroutineScope {
        // What the person saw last is the beginning; it survives a drop of the connection.
        val watch = watches.getOrPut(connection.serverId) { AlertWatch(connection.sessionsSeen.value) }
        val bells = Channel<Unit>(Channel.CONFLATED)
        launch { connection.bells.collect { bells.trySend(Unit) } }
        var rangAt = 0L
        while (true) {
            var rang = withTimeoutOrNull(if (watch.unsure) CONFIRM else PACE) { bells.receive() } != null
            connection.refreshOverview()
            val seen = connection.sessionsSeen.value ?: continue
            val now = android.os.SystemClock.elapsedRealtime()
            if (rang && now - rangAt < NOT_AGAIN) rang = false
            val open = connection.session.value?.let { it to connection.windows.value.firstOrNull { w -> w.active }?.id }
            val alerts = watch.look(seen, rang, open)
            if (alerts.any { it.rings }) rangAt = now
            if (alerts.isNotEmpty()) app.repository.byId(connection.serverId)?.let { server -> alerts.forEach { say(it, server.id, server.name) } }
        }
    }

    /** Neither the title of the window nor a word from it: the text may stand on a locked screen. */
    private fun say(alert: Alert, server: Long, name: String) {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.alerts), NotificationManager.IMPORTANCE_DEFAULT))
        val title = context.getString(if (alert.rings) R.string.alert_rings else R.string.alert_stopped)
        val open = Intent(context, MainActivity::class.java).setAction(OPEN).putExtra(SERVER, server).putExtra(SESSION, alert.session).putExtra(WINDOW, alert.window?.id)
        val tag = "$server:${alert.window?.id}"
        fun plain() = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentTitle(title)
        val notification = plain()
            .setContentText(alert.window?.let { context.getString(R.string.alert_where, name, it.index) } ?: name)
            .setContentIntent(PendingIntent.getActivity(context, tag.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(plain().build())
            .build()
        NotificationManagerCompat.from(context).notify(tag, ID, notification)
    }

    private fun clear() = manager.activeNotifications.filter { it.id == ID }.forEach { manager.cancel(it.tag, ID) }

    companion object {
        private const val CHANNEL = "alerts"
        private const val ID = 2
        private const val PACE = 20_000L
        private const val CONFIRM = 4_000L
        private const val NOT_AGAIN = 60_000L
        private const val OPEN = "cz.netbite.sshpal.OPEN_WINDOW"
        private const val SERVER = "server"
        private const val SESSION = "session"
        private const val WINDOW = "window"

        /**
         * Goes to the window a tapped notification means and returns its server. Any app can send such an intent,
         * so it only ever chooses among windows of a connection the person has open.
         */
        fun target(app: SshPalApp, intent: Intent?): Long? {
            if (intent?.action != OPEN) return null
            val connection = app.connections.known(intent.getLongExtra(SERVER, 0))?.takeIf { it.state.value.isLive } ?: return null
            val session = connection.sessionsSeen.value?.sessions?.firstOrNull { it.first.name == intent.getStringExtra(SESSION) } ?: return connection.serverId
            connection.switchSession(session.first.name, place = session.first.place, window = session.second.firstOrNull { it.id == intent.getStringExtra(WINDOW) })
            return connection.serverId
        }
    }
}
