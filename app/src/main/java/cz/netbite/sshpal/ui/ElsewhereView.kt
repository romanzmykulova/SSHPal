package cz.netbite.sshpal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.term.Look
import cz.netbite.sshpal.term.TmuxPlace
import cz.netbite.sshpal.term.TmuxSession

/** How many earlier conversations are shown at once. */
private const val LATEST = 3

/** What `claude` offers its earlier conversations with. */
const val RESUME = "claude --resume"

/**
 * What else there is on the server: sessions of other tmux servers to join with a tap, what cannot be joined and why,
 * earlier Claude conversations, and at the end where was looked.
 */
@Composable
fun ElsewhereView(look: Look, here: TmuxPlace?, /** Whether a session of the tmux at [here] is open. */ open: Boolean, modifier: Modifier = Modifier, /** False where they are listed already. */ places: Boolean = true, onJoin: (TmuxPlace?, TmuxSession) -> Unit, onTalk: (String) -> Unit) =
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val context = LocalContext.current
        if (places) OtherPlaces(look, here, open, onJoin = onJoin)
        for (user in look.locked) Note(stringResource(R.string.tmux_locked, user))
        if (look.outside.isNotEmpty()) Note(
            look.outside.joinToString("\n") { context.getString(R.string.outside, it.program, Paths.shown(it.folder)) } + "\n" + stringResource(R.string.outside_why),
        )
        // Its conversations belong to the login user; in somebody else's tmux another person's Claude would open.
        if (here == null && look.talks.isNotEmpty()) {
            Heading(stringResource(R.string.talks))
            Note(stringResource(R.string.talks_about, RESUME))
            var all by rememberSaveable { mutableStateOf(false) }
            for (talk in if (all) look.talks else look.talks.take(LATEST)) Choice(Paths.shown(talk.folder), stringResource(R.string.session_used, duration(context, look.now - talk.at)), "talk:${talk.folder}") { onTalk(talk.folder) }
            if (!all && look.talks.size > LATEST) TextButton({ all = true }, Modifier.testTag("all-talks")) { Text(stringResource(R.string.show_all, look.talks.size)) }
        }
        val since = look.at(here)?.since
        val socket = here?.socket ?: look.socket
        val user = here?.user ?: look.user
        Text(
            if (since == null) stringResource(R.string.looked_nothing, user, socket) else stringResource(R.string.looked, user, socket, duration(context, look.now - since)),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("looked"),
        )
    }

/** Sessions of other tmux servers and, for root, of other users. */
@Composable
fun OtherPlaces(look: Look, here: TmuxPlace?, /** Whether a session of the tmux at [here] is open. */ open: Boolean, modifier: Modifier = Modifier, onJoin: (TmuxPlace?, TmuxSession) -> Unit) {
    val context = LocalContext.current
    val others = look.places.filter { !open || it.place != here }
    if (others.isNotEmpty()) Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading(stringResource(R.string.elsewhere))
        for (found in others) for (s in found.sessions) {
            val whose = found.place.let { if (it == null) stringResource(R.string.tmux_usual, look.user) else if (it.user != null) stringResource(R.string.tmux_of, it.user) else stringResource(R.string.tmux_other, it.socket) }
            val used = if (s.activity > 0) stringResource(R.string.session_used, duration(context, look.now - s.activity)) else null
            Choice(Paths.shown(s.name), listOfNotNull(whose, pluralStringResource(R.plurals.windows, s.windows, s.windows), used).joinToString(" · "), "elsewhere:${s.name}") { onJoin(found.place, s) }
        }
    }
}

@Composable
private fun Heading(text: String) = Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Choice(title: String, about: String, tag: String, onClick: () -> Unit) =
    Surface(onClick, shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Column(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.Center, Alignment.Start) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
