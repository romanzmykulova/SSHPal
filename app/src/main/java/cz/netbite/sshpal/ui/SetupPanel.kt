package cz.netbite.sshpal.ui

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.guide.Agent
import cz.netbite.sshpal.guide.Run
import cz.netbite.sshpal.guide.SetupState
import cz.netbite.sshpal.guide.SetupStep
import cz.netbite.sshpal.guide.SignIn
import cz.netbite.sshpal.guide.Stop
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.copyPrivately
import cz.netbite.sshpal.ui.theme.Mono
import cz.netbite.sshpal.ui.theme.status
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Under the terminal while an agent is being set up there; takes no room at any other time. */
@Composable
fun SetupUnderTerminal(app: SshPalApp, nav: Navigator, serverId: Long, connection: ServerConnection, onDraft: (String) -> Unit) {
    val state by app.setups.state(serverId).collectAsStateWithLifecycle()
    val link by connection.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var said by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(said) { if (said != null) { delay(6_000); said = null } }
    LaunchedEffect(serverId, link.hasLink) { if (link.hasLink) app.setups.mayOffer(serverId) }
    LaunchedEffect(serverId, state.run) {
        if (state.run == null || state.run?.phase == Run.Phase.Jobs) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (connection.state.value.hasLink) app.setups.check(serverId)?.let { nav.show(Route.Terminal(it)) }
                delay(2_000)
            }
        }
    }
    if (!link.hasLink) return
    if (state.run == null && !state.offer) return RequestsUnderTerminal(app, nav, serverId, connection)
    SetupPanel(
        state, said,
        onPut = { nav.open(SetupRoute.Found(serverId)) },
        onDismiss = { app.setups.dismiss(serverId) },
        onAgain = { scope.launch { app.setups.again(serverId) } },
        onOpen = { if (!openPage(context, it)) said = R.string.sign_in_no_browser },
        onCopy = { copyPrivately(context, it) },
        onPaste = {
            val code = SignIn.codeFrom(context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString())
            if (code == null) said = R.string.sign_in_no_code
            else scope.launch { if (!app.setups.giveCode(serverId, code)) said = R.string.sign_in_gone }
        },
        onJob = { app.setups.dismiss(serverId); onDraft(it) },
    )
}

private fun openPage(context: Context, address: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE))
    true
} catch (_: ActivityNotFoundException) {
    false
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupPanel(
    state: SetupState, said: Int?, onPut: () -> Unit, onDismiss: () -> Unit, onAgain: () -> Unit,
    onOpen: (String) -> Unit, onCopy: (String) -> Unit, onPaste: () -> Unit, onJob: (String) -> Unit,
) {
    val run = state.run
    if (run == null) {
        if (state.offer) UnderPanel(stringResource(R.string.offer_title), null) {
            Words(stringResource(R.string.offer_about))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onPut, Modifier.testTag("offer-put")) { Text(stringResource(R.string.found_put)) }
                TextButton(onDismiss, Modifier.testTag("offer-no")) { Text(stringResource(R.string.not_now)) }
            }
        }
        return
    }
    val agent = run.agent
    val progress = state.progress
    // The word of a script that begins right now is a moment on its way; much later nothing began at all.
    var late by remember(run) { mutableStateOf(false) }
    LaunchedEffect(run, progress == null) { late = false; if (progress == null) { delay(20_000); late = true } }
    when {
        run.phase == Run.Phase.Jobs -> UnderPanel(stringResource(R.string.jobs_title), onDismiss) {
            Words(stringResource(R.string.jobs_about, agent.label))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((name, text) in JOBS) {
                    val request = stringResource(text)
                    SuggestionChip({ onJob(request) }, { Text(stringResource(name)) }, Modifier.testTag("job"))
                }
                SuggestionChip({ onJob("") }, { Text(stringResource(R.string.jobs_own)) })
            }
        }
        state.trouble != null || (progress == null && late) -> UnderPanel(stringResource(R.string.setup_waiting, agent.label), onDismiss) {
            Words(state.trouble?.takeIf { it.isNotBlank() } ?: stringResource(R.string.setup_waiting_about))
            Button(onAgain) { Text(stringResource(R.string.setup_go_on)) }
        }
        progress?.stop != null -> UnderPanel(stringResource(R.string.setup_stopped), onDismiss, MaterialTheme.status.warn) {
            Words(whyStopped(progress.stop, agent) + " " + stringResource(R.string.setup_nothing_lost))
            Button(onAgain, Modifier.testTag("setup-again")) { Text(stringResource(R.string.try_again)) }
        }
        progress?.step == SetupStep.SignIn -> SignInPanel(agent, state.signIn, said, onOpen, onCopy, onPaste)
        else -> UnderPanel(
            when (progress?.step) {
                SetupStep.Tools -> stringResource(R.string.setup_tools)
                SetupStep.Install, SetupStep.Note -> stringResource(R.string.setup_installing, agent.label)
                else -> stringResource(R.string.setup_preparing)
            },
            null,
        ) {
            if (progress == null && run.sudo && run.phase == Run.Phase.Admin) Words(stringResource(R.string.setup_sudo))
            Words(stringResource(R.string.setup_wait))
        }
    }
}

