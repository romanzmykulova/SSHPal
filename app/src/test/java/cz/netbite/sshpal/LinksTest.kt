package cz.netbite.sshpal

import cz.netbite.sshpal.drawer.Sort
import cz.netbite.sshpal.drawer.Thing
import cz.netbite.sshpal.term.MarkedRows
import cz.netbite.sshpal.ui.Cell
import cz.netbite.sshpal.ui.FoundLink
import cz.netbite.sshpal.ui.Link
import cz.netbite.sshpal.ui.Link.Way
import cz.netbite.sshpal.ui.Span
import cz.netbite.sshpal.ui.linkAt
import cz.netbite.sshpal.ui.madeAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LinksTest {
    private fun mark(url: String, id: String = "id=tmux1") = "\u001b]8;$id;$url\u001b\\"
    private val end = "\u001b]8;;\u001b\\"

    /** In pieces of every size: the network cuts where it likes. */
    private fun rows(input: String, columns: Int = 40): String {
        val all = input.toByteArray()
        val answers = listOf(1, 2, 3, 7, all.size).map { step ->
            val out = java.io.ByteArrayOutputStream()
            val rows = MarkedRows { columns }
            all.toList().chunked(step).forEach { rows.pass(it.toByteArray(), it.size); out.write(rows.bytes, 0, rows.size) }
            out.toString("UTF-8")
        }
        assertEquals("the same however it is cut", 1, answers.toSet().size)
        return answers[0]
    }

    // What tmux 3.6 sends: the mark first, then the way to the row of its text.
    @Test fun aMarkBeginsWhereItsTextDoes() {
        val u = mark("https://a.example/x")
        assertEquals("$end\r\n${u}Docs$end and", rows("$u\r\nDocs$end and"))
        assertEquals("$end\u001b[H${u}Docs$end", rows("$u\u001b[HDocs$end"))
    }

    @Test fun everyRowGetsItsOwn() {
        val u = mark("https://a.example/x")
        assertEquals("$end\r\n${u}one$end\r\n${u}two$end", rows("$u\r\none\r\ntwo$end"))
        assertEquals("a full row wraps without a word", "$end\r${u}abcde${end}f\b${u}fgh$end", rows("\r${u}abcdefgh$end", 5))
        assertEquals("wide letters count twice", "$end\r${u}日本${end}語\b\b${u}語$end", rows("\r${u}日本語$end", 5))
        assertEquals("colours do not end it", "$end\r${u}a\u001b[1mb$end", rows("\r${u}a\u001b[1mb$end"))
    }

    @Test fun everythingElsePassesAsItIs() {
        val other = "a\u001b[31mž日\u001b(B\u001b]0;title\u0007\u001b]52;c;aGVsbG8=\u001b\\\u001b[2;5Hx\u001b7\u001b8\u001bP+q544e\u001b\\\u001b[?1049h\tz"
        assertEquals(other, rows(other).replace(end, ""))
        // An address nobody can read is no link; the text stays.
        assertEquals("\rtext", rows("\r" + mark("https://a.example/" + "x".repeat(5000)) + "text$end").replace(end, ""))
    }

    private fun file(path: String, named: String? = null) = Thing(path, Sort.of(path), 1, 10, named = named)

    /** Which file a tap on [word] opens, on a screen 48 cells wide. */
    private fun made(word: String, screen: String, vararg files: Thing, from: Int = 0, to: Int = 48): String? {
        val rows = screen.lines().withIndex().associate { it.index to it.value }
        val row = rows.entries.first { word in it.value }
        val hit = madeAt(rows, from, to, Cell(row.value.indexOf(word) + word.length / 2, row.key), files.toList())
        if (hit != null) assertTrue("the mark lies under the finger", hit.spans.any { Cell(row.value.indexOf(word) + word.length / 2, row.key) in it })
        return hit?.thing?.target
    }

    @Test fun aNameOfTheDrawersFilesOpensThem() {
        val report = file("/srv/shop/out/report.html")
        for (said in listOf("report.html", "out/report.html", "./out/report.html", "../shop/out/report.html", "~/shop/out/report.html", "/srv/shop/out/report.html", "`out/report.html`", "(report.html)", "file:///srv/shop/out/report.html", "report.html."))
            assertEquals(said, report.target, made("report", "● I wrote $said for you", report))
        for (other in listOf("my-report.html", "old/report.html", "/srv/report.html", "/report.html", "report.html.bak", "report.html5", "report.html/x", "report.htm"))
            assertNull(other, made(other.substringAfterLast('/').take(9), "● See $other now", report))
        assertNull("beside the name nothing happens", made("wrote", "● I wrote report.html", report))
        assertNull(made("report", "● report.html", report.copy(gone = true)))
        assertEquals("a name with a space", "/srv/my box/sales chart.png", made("chart", "● /srv/my box/sales chart.png is there", file("/srv/my box/sales chart.png")))
        assertEquals("as it was called, behind a link", "/data/r.html", made("today", "● out/today.html", file("/data/r.html", "/srv/out/today.html")))
        assertNull("two of one name", made("index", "● index.html", file("/a/index.html"), file("/b/index.html")))
        assertEquals("/b/index.html", made("index", "● b/index.html", file("/a/index.html"), file("/b/index.html")))
    }

    @Test fun aNameThatWrapsIsOneName() {
        val long = file("/srv/projects/shop/agent-workdir/pictures/of-the-new-front-page.png")
        val screen = "● The picture is /srv/projects/shop/agent-work\n  dir/pictures/of-the-new-front-page.png and more"
        assertEquals(long.target, made("projects", screen, long))
        assertEquals(long.target, made("front", screen, long))
        assertEquals("broken between two words", long.target, made("front", "● Look at this one, it is finished and fine:\n  pictures/of-the-new-front-page.png", long))
        assertNull("a short line ends there", made("front", "● See /srv/x\n  of-the-new-front-page.png.old", long))
        // In a split window the other pane is no part of it.
        val split = "left side text here   │● Made /srv/shop/out/rep\nmore on the left      │  ort.html                "
        assertEquals("/srv/shop/out/report.html", made("shop", split, file("/srv/shop/out/report.html"), from = 23, to = 47))
    }

    private fun way(address: String, text: String = address) = Link(address, text, emptyList()).way

    @Test fun onlyWhatCanBeReadOpensAtOnce() {
        assertEquals(Way.Open, way("https://git.example.com/shop/pull/12"))
        assertEquals(Way.Open, way("https://example.com/", "https://example.com"))
        assertEquals(Way.Open, way("https://example.com/docs", "example.com/docs"))
        assertEquals(Way.Ask, way("https://example.com/docs", "Documentation"))
        assertEquals(Way.Ask, way("https://evil.example/", "https://bank.example"))
        assertEquals("a word like any other", Way.Ask, way("https://socket.io", "socket.io"))
        assertEquals("the real host stands behind the @", Way.Ask, way("https://bank.example@evil.example/"))
        assertEquals("evil.example", Link("https://bank.example:x@evil.example:81/", "", emptyList()).host)
        // The first letter is Cyrillic.
        assertEquals(Way.Ask, way("https://\u0430pple.com/"))
        assertEquals("xn--pple-43d.com", Link("https://\u0430pple.com/", "", emptyList()).host)
    }

    @Test fun theServersOwnAddressesDoNotOpenOnThePhone() {
        for (a in listOf("http://localhost:3000/", "http://127.0.0.1:8080", "http://127.1.2.3/", "https://shop.localhost", "http://[::1]:5173/", "http://0.0.0.0:8000")) assertEquals(a, Way.Server, way(a))
        assertEquals(Way.Open, way("http://192.168.1.20:8080/"))
        assertEquals(Way.Open, way("http://localhost.example.com/"))
    }

    @Test fun otherKindsNeverOpen() {
        for (a in listOf("file:///etc/passwd", "javascript:alert(1)", "intent://x#Intent;end", "ftp://example.com/a", "https://", "https://good.example\\@evil.example/", "https://a.example/\u202Egpj.exe", "https://a.example/\nx", "")) assertEquals(a, Way.Never, way(a))
    }

    private fun plain(url: String, vararg spans: Span) = FoundLink(url, false, spans.toList(), url)

    @Test fun whatStandsAroundAnAddressIsNotPartOfIt() {
        fun at(url: String) = linkAt(listOf(plain(url, Span(0, 0, url.length))), Cell(1, 0))!!.address
        for (after in listOf(".", ",", "'", "**", ")", ").", "”.", "?", "…", "'),")) assertEquals(after, "https://a.example/x", at("https://a.example/x$after"))
        assertEquals("https://a.example/x_(y)", at("https://a.example/x_(y)"))
        assertEquals("https://a.example/?q=1#top", at("https://a.example/?q=1#top"))
        assertEquals("http://10.0.0.5:8080/x", at("10.0.0.5:8080/x"))
        assertNull("the full stop is no link", linkAt(listOf(plain("https://a.example.", Span(0, 0, 18))), Cell(17, 0)))
        assertEquals(listOf(Span(0, 30, 40), Span(1, 0, 9)), linkAt(listOf(plain("https://a.example/x.", Span(0, 30, 40), Span(1, 0, 10))), Cell(3, 1))!!.spans)
    }

    @Test fun aMarkOverSeveralRowsIsReadAsOne() {
        val url = "https://git.example.com/shop/pull/12"
        val rows = listOf(FoundLink(url, true, listOf(Span(3, 10, 30)), url.take(20)), FoundLink(url, true, listOf(Span(4, 0, 16)), url.drop(20)), FoundLink(url, true, listOf(Span(5, 0, 6)), "PR 12 "))
        val whole = linkAt(rows, Cell(2, 4))!!
        assertEquals(Way.Open, whole.way)
        assertEquals(listOf(Span(3, 10, 30), Span(4, 0, 16)), whole.spans)
        assertEquals(Way.Ask, linkAt(rows, Cell(2, 5))!!.way)
        assertEquals("half of it scrolled away", Way.Ask, linkAt(rows.drop(1), Cell(2, 4))!!.way)
        // The library drops the letter in the last column of a full row.
        val full = listOf(FoundLink(url, true, listOf(Span(3, 10, 39)), url.take(20), edge = url[20].toString()), FoundLink(url, true, listOf(Span(4, 0, 15)), url.drop(21)))
        assertEquals(Way.Open to listOf(Span(3, 10, 40), Span(4, 0, 15)), linkAt(full, Cell(2, 4))!!.let { it.way to it.spans })
        assertEquals("a full stop there is not of it", Way.Open, linkAt(listOf(FoundLink(url, true, listOf(Span(1, 3, 39)), url, edge = ".")), Cell(9, 1))!!.way)
        assertEquals("the mark wins over the look", "https://evil.example/", linkAt(listOf(plain("https://bank.example", Span(0, 0, 20)), FoundLink("https://evil.example/", true, listOf(Span(0, 0, 20)), "https://bank.example")), Cell(1, 0))!!.address)
    }

    // Until this was cut, http://localhost:5173/ with "Mail" below it opened /Mail.
    @Test fun anAddressGoesOnOnlyOverTheEdge() {
        val url = "https://a.example/"
        fun at(gap: Int, next: String = "") = linkAt(listOf(FoundLink(url + "Mail", false, listOf(Span(0, 0, 18), Span(1, 0, 4)), url + "Mail", listOf(gap, 30), next)), Cell(1, 0))!!
        assertEquals("a full row", url + "Mail", at(0).address)
        assertEquals("a line that ended", url, at(20).address)
        assertEquals(Way.Open, at(20).way)
        assertEquals("nobody can tell", Way.Ask to url + "Mail", at(2).way to at(2).longer)
        fun one(gap: Int, next: String) = linkAt(listOf(FoundLink("https://a.example/lon", false, listOf(Span(0, 0, 21)), "https://a.example/lon", listOf(gap), next)), Cell(1, 0))!!
        assertEquals("https://a.example/long.html", one(2, "g.html.").longer)
        assertEquals(null, one(30, "g.html").longer)
        val twice = FoundLink("https://a.example/longer", false, listOf(Span(0, 0, 20), Span(1, 0, 4)), "https://a.example/longer", listOf(0, 2), "Running")
        assertEquals("it broke at the edge before, so here it ends", Way.Open, linkAt(listOf(twice), Cell(1, 1))!!.way)
        assertEquals("another one begins", null, one(2, "https://b.example").longer)
    }
}
