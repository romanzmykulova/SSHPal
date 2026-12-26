package cz.netbite.sshpal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.guide.Admin
import cz.netbite.sshpal.guide.Agent
import cz.netbite.sshpal.guide.ServerLook
import cz.netbite.sshpal.guide.Setup
import cz.netbite.sshpal.guide.SetupStep
import cz.netbite.sshpal.guide.runAsMyself
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.ui.theme.MonoSmall
import cz.netbite.sshpal.ui.theme.status
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** From the first look at a new server to the yes that sets an agent up. */
sealed interface SetupRoute : Route {
    val server: Long

    data class Found(override val server: Long) : SetupRoute
    data class Choose(override val server: Long) : SetupRoute
    data class Plan(override val server: Long, val agent: Agent) : SetupRoute
}

@Composable
fun SetupScreens(app: SshPalApp, nav: Navigator, route: SetupRoute) {
    val id = route.server
    val server by app.repository.dao.observe(id).collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    var look by remember { mutableStateOf(app.setups.seen(id)) }
    var failed by remember { mutableStateOf(false) }
    val connection = remember(id) { app.connections.get(id) }
    LaunchedEffect(id) {
        if (look != null && route !is SetupRoute.Found) return@LaunchedEffect
        app.connections.open(id)
        val state = withTimeoutOrNull(45_000) { connection.state.first { it.hasLink || it is ConnState.Failed || it is ConnState.AskSecret || it is ConnState.AskTrust } }
        val read = if (state?.hasLink == true) app.setups.look(id) else null
        if (read != null) look = read else failed = look == null
    }
    val terminal = { nav.show(Route.Terminal(id)) }
    when (route) {
        is SetupRoute.Found -> FoundPage(
            look, failed, server?.host.orEmpty(), onBack = nav::back,
            onPut = { nav.open(SetupRoute.Choose(id)) },
            onOpen = { agent ->
                app.setups.dismiss(id)
                connection.runAsMyself("~/${agent.path}")
                terminal()
            },
            onTerminal = { if (look != null) app.setups.dismiss(id); terminal() },
        )
        is SetupRoute.Choose -> look?.let { ChoosePage(it, nav::back) { agent -> nav.open(SetupRoute.Plan(id, agent)) } }
        is SetupRoute.Plan -> look?.let { seen ->
            var own by remember { mutableStateOf(seen.admin != Admin.None) }
            var all by remember { mutableStateOf(false) }
            var line by remember { mutableStateOf<String?>(null) }
            var starting by remember { mutableStateOf(false) }
            var trouble by remember { mutableStateOf<String?>(null) }
            var noKey by remember { mutableStateOf(false) }
            LaunchedEffect(id) { line = runCatching { app.setups.publicLine(id) }.getOrNull(); noKey = line == null }
            if (noKey) GuidePage(stringResource(R.string.plan_title), stringResource(R.string.plan_subtitle), nav::back) { NoteCard(stringResource(R.string.guide_no_key), stringResource(R.string.guide_key_failed), color = MaterialTheme.status.bad) }
            val setup = remember(own, all, line) { line?.let { Setup.plan(seen, route.agent, own, it, all) } }
            if (setup != null) PlanPage(seen, setup, own, { own = it }, starting, trouble, nav::back, all = all, onAll = { all = it }) {
                starting = true
                scope.launch {
                    if (app.setups.begin(id, setup, seen)) terminal()
                    else {
                        trouble = app.setups.state(id).value.trouble.orEmpty()
                        app.setups.dismiss(id)
                        starting = false
                    }
                }
            }
        }
    }
}

