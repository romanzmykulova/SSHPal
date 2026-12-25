package cz.netbite.sshpal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.netbite.sshpal.R
import cz.netbite.sshpal.term.CleanText
import cz.netbite.sshpal.term.Passage
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.copyPrivately
import cz.netbite.sshpal.term.isAgent
import cz.netbite.sshpal.ui.theme.MonoSmall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What an agent wrote, as text to read; [raw], the window as it is, stays one tap away and is all there is for other programs. */
@Composable
fun AgentText(connection: ServerConnection, onClose: () -> Unit, raw: @Composable () -> Unit) {
    val context = LocalContext.current
    var asIs by remember { mutableStateOf(connection.windows.value.firstOrNull { it.active }?.isAgent != true) }
    if (asIs) return raw()
    var passages by remember { mutableStateOf<List<Passage>?>(null) }
    var onlyScreen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(150)
        val said = connection.paneText()
        if (said == null) asIs = true else {
            onlyScreen = said.onlyScreen
            passages = withContext(Dispatchers.Default) { CleanText.of(said.text, said.width) }
            // Nothing recognised is no reason to show an empty page.
            if (passages.isNullOrEmpty()) asIs = true
        }
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        AgentTextView(passages, onlyScreen, { copyPrivately(context, it); onClose() }, { asIs = true }, onClose)
    }
}

@Composable
fun AgentTextView(passages: List<Passage>?, onlyScreen: Boolean, onCopyAll: (String) -> Unit, onRaw: () -> Unit, onClose: () -> Unit) = Page(
    stringResource(R.string.clean_text), onClose,
    actions = {
        TextButton(onRaw, Modifier.testTag("text-raw")) { Text(stringResource(R.string.clean_text_raw)) }
        IconButton({ passages?.let { all -> onCopyAll(all.joinToString("\n\n") { it.text }) } }) { Icon(Icons.Outlined.ContentCopy, stringResource(R.string.copy_all)) }
    },
) { padding ->
    val scroll = rememberScrollState()
    var shown by remember { mutableIntStateOf(0) }
    LaunchedEffect(passages, scroll.maxValue) {
        // Start at the end, where the conversation is.
        if (scroll.maxValue != Int.MAX_VALUE && shown < 2 && passages != null) { scroll.scrollTo(scroll.maxValue); shown++ }
    }
    SelectionContainer(Modifier.fillMaxSize().padding(padding)) {
        Column(Modifier.verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 8.dp).testTag("clean-text"), Arrangement.spacedBy(12.dp)) {
            if (onlyScreen) Text(stringResource(R.string.clean_text_screen_only), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            passages?.forEach { p ->
                if (p.code) Column(Modifier.fillMaxWidth().clip(Rounded).background(MaterialTheme.colorScheme.surfaceContainerHigh).horizontalScroll(rememberScrollState()).padding(12.dp)) {
                    Text(p.text, style = MonoSmall, color = MaterialTheme.colorScheme.onSurface, softWrap = false)
                } else Text(p.text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
            }
        }
    }
}
