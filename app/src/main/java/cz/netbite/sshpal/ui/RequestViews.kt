package cz.netbite.sshpal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.guide.Errand
import cz.netbite.sshpal.guide.Request
import cz.netbite.sshpal.guide.Started
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.ui.theme.MonoSmall
import cz.netbite.sshpal.ui.theme.status
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What an agent asks the administrator for, word by word, before it may run. */
data class RequestRoute(val server: Long, val request: Request) : Route

@Composable
fun RequestScreen(app: SshPalApp, nav: Navigator, route: RequestRoute) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var wait by remember { mutableStateOf(false) }
    val server by app.repository.dao.observe(route.server).collectAsStateWithLifecycle(null)
    RequestPage(
        route.request, busy, failed, nav::back, server = server?.let { "${it.name}, ${it.host}" }.orEmpty(),
        onYes = {
            busy = true
            failed = false
            wait = false
            scope.launch {
                when (val started = app.requests.agree(route.server, route.request)) {
                    is Started.At -> nav.show(Route.Terminal(started.admin))
                    Started.Busy -> { busy = false; wait = true }
                    Started.Not -> { busy = false; failed = true }
                }
            }
        },
        onNo = { busy = true; scope.launch { app.requests.refuse(route.server, route.request); nav.back() } },
        onRights = { nav.open(RightsRoute(route.server)) }, wait = wait,
    )
}

@Composable
fun RequestPage(request: Request, busy: Boolean, failed: Boolean, onBack: () -> Unit, onYes: () -> Unit, onNo: () -> Unit, onRights: () -> Unit = {}, server: String = "", wait: Boolean = false) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    // Nobody agrees to lines that were never on the screen.
    var read by remember(request) { mutableStateOf(false) }
    LaunchedEffect(request, scroll.value, scroll.maxValue) { if (scroll.maxValue != Int.MAX_VALUE && scroll.value >= scroll.maxValue) read = true }
    GuidePage(
        stringResource(R.string.request_page), request.name, onBack, scroll,
        bottom = {
            if (!request.hides && request.tooLong == null) {
                if (read) MainButton(stringResource(R.string.request_yes), Modifier.testTag("request-yes"), enabled = !busy, onClick = onYes)
                else MainButton(stringResource(R.string.request_read_on), Modifier.testTag("request-read-on")) { scope.launch { scroll.animateScrollBy(scroll.viewportSize * 0.8f) } }
            }
            QuietButton(stringResource(R.string.request_no), Modifier.testTag("request-no"), onNo)
        },
    ) {
        if (wait) NoteCard(stringResource(R.string.request_busy), stringResource(R.string.request_busy_about))
        if (failed) NoteCard(stringResource(R.string.request_failed), stringResource(R.string.request_failed_about), color = MaterialTheme.status.bad)
        if (request.why.isNotBlank()) {
            Text(stringResource(R.string.request_says), style = MaterialTheme.typography.titleSmall)
            Quiet(request.why)
        }
        if (request.tooLong != null) {
            NoteCard(stringResource(R.string.request_long), stringResource(R.string.request_long_about, request.tooLong), color = MaterialTheme.status.bad)
            return@GuidePage
        }
        if (request.hides) NoteCard(stringResource(R.string.request_hides), stringResource(R.string.request_hides_about), color = MaterialTheme.status.bad)
        else NoteCard(stringResource(R.string.request_care), stringResource(R.string.request_care_about))
        if (server.isNotEmpty()) Text(stringResource(R.string.request_where, server), Modifier.testTag("request-where"), style = MaterialTheme.typography.titleSmall)
        Surface(shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
            SelectionContainer { Text(request.shown, Modifier.padding(12.dp).testTag("request-text"), style = MonoSmall.copy(textDirection = TextDirection.Ltr)) }
        }
        if (!request.hides) QuietButton(stringResource(R.string.request_rights), Modifier.testTag("request-rights"), onRights)
    }
}

/** Under the terminal: what waits for a yes at the agent's server, and how an agreed one went at the administrator's. */
@Composable
fun RequestsUnderTerminal(app: SshPalApp, nav: Navigator, serverId: Long, connection: ServerConnection) {
    val waiting by app.requests.waiting(serverId).collectAsStateWithLifecycle()
    val errand by app.requests.errand(serverId).collectAsStateWithLifecycle()
    val link by connection.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(serverId) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (connection.state.value.hasLink) {
                    app.requests.look(serverId)
                    app.requests.check(serverId)
                    app.requests.checkFor(serverId)
                }
                delay(if (errand != null) 2_000 else 8_000)
            }
        }
    }
    if (!link.hasLink) return
    errand?.let { e -> ErrandPanel(e, onClose = { app.requests.done(serverId) }) { app.requests.done(serverId); nav.show(Route.Terminal(e.agentsServer)) } }
        ?: waiting.firstOrNull()?.let { r -> WaitingPanel(r) { nav.open(RequestRoute(serverId, r)) } }
}

@Composable
fun WaitingPanel(request: Request, onOpen: () -> Unit) = UnderPanel(stringResource(R.string.request_title), null) {
    Words(request.why.ifBlank { request.name })
    Button(onOpen, Modifier.testTag("request-open")) { Text(stringResource(R.string.request_look)) }
}

@Composable
fun ErrandPanel(errand: Errand, onClose: () -> Unit = {}, onBack: () -> Unit) = UnderPanel(
    stringResource(if (!errand.ended) R.string.errand_runs else when (errand.exit) { null -> R.string.errand_cut; 0 -> R.string.errand_done; else -> R.string.errand_failed }),
    onClose, if (!errand.ended || errand.exit == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.status.warn,
) {
    Words(
        stringResource(
            when {
                !errand.ended -> R.string.errand_runs_about
                !errand.asked -> if (errand.exit == 0) R.string.rights_done_about else R.string.rights_failed_about
                errand.told -> R.string.errand_done_about
                else -> R.string.errand_untold
            },
        ),
    )
    if (errand.ended) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button(onBack, Modifier.testTag("errand-back")) { Text(stringResource(R.string.errand_back)) } }
}
