package cz.netbite.sshpal.term

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import cz.netbite.sshpal.MainActivity
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Tells Android that connections are in use, so it keeps the process and its network. */
class ConnectionService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as SshPalApp
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_connection), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
        show(getString(R.string.notification_connecting))
        scope.launch {
            combine(app.connections.states, app.repository.observeAll(), app.settings.state) { states, servers, settings ->
                val live = states.filterValues { it.isLive }
                val names = servers.filter { it.id in live }.joinToString { it.name }
                val text = when {
                    live.isEmpty() -> null
                    live.values.any { it is ConnState.Reconnecting } -> getString(R.string.notification_reconnecting, names)
                    live.values.all { it is ConnState.Connected } -> getString(R.string.notification_connected, names)
                    else -> getString(R.string.notification_connecting)
                }
                text to (settings.stayAwake && live.isNotEmpty())
            }.distinctUntilChanged().collect { (text, awake) ->
                hold(awake)
                if (text == null) stopSelf() else show(text)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) (application as SshPalApp).connections.disconnectAll()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        hold(false)
        scope.cancel()
        super.onDestroy()
    }

    private fun show(text: String) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ConnectionService::class.java).setAction(ACTION_DISCONNECT), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .addAction(0, getString(R.string.disconnect), stop)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        runCatching { ServiceCompat.startForeground(this, 1, notification, type) }
    }

    @Suppress("DEPRECATION")
    private fun hold(on: Boolean) {
        if (on && cpu == null) {
            cpu = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sshpal:connection").apply { acquire() }
            wifi = getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "sshpal:connection").apply { acquire() }
        } else if (!on) {
            cpu?.release()
            wifi?.release()
            cpu = null
            wifi = null
        }
    }

    companion object {
        private const val CHANNEL = "connection"
        private const val ACTION_DISCONNECT = "cz.netbite.sshpal.DISCONNECT"

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ConnectionService::class.java)) }
        }
    }
}
