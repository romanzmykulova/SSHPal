package cz.netbite.sshpal.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.drawer.Thing
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.term.copyPrivately
import cz.netbite.sshpal.ui.theme.MonoSmall
import java.net.IDN
import org.connectbot.terminal.TerminalEmulator

/** As the terminal has it: a [marked] link may say anything in its [text], a plain one is its own address. */
data class FoundLink(
    val url: String, val marked: Boolean, val spans: List<Span>, val text: String,
    /** Empty cells behind each span up to the edge of its pane. */
    val gaps: List<Int> = spans.map { 0 },
    /** What the row below begins with. */
    val next: String = "",
    /** The letter in the last column, when the link seems to end just before it: the library loses that one from a full row. */
    val edge: String = "",
)

/** Whoever wrote the text wrote the link, so a tap alone opens only what the person could read. */
data class Link(
    val address: String, val text: String, override val spans: List<Span>,
    /** A program broke its lines a little before the edge, so nobody can tell whether the address ends there: with the next row. */
    val longer: String? = null,
) : Under {
    enum class Way {
        /** The address stands on the screen. */
        Open,
        /** The words and the address differ, or the address needs a second look. */
        Ask,
        /** It means the machine it stands on, and that is the server. */
        Server,
        /** Not a web address. */
        Never,
    }

    private val parts = Regex("(https?)://([^/?#]*)(.*)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).matchEntire(address)
        ?.takeIf { address.none { c -> c == '\\' || c.isWhitespace() || c.isISOControl() || Character.getType(c).toByte() == Character.FORMAT } }
    private val authority = parts?.groupValues?.get(2).orEmpty()

    /** As the browser will ask for it: foreign letters that look like Latin ones show what they are. */
    val host: String = authority.substringAfterLast('@').replace(Regex(":\\d*$"), "").let { runCatching { IDN.toASCII(it) }.getOrDefault("") }.lowercase()

    val way: Way = when {
        parts == null || host.isEmpty() -> Way.Never
        host == "localhost" || host.endsWith(".localhost") || host == "0.0.0.0" || host == "[::1]" || Regex("127\\.\\d+\\.\\d+\\.\\d+").matches(host) -> Way.Server
        '@' in authority || host != authority.lowercase().replace(Regex(":\\d*$"), "") -> Way.Ask
        longer != null -> Way.Ask
        readable(text, address) -> Way.Open
        else -> Way.Ask
    }

    companion object {
        /** Whether [text] says where the link goes. A bare name such as socket.io may be just a word. */
        fun readable(text: String, address: String): Boolean {
            fun bare(s: String) = s.trim().removeSuffix("/")
            val said = bare(text)
            return said == bare(address) || '/' in said && said == bare(address.substringAfter("://"))
        }
    }
}

private val BARE_NUMBER = Regex("[\\d.]+:\\d+.*")

/** Quotes, stars and brackets around an address are not part of it. */
private fun tidy(url: String): String {
    var end = url.length
    while (end > 0) {
        val c = url[end - 1]
        fun open(a: Char, b: Char) = c == b && url.substring(0, end).let { s -> s.count { it == a } < s.count { it == b } }
        if (c in ".,;:!?'*_~»”’“„…。，、）" || open('(', ')') || open('[', ']')) end-- else break
    }
    return url.substring(0, end)
}

/** Programs with a margin break their lines this far from the edge. */
private const val MARGIN = 4

/** The library lets an address that ends in a slash go on in the next row wherever it stands; here only the edge does that. */
private fun plain(found: FoundLink): Link {
    val rows = found.gaps.dropLast(1).indexOfFirst { it > 0 }.let { if (it < 0) found.spans.size else it + 1 }
    val whole = if (rows == found.spans.size) found.url else found.url.take(found.spans.take(rows).sumOf { it.to - it.from })
    val rest = if (rows < found.spans.size) found.url.drop(whole.length) else found.next
    val url = tidy(whole)
    // A row that is full to the edge was joined by the library already, if there was anything to join.
    val longer = tidy(whole + rest).takeIf { url == whole && rows == 1 && found.gaps[rows - 1] in 1..MARGIN && rest.isNotEmpty() && "://" in url && "://" !in rest && it != url }
    var left = url.length
    val spans = found.spans.take(rows).mapNotNull { s -> s.copy(to = minOf(s.to, s.from + left)).also { left -= it.to - it.from }.takeIf { it.to > it.from } }
    return Link(if ("://" in url) url else (if (BARE_NUMBER.matches(url)) "http://" else "https://") + url, url, spans, longer)
}

/** The link at [cell], if any. A mark counts more than what the text looks like. */
fun linkAt(all: List<FoundLink>, cell: Cell): Link? {
    all.firstOrNull { l -> l.marked && l.spans.any { cell in it } }?.let { return marked(all, it) }
    return all.asSequence().filter { !it.marked }.map(::plain).firstOrNull { l -> l.spans.any { cell in it } }
}

/** For who heard the link instead of touching it: the library then tells only the address. */
fun linkNamed(all: List<FoundLink>, url: String): Link =
    all.firstOrNull { it.url == url }?.let { if (it.marked) marked(all, it) else plain(it) } ?: Link(url, "", emptyList())

/** An address over several rows has a mark in each: together they may be readable, a part of it never is. */
private fun marked(all: List<FoundLink>, hit: FoundLink): Link {
    val rows = all.filter { it.marked && it.url == hit.url }
    val run = mutableListOf(hit)
    while (true) run.add(0, rows.lastOrNull { it.spans[0].row == run.first().spans[0].row - 1 } ?: break)
    while (true) run.add(rows.firstOrNull { it.spans[0].row == run.last().spans[0].row + 1 } ?: break)
    val at = run.indexOf(hit)
    for (from in 0..at) for (to in at..run.lastIndex) {
        val part = run.subList(from, to + 1)
        val text = part.dropLast(1).joinToString("") { it.text + it.edge } + part.last().text
        for (last in setOf("", part.last().edge)) if (Link.readable(text + last, hit.url)) {
            val whole = part.flatMapIndexed { i, l -> if (l.edge.isEmpty() || i == part.lastIndex && last.isEmpty()) l.spans else l.spans.map { it.copy(to = it.to + 1) } }
            return Link(hit.url, text + last, whole)
        }
    }
    return Link(hit.url, hit.text.trim(), hit.spans)
}

/** The ways out of the terminal: an address into the browser, a file of the drawer into its page. */
class LinkDoor(
    private val context: Context, private val browser: UriHandler,
    /** What the drawer has, and what opens one of them. */
    val made: () -> List<Thing> = { emptyList() }, private val onMade: (Thing) -> Unit = {},
    private val say: (Int) -> Unit,
) {
    /** Shown in a sheet before anything opens. */
    var asked by mutableStateOf<Link?>(null)

    fun tap(under: Under) = when (under) {
        is Link -> if (under.way == Link.Way.Open) open(under) else asked = under
        is Made -> onMade(under.thing)
    }

    fun open(link: Link) {
        asked = null
        if (link.way != Link.Way.Open && link.way != Link.Way.Ask) return
        if (runCatching { browser.openUri(link.address) }.isFailure) say(R.string.link_no_browser)
    }

    fun copy(link: Link) {
        asked = null
        copyPrivately(context, link.address)
        say(R.string.link_copied)
    }

    fun share(link: Link) = shareText(context, link.address)

    fun heard(emulator: TerminalEmulator, url: String) = tap(linkNamed(ScreenText.links(emulator, true), url))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LinkSheet(link: Link, onOpen: (Link) -> Unit, onCopy: () -> Unit, onClose: () -> Unit) = Sheet(onClose) {
    Column(Modifier.padding(horizontal = 20.dp).testTag("link-sheet"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val opens = link.way == Link.Way.Open || link.way == Link.Way.Ask
        if (link.text.isNotBlank() && !Link.readable(link.text, link.address)) Text(
            stringResource(R.string.link_says, link.text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
        if (link.host.isNotEmpty()) Text(link.host, Modifier.testTag("link-host"), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        SelectionContainer { Text(Paths.shown(link.address.take(1500)), Modifier.testTag("link-address"), style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        when (link.way) {
            Link.Way.Server -> Text(stringResource(R.string.link_server), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Link.Way.Never -> Text(stringResource(R.string.link_never), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            else -> if (link.address.startsWith("http://", true)) Text(stringResource(R.string.link_not_encrypted), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (opens) Button({ onOpen(link) }, Modifier.testTag("link-open")) { Text(stringResource(R.string.link_open)) }
            OutlinedButton(onCopy, Modifier.testTag("link-copy")) { Text(stringResource(R.string.link_copy)) }
        }
        link.longer?.let { longer ->
            Text(stringResource(R.string.link_longer), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            SelectionContainer { Text(longer, style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            OutlinedButton({ onOpen(Link(longer, longer, link.spans)) }, Modifier.testTag("link-longer")) { Text(stringResource(R.string.link_open_longer)) }
        }
    }
}

/** Outside of the terminal, where nobody sees the address before the tap: always shown first, whatever it is. */
@Composable
fun LinkQuestion(address: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val uris = LocalUriHandler.current
    val link = remember(address) { Link(address, "", emptyList()) }
    val door = remember(uris) { LinkDoor(context, uris) { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() } }
    LinkSheet(link, { onClose(); door.open(it) }, { onClose(); door.copy(link) }, onClose)
}

/** Under the finger, so that it is seen what was hit. */
@Composable
fun HitMark(spans: List<Span>, cell: Size, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
    Canvas(modifier.testTag("hit")) {
        for (s in spans) drawRect(color, Offset(s.from * cell.width, s.row * cell.height), Size((s.to - s.from) * cell.width, cell.height))
    }
}
