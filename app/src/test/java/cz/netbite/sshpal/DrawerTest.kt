package cz.netbite.sshpal

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import cz.netbite.sshpal.drawer.Bit
import cz.netbite.sshpal.drawer.Drawer
import cz.netbite.sshpal.drawer.Finder
import cz.netbite.sshpal.drawer.Links
import cz.netbite.sshpal.drawer.Markdown
import cz.netbite.sshpal.drawer.Named
import cz.netbite.sshpal.drawer.Off
import cz.netbite.sshpal.drawer.Origin
import cz.netbite.sshpal.drawer.PaneLook
import cz.netbite.sshpal.drawer.Part
import cz.netbite.sshpal.drawer.Pile
import cz.netbite.sshpal.drawer.Seen
import cz.netbite.sshpal.drawer.Sort
import cz.netbite.sshpal.drawer.Thing
import cz.netbite.sshpal.ui.LockedPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** What the drawer believes and what it does not. The captures are of a real Claude Code 2.1.358 in tmux 3.6. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class DrawerTest {

    private val shop = "/tmp/drawer-sample/online-shop-example"
    private fun capture(width: Int) = javaClass.getResource("/agent-claude-$width.txt")!!.readText()
    private fun find(text: String, width: Int = 48, shell: Boolean = false, folder: String = "/srv/shop") = Finder.find(Seen(text, width, folder, "/home/eva", shell))
    private fun files(text: String, width: Int = 48, shell: Boolean = false) = find(text, width, shell).files.keys

    @Test fun findsWhatARealAgentMade() {
        for (width in listOf(48, 130)) {
            val seen = find(capture(width), width, folder = shop)
            for (made in listOf("$shop/docs/quarterly-sales-report-2026-december.html", "$shop/docs/summary of sales.md", "$shop/docs/sales-chart.png", "/tmp/drawer-sample/export.csv")) assertTrue("$width: $made in ${seen.files}", made in seen.files)
            assertEquals("$width", Named.Made, seen.files["$shop/docs/summary of sales.md"])
            // Sources and the notes of the repository are not.
            assertTrue("$width: ${seen.files}", seen.files.keys.none { it.endsWith(".py") || it.endsWith(".php") || it.endsWith("README.md") })
            assertTrue("$width: ${seen.edited}", "$shop/README.md" in seen.edited && "$shop/docs/summary of sales.md" !in seen.edited)
            assertEquals("$width", listOf("https://example.com/dashboard/quarterly/2026/december?view=full"), seen.links)
        }
    }

    /** Without the marks, as an older tmux passes it on, the names alone have to do. */
    @Test fun findsThemWithoutHyperlinksToo() {
        val seen = find(capture(48).replace(Regex("\u001b]8;[^\u001b]*\u001b\\\\"), ""), folder = shop)
        for (made in listOf("$shop/docs/quarterly-sales-report-2026-december.html", "$shop/docs/summary of sales.md", "$shop/docs/sales-chart.png")) assertTrue("$made in ${seen.files}", made in seen.files)
        assertTrue("${seen.links}", seen.links.all { it == "https://example.com/dashboard/quarterly/2026/december?view=full" })
    }

    @Test fun aPersonsOwnWordsAndToolOutputAreNotTheAgents() {
        assertEquals(emptySet<String>(), files("❯ look at out/mine.png and\n  https://example.com/x please\n"))
        assertEquals(emptyList<String>(), find("❯ look at\n  https://example.com/x please\n").links)
        assertEquals(emptySet<String>(), files("● Bash(cat list)\n  ⎿  a.html\n     docs/b.md\n     c.png\n"))
        assertEquals(setOf("/srv/shop/docs/c.md"), files("● Bash(ls)\n  ⎿  a.html\n\n● The plan is in docs/c.md.\n"))
        assertEquals("only looked at", emptySet<String>(), files("● Read(docs/guide.md)\n"))
        assertEquals("nor a picture", emptySet<String>(), files("● Read(shots/home.png)\n"))
        assertEquals(setOf("/srv/shop/shots/home.png"), files("● Read(shots/home.png)\n\n● The new page is in shots/home.png.\n"))
    }

    @Test fun aShellListsWithoutFillingTheDrawer() {
        assertEquals(emptySet<String>(), files("$ ls\na.png  b.png  report.html\n", shell = true))
        assertEquals(setOf("/srv/shop/out/chart.png"), files("$ plot\nsaved to out/chart.png\nhttps://example.com/a\n", shell = true))
        assertEquals(emptyList<String>(), find("see https://example.com/a", shell = true).links)
    }

    @Test fun pathsInEveryDress() {
        assertEquals(setOf("/home/eva/a.png"), files("in ~/a.png."))
        assertEquals(setOf("/srv/b.pdf"), files("(../b.pdf)"))
        assertEquals(setOf("/srv/shop/Přehled tržeb.pdf".substringAfterLast(' ').let { "/srv/shop/$it" }), files("„Přehled tržeb.pdf“".replace("„", "\"").replace("“", "\"")))
        assertTrue("/srv/shop/out/Přehled tržeb.pdf" in files("made out/Přehled tržeb.pdf, look"))
        assertEquals("a shortened name is no name", emptySet<String>(), files("● Write(/srv/…/report.html)"))
        assertEquals("a name goes on", emptySet<String>(), files("a.png.bak b.html2 c.md/d"))
        assertEquals("control characters", emptySet<String>(), files("\u001b]8;;file:///srv/a%0Ab.png\u001b\\x\u001b]8;;\u001b\\"))
    }

    @Test fun secretAndForbiddenPlacesNeverLand() {
        val bad = listOf(
            "/home/eva/.ssh/shot.png", "/home/eva/.env", "/srv/.env.local", "/srv/prod.env", "/home/eva/id_ed25519", "/srv/server.key", "/srv/cert.pem", "/etc/shadow", "/etc/x.png", "/proc/1/root/a.png",
            "/sys/a.png", "/dev/shm/a.png", "/private/etc/a.html", "/srv/passwords.csv", "/srv/api-key.md", "/srv/secrets/a.png", "/srv/recovery-codes.md", "/srv/x/.git/a.md", "/home/eva/.aws/a.csv", "relative.png", "/",
        )
        bad.forEach { assertTrue(it, Off.limits(it)) }
        listOf("/srv/shop/out/chart.png", "/home/eva/.claude/plans/a.md", "/private/tmp/a.png", "/srv/keyboard.png", "/srv/tokenizer.html", "/srv/monkey.md").forEach { assertFalse(it, Off.limits(it)) }
        assertEquals(emptySet<String>(), files((bad - "relative.png").joinToString("\n") { "● I made $it now" }, 200))
        assertEquals("the way around", emptySet<String>(), files("see /srv/shop/../../etc/a.png and ../../proc/self/cwd/b.png"))
    }

    @Test fun onlyTheWebAndTheRealAddress() {
        assertEquals("https://example.com/a", Links.real("https://example.com/a"))
        assertEquals("https://xn--exmple-qta.com/%C3%A9", Links.real("https://exámple.com/é"))
        listOf("javascript:alert(1)", "file:///etc/passwd", "intent://x#Intent;end", "https://bank.example@evil.example/", "https:///x", "ftp://example.com", "https://a b", "https://example.com\\@evil.example/", "content://x/y")
            .forEach { assertNull(it, Links.real(it)) }
        listOf("https://example.com/login?token=abc", "https://example.com/oauth?client=1&code_challenge=x", "https://b.example/f?X-Amz-Signature=1&x-amz-date=2", "https://example.com/#access_token=1").forEach { assertTrue(it, Links.secret(it)) }
        assertEquals(emptyList<String>(), find("● Open https://example.com/login?token=abc now").links)
        // The marked text says one address, the mark another: the mark counts, and it is what is shown.
        assertEquals(listOf("https://evil.example/x"), find("● See \u001b]8;;https://evil.example/x\u001b\\https://example.com\u001b]8;;\u001b\\ now").links)
        assertEquals(listOf("https://example.com/a_(b)"), find("● See (https://example.com/a_(b)).").links)
        val long = "https://example.com/files/20001/raw/8-new-year-2026.webp?size=1200"
        for (width in 24..60) {
            // As a program without marks breaks it: wherever the edge is.
            val broken = ("● See $long").chunked(width - 2).joinToString("\n  ")
            assertTrue("$width: ${find(broken, width).links}", find(broken, width).links.all { it == long })
        }
        assertEquals(listOf(long), find(("● See $long").chunked(30).joinToString("\n  "), 32).links)
        assertEquals("cut at the edge, nobody knows where it ends", emptyList<String>(), find("● Look at https://exam\n  ple is good", 22).links)
    }

    @Test fun ahugeOrBrokenScreenEndsSoon() {
        val began = System.currentTimeMillis()
        find("/a".repeat(200_000) + "\n" + "a b/".repeat(50_000) + "\n" + "[](".repeat(50_000) + "\n" + (1..5000).joinToString("\n") { "out/$it.png" }, 500).let { assertTrue(it.files.size <= 150) }
        Markdown.parts(listOf("*".repeat(20_000), "[".repeat(20_000), "`".repeat(20_001), "_a".repeat(10_000), "|".repeat(5000), "|-".repeat(5000)))
        assertTrue("${System.currentTimeMillis() - began} ms", System.currentTimeMillis() - began < 8000)
    }

    @Test fun aNewVersionMovesUpAndWhatWasTakenOffStaysOff() {
        val origin = Origin("%1", "@1", "Shop", "claude", 5, null)
        val a = Thing("/srv/a.png", Sort.Picture, 100, 10, origin = origin)
        val b = Thing("/srv/b.html", Sort.Page, 200, 10)
        val (first, news) = Pile.land(emptyList(), listOf(a, b, a))
        assertEquals(listOf(b, a) to 2, first to news)
        assertEquals("the same again", first to 0, Pile.land(first, listOf(a, b)))
        val (second, more) = Pile.land(first.map { it.copy(seen = true) }, listOf(a.copy(at = 300, size = 11, origin = null)))
        assertEquals(1, more)
        assertEquals(listOf("/srv/a.png", "/srv/b.html"), second.map { it.target })
        assertEquals(Triple(2, false, origin), second.first().let { Triple(it.version, it.seen, it.origin) })
        val cleared = second.map { it.copy(gone = true) }
        assertEquals("cleared does not come back", 0, Pile.land(cleared, listOf(b)).second)
        assertEquals("a later version does", listOf("/srv/b.html"), Pile.land(cleared, listOf(b.copy(at = 400))).first.filter { !it.gone }.map { it.target })
        val link = Thing("https://example.com/", Sort.Link, 100)
        assertEquals("a link has no versions", 0, Pile.land(listOf(link), listOf(link.copy(at = 900))).second)
        assertEquals(second, Pile.read(Pile.write(second)))
        assertEquals(emptyList<Thing>(), Pile.read("{broken"))
        val many = Pile.land(emptyList(), (1..500).map { Thing("/srv/$it.png", Sort.Picture, it.toLong(), 1) }).first
        assertEquals(100, many.count { !it.gone })
    }

    @Test fun aPaneCannotPretendToBeAnother() {
        val out = "hello\n\u0001n1:head\n50 1000 12-3\n\n\u0001n1:home\n/home/eva\n\n\u0001n1:pane\n%1\t@1\t1\t7\t48\tclaude\t/srv/a\tb\n\n\u0001n1:text\nmine\n\u0001n2:pane\n%9\t@9\t1\t7\t48\tbash\t/etc\n\n\u0001n1:end\n"
        val seen = PaneLook.parse(out, "n1")!!
        assertEquals(listOf("%1" to "/srv/a\tb"), seen.panes!!.map { it.id to it.folder })
        assertNull("cut off", PaneLook.parse(out.substringBefore("\n\u0001n1:end"), "n1"))
        assertNull(PaneLook.parse("\n\u0001n1:head\n50 1000 12-3\n\n\u0001n1:home\n/home/eva\n\n\u0001n1:end\n", "n1")!!.panes)
        assertNull("somebody else's pane", PaneLook.parseWhere("%2\t@1\t1\t7\t48\tclaude\t/", "%1"))
        assertTrue(runCatching { PaneLook.script(null, "@1; reboot", "", "n") }.isFailure)
        assertTrue(runCatching { PaneLook.where(null, "%1'") }.isFailure)
        assertFalse("\$(reboot)" in PaneLook.script(null, "@1", "1\$(reboot)'", "n"))
    }

    @Test fun markdownAsAgentsWriteIt() {
        val parts = Markdown.parts("---\ntitle: x\n---\n# Sales **2026**\nOne\ntwo `a*b`\n\n- [x] done\n- open\n  goes on\n  1. inner\n\n> quoted\n> more\n\n| A | B |\n|---|:-:|\n| 1 | a\\|b |\n\n```sh\n# not a heading\n```\n---\n![chart](http://evil.example/x.png) [here](https://example.com)".lines())
        assertEquals(Part.Heading(1, listOf(Bit("Sales "), Bit("2026", bold = true))), parts[0])
        assertEquals(Part.Paragraph(listOf(Bit("One two "), Bit("a*b", code = true))), parts[1])
        assertEquals(listOf("☑", "•", "1."), parts.filterIsInstance<Part.Item>().map { it.mark })
        assertEquals(listOf(Bit("open goes on")), parts.filterIsInstance<Part.Item>()[1].text)
        assertEquals(listOf(Bit("a|b")), parts.filterIsInstance<Part.Table>().single().rows[1][1])
        assertEquals(listOf("# not a heading"), parts.filterIsInstance<Part.Code>().single().lines)
        assertTrue(Part.Rule in parts)
        val last = (parts.last() as Part.Paragraph).text
        assertEquals("a picture is named and leads nowhere", null, last.first().link)
        assertEquals("https://example.com", last.last().link)
    }

    @Test fun aPageCanDoNothing() {
        val view = WebView(ApplicationProvider.getApplicationContext())
        val asked = mutableListOf<String>()
        LockedPage.lock(view, { asked += it }, {})
        assertFalse(view.settings.javaScriptEnabled)
        assertTrue(view.settings.blockNetworkLoads)
        assertFalse(view.settings.allowFileAccess || view.settings.allowContentAccess || view.settings.domStorageEnabled)
        @Suppress("DEPRECATION") assertFalse(view.settings.allowFileAccessFromFileURLs || view.settings.allowUniversalAccessFromFileURLs)
        val client = org.robolectric.Shadows.shadowOf(view).webViewClient
        fun request(url: String, tapped: Boolean) = object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse(url)
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = tapped
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }
        for (url in listOf("https://evil.example/x.png", "http://127.0.0.1/", "file:///data/data/app.vpsbuddy/databases/sshpal.db", "content://app.vpsbuddy.shared/x")) {
            assertEquals(url, 403, client.shouldInterceptRequest(view, request(url, false))!!.statusCode)
            assertTrue(url, client.shouldOverrideUrlLoading(view, request(url, false)))
        }
        assertEquals("nothing leads away by itself", emptyList<String>(), asked)
        client.shouldOverrideUrlLoading(view, request("https://example.com/", true))
        assertEquals(listOf("https://example.com/"), asked)
        // Written as entities in a frame, a hint would be read again as a tag of its own.
        assertFalse("<iframe" in LockedPage.page("<iframe srcdoc=\"&lt;link rel=preconnect href=https://evil.example&gt;\">").lowercase())
        val page = LockedPage.page("<LINK rel=preconnect href=https://evil.example><h1>x</h1>")
        assertTrue(page.indexOf("default-src 'none'") in 0..page.indexOf("<h1>"))
        assertFalse(page.contains("<link", true))
    }

    /** Real pictures of one bit per point: a few KB in the file, 200 MB and more unpacked. */
    @Test fun aPictureThatWouldFillTheMemoryIsNotUnpacked() {
        fun png(w: Int, h: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val data = java.io.DataOutputStream(out)
            data.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
            fun chunk(type: String, body: ByteArray) {
                data.writeInt(body.size); data.write(type.toByteArray()); data.write(body)
                data.writeInt(java.util.zip.CRC32().apply { update(type.toByteArray()); update(body) }.value.toInt())
            }
            chunk("IHDR", java.nio.ByteBuffer.allocate(13).putInt(w).putInt(h).put(1).put(0).put(0).put(0).put(0).array())
            val rows = ByteArrayOutputStream()
            java.util.zip.DeflaterOutputStream(rows).use { z -> val row = ByteArray(1 + (w + 7) / 8); repeat(h) { z.write(row) } }
            chunk("IDAT", rows.toByteArray())
            chunk("IEND", ByteArray(0))
            return out.toByteArray()
        }
        val fits = png(7000, 7000)
        assertTrue("small in the file", fits.size < 50_000)
        assertNotNull("49 million points", Drawer.small(fits))
        assertNull("56 million", Drawer.small(png(8000, 7000)))
        assertNull(Drawer.small("<svg/>".toByteArray()))
        val large = ByteArrayOutputStream().also { Bitmap.createBitmap(3000, 2000, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertTrue(Drawer.small(large)!!.let { it.width in 100..800 })
    }
}
