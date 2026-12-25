package cz.netbite.sshpal

import cz.netbite.sshpal.files.Change
import cz.netbite.sshpal.files.ChangedFile
import cz.netbite.sshpal.files.DiffPart
import cz.netbite.sshpal.files.Git
import cz.netbite.sshpal.files.GitException
import cz.netbite.sshpal.files.GitTrouble
import cz.netbite.sshpal.files.LineKind
import cz.netbite.sshpal.ssh.ExecResult
import cz.netbite.sshpal.term.shellQuote
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** The reader's own scripts against real git repositories in a temporary folder. */
class GitTest {

    private val box: File = Files.createTempDirectory("sshpal-git-test").toFile()
    private val home = File(box, "home").apply { mkdirs() }
    private val repo = File(box, "it's a \"repo\" ž").apply { mkdirs() }
    private val tripped = File(box, "tripped")

    /** Put before the usual places, to play another system. */
    private var path = System.getenv("PATH")
    private var shell = listOf("sh", "-s")

    private val git = Git { script, timeout -> run(script, timeout) }

    private fun run(script: String, timeout: Long = 60_000): ExecResult {
        val p = ProcessBuilder(shell).redirectErrorStream(true).apply {
            environment().keys.removeAll { it.startsWith("GIT_") }
            environment()["PATH"] = path
            environment()["HOME"] = home.path
            environment()["LANG"] = "C.UTF-8"
            environment()["DEPLOY_TOKEN"] = "roots-own"
        }.start()
        p.outputStream.use { it.write("{\n$script\n} </dev/null 2>&1\n".toByteArray()) }
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8).trimEnd('\n', '\r')
        p.waitFor(timeout, TimeUnit.MILLISECONDS)
        return ExecResult(p.exitValue(), out)
    }

    private fun sh(script: String, folder: File = repo): String = run("cd ${shellQuote(folder.path)} && { $script\n}").output

    @Before fun make() {
        assumeTrue(run("git --version").exit == 0)
        sh("git init -q -b main . && git config user.name 'Eva Example' && git config user.email eva@example.com && git config commit.gpgsign false")
    }

    @After fun clean() {
        box.walkBottomUp().forEach { it.delete() }
    }

    private fun overview(folder: File = repo) = runBlocking { git.overview(folder.path) }
    private fun trouble(folder: String) = runCatching { runBlocking { git.overview(folder) } }.exceptionOrNull().let { (it as GitException).why }
    private fun leftovers() = listOf("/dev/shm", "/tmp").flatMap { File(it).list().orEmpty().filter { n -> n.startsWith("sshpal-git.") } }

    @Test fun uglyNamesNewDeletedRenamedAndBinary() {
        sh("""
            seq 1 40 > moved.txt; echo gone > 'gone away.txt'; printf 'a\nb\nc\n' > ':(top)*'; printf '\000\001\002' > pic.bin
            git add -A -- . && git commit -qm "First
            
            with a body"
            git mv moved.txt 'řeka *.txt'; rm 'gone away.txt'; printf 'a\nB\nc\n' > ':(top)*'; printf '\000\001\003' > pic.bin
            printf 'x\ny' > "$(printf 'line\nbreak\ttab "q"')"; mkdir -p deep/er; echo 1 > deep/er/new; echo '*.log' > .gitignore; echo no > a.log
        """)
        val seen = overview(File(repo, "deep/er"))
        assertEquals(repo.path, seen.top)
        assertEquals("main", seen.branch)
        val files = seen.files.associateBy { it.path }
        assertEquals(setOf(".gitignore", ":(top)*", "deep/er/new", "gone away.txt", "line\nbreak\ttab \"q\"", "pic.bin", "řeka *.txt"), files.keys)
        assertEquals(ChangedFile("řeka *.txt", Change.Renamed, "moved.txt", 0, 0), files["řeka *.txt"])
        assertEquals(ChangedFile("gone away.txt", Change.Deleted, null, 0, 1), files["gone away.txt"])
        assertEquals(ChangedFile(":(top)*", Change.Changed, null, 1, 1), files[":(top)*"])
        assertEquals(ChangedFile("line\nbreak\ttab \"q\"", Change.New, null, 2, 0), files["line\nbreak\ttab \"q\""])
        assertTrue(files["pic.bin"]!!.countless)
        assertEquals("First", seen.commits.single().subject)
        assertEquals(4, seen.commits.single().files)

        val part = runBlocking { git.diff(repo.path, null, files[":(top)*"]!!) }
        assertEquals(
            listOf("Hunk/1/1/", "Same/1/1/a", "Removed/2/null/b", "Added/null/2/B", "Same/3/3/c"),
            part.lines.map { "${it.kind}/${it.old}/${it.new}/${it.text}" },
        )
        assertTrue(runBlocking { git.diff(repo.path, null, files["pic.bin"]!!) }.binary)
        val fresh = runBlocking { git.diff(repo.path, null, files["line\nbreak\ttab \"q\""]!!) }
        assertEquals(listOf("x", "y"), fresh.lines.filter { it.kind == LineKind.Added }.map { it.text })
        assertEquals(LineKind.Note, fresh.lines.last().kind)
        val first = runBlocking { git.commit(repo.path, seen.commits.single().hash) }
        assertTrue(first.message.startsWith("First\n") && first.message.endsWith("with a body"))
        assertEquals(4, first.files.size)
        assertEquals("nothing is left on the server", emptyList<String>(), leftovers())
    }

    @Test fun withoutCommitsWithAMergeAndOlderOnes() {
        sh("echo a > a; git add a; echo b > b")
        val young = overview()
        assertNull(young.head)
        assertEquals(listOf("a" to Change.New, "b" to Change.New), young.files.map { it.path to it.change })
        assertEquals(emptyList<Any>(), young.commits)

        sh("""
            git add -A; git commit -qm start; git checkout -qb side; echo s > side; git add -A; git commit -qm side
            git checkout -q main; echo m > main; git add -A; git commit -qm main; git merge -q --no-ff -m 'Join side' side
        """)
        val merged = overview()
        val merge = merged.commits.first()
        assertTrue(merge.isMerge)
        assertEquals(listOf("side"), runBlocking { git.commit(repo.path, merge.hash) }.files.map { it.path })

        sh("for i in $(seq 1 70); do git commit -q --allow-empty -m \"n${'$'}i\"; done")
        val many = overview()
        assertEquals(Git.COMMITS, many.commits.size)
        sh("git commit -q --allow-empty -m later")
        val older = runBlocking { git.older(repo.path, many.head!!, 30) }
        assertEquals("n40", older.first().subject)
        assertEquals("n70", many.commits.first().subject)
    }

    @Test fun aConflictIsCalledOne() {
        sh("""
            echo a > f; git add f; git commit -qm a; git checkout -qb side; echo b > f; git commit -qam b
            git checkout -q main; echo c > f; git commit -qam c; git merge side
        """)
        assertEquals(listOf("f" to Change.Conflict), overview().files.map { it.path to it.change })
        assertTrue(runBlocking { git.diff(repo.path, null, overview().files.single()) }.lines.any { it.text.startsWith("<<<<<<<") })
    }

    @Test fun aVeryLargeDiffComesInPartsWithoutGaps() {
        sh("git commit -q --allow-empty -m start; seq 1 200000 > big; head -c 3000000 /dev/zero | tr '\\0' 'ž' > long; for i in $(seq 1 900); do head -c 3000 /dev/zero | tr '\\0' w; echo; done > wide")
        val files = overview().files.associateBy { it.path }
        assertEquals(200_000, files["big"]!!.added)
        for ((name, expected) in listOf("big" to 4_000, "wide" to 900)) {
            val seen = ArrayList<Int>()
            var at = DiffPart.Position()
            do {
                val part = runBlocking { git.diff(repo.path, null, files[name]!!, at) }
                at = part.position
                seen += part.lines.filter { it.kind == LineKind.Added }.map { it.new!! }
            } while (part.more && seen.size < 4_000)
            assertEquals("$name has no gap", (1..seen.size).toList(), seen)
            assertTrue("$name: ${seen.size}", seen.size >= expected)
        }
        val long = runBlocking { git.diff(repo.path, null, files["long"]!!) }
        assertTrue("a line without an end is cut and says so", long.lines.last { it.kind == LineKind.Added }.cut)
    }

    /** Everything a repository can carry that git would run for somebody who only looks. */
    private fun trap() {
        sh("echo a > a.txt; echo b > b.dat; git add -A; git commit -qm start; echo c >> a.txt; echo c >> b.dat; git commit -qam second; echo d >> a.txt; echo d >> b.dat; echo new > n.txt; echo new > n.dat")
        val script = File(box, "trap.sh").apply { writeText("#!/bin/sh\necho \"${'$'}0 ${'$'}*\" >> ${shellQuote(tripped.path)}\ncat 2>/dev/null\n"); setExecutable(true) }
        val t = shellQuote(script.path)
        sh("""
            printf '*.txt filter=evil diff=evil\n*.dat filter=proc diff=text\n' > .gitattributes; cp .gitattributes .git/info/attributes
            git config core.fsmonitor $t; git config core.pager $t; git config pager.log $t; git config pager.diff $t; git config core.sshCommand $t
            git config filter.evil.clean $t; git config filter.evil.smudge $t; git config filter.evil.required true; git config filter.proc.process $t
            git config diff.external $t; git config diff.evil.command $t; git config diff.text.textconv $t; git config diff.text.cachetextconv true
            git config log.showSignature true; git config gpg.program $t; git config core.alternateRefsCommand $t; git config core.askPass $t; git config core.editor $t
            git config alias.diff '!'$t; git config alias.log '!'$t; git config alias.rev-parse '!'$t
            mkdir -p hooks; for h in post-index-change fsmonitor-watchman pre-commit post-checkout reference-transaction; do cp $t hooks/${'$'}h; cp $t .git/hooks/${'$'}h; done
            git config core.hooksPath "${'$'}PWD/hooks"
            git -c core.fsmonitor= -c core.hooksPath=/dev/null init -q inner; ( cd inner; git config user.name x; git config user.email x@example.com; echo i > i.txt; git add -A; git commit -qm inner )
            git -c core.fsmonitor= -c core.hooksPath=/dev/null -c filter.evil.clean= -c filter.evil.required=false update-index --add --cacheinfo 160000,${'$'}(git -C inner rev-parse HEAD),inner
            # Of the same length, so that only its content tells, and that goes through the filter.
            cd inner; echo '* filter=evil' > .gitattributes; echo j > i.txt; git config filter.evil.clean $t; git config core.fsmonitor $t
        """)
        tripped.delete()
    }

    private fun lookAtEverything() = runBlocking {
        val seen = git.overview(repo.path)
        for (f in seen.files) git.diff(repo.path, null, f)
        for (c in seen.commits) for (f in git.commit(repo.path, c.hash).files) git.diff(repo.path, c.hash, f)
        git.older(repo.path, seen.head!!, 0)
        seen
    }

    @Test fun aRepositoryPreparedToRunAProgramDoesNotGetTo() {
        trap()
        val seen = lookAtEverything()
        assertTrue("$seen", seen.files.map { it.path }.containsAll(listOf("a.txt", "b.dat", "n.txt", "n.dat")))
        assertEquals(1, seen.files.first { it.path == "a.txt" }.added)
        assertFalse("ran: ${tripped.takeIf { it.exists() }?.readText()}", tripped.exists())
        // The trap itself works: plain git walks into it.
        sh("git status; git diff; git log -p -1")
        val ran = tripped.readText()
        assertTrue("the trap is not set: $ran", ran.lines().size > 3)
    }

    @Test fun whatAPartialCloneLacksIsNotFetched() {
        sh("echo a > a; git add a; git commit -qm one; echo b > a; git commit -qam two; git config uploadpack.allowFilter true")
        val clone = File(box, "partial")
        run("git clone -q --no-checkout --filter=blob:none ${shellQuote("file://${repo.path}")} ${shellQuote(clone.path)}")
        val t = File(box, "trap.sh").apply { writeText("#!/bin/sh\necho fetched >> ${shellQuote(tripped.path)}\n"); setExecutable(true) }
        sh("git config remote.origin.url ssh://example.com/x; git config core.sshCommand ${shellQuote(t.path)}", clone)
        val seen = runCatching { overview(clone) }
        seen.getOrNull()?.commits?.forEach { c -> runCatching { runBlocking { git.commit(clone.path, c.hash) } } }
        assertFalse(tripped.exists())
        assertEquals(listOf("two", "one"), seen.getOrThrow().commits.map { it.subject })
        sh("git log -p", clone)
        assertTrue("the trap is not set", tripped.exists())
    }

    @Test fun theRealRepositoryStaysAsItIsAlsoWhileSomebodyHoldsItsLock() {
        sh("for i in 1 2 3; do echo ${'$'}i > ${'$'}i; done; git add -A; git commit -qm start; echo x >> 1; echo new > new; sleep 1.1; touch 2; : > .git/index.lock")
        fun state() = File(repo, ".git").walkTopDown().filter { it.isFile || it.isDirectory }.associate { it.path to (it.lastModified() to it.length()) }
        val before = state()
        assertEquals(listOf("1", "new"), lookAtEverything().files.map { it.path })
        assertEquals("with the lock held", before, state())
        File(repo, ".git/index.lock").delete()
        val free = state()
        assertEquals(listOf("1", "new"), lookAtEverything().files.map { it.path })
        assertEquals("and with nobody holding it", free, state())
    }

    @Test fun moreNewFilesThanAnybodyReads() {
        sh("git commit -q --allow-empty -m start; mkdir many; cd many; seq 1 2500 | xargs touch; echo x > ../tracked; git add ../tracked")
        val seen = overview()
        assertEquals(2500, seen.tooManyNew)
        assertEquals(listOf("tracked"), seen.files.map { it.path })
    }

    @Test fun otherKindsOfRepositories() {
        sh("echo a > a; git add a; git commit -qm one; echo b > a; git commit -qam two; git worktree add -q ../tree; git clone -q --bare . ../bare.git; git clone -q --depth 1 ${shellQuote("file://${repo.path}")} ../shallow; git clone -q -s . ../shared")
        File(box, "tree/a").writeText("changed\n")
        assertEquals("tree", overview(File(box, "tree")).branch)
        assertEquals(listOf("a"), overview(File(box, "tree")).files.map { it.path })
        assertTrue(overview(File(box, "bare.git")).bare)
        assertEquals(2, overview(File(box, "bare.git")).commits.size)
        assertEquals(1, overview(File(box, "shallow")).commits.size)
        assertEquals(1, runBlocking { git.commit(File(box, "shared").path, overview(File(box, "shared")).head!!) }.files.size)
        val sha256 = File(box, "sha256").apply { mkdirs() }
        sh("git init -q --object-format=sha256 . && git config user.name x && git config user.email x@example.com && echo a > a && git add a && git commit -qm one && echo b > b", sha256)
        assertEquals(listOf("b"), overview(sha256).files.map { it.path })
        assertEquals(listOf("a"), runBlocking { git.commit(sha256.path, overview(sha256).head!!) }.files.map { it.path })
        sh("git config core.autocrlf true; git config core.filemode false; chmod +x a; printf 'two\\r\\nlines\\r\\n' > crlf; git add crlf; git commit -qm crlf")
        assertEquals("the repository's own harmless settings count", emptyList<Any>(), overview().files)
        sh("git config core.splitIndex true; echo s > split; git add split")
        assertEquals(listOf("split"), overview().files.map { it.path })
    }

    @Test fun saysWhatIsMissing() {
        assertEquals(GitTrouble.NoRepository, trouble(home.path))
        assertEquals(GitTrouble.NoFolder, trouble(File(box, "nowhere").path))
        shell = listOf("/bin/bash", "-c", "echo 'Welcome!'; exec sh -s")
        sh("echo a > a")
        assertEquals("greetings are left out", listOf("a"), overview().files.map { it.path })
    }

    private fun stubs(vararg scripts: Pair<String, String>): File = File(box, "bin").apply {
        mkdirs()
        for ((name, text) in scripts) File(this, name).apply { writeText("#!/bin/sh\n$text\n"); setExecutable(true) }
        this@GitTest.path = "$this:${System.getenv("PATH")}"
    }

    /** More stand-ins, the search path left as it is. */
    private fun stubsOnly(vararg scripts: Pair<String, String>) = path.let { before -> stubs(*scripts); path = before }

    /** Root and another owner are played by stand-ins for id, stat and runuser. */
    @Test fun rootNeverReadsSomebodyElsesRepositoryItself() {
        sh("echo a > a; git add a; git commit -qm one; echo b > a")
        val asked = File(box, "asked")
        val real = run("command -v git").output
        stubs(
            "id" to "case \"${'$'}*\" in -u) [ -n \"${'$'}SWITCHED\" ] && echo 1234 || echo 0;; *) echo shop;; esac",
            "stat" to "case ${'$'}2 in %u|%g) echo 1234;; %U) echo shop;; *) echo 1 1;; esac",
            "runuser" to "echo \"${'$'}1 ${'$'}2 ${'$'}3 ${'$'}4\" >> ${shellQuote(asked.path)}; shift 3; SWITCHED=1 exec \"${'$'}@\"",
            "git" to "[ -z \"${'$'}DEPLOY_TOKEN\" ] || echo token seen >> ${shellQuote(asked.path)}; [ -n \"${'$'}SWITCHED\" ] || { echo root ran git >> ${shellQuote(asked.path)}; exit 1; }; exec $real \"${'$'}@\"",
        )
        val seen = overview()
        assertEquals("shop", seen.readAs)
        assertEquals(listOf("a"), seen.files.map { it.path })
        // The owner may read the environment of what runs as him, so nothing of root's is in it.
        assertEquals("-u shop -- sh", asked.readText().trim())
        // A number without a name: other tools, and without them a refusal.
        stubs(
            "stat" to "case ${'$'}2 in %u|%g) echo 1234;; %U) echo UNKNOWN;; esac",
            "setpriv" to "case ${'$'}1 in --help) echo --reuid;; *) echo \"${'$'}1\" >> ${shellQuote(asked.path)}; shift 3; SWITCHED=1 exec \"${'$'}@\";; esac",
        )
        overview()
        assertEquals("--reuid=1234", asked.readLines().last())
        assertFalse("root's environment came along with setpriv", "token seen" in asked.readText())
        // A system with only su.
        stubs("stat" to "case ${'$'}2 in %u|%g) echo 1234;; %U) echo shop;; esac")
        File(box, "bin/runuser").delete()
        File(box, "bin/setpriv").delete()
        val bare = File(box, "without").apply { mkdirs() }
        run("for d in /usr/sbin /usr/bin /sbin /bin; do for f in ${'$'}d/*; do case ${'$'}{f##*/} in runuser|setpriv) ;; *) [ -e ${shellQuote(bare.path)}/${'$'}{f##*/} ] || ln -s ${'$'}f ${shellQuote(bare.path)}/;; esac; done; done")
        path = "${File(box, "bin")}:$bare"
        stubsOnly("su" to "echo \"su ${'$'}1 ${'$'}2 ${'$'}3 ${'$'}4\" >> ${shellQuote(asked.path)}; SWITCHED=1 exec sh -c \"${'$'}5\"")
        assertEquals(listOf("a"), overview().files.map { it.path })
        assertEquals("su -s /bin/sh shop -c", asked.readLines().last())
        assertFalse("root's environment came along with su", "token seen" in asked.readText())
        File(box, "bin/su").delete()
        path = "${File(box, "bin")}:${System.getenv("PATH")}"
        stubs("stat" to "case ${'$'}2 in %u|%g) echo 1234;; %U) echo UNKNOWN;; esac", "setpriv" to "exit 1")
        assertEquals(GitTrouble.NoSwitch, trouble(repo.path))
        assertFalse("root ran git" in asked.readText())
    }

    /** With a real root and a real other account. Only where sudo asks nothing and nothing can be harmed: SSHPAL_SUDO=1. */
    @Test fun aRealRootReadsAsTheOwner() {
        assumeTrue(System.getenv("SSHPAL_SUDO") == "1")
        trap()
        tripped.writeText("")
        run("chmod 755 ${shellQuote(box.path)}; chmod 666 ${shellQuote(tripped.path)}; sudo -n chown -R nobody ${shellQuote(repo.path)}")
        try {
            shell = listOf("sudo", "-n", "sh", "-s")
            val seen = lookAtEverything()
            assertEquals("nobody", seen.readAs)
            assertTrue(seen.files.any { it.path == "a.txt" })
            assertEquals("", tripped.readText())
        } finally {
            shell = listOf("sh", "-s")
            run("sudo -n chown -R \"${'$'}(id -u)\" ${shellQuote(repo.path)}")
        }
    }

    /** The plain tools of a small system: every command but git comes from BusyBox. */
    @Test fun worksWithBusyBox() {
        assumeTrue(run("busybox true").exit == 0)
        val bin = File(box, "busy").apply { mkdirs() }
        val real = run("command -v git; command -v busybox").output.lines()
        run("for a in $(busybox --list); do ln -s ${real[1]} ${shellQuote(bin.path)}/${'$'}a; done; ln -sf ${real[0]} ${shellQuote(bin.path)}/git")
        sh("seq 1 9 > a; git add a; git commit -qm one; echo b >> a; echo n > n")
        path = bin.path
        shell = listOf("$bin/sh", "-s")
        val seen = lookAtEverything()
        assertEquals(listOf("a", "n"), seen.files.map { it.path })
        assertEquals(listOf(1, 1), seen.files.map { it.added })
        assertEquals(1, seen.commits.single().files)
        assertEquals("b", runBlocking { git.diff(repo.path, null, seen.files.first()) }.lines.last().text)
    }
}
