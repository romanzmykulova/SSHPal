package cz.netbite.sshpal.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.guide.Asked
import cz.netbite.sshpal.guide.Typed
import cz.netbite.sshpal.guide.VisitResult
import cz.netbite.sshpal.guide.VisitState
import cz.netbite.sshpal.guide.VisitStep
import cz.netbite.sshpal.ssh.Reach
import cz.netbite.sshpal.ui.theme.MonoSmall
import cz.netbite.sshpal.ui.theme.status
import kotlinx.coroutines.delay

/** Pages for somebody who never saw a terminal. */
sealed interface GuideRoute : Route {
    data object Start : GuideRoute
    data object Key : GuideRoute
    data object Address : GuideRoute
}

@Composable
fun GuideScreens(app: SshPalApp, nav: Navigator, route: GuideRoute) {
    val context = LocalContext.current
    when (route) {
        GuideRoute.Start -> GuidePage(stringResource(R.string.app_name), null, nav::back) { FirstServerPart(app, nav) }
        GuideRoute.Key -> {
            val key by produceState<Result<String>?>(null) { value = runCatching { app.guide.waitingKey() } }
            var provider by remember { mutableStateOf(Provider.entries.firstOrNull { it.name == app.guide.provider }) }
            KeyPage(
                key, provider, { provider = it; app.guide.provider = it.name },
                onCopy = { copyOpenly(context, it) }, onShare = { shareText(context, it) }, onBack = nav::back,
                onReady = { app.guide.begin(withPassword = false); nav.open(GuideRoute.Address) },
                onLater = { nav.show(Route.Servers); nav.back() },
            )
        }
        GuideRoute.Address -> {
            val state by app.guide.visit.collectAsStateWithLifecycle()
            LaunchedEffect(state.done) {
                state.done?.let {
                    app.guide.finish()
                    app.setups.added(it)
                    nav.show(SetupRoute.Found(it))
                }
            }
            AddressPage(
                state, { app.guide.type(address = it) }, { app.guide.type(user = it) }, onGo = app.guide::go,
                onTrust = app.guide::answerTrust, onSecret = app.guide::answerSecret,
                onBack = { app.guide.stop(); nav.back() },
            )
        }
    }
}

/** Nobody needs to hide a public key, so it goes to the clipboard like any other text. */
private fun copyOpenly(context: Context, text: String) =
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("VPSBuddy", text))

/** What the list of servers shows while it is empty. */
@Composable
fun FirstServerPart(app: SshPalApp, nav: Navigator, onBring: (() -> Unit)? = null) {
    val waits by produceState(false) { value = runCatching { app.guide.keyWaits() }.getOrDefault(false) }
    FirstServer(
        waits, onRent = { nav.open(GuideRoute.Key) }, onHave = { app.guide.begin(withPassword = true); nav.open(GuideRoute.Address) },
        onExpert = { nav.open(Route.EditServer(null)) }, onBring = onBring,
    )
}

@Composable
fun FirstServer(keyWaits: Boolean, onRent: () -> Unit, onHave: () -> Unit, onExpert: () -> Unit, onBring: (() -> Unit)?) =
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(stringResource(R.string.guide_headline), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
        Quiet(stringResource(R.string.guide_about))
        ChoiceCard(
            stringResource(if (keyWaits) R.string.guide_waiting else R.string.guide_rent),
            stringResource(if (keyWaits) R.string.guide_waiting_about else R.string.guide_rent_about),
            Modifier.testTag("guide-rent"), chosen = keyWaits, onClick = onRent,
        )
        ChoiceCard(stringResource(R.string.guide_have), stringResource(R.string.guide_have_about), Modifier.testTag("guide-have"), onClick = onHave)
        Column {
            QuietButton(stringResource(R.string.guide_expert), Modifier.testTag("guide-expert"), onExpert)
            if (onBring != null) QuietButton(stringResource(R.string.transfer_bring), onClick = onBring)
        }
    }

