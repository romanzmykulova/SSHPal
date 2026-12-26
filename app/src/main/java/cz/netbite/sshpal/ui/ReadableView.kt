package cz.netbite.sshpal.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import cz.netbite.sshpal.R
import cz.netbite.sshpal.drawer.Bit
import cz.netbite.sshpal.drawer.Links
import cz.netbite.sshpal.drawer.Markdown
import cz.netbite.sshpal.drawer.Part
import cz.netbite.sshpal.drawer.Sort
import cz.netbite.sshpal.files.Content
import cz.netbite.sshpal.term.copyPrivately
import cz.netbite.sshpal.ui.theme.Mono
import cz.netbite.sshpal.ui.theme.MonoSmall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

/** Which files are more than their text. */
object Readable {
    fun wanted(path: String, content: Content.Text) = content.whole && content.lines.isNotEmpty() && Sort.of(path) in setOf(Sort.Text, Sort.Page, Sort.Drawing)

    /** Another app may show more of these than this one does. */
    fun other(path: String) = Sort.of(path) !in setOf(Sort.Other, Sort.Archive, Sort.Link)
}

/** Markdown as formatted text, a page or a drawing in a view that can do nothing but show it. */
@Composable
fun ReadableContent(path: String, content: Content.Text, onText: () -> Unit) {
    var link by remember { mutableStateOf<String?>(null) }
    val sort = Sort.of(path)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (sort == Sort.Text) R.string.readable_text else R.string.readable_page), Modifier.weight(1f).padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onText, Modifier.testTag("as-text")) { Text(stringResource(R.string.readable_as_text)) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (sort == Sort.Text) MarkdownView(content.lines) { link = it } else PageView(content.lines.joinToString("\n"), sort == Sort.Drawing) { link = it }
        }
    }
    link?.let { LinkDialog(it) { link = null } }
}

