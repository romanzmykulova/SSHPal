package cz.netbite.sshpal.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.monitor.Level
import cz.netbite.sshpal.ui.theme.MonoBody
import cz.netbite.sshpal.ui.theme.status

val Rounded = RoundedCornerShape(12.dp)
private val PAGE_WIDTH = 760.dp

@Composable
fun levelColor(level: Level): Color = when (level) {
    Level.Fine -> MaterialTheme.status.fine
    Level.Warn, Level.Unknown -> MaterialTheme.status.warn
    Level.Bad -> MaterialTheme.status.bad
    Level.Info -> MaterialTheme.status.quiet
}

@Composable
fun Dot(color: Color, size: Dp = 9.dp, modifier: Modifier = Modifier) =
    Box(modifier.size(size).clip(CircleShape).background(color))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(
    title: String,
    onBack: (() -> Unit)?,
    subtitle: String? = null,
    snackbar: SnackbarHostState? = null,
    actions: @Composable RowScope.() -> Unit = {},
    floating: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (subtitle != null) {
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                    }
                },
                actions = actions,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        snackbarHost = { if (snackbar != null) SnackbarHost(snackbar) },
        floatingActionButton = floating,
        content = { inside ->
            // Lines longer than this are hard to follow, for example on a tablet.
            BoxWithConstraints {
                val beside = ((maxWidth - PAGE_WIDTH) / 2).coerceAtLeast(0.dp)
                content(
                    PaddingValues(
                        inside.calculateStartPadding(LocalLayoutDirection.current) + beside, inside.calculateTopPadding(),
                        inside.calculateEndPadding(LocalLayoutDirection.current) + beside, inside.calculateBottomPadding(),
                    ),
                )
            }
        },
    )
}

/** A field for addresses, names of things on the server and commands: no autocorrection. */
@Composable
fun PlainField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    help: String? = null,
    error: Boolean = false,
    number: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = 1,
    style: TextStyle = MonoBody,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it, style = style) } },
        supportingText = help?.let { { Text(it) } },
        isError = error,
        modifier = modifier.fillMaxWidth(),
        singleLine = maxLines == 1,
        minLines = minLines,
        maxLines = maxLines,
        textStyle = style,
        shape = Rounded,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = if (number) KeyboardType.Number else KeyboardType.Ascii,
        ),
    )
}

@Composable
fun ConfirmDialog(title: String, text: String, action: String, onDismiss: () -> Unit, danger: Boolean = true, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            Button(
                onClick = { onDismiss(); onConfirm() },
                colors = if (danger) {
                    ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)
                } else ButtonDefaults.buttonColors(),
            ) { Text(action) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun NameDialog(title: String, initial: String, action: String, onDismiss: () -> Unit, allowEmpty: Boolean = false, help: String? = null, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { PlainField(text, { text = it }, stringResource(R.string.name), help = help) },
        confirmButton = {
            Button({ onDismiss(); onDone(text.trim()) }, enabled = allowEmpty || text.isNotBlank()) { Text(action) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) = Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp),
)

/** One of a few things people come for most. [about] is spoken; on the screen the word and the picture have to do. */
class Tile(val text: Int, val icon: ImageVector, val about: Int, val tag: String, val onClick: () -> Unit)

/** Side by side, and in two rows where large text leaves no room for the words. */
@Composable
fun Tiles(tiles: List<Tile>, modifier: Modifier = Modifier) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val each = 76.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val columns = (maxWidth / each).toInt().coerceIn(1, tiles.size).let { if (it == 3 && tiles.size == 4) 2 else it }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in tiles.chunked(columns)) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (t in row) Column(
                Modifier.weight(1f).fillMaxHeight().heightIn(min = 72.dp).clip(Rounded).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable(onClickLabel = stringResource(t.about), role = Role.Button, onClick = t.onClick).testTag(t.tag).padding(horizontal = 4.dp, vertical = 10.dp),
                Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
            ) {
                Icon(t.icon, null, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(t.text), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

fun shareText(context: Context, text: String) {
    context.startActivity(
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null),
    )
}
