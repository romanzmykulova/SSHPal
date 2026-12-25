package cz.netbite.sshpal.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import cz.netbite.sshpal.AppLock
import cz.netbite.sshpal.BuildConfig
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SettingsState
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.ui.festive.FestiveMode

/** The app's own page in Android's settings; the person chooses there, the app asks for no right to do it. */
fun askForBattery(context: Context) {
    runCatching { context.startActivity(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
}

fun unrestricted(context: Context) =
    context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

@Composable
fun SettingsScreen(app: SshPalApp, nav: Navigator) {
    val context = LocalContext.current
    val state by app.settings.state.collectAsStateWithLifecycle()
    var free by remember { mutableStateOf(unrestricted(context)) }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(Unit) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { free = unrestricted(context) } }
    val title = stringResource(R.string.unlock_title)
    val transfer = rememberTransfer(app)
    val mayNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes -> app.settings.update { it.copy(alerts = yes) } }

    SettingsView(
        state, free, AppLock.available(context), nav::back,
        onAllow = { askForBattery(context) },
        onLock = { on ->
            // Turning the lock off is worth a fingerprint too.
            if (on) app.settings.update { it.copy(lock = true) }
            else app.lock.ask(context as FragmentActivity, title) { app.settings.update { it.copy(lock = false) } }
        },
        onChange = app.settings::update,
        transfer = transfer,
        onRead = { nav.open(Route.Read(it)) },
        onAlerts = { on ->
            if (on && Build.VERSION.SDK_INT >= 33) mayNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
            else app.settings.update { it.copy(alerts = on) }
        },
        onKeys = { nav.open(Route.Keys) },
        silenced = !NotificationManagerCompat.from(context).areNotificationsEnabled(),
    )
}

@Composable
fun SettingsView(
    state: SettingsState,
    unrestricted: Boolean,
    lockAvailable: Boolean,
    onBack: () -> Unit,
    onAllow: () -> Unit,
    onLock: (Boolean) -> Unit,
    onChange: ((SettingsState) -> SettingsState) -> Unit,
    transfer: TransferActions = TransferActions({}, {}),
    onRead: (Reading) -> Unit = {},
    onAlerts: (Boolean) -> Unit = {},
    onKeys: () -> Unit = {},
    /** Android shows no notifications of this app. */
    silenced: Boolean = false,
) = Page(stringResource(R.string.settings), onBack) { padding ->
    var shortcuts by remember { mutableStateOf(false) }
    if (shortcuts) ShortcutsDialog { shortcuts = false }
    Column(
        Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        SectionTitle(stringResource(R.string.terminal))
        Group {
            Line(R.string.keys_title, R.string.keys_line_about, "keys", onKeys)
            Toggle(R.string.session_tabs, R.string.session_tabs_about, state.sessionTabs, tag = "session-tabs") { on -> onChange { it.copy(sessionTabs = on) } }
            Line(R.string.shortcuts, R.string.shortcuts_line_about, "shortcuts-line") { shortcuts = true }
        }
        SectionTitle(stringResource(R.string.connection))
        Group {
            Toggle(R.string.stay_awake, R.string.stay_awake_about, state.stayAwake) { on -> onChange { it.copy(stayAwake = on) } }
            Toggle(
                R.string.alerts, if (silenced) R.string.alerts_silenced else if (state.stayAwake) R.string.alerts_about else R.string.alerts_about_asleep,
                state.alerts && !silenced, tag = "alerts", onChange = onAlerts,
            )
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.battery), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(if (unrestricted) R.string.battery_allowed else R.string.battery_about),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!unrestricted) Button(onAllow) { Text(stringResource(R.string.battery_allow)) }
            }
        }
        SectionTitle(stringResource(R.string.security))
        Group {
            Toggle(
                R.string.lock_app, if (lockAvailable) R.string.lock_app_about else R.string.lock_app_unavailable,
                state.lock && lockAvailable, enabled = lockAvailable, onChange = onLock,
            )
            Toggle(R.string.block_screenshots, R.string.block_screenshots_about, state.blockScreenshots) { on -> onChange { it.copy(blockScreenshots = on) } }
        }
        SectionTitle(stringResource(R.string.your_servers))
        Group {
            Line(R.string.transfer_save, R.string.transfer_save_about, "transfer-save", transfer.save)
            Line(R.string.transfer_bring, R.string.transfer_bring_about, "transfer-bring", transfer.bring)
        }
        SectionTitle(stringResource(R.string.festive))
        Group {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.festive_about), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val names = mapOf(FestiveMode.Auto to R.string.festive_auto, FestiveMode.Always to R.string.festive_always, FestiveMode.Off to R.string.festive_off)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    FestiveMode.entries.forEachIndexed { i, mode ->
                        SegmentedButton(state.festive == mode, { onChange { it.copy(festive = mode) } }, SegmentedButtonDefaults.itemShape(i, FestiveMode.entries.size)) {
                            Text(stringResource(names.getValue(mode)), maxLines = 1)
                        }
                    }
                }
            }
        }
        SectionTitle(stringResource(R.string.about))
        Group { Reading.entries.forEach { Line(it.title, null, "read-${it.name}") { onRead(it) } } }
        Text(
            "VPSBuddy ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 24.dp, bottom = 24.dp),
        )
    }
}

@Composable
private fun Group(content: @Composable () -> Unit) =
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = Rounded, modifier = Modifier.fillMaxWidth()) { Column { content() } }

@Composable
private fun Line(title: Int, about: Int?, tag: String, onClick: () -> Unit) = Column(Modifier.fillMaxWidth().clickable(onClick = onClick).testTag(tag).padding(16.dp)) {
    Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
    if (about != null) Text(stringResource(about), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Toggle(title: Int, about: Int, on: Boolean, enabled: Boolean = true, tag: String = "", onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange).testTag(tag).padding(16.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
) {
    Column(Modifier.weight(1f)) {
        Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(about), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, null, enabled = enabled)
}