@Composable
private fun MarkdownView(lines: List<String>, onLink: (String) -> Unit) {
    val parts by produceState<List<Part>?>(null, lines) { value = withContext(Dispatchers.Default) { Markdown.parts(lines) } }
    val all = parts ?: return Waiting()
    val type = MaterialTheme.typography
    SelectionContainer {
        LazyColumn(Modifier.fillMaxSize().testTag("markdown"), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(all) { part ->
                when (part) {
                    is Part.Heading -> Said(part.text, when (part.level) { 1 -> type.headlineSmall; 2 -> type.titleLarge; else -> type.titleMedium }.copy(fontWeight = FontWeight.SemiBold), Modifier.padding(top = if (part.level < 3) 10.dp else 4.dp), onLink)
                    is Part.Paragraph -> Said(part.text, type.bodyLarge, onLink = onLink)
                    is Part.Item -> Row(Modifier.padding(start = 14.dp * part.depth), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(part.mark, style = type.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Said(part.text, type.bodyLarge, onLink = onLink)
                    }
                    is Part.Quote -> Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.width(3.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
                        Said(part.text, type.bodyLarge.copy(fontStyle = FontStyle.Italic), onLink = onLink)
                    }
                    is Part.Code -> Box(Modifier.fillMaxWidth().clip(Rounded).background(MaterialTheme.colorScheme.surfaceContainerHigh).horizontalScroll(rememberScrollState()).padding(12.dp)) {
                        Text(part.lines.joinToString("\n") { displayed(it) }, style = MonoSmall, color = MaterialTheme.colorScheme.onSurface, softWrap = false)
                    }
                    is Part.Table -> TableView(part, onLink)
                    Part.Rule -> HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@Composable
private fun TableView(table: Part.Table, onLink: (String) -> Unit) = Row(
    Modifier.horizontalScroll(rememberScrollState()).clip(Rounded).border(1.dp, MaterialTheme.colorScheme.outlineVariant, Rounded),
) {
    // Column by column, so that each is as wide as its widest cell; long cells stay on one line for that.
    for (column in table.rows.first().indices) Column(Modifier.width(IntrinsicSize.Max)) {
        table.rows.forEachIndexed { i, row ->
            Box(Modifier.fillMaxWidth().background(if (i == 0) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.background).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Said(row[column], MaterialTheme.typography.bodyMedium.copy(fontWeight = if (i == 0) FontWeight.SemiBold else null), Modifier.widthIn(min = 24.dp), onLink, oneLine = true)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun Said(bits: List<Bit>, style: TextStyle, modifier: Modifier = Modifier, onLink: (String) -> Unit, oneLine: Boolean = false) {
    val accent = MaterialTheme.colorScheme.primary
    val code = MaterialTheme.colorScheme.surfaceContainerHigh
    val text: AnnotatedString = remember(bits, accent, code) {
        buildAnnotatedString {
            for (b in bits) withStyle(
                SpanStyle(
                    fontWeight = if (b.bold) FontWeight.Bold else null, fontStyle = if (b.italic) FontStyle.Italic else null,
                    fontFamily = if (b.code) Mono else null, background = if (b.code) code else androidx.compose.ui.graphics.Color.Unspecified,
                    textDecoration = if (b.struck) TextDecoration.LineThrough else null,
                ),
            ) {
                val target = b.link
                if (target == null) append(b.text)
                else withLink(LinkAnnotation.Clickable("link", TextLinkStyles(SpanStyle(color = accent, textDecoration = TextDecoration.Underline))) { onLink(target) }) { append(b.text) }
            }
        }
    }
    Text(text, modifier, style = style, color = MaterialTheme.colorScheme.onBackground, softWrap = !oneLine, maxLines = if (oneLine) 1 else Int.MAX_VALUE)
}

/** A written page is somebody else's program: this view runs none of it and asks nobody for anything. */
internal object LockedPage {
    private const val RULES = "default-src 'none'; style-src 'unsafe-inline'; img-src data:; font-src data:; media-src data:; form-action 'none'; base-uri 'none'"
    private const val HEAD = "<!DOCTYPE html><meta http-equiv=\"Content-Security-Policy\" content=\"$RULES\"><meta http-equiv=\"x-dns-prefetch-control\" content=\"off\"><meta charset=\"utf-8\">"

    /** `<link>` may ask for a name or a connection ahead of any loading, which nothing below would hear of. */
    private val AHEAD = Regex("<link\\b", RegexOption.IGNORE_CASE)

    fun page(html: String) = HEAD + AHEAD.replace(html, "<not-loaded")

    /** As a picture a drawing can neither run a script nor load another file. */
    fun drawing(svg: String) = HEAD + "<meta name=viewport content='width=device-width'><body style='margin:0;background:#fff'><img style='max-width:100%;display:block;margin:auto' src=\"data:image/svg+xml;base64," +
        Base64.encodeToString(svg.toByteArray(), Base64.NO_WRAP) + "\">"

    @SuppressLint("SetJavaScriptEnabled")
    fun lock(view: WebView, onLink: (String) -> Unit, onGone: () -> Unit) {
        view.settings.apply {
            javaScriptEnabled = false
            javaScriptCanOpenWindowsAutomatically = false
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            domStorageEnabled = false
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        view.webViewClient = object : WebViewClient() {
            /** Nothing the page asks for is fetched; what lies inside it needs no asking. */
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (request.url.scheme == "data") null else WebResourceResponse("text/plain", "utf-8", 403, "Not loaded", emptyMap(), ByteArrayInputStream(ByteArray(0)))

            /** Only a tap may lead anywhere, and then the person sees the address first. */
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.hasGesture() && !request.isRedirect) onLink(request.url.toString())
                return true
            }

            /** Without an answer Android ends the whole app when a page is too much. */
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                onGone()
                return true
            }
        }
    }
}

@Composable
private fun PageView(source: String, drawing: Boolean, onLink: (String) -> Unit) {
    var gone by remember { mutableStateOf(false) }
    if (gone) return Text(stringResource(R.string.readable_too_much), Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onBackground)
    val html = remember(source) { if (drawing) LockedPage.drawing(source) else LockedPage.page(source) }
    AndroidView(
        { context -> WebView(context).also { LockedPage.lock(it, onLink) { gone = true }; it.loadDataWithBaseURL(null, html, "text/html", "utf-8", null) } },
        Modifier.fillMaxSize().testTag("page"),
        onRelease = { it.destroy() },
    )
}

/** Where a link leads, letter by letter, before anything opens. */
@Composable
fun LinkDialog(address: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val real = remember(address) { Links.real(address) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(if (real == null) R.string.link_not_web else R.string.link_open_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (real != null) Text(Links.host(real), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                SelectionContainer { Text(cz.netbite.sshpal.files.Paths.shown((real ?: address).take(2000)), Modifier.testTag("link-address"), style = MonoSmall) }
                if (real?.startsWith("http://") == true) Text(stringResource(R.string.link_not_encrypted), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { if (real != null) Button({ onClose(); openWeb(context, real) }, Modifier.testTag("link-open")) { Text(stringResource(R.string.link_open)) } },
        dismissButton = {
            FlowRow(horizontalArrangement = Arrangement.End) {
                TextButton({ onClose(); copyPrivately(context, real ?: address) }) { Text(stringResource(R.string.link_copy)) }
                TextButton(onClose) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

private fun openWeb(context: Context, address: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE)
    try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { copyPrivately(context, address) }
}
