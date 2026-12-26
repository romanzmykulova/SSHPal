package cz.netbite.sshpal

import cz.netbite.sshpal.files.FolderSearch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** Runs the real script on a folder made for it, with the tools of this machine and with BusyBox. */
class FolderSearchTest {
    private val box: File = Files.createTempDirectory("sshpal-folders").toFile().canonicalFile

    @After fun tearDown() { run("chmod -R u+rwx .; cd /; rm -rf '$box'") }

    private fun run(script: String, path: String? = null): String {
        val p = ProcessBuilder(if (path != null && File(path, "sh").exists()) "$path/sh" else "/bin/sh", "-s").directory(box).redirectErrorStream(true).apply {
            environment()["HOME"] = "$box/home/eva"
            path?.let { environment()["PATH"] = it }
        }.start()
        p.outputStream.use { it.write("{\n$script\n} </dev/null 2>&1\n".toByteArray()) }
        val out = p.inputStream.bufferedReader().readText().trimEnd('\n')
        assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        return out
    }

    private fun prepare() = run("""
        mkdir -p home/eva/notes home/eva/.config/deep projects/crm/docs "projects/Eva's shop/two words" projects/crm/.git/objects projects/crm/node_modules/left
        mkdir -p projects/crm/vendor/x a/b/c/d/e/f/g locked/inside; n=${'$'}(printf 'evil\nX'); mkdir -p "${'$'}{n%X}/etc/fake"; mkdir "${'$'}(printf 'bell\007')"
        touch projects/file; ln -s projects link; chmod 000 locked
    """)

    /** Time enough also on a busy machine; how the app limits itself has a test of its own. */
    private val PLENTY = 60
    private fun found(path: String? = null, seconds: Int = PLENTY) = FolderSearch.parse(run(FolderSearch.script(box.path, seconds = seconds), path))

    private fun check(found: FolderSearch.Found) {
        assertEquals("$box/home/eva", found.home)
        val names = found.folders.map { it.removePrefix("$box/") }
        assertTrue("$names", names.containsAll(listOf("projects", "projects/crm", "projects/crm/docs", "projects/Eva's shop/two words", "home/eva/.config", "a/b/c/d/e/f")))
        val not = listOf("fake", "bell", ".git", "node_modules", "vendor", "deep", "/g", "file", "link")
        assertEquals("nothing foreign, hidden inside or too deep", emptyList<String>(), names.filter { n -> not.any { n.endsWith(it) } })
        assertEquals(names.size, names.toSet().size)
        assertTrue("shallow before deep", names.indexOf("projects/crm") < names.indexOf("a/b/c/d/e"))
    }

    @Test fun readsTheFoldersOfAServer() {
        prepare()
        check(found())
    }

    private fun busybox(vararg but: String): String {
        val real = run("command -v busybox")
        assumeTrue(real.startsWith("/"))
        val tools = listOf("sh", "find", "awk", "head", "date", "timeout", "nice", "gzip", "base64", "sleep", "true", "sed", "cat") - but.toSet()
        return "$box/tools".also { File(it).mkdirs(); run(tools.joinToString("\n") { t -> "ln -sf $real tools/$t" }) }
    }

    @Test fun readsThemWithBusyBox() {
        prepare()
        check(found(busybox()))
    }

    @Test fun readsThemWithoutTheToolsThatOnlyHelp() {
        prepare()
        // BusyBox's own shell would run its built-in ones all the same.
        val tools = busybox("sh", "timeout", "nice", "gzip", "base64")
        assertFalse(run(FolderSearch.script(box.path, seconds = PLENTY), tools).startsWith("packed"))
        check(found(tools))
    }

    @Test fun aDiskThatDoesNotAnswerEndsInNothingAndNotInWaiting() {
        val tools = "$box/tools"
        File(tools).mkdirs()
        File(tools, "find").apply { writeText("#!/bin/sh\necho $box/slow\nexec sleep 100\n"); setExecutable(true) }
        val began = System.nanoTime()
        assertEquals(listOf("$box/slow"), found("$tools:/usr/bin:/bin", FolderSearch.SECONDS - 4).folders)
        val seconds = (System.nanoTime() - began) / 1_000_000_000
        assertTrue("$seconds s", seconds < FolderSearch.SECONDS)
    }

