package cz.netbite.sshpal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.guide.Rights
import cz.netbite.sshpal.guide.ServerLook
import cz.netbite.sshpal.guide.Started
import cz.netbite.sshpal.ui.theme.MonoSmall
import cz.netbite.sshpal.ui.theme.status
import kotlinx.coroutines.launch

/** What the agent of a server may do, and the change of it. */
data class RightsRoute(val server: Long) : Route

@Composable
fun RightsScreen(app: SshPalApp, nav: Navigator, route: RightsRoute) {
    val server by app.repository.dao.observe(route.server).collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    var all by remember { mutableStateOf<Boolean?>(null) }
    var trouble by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(route.server) {
        all = app.requests.mayAll(route.server)
        if (all == null) trouble = R.string.rights_unknown
    }
    RightsPage(all, server?.username?.takeIf(ServerLook.NAME::matches), server?.name.orEmpty(), trouble, busy, nav::back) { script ->
        busy = true
        trouble = null
        scope.launch {
            when (val started = app.requests.change(route.server, script)) {
                is Started.At -> nav.show(Route.Terminal(started.admin))
                Started.Busy -> { busy = false; trouble = R.string.request_busy }
                Started.Not -> { busy = false; trouble = R.string.request_failed }
            }
        }
    }
}

/** @param all what it may do now, null while nobody knows */
@Composable
fun RightsPage(all: Boolean?, user: String?, server: String, trouble: Int?, busy: Boolean, onBack: () -> Unit, onChange: (String) -> Unit) {
    val script = remember(all, user) { if (all == null || user == null) null else Rights.script(user, !all) }
    GuidePage(
        stringResource(R.string.rights_page), server, onBack,
        bottom = {
            if (script != null) MainButton(stringResource(if (all == true) R.string.rights_take else R.string.rights_give), Modifier.testTag("rights-change"), enabled = !busy) { onChange(script) }
            // What stands above is the word of the agent's own user.
            if (all == false && user != null && !busy) QuietButton(stringResource(R.string.rights_make_sure), Modifier.testTag("rights-make-sure")) { onChange(Rights.script(user, false)) }
        },
    ) {
        if (trouble != null) NoteCard(
            stringResource(trouble), stringResource(when (trouble) { R.string.rights_unknown -> R.string.rights_unknown_about; R.string.request_busy -> R.string.request_busy_about; else -> R.string.request_failed_about }), color = MaterialTheme.status.bad,
        )
        if (script == null) {
            if (trouble == null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                Quiet(stringResource(R.string.found_looking))
            }
            return@GuidePage
        }
        Text(stringResource(if (all == true) R.string.rights_now_all else R.string.rights_now_asks), Modifier.testTag("rights-now"), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        if (all == true) NoteCard(stringResource(R.string.rights_take_care), stringResource(R.string.rights_take_about), color = MaterialTheme.colorScheme.onSurface)
        else NoteCard(stringResource(R.string.rights_give_care), stringResource(R.string.rights_give_about))
        Quiet(stringResource(R.string.rights_commands))
        Surface(shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
            SelectionContainer { Text(script, Modifier.padding(12.dp), style = MonoSmall) }
        }
    }
}