/** Where a provider takes the key; names in plain text only. */
enum class Provider(val label: String?, val hint: Int) {
    Hetzner("Hetzner", R.string.guide_hetzner),
    DigitalOcean("DigitalOcean", R.string.guide_digitalocean),
    Hostinger("Hostinger", R.string.guide_hostinger),
    Contabo("Contabo", R.string.guide_contabo),
    Ovh("OVHcloud", R.string.guide_ovh),
    Other(null, R.string.guide_other_hint),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyPage(
    key: Result<String>?, provider: Provider?, onProvider: (Provider) -> Unit, onCopy: (String) -> Unit, onShare: (String) -> Unit,
    onBack: () -> Unit, onReady: () -> Unit, onLater: () -> Unit,
) {
    val line = key?.getOrNull()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }
    GuidePage(
        stringResource(R.string.guide_key), stringResource(R.string.guide_step, 1), onBack,
        bottom = {
            MainButton(stringResource(R.string.guide_ready), Modifier.testTag("guide-ready"), enabled = line != null, onClick = onReady)
            QuietButton(stringResource(R.string.guide_later), onClick = onLater)
        },
    ) {
        Quiet(stringResource(R.string.guide_key_about))
        if (key?.isFailure == true) NoteCard(stringResource(R.string.guide_key_failed), null, color = MaterialTheme.status.bad)
        else Surface(shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
            SelectionContainer { Text(line ?: stringResource(R.string.guide_key_making), Modifier.padding(12.dp).testTag("guide-key"), style = MonoSmall) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton({ line?.let(onCopy); copied = true }, Modifier.testTag("guide-copy"), enabled = line != null) { Text(stringResource(if (copied) R.string.guide_copied else R.string.guide_copy)) }
            FilledTonalButton({ line?.let(onShare) }, enabled = line != null) { Text(stringResource(R.string.guide_send)) }
        }
        Text(stringResource(R.string.guide_where), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Provider.entries.forEach { p -> FilterChip(p == provider, { onProvider(p) }, { Text(p.label ?: stringResource(R.string.guide_other)) }, Modifier.testTag("provider:${p.name}")) }
        }
        if (provider != null) Surface(shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(provider.hint), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

const val SHORTEST_PASSWORD = 12

@Composable
fun AddressPage(
    state: VisitState, onAddress: (String) -> Unit, onUser: (String) -> Unit, onGo: (password: String?, newPassword: String?) -> Unit,
    onTrust: (Boolean) -> Unit, onSecret: (String?) -> Unit, onBack: () -> Unit,
) {
    // Only here and in the call that uses them; nothing writes them down.
    var password by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var got by remember { mutableStateOf(false) }
    val result = state.result
    val asksNew = result is VisitResult.NewPasswordWanted
    val asks = state.withPassword || got || asksNew || result is VisitResult.PasswordWanted
    val typed = remember(state.address) { Typed.read(state.address) }
    val busy = state.step != null
    GuidePage(
        stringResource(R.string.guide_title), if (state.withPassword) null else stringResource(R.string.guide_step, 2), onBack,
        bottom = {
            if (state.step != null) Row(Modifier.padding(vertical = 14.dp).testTag("guide-busy"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                Text(
                    stringResource(
                        when (state.step) {
                            VisitStep.Reaching -> R.string.guide_reaching
                            VisitStep.NewPassword -> R.string.guide_changing
                            VisitStep.PuttingKey -> R.string.guide_putting
                            VisitStep.Checking -> R.string.guide_checking
                        },
                    ),
                )
            } else MainButton(
                stringResource(if (result is VisitResult.Unreachable) R.string.try_again else R.string.connect), Modifier.testTag("guide-connect"),
                enabled = typed.host.isNotEmpty() && (typed.user ?: state.user).isNotBlank() && (!asks || password.isNotEmpty()) && (!asksNew || new.length >= SHORTEST_PASSWORD),
            ) { onGo(password.takeIf { asks }, new.takeIf { asksNew }) }
        },
    ) {
        result?.let { Trouble(it) }
        Quiet(stringResource(R.string.guide_address_about))
        PlainField(state.address, { if (!busy) onAddress(it) }, stringResource(R.string.address), Modifier.testTag("guide-address"), placeholder = "203.0.113.7")
        PlainField(typed.user ?: state.user, { if (!busy && typed.user == null) onUser(it) }, stringResource(R.string.user), Modifier.testTag("guide-user"), help = stringResource(R.string.guide_user_help))
        if (asks) SecretField(password, { password = it }, stringResource(R.string.password), Modifier.testTag("guide-password"), help = stringResource(R.string.guide_password_once))
        else {
            Quiet(stringResource(R.string.guide_key_there))
            TextButton({ got = true }, Modifier.testTag("guide-got-password")) { Text(stringResource(R.string.guide_got_password)) }
        }
        if (asksNew) SecretField(new, { new = it }, stringResource(R.string.guide_new_password), Modifier.testTag("guide-new-password"), visible = true, help = stringResource(R.string.guide_new_password_short))
    }

    when (val ask = state.asked) {
        is Asked.Trust -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.guide_trust_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.guide_trust_text))
                    SelectionContainer { Text(ask.fingerprint, style = MonoSmall) }
                    Text(stringResource(R.string.guide_trust_check, typed.host))
                }
            },
            confirmButton = { Button({ onTrust(true) }) { Text(stringResource(R.string.guide_trust)) } },
            dismissButton = { TextButton({ onTrust(false) }) { Text(stringResource(R.string.cancel)) } },
        )
        is Asked.Secret -> SecretDialog(
            stringResource(R.string.password_title, typed.host), ask.question, stringResource(R.string.connect), visible = ask.visible,
            label = stringResource(R.string.answer), onDismiss = { onSecret(null) }, onDone = onSecret,
        )
        null -> Unit
    }
}

