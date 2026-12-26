package cz.netbite.sshpal.ui

import android.animation.ValueAnimator
import android.os.PowerManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp

/** The way to the drawer. While it is on the screen, and only then, the drawer looks for what agents made. */
@Composable
fun DrawerButton(app: SshPalApp, serverId: Long, onOpen: () -> Unit) {
    val drawer = remember(serverId) { app.drawers.get(serverId) }
    val things by drawer.things.collectAsStateWithLifecycle()
    val landings by drawer.landings.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(drawer) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { drawer.watch() } }
    DrawerIcon(things.count { !it.gone && !it.seen }, landings, onOpen)
}

/** A sheet of paper sinks into the tray once for every time something [landings], however much it was. It stays inside the button. */
@Composable
fun DrawerIcon(news: Int, landings: Int, onOpen: () -> Unit) {
    val context = LocalContext.current
    val fall = remember { Animatable(1f) }
    var shown by remember { mutableIntStateOf(landings) }
    LaunchedEffect(landings) {
        if (landings == shown) return@LaunchedEffect
        shown = landings
        if (!ValueAnimator.areAnimatorsEnabled() || context.getSystemService(PowerManager::class.java).isPowerSaveMode) return@LaunchedEffect
        fall.snapTo(0f)
        fall.animateTo(1f, tween(900, easing = FastOutSlowInEasing))
    }
    val spoken = if (news > 0) pluralStringResource(R.plurals.drawer_new, news, news) else stringResource(R.string.drawer)
    Box(
        Modifier.width(48.dp).fillMaxHeight().clipToBounds().clickable(onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = spoken; liveRegion = LiveRegionMode.Polite }.testTag("drawer"),
        contentAlignment = Alignment.Center,
    ) {
        if (fall.value < 1f) Box(
            Modifier.size(11.dp, 13.dp).graphicsLayer {
                translationY = (-26 + 24 * fall.value).dp.toPx()
                alpha = if (fall.value < 0.8f) 1f else (1f - fall.value) * 5
            }.clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.primary),
        )
        Icon(Icons.Outlined.Inbox, null, tint = if (news > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        if (news > 0) Badge(Modifier.align(Alignment.Center).offset(12.dp, (-10).dp)) {
            // It has the bar's height and no more, however large the person's text is.
            Text(if (news > 99) "99+" else "$news", fontSize = with(LocalDensity.current) { 11.dp.toSp() }, lineHeight = with(LocalDensity.current) { 14.dp.toSp() })
        }
    }
}