@Composable
private fun SignInPanel(agent: Agent, seen: SignIn?, said: Int?, onOpen: (String) -> Unit, onCopy: (String) -> Unit, onPaste: () -> Unit) = UnderPanel(stringResource(R.string.sign_in_title, agent.label), null) {
    if (agent == Agent.Codex) Text(stringResource(R.string.sign_in_codex), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.status.warn)
    val page = seen?.page
    val code = seen?.code
    if (page == null) Words(stringResource(if (seen?.choose == true) R.string.sign_in_choose else R.string.sign_in_no_page, agent.label))
    if (!agent.codeComesBack && code != null) Surface(shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
        SelectionContainer {
            Text(code, Modifier.padding(10.dp).testTag("sign-in-code"), style = TextStyle(fontFamily = Mono, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, letterSpacing = 1.5.sp))
        }
    }
    if (page != null) {
        if (agent.codeComesBack || code == null) Button({ onOpen(page) }, Modifier.fillMaxWidth().testTag("sign-in-open")) { Text(stringResource(R.string.sign_in_open)) }
        else Button({ onCopy(code); onOpen(page) }, Modifier.fillMaxWidth().testTag("sign-in-copy-open")) { Text(stringResource(R.string.sign_in_copy_open)) }
    }
    if (agent.codeComesBack && page != null) OutlinedButton(onPaste, Modifier.fillMaxWidth().testTag("sign-in-paste")) { Text(stringResource(R.string.sign_in_paste)) }
    if (said != null) Text(stringResource(said), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.status.warn)
    // Below the buttons: with large text these must not be the ones to scroll away.
    Words(stringResource(R.string.sign_in_about, agent.maker))
}

@Composable
private fun whyStopped(stop: Stop, agent: Agent) = when (stop) {
    Stop.Packages -> stringResource(R.string.stop_packages)
    Stop.User -> stringResource(R.string.stop_user)
    Stop.Key -> stringResource(R.string.stop_key)
    Stop.Rights -> stringResource(R.string.stop_rights)
    Stop.Download -> stringResource(R.string.stop_download, agent.maker)
    Stop.Installer -> stringResource(R.string.stop_installer, agent.maker)
    Stop.Memory -> stringResource(R.string.stop_memory)
    Stop.Missing -> stringResource(R.string.stop_missing)
    Stop.SignIn -> stringResource(R.string.stop_sign_in)
    Stop.Interrupted -> stringResource(R.string.stop_interrupted)
    Stop.Other -> stringResource(R.string.stop_other)
}

private val JOBS = listOf(
    R.string.jobs_website to R.string.jobs_website_text, R.string.jobs_backup to R.string.jobs_backup_text,
    R.string.jobs_safe to R.string.jobs_safe_text, R.string.jobs_minecraft to R.string.jobs_minecraft_text,
)

@Composable
fun Words(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun UnderPanel(title: String, onClose: (() -> Unit)?, color: Color = Color.Unspecified, content: @Composable ColumnScope.() -> Unit) = Surface(
    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
    // The terminal above has to stay readable, also with large text or on a phone held sideways.
    modifier = Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.5f).dp).testTag("setup-panel"),
) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = color)
            if (onClose != null) IconButton(onClose) { Icon(Icons.Default.Close, stringResource(R.string.guide_close)) }
        }
        content()
    }
}
