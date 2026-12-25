package cz.netbite.sshpal.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R

enum class Reading(val title: Int, val text: Int) {
    Privacy(R.string.privacy, R.raw.privacy),
    Licences(R.string.licences, R.raw.licences),
}

/** A text shipped with the app: paragraphs parted by empty lines, headings behind a #. */
@Composable
fun ReadingScreen(what: Reading, onBack: () -> Unit) = Page(stringResource(what.title), onBack) { padding ->
    val context = LocalContext.current
    val parts = remember(what) { context.resources.openRawResource(what.text).bufferedReader().readText().trim().split(Regex("\n\\s*\n")) }
    SelectionContainer(Modifier.padding(padding)) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp).testTag("reading")) {
            items(parts) { part ->
                if (part.startsWith("# ")) Text(part.drop(2), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.padding(top = 18.dp, bottom = 6.dp))
                else Text(part, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
            }
        }
    }
}
