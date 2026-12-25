package cz.netbite.sshpal.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.netbite.sshpal.R
import cz.netbite.sshpal.files.Content
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.files.ServerFiles
import cz.netbite.sshpal.files.Transfers
import cz.netbite.sshpal.files.Viewer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val RED = Color(0xFFE53935)

/** The person pulls a ring around what is meant; [onDone] gets a copy with the ring in it. The original stays as it is. */
@Composable
fun MarkSpot(files: ServerFiles, path: String, onBack: () -> Unit, onDone: (File) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    var trouble by remember { mutableStateOf<String?>(null) }
    /** In parts of the picture's width and height. */
    var ring by remember { mutableStateOf<Rect?>(null) }
    LaunchedEffect(path) {
        reading({ trouble = troubleText(context, it) }) {
            picture = (Viewer.load(files, path, false) as? Content.Picture)?.bitmap
            if (picture == null) trouble = context.getString(R.string.view_picture_broken)
        }
    }
    Dialog(onBack, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(trouble ?: stringResource(R.string.drawer_mark_about), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val shown = picture
                if (shown == null) { if (trouble == null) Waiting() }
                else Box(Modifier.aspectRatio(shown.width.toFloat() / shown.height, matchHeightConstraintsFirst = shown.height > shown.width)) {
                    Image(remember(shown) { shown.asImageBitmap() }, null, Modifier.fillMaxSize())
                    Canvas(
                        Modifier.fillMaxSize().testTag("mark-area").pointerInput(shown) {
                            var from = Offset.Zero
                            fun part(p: Offset) = Offset((p.x / size.width).coerceIn(0f, 1f), (p.y / size.height).coerceIn(0f, 1f))
                            detectDragGestures(onDragStart = { from = part(it) }) { change, _ ->
                                val to = part(change.position)
                                ring = Rect(minOf(from.x, to.x), minOf(from.y, to.y), maxOf(from.x, to.x), maxOf(from.y, to.y))
                            }
                        },
                    ) {
                        ring?.let { r -> drawOval(RED, Offset(r.left * size.width, r.top * size.height), Size(r.width * size.width, r.height * size.height), style = Stroke(4.dp.toPx())) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onBack) { Text(stringResource(R.string.cancel)) }
                Button(
                    { scope.launch { runCatching { withContext(Dispatchers.IO) { ringed(context, picture!!, ring!!, Paths.name(path)) } }.onSuccess(onDone).onFailure { trouble = context.getString(R.string.trouble_phone) } } },
                    Modifier.testTag("mark-ok"), enabled = picture != null && ring != null,
                ) { Text(stringResource(R.string.drawer_mark_done)) }
            }
        }
    }
}

/** Lies where shared files lie and is cleared with them. */
internal fun ringed(context: Context, picture: Bitmap, ring: Rect, name: String): File {
    val copy = picture.copy(Bitmap.Config.ARGB_8888, true)
    val stroke = maxOf(copy.width, copy.height) / 150f + 2
    Canvas(copy).drawOval(
        RectF(ring.left * copy.width, ring.top * copy.height, ring.right * copy.width, ring.bottom * copy.height),
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; color = 0xFFE53935.toInt() },
    )
    val file = File(context.cacheDir, "${Transfers.SHARED}/${System.currentTimeMillis()}").apply { mkdirs() }.resolve(Paths.fileName(name.substringBeforeLast('.') + "-marked.png", plain = true))
    file.outputStream().use { copy.compress(Bitmap.CompressFormat.PNG, 100, it) }
    return file
}