@Composable
private fun Rows(vararg rows: Triple<String, String, Color?>) = Surface(shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
    Column {
        rows.forEachIndexed { i, (name, value, color) ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(name, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, Modifier.weight(1f), textAlign = TextAlign.End, color = color ?: MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

/** As providers write it: whole numbers from 3 GB up. */
private fun gb(kb: Long) = (kb / 1024.0 / 1024.0).let { if (it >= 2.8) String.format(Locale.ROOT, "%.0f", it) else String.format(Locale.ROOT, "%.1f", it).removeSuffix(".0") }

@Composable
fun FoundPage(look: ServerLook?, failed: Boolean, host: String, onBack: () -> Unit, onPut: () -> Unit, onOpen: (Agent) -> Unit, onTerminal: () -> Unit) {
    val agent = look?.agents?.firstOrNull()
    val put = look != null && look.agents.isEmpty() && look.canSetUp
    GuidePage(
        stringResource(R.string.found_title), host, onBack,
        bottom = {
            if (agent != null) MainButton(stringResource(R.string.found_open, agent.label), Modifier.testTag("found-open")) { onOpen(agent) }
            else if (put) MainButton(stringResource(R.string.found_put), Modifier.testTag("found-put"), onClick = onPut)
            if (agent != null || put) QuietButton(stringResource(R.string.found_terminal), Modifier.testTag("found-terminal"), onTerminal)
            else if (look != null || failed) MainButton(stringResource(R.string.found_open_terminal), Modifier.testTag("found-terminal"), onClick = onTerminal)
        },
    ) {
        if (look == null) {
            if (failed) NoteCard(stringResource(R.string.found_no_link), stringResource(R.string.found_no_link_about))
            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                Quiet(stringResource(R.string.found_looking))
            }
            return@GuidePage
        }
        Text(
            if (agent != null) stringResource(R.string.found_agent, look.agents.joinToString { it.label }) else stringResource(if (look.sessions > 0) R.string.found_sessions else if (look.canSetUp) R.string.found_fresh else R.string.found_empty),
            style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.testTag("found"),
        )
        val unknown = stringResource(R.string.found_unknown)
        val small = look.agents.isEmpty() && look.small(Agent.Claude)
        Rows(
            Triple(stringResource(R.string.found_system), look.system, null),
            Triple(stringResource(R.string.found_memory), look.memoryKb?.let { stringResource(R.string.found_gb, gb(it)) } ?: unknown, if (small) MaterialTheme.status.warn else null),
            Triple(stringResource(R.string.found_free), look.freeKb?.let { stringResource(R.string.found_gb, gb(it)) } ?: unknown, if ((look.freeKb ?: Long.MAX_VALUE) < 2L * 1024 * 1024) MaterialTheme.status.warn else null),
            Triple(stringResource(R.string.found_agents), look.agents.joinToString { it.label }.ifEmpty { stringResource(R.string.found_none) }, if (agent != null) MaterialTheme.status.fine else null),
        )
        Quiet(stringResource(R.string.found_only_looked))
        if (look.agents.isEmpty() && !look.canSetUp) NoteCard(
            if (look.apt) stringResource(R.string.found_no_admin, look.user) else stringResource(R.string.found_cannot), null, color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun planOf(agent: Agent) = when (agent) {
    Agent.Claude -> R.string.plan_claude
    Agent.Codex -> R.string.plan_codex
    Agent.Antigravity -> R.string.plan_antigravity
    Agent.Grok -> R.string.plan_grok
}

@Composable
fun ChoosePage(look: ServerLook, onBack: () -> Unit, onChoose: (Agent) -> Unit) {
    val possible = Agent.entries.filter { look.hindrance(it) == null }
    var chosen by remember { mutableStateOf(possible.firstOrNull { it !in look.agents } ?: possible.firstOrNull()) }
    GuidePage(
        stringResource(R.string.choose_title), stringResource(R.string.choose_more), onBack,
        bottom = { chosen?.let { agent -> MainButton(stringResource(R.string.choose_go, agent.label), Modifier.testTag("choose-go")) { onChoose(agent) } } },
    ) {
        Quiet(stringResource(R.string.choose_about))
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Agent.entries.forEach { agent ->
                val why = when (look.hindrance(agent)) {
                    ServerLook.Hindrance.Alpine -> stringResource(R.string.cannot_alpine, agent.maker)
                    ServerLook.Hindrance.Processor -> stringResource(R.string.cannot_processor, look.processor)
                    null -> null
                }
                val here = if (agent in look.agents) stringResource(R.string.choose_here) + ". " else ""
                if (why != null) NoteCard(agent.label, why, Modifier.testTag("agent:${agent.name}"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                else ChoiceCard(agent.label, here + stringResource(planOf(agent)), Modifier.semantics { role = Role.RadioButton; selected = agent == chosen }.testTag("agent:${agent.name}"), chosen = agent == chosen) { chosen = agent }
            }
        }
    }
}

@Composable
private fun wordsOf(step: SetupStep, setup: Setup, look: ServerLook): String = when (step) {
    SetupStep.Tools -> stringResource(R.string.plan_step_tools)
    SetupStep.User -> stringResource(if (look.ownUserThere) R.string.plan_step_user_there else R.string.plan_step_user, setup.user)
    SetupStep.KeepRunning -> stringResource(R.string.plan_step_running)
    SetupStep.Rights -> stringResource(R.string.plan_step_rights)
    SetupStep.Note -> stringResource(R.string.plan_step_note)
    SetupStep.Install -> stringResource(R.string.plan_step_install, setup.agent.label, setup.agent.maker)
    SetupStep.SignIn -> stringResource(R.string.plan_step_sign_in)
}

@Composable
fun PlanPage(look: ServerLook, setup: Setup, own: Boolean, onOwn: (Boolean) -> Unit, starting: Boolean, trouble: String?, onBack: () -> Unit, showCommands: Boolean = false, all: Boolean = false, onAll: (Boolean) -> Unit = {}, onYes: () -> Unit) {
    var commands by remember { mutableStateOf(showCommands) }
    val agent = setup.agent
    val small = look.small(agent)
    GuidePage(
        stringResource(R.string.plan_title), stringResource(R.string.plan_subtitle), onBack,
        bottom = { MainButton(stringResource(if (small) R.string.plan_try else R.string.plan_yes), Modifier.testTag("plan-yes"), enabled = !starting, onClick = onYes) },
    ) {
        if (trouble != null) NoteCard(stringResource(R.string.plan_failed), stringResource(R.string.plan_failed_about, trouble), color = MaterialTheme.status.bad)
        if (small) NoteCard(stringResource(R.string.plan_small), stringResource(R.string.plan_small_about, agent.maker, agent.memoryGb ?: 0, gb(look.memoryKb ?: 0)))
        Surface(shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
            Column {
                setup.steps.forEachIndexed { i, step ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text("${i + 1}", Modifier.width(28.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(wordsOf(step, setup, look), Modifier.weight(1f))
                    }
                }
            }
        }
        if (look.admin == Admin.None) Quiet(stringResource(R.string.plan_own_none, look.user))
        else {
            Decision(
                stringResource(R.string.plan_own), if (!own) stringResource(R.string.plan_own_off, look.user) else stringResource(if (all) R.string.plan_own_all else R.string.plan_own_on),
                own, !starting, careful = !own, tag = "plan-own", onChange = onOwn,
            )
            if (own) Decision(
                stringResource(R.string.rights_title), stringResource(if (all) R.string.rights_on else R.string.rights_off),
                all, !starting, careful = all, tag = "plan-all", onChange = onAll,
            )
        }
        TextButton({ commands = !commands }, Modifier.testTag("plan-commands")) { Text(stringResource(if (commands) R.string.plan_commands_hide else R.string.plan_commands)) }
        if (commands) Surface(shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
            SelectionContainer { Text(setup.shown, Modifier.padding(12.dp), style = MonoSmall) }
        }
    }
}

/** A switch with what it means now; [careful] when that is something to think about. */
@Composable
private fun Decision(title: String, about: String, on: Boolean, enabled: Boolean, careful: Boolean, tag: String, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange).testTag(tag),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(about, style = MaterialTheme.typography.bodyMedium, color = if (careful) MaterialTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, null, enabled = enabled)
}