    @Test fun otherDisksAreSearchedButNoNetworkAndNoContainers() {
        prepare()
        val data = Files.createTempDirectory("sshpal-disk").toFile().canonicalFile
        try {
            run("cd '$data' && mkdir -p 'my disk/web/shop/a/b/c/d' net/share docker/inner again/web zfs/pool sub/vol 'back\\\\slash/x' tmp/t")
            fun esc(path: String) = path.replace("\\", "\\134").replace(" ", "\\040")
            val mounts = File(box, "mounts")
            // As /proc/mounts writes them; only the folders are made up.
            mounts.writeText(listOf(
                "/dev/sda1 / ext4 rw,relatime 0 0", "proc /proc proc rw 0 0", "/dev/sdb1 ${esc("$data/my disk")} xfs rw,noatime 0 0", "10.0.0.5:/share $data/net nfs4 rw 0 0", "//nas/share $data/net cifs rw 0 0",
                "overlay $data/docker overlay rw,lowerdir=/x 0 0", "/dev/sdb1 $data/again xfs rw 0 0", "tank/home $data/zfs zfs rw,xattr 0 0", "/dev/sdc1 $data/sub btrfs rw,subvolid=257,subvol=/@data 0 0",
                "/dev/sdc1 ${esc("$data/back\\slash")} btrfs rw,subvolid=258,subvol=/@other 0 0", "tmpfs $data/tmp tmpfs rw 0 0", "/dev/sdb1 /var/lib/docker/volumes xfs rw 0 0", "/dev/sda1 /boot ext4 rw 0 0",
            ).joinToString("\n") + "\n")
            for (prepareTools in listOf({ null }, { busybox() }, { busybox("sh") })) {
                val tools = prepareTools()
                val found = FolderSearch.parse(run(FolderSearch.script(box.path, mounts.path, PLENTY), tools)).folders
                val there = found.filter { it.startsWith("$data") }.map { it.removePrefix("$data/") }.toSet()
                assertEquals(setOf("my disk", "my disk/web", "my disk/web/shop", "my disk/web/shop/a", "my disk/web/shop/a/b", "my disk/web/shop/a/b/c", "my disk/web/shop/a/b/c/d", "zfs", "zfs/pool", "sub", "sub/vol", "back\\slash", "back\\slash/x"), there)
                assertTrue("the first disk as well", "$box/projects/crm" in found)
                assertTrue("shallow ones of every disk before deep ones of any", found.indexOf("$data/my disk/web/shop") < found.indexOf("$box/a/b/c/d/e"))
                assertEquals("/$data".drop(1) + "/my disk/web/shop", FolderSearch.find("shop", emptyList(), found.filter { it.startsWith("$data") }, 1).single())
                File(box, "tools").deleteRecursively()
            }
        } finally { data.deleteRecursively() }
    }

    @Test fun anAnswerThatBrokeOffIsUsedAsFarAsItCame() {
        prepare()
        run("cd projects && for i in 1 2 3 4 5 6 7 8 9; do for j in 1 2 3 4 5 6 7 8 9; do mkdir ${'$'}i-${'$'}j-${'$'}(date +%N); done; done")
        val whole = run(FolderSearch.script(box.path, seconds = PLENTY))
        assertTrue(whole.startsWith("packed"))
        val part = FolderSearch.parse(whole.take(whole.length * 2 / 3)).folders
        assertTrue("${part.size}", part.size > 10)
        assertTrue("a folder cut in the middle may be the last", FolderSearch.parse(whole).folders.containsAll(part.dropLast(1)))
        assertEquals(emptyList<String>(), FolderSearch.parse("packed\n!!").folders)
        assertNull(FolderSearch.parse("sh: 1: Syntax error").home)
    }

    private val server = listOf("/srv/crm-old", "/opt/tools/crm", "/projects/crm", "/projects/my-crm", "/home/eva/deep/down/CRM", "/projects/crm/crm-theme", "/projects")

    @Test fun theSameNameComesFirstThenTheBeginningThenTheInside() {
        assertEquals(
            listOf("/projects/crm", "/opt/tools/crm", "/home/eva/deep/down/CRM", "/srv/crm-old", "/projects/crm/crm-theme", "/projects/my-crm"),
            FolderSearch.find("crm", emptyList(), server, 20),
        )
        assertEquals("used before comes first among equals", listOf("/opt/tools/crm", "/projects/crm"), FolderSearch.find("crm", listOf("/opt/tools/crm"), server, 2))
        assertEquals("but not before a better match", "/projects/crm", FolderSearch.find("crm", listOf("/projects/my-crm"), server, 1).single())
        assertEquals(listOf("/projects/crm"), FolderSearch.find("proj/crm", emptyList(), server - "/projects/crm/crm-theme", 1))
        assertEquals(listOf("/a", "/b"), FolderSearch.find(" ", listOf("/a", "/b", "/a"), server, 20))
        assertEquals(emptyList<String>(), FolderSearch.find("nothing like it", listOf("/a"), server, 20))
    }

    @Test fun aPathIsCompletedByTheNextFolder() {
        val names = mapOf("/" to listOf("srv", "projects", ".cache"), "/srv" to listOf("web", "Web2", "www", "a'b", "bad\nname"), "/srv/web" to listOf("shop"), "~" to listOf("notes", ".ssh"))
        fun complete(text: String) = FolderSearch.complete(text, { names[it].orEmpty() }, 20)
        assertEquals(listOf("/projects", "/srv"), complete("/"))
        assertEquals(listOf("/srv"), complete("/s"))
        assertEquals(listOf("/srv/a'b", "/srv/web", "/srv/Web2", "/srv/www"), complete("/srv/"))
        assertEquals("a finished name goes on with what is inside", listOf("/srv/Web2", "/srv/web/shop"), complete("/srv/web"))
        assertEquals(listOf("~/notes"), complete("~"))
        assertEquals(listOf("~/.ssh"), complete("~/."))
        assertEquals("/home/eva/notes", FolderSearch.absolute("~/notes", "/home/eva"))
        assertNull(FolderSearch.absolute("crm", "/home/eva"))
    }
}