/** What happened and what to do about it. */
@Composable
private fun Trouble(result: VisitResult) {
    val (title, text) = when (result) {
        is VisitResult.Done -> return
        is VisitResult.PasswordWanted ->
            if (result.wrong) stringResource(R.string.guide_password_wrong) to stringResource(R.string.guide_password_wrong_about)
            else if (result.keyOpened) stringResource(R.string.guide_key_opened) to stringResource(R.string.guide_key_opened_about)
            else stringResource(R.string.guide_key_unknown) to stringResource(R.string.guide_key_unknown_about)
        is VisitResult.NewPasswordWanted -> stringResource(R.string.guide_new_password) to listOfNotNull(
            result.refused?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.guide_new_password_refused, it) }, stringResource(R.string.guide_new_password_about),
        ).joinToString("\n\n")
        VisitResult.KeyIgnored -> stringResource(R.string.guide_key_ignored) to stringResource(R.string.guide_key_ignored_about)
        is VisitResult.CannotPut -> stringResource(R.string.guide_cannot_put) to
            if (result.words.isBlank()) stringResource(R.string.guide_cannot_put_silent) else stringResource(R.string.guide_cannot_put_words, result.words)
        is VisitResult.Unreachable -> when (result.why) {
            Reach.NoSuchName -> stringResource(R.string.guide_no_name) to stringResource(R.string.guide_no_name_about)
            Reach.NotSsh -> stringResource(R.string.guide_not_server) to stringResource(R.string.guide_not_server_about)
            else -> stringResource(R.string.guide_no_answer) to stringResource(R.string.guide_no_answer_about)
        }
        VisitResult.NoKey -> stringResource(R.string.guide_no_key) to stringResource(R.string.guide_key_failed)
        VisitResult.OtherIdentity -> stringResource(R.string.guide_other_identity) to stringResource(R.string.guide_other_identity_about)
        VisitResult.NotTrusted -> stringResource(R.string.guide_not_trusted) to stringResource(R.string.guide_not_trusted_about)
    }
    NoteCard(title, text, Modifier.testTag("guide-trouble"))
}
