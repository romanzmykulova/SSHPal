package cz.netbite.sshpal

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import cz.netbite.sshpal.data.AppDatabase
import cz.netbite.sshpal.data.KeyVault
import cz.netbite.sshpal.data.WorkspaceRepository
import cz.netbite.sshpal.drawer.Drawers
import cz.netbite.sshpal.guide.Guide
import cz.netbite.sshpal.guide.Requests
import cz.netbite.sshpal.guide.Setups
import cz.netbite.sshpal.files.Desks
import cz.netbite.sshpal.monitor.Monitors
import cz.netbite.sshpal.ssh.SshConnector
import cz.netbite.sshpal.term.Connections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import net.i2p.crypto.eddsa.EdDSASecurityProvider
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.security.Security
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

open class SshPalApp : Application() {

    /** Tests run without an Android keystore and bring their own. */
    protected open fun openVault(): KeyVault = KeyVault(this)


    /** Work that outlives every screen: connections and their terminals. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val repository by lazy { WorkspaceRepository(AppDatabase.get(this).workspaceDao()) { openVault() } }
    val settings by lazy { Settings(this) }
    val connections by lazy { Connections(this, repository, SshConnector(), settings, scope) }
    val monitors by lazy { Monitors(repository, connections, settings) }
    val desks by lazy { Desks(this, connections, settings) }
    val drawers by lazy { Drawers(this, desks, settings) }
    val guide by lazy { Guide(this, repository, scope) }
    val setups by lazy { Setups(this, repository, connections) }
    val requests by lazy { Requests(this, connections, setups, scope) }
    val lock by lazy { AppLock(settings) }

    /** Some screen of the app is in front of the person. */
    val visible = MutableStateFlow(false)

    /** Set when a command was typed into a window without running it; the terminal then says so. */
    val typedNotice = MutableStateFlow(false)

    fun showKeyboard(context: Context, show: Boolean) {
        val window = (context as? android.app.Activity)?.window ?: return
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (show) controller.show(WindowInsetsCompat.Type.ime()) else controller.hide(WindowInsetsCompat.Type.ime())
    }

    override fun onCreate() {
        super.onCreate()
        installCrashLogger()
        registerSecurityProviders()
    }

    /**
     * Write any uncaught exception to `filesDir/crash.log` before the
     * default handler kills the process. Pull off-device with:
     *   adb shell run-as app.vpsbuddy cat files/crash.log
     * The file is truncated on each crash so we always have the latest.
     */
    private fun installCrashLogger() {
        val default = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, ex ->
            runCatching {
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
                val device = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} " +
                    "(API ${android.os.Build.VERSION.SDK_INT})"
                val body = buildString {
                    append("=== VPSBuddy crash $ts ===\n")
                    append("device: $device\n")
                    append("thread: ${thread.name}\n\n")
                    append(Log.getStackTraceString(ex))
                }
                File(filesDir, "crash.log").writeText(body)
                Log.e(TAG, "Uncaught exception written to ${filesDir}/crash.log", ex)
            }
            default?.uncaughtException(thread, ex)
        }
    }

    /**
     * sshj's auto-registration is unreliable on Android. Without these,
     * `Signature.getInstance("NONEwithEdDSA")` blows up with "no such
     * algorithm" the moment you authenticate with an Ed25519 key.
     *
     * - EdDSA: net.i2p.crypto.eddsa provider, supplies NONEwithEdDSA.
     * - BC:    Android ships a stripped-down "BC" stub for KeyStore only,
     *          so we drop it and insert the real bcprov-jdk18on at the top
     *          of the search order.
     */
    private fun registerSecurityProviders() {
        if (Security.getProvider("EdDSA") == null) {
            runCatching { Security.addProvider(EdDSASecurityProvider()) }
                .onFailure { Log.w(TAG, "EdDSA provider registration failed", it) }
        }
        runCatching {
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        }.onFailure { Log.w(TAG, "BouncyCastle provider registration failed", it) }
    }

    companion object {
        private const val TAG = "SshPalApp"
    }
}
