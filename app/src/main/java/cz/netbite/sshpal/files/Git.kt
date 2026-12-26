package cz.netbite.sshpal.files

import cz.netbite.sshpal.ssh.ExecResult
import cz.netbite.sshpal.term.Tmux
import cz.netbite.sshpal.term.shellQuote
import kotlin.random.Random

enum class Change { New, Changed, Deleted, Renamed, Kind, Conflict }

data class ChangedFile(
    val path: String,
    val change: Change,
    /** Where a renamed file was. */
    val from: String? = null,
    /** Null when git does not count lines: binary or very large. */
    val added: Int? = null,
    val removed: Int? = null,
    /** Another repository inside this one; git only knows which commit it stands on. */
    val repository: Boolean = false,
) {
    val countless: Boolean get() = added == null
}

data class Commit(val hash: String, val time: Long, val parents: List<String>, val author: String, val subject: String, val files: Int) {
    val isMerge: Boolean get() = parents.size > 1
}

/** What one reading of a repository said. */
data class Overview(
    val top: String,
    val branch: String?,
    val head: String?,
    val now: Long,
    /** The account git ran as, when it was not the person's own. */
    val readAs: String?,
    val bare: Boolean,
    val files: List<ChangedFile>,
    /** More files are new than are worth reading: only their number is known, and none is in [files]. */
    val tooManyNew: Int?,
    val cut: Boolean,
    val commits: List<Commit>,
    /** What git complained about while it read. */
    val warning: String? = null,
)

data class CommitFiles(val message: String, val files: List<ChangedFile>, val cut: Boolean)

enum class LineKind { Same, Added, Removed, Hunk, Note }

data class DiffLine(val kind: LineKind, val text: String, val old: Int? = null, val new: Int? = null, val cut: Boolean = false)

/** A piece of a diff. [position] is where the next piece begins. */
data class DiffPart(val lines: List<DiffLine>, val binary: Boolean, val more: Boolean, val position: Position, val stamp: String) {
    data class Position(val line: Int = 0, val old: Int = 0, val new: Int = 0, val inside: Boolean = false)
}

enum class GitTrouble { NoFolder, NoGit, NoRepository, NoTemp, OwnerBlocked, NoSwitch, Refused, TimedOut, NoAnswer }

class GitException(val why: GitTrouble, val detail: String = "") : Exception("$why $detail")

/**
 * Reads a repository without taking part in it.
 *
 * A repository can name programs in its configuration that git runs when somebody merely looks (fsmonitor, filters,
 * external diff, textconv, signature checks, fetching what a partial clone lacks). So git never reads content under that
 * configuration: every reading makes a private, empty repository in the server's memory or temporary folder, which
 * borrows the real objects for reading only and gets a copy of the index. What git wants to write goes there and is
 * removed with it. The real repository is asked only where things are (`rev-parse`, `config --get`), which runs nothing.
 */
class Git(private val exec: suspend (script: String, timeoutMs: Long) -> ExecResult?) {

    suspend fun overview(folder: String): Overview {
        val said = run(folder, OVERVIEW + log("\$head", 0))
        val files = parseFiles(said["files"].orEmpty())
        // Names only, from a git that could not count them.
        val names = said["names"].orEmpty().split('\u0000').dropLast(1).map { ChangedFile(it.removeSuffix("/"), Change.New, repository = it.endsWith("/")) }
        val conflicts = said["conflicts"].orEmpty().split('\u0000').map { it.substringAfter('\t') }.toSet()
        return Overview(
            top = said.line("top"), branch = said.line("branch").ifEmpty { null }, head = said.line("head").ifEmpty { null },
            now = said.line("now").toLongOrNull() ?: 0, readAs = said.line("as").ifEmpty { null }, bare = said.line("bare") == "true",
            files = (files.first + names).distinctBy { it.path }.map { if (it.path in conflicts) it.copy(change = Change.Conflict) else it }.sortedBy { it.path }, cut = files.second, warning = said["err"]?.lines()?.lastOrNull { it.isNotBlank() }, tooManyNew = said.line("toomany").toIntOrNull(), commits = parseLog(said["log"].orEmpty()),
        )
    }

    /** Continues from the same [head], so that a commit made meanwhile moves nothing. */
    suspend fun older(folder: String, head: String, skip: Int): List<Commit> = parseLog(run(folder, log(hash(head), skip))["log"].orEmpty())

    suspend fun commit(folder: String, id: String): CommitFiles {
        val said = run(
            folder,
            """
            ${range(id)}
            mark message; g log -1 --no-show-signature --format=%B "${'$'}to" 2>>"${'$'}S/err" | head -c 20000; echo
            mark files; g diff $FLAGS --raw --numstat -z "${'$'}from" "${'$'}to" -- 2>>"${'$'}S/err" | head -c $LIST_BYTES
            """.trimIndent(),
        )
        val files = parseFiles(said["files"].orEmpty())
        if (files.first.isEmpty()) said["err"]?.trim()?.takeIf { it.isNotEmpty() }?.let { throw GitException(GitTrouble.Refused, it) }
        return CommitFiles(said["message"].orEmpty().trim(), files.first, files.second)
    }

    /** Which of [names] in [folder] are in the last commit: those are somebody's sources. Empty without a repository. */
    suspend fun committed(folder: String, names: List<String>): Set<String> = try {
        val list = names.joinToString(" ") { "\"\$pre\"" + shellQuote(it) }
        run(folder, "case \$P in \"\$top\") pre=;; *) pre=\${P#\"\${top%/}\"/}/;; esac\nmark known; g ls-tree -z --name-only --full-tree \"\$base\" -- $list 2>>\"\$S/err\"")["known"].orEmpty()
            .split('\u0000').filter { it.isNotEmpty() }.map { it.substringAfterLast('/') }.toSet()
    } catch (e: GitException) {
        if (e.why == GitTrouble.NoRepository || e.why == GitTrouble.NoGit) emptySet() else throw e
    }

    /**
     * One file's diff in a commit, or not committed yet when [id] is null, from [start] on.
     * Throws nothing special when the file changed between two parts: [DiffPart.stamp] tells.
     */
    suspend fun diff(folder: String, id: String?, file: ChangedFile, start: DiffPart.Position = DiffPart.Position()): DiffPart {
        val paths = listOfNotNull(file.from, file.path).joinToString(" ") { shellQuote(it) }
        val own = shellQuote(file.path)
        val said = run(
            folder,
            (if (id == null) "$INDEX\nfrom=\$base; to=\n[ -n \"\$(g ls-files -- $own | head -c 1)\" ] || printf '%s\\0' $own | known\nmark stamp; stat -c '%Y %s' -- $own 2>/dev/null || ls -ln -- $own 2>/dev/null\n" else range(id)) +
                "\nmark diff; g diff $FLAGS --unified=3 \"\$from\" \$to -- $paths 2>>\"\$S/err\" | " +
                "sed -n '${start.line + 1},${start.line + PART_LINES + 1}p;${start.line + PART_LINES + 1}q' | cut -b1-${LINE_BYTES + 1} | head -c $DIFF_BYTES",
        )
        val text = said["diff"].orEmpty()
        if (text.isEmpty()) said["err"]?.trim()?.takeIf { it.isNotEmpty() }?.let { throw GitException(GitTrouble.Refused, it) }
        return parseDiff(text, start, said.line("stamp"))
    }

    private fun Map<String, String>.line(key: String) = this[key].orEmpty().removeSuffix("\n")

    private suspend fun run(folder: String, body: String): Map<String, String> {
        val nonce = Random.nextLong().toULong().toString(16)
        val result = exec(script(folder, body, nonce), TIMEOUT) ?: throw GitException(GitTrouble.NoAnswer)
        val said = sections(result.output, nonce)
        said["trouble"]?.let { line ->
            val (why, detail) = line.trim().let { it.substringBefore(' ') to it.substringAfter(' ', "") }
            throw GitException(GitTrouble.entries.first { it.name == why }, detail)
        }
        if (result.timedOut || "slow" in said) throw GitException(GitTrouble.TimedOut)
        if ("top" !in said) throw GitException(GitTrouble.Refused, result.output.lines().lastOrNull { it.isNotBlank() }.orEmpty().take(300))
        return said
    }

    companion object {
        const val PART_LINES = 1500
        const val LINE_BYTES = 4000
        const val COMMITS = 30
        private const val NEW_FILES = 2000
        private const val LIST_BYTES = 700_000
        private const val DIFF_BYTES = 800_000
        private const val TIMEOUT = 40_000L

        private const val FLAGS = "--no-ext-diff --no-textconv --no-color --ignore-submodules=dirty --submodule=short -M --src-prefix=a/ --dst-prefix=b/"

        /** Finds the repository, builds the private one (`g`), and says where things are. `q` asks the real one. */
        private const val OPEN = """
cd -- "${'$'}P" 2>/dev/null || trouble OwnerBlocked "${'$'}(id -un)"
S=
for t in /dev/shm "${'$'}{TMPDIR:-/tmp}" /tmp; do S=${'$'}(mktemp -d "${'$'}t/sshpal-git.XXXXXX" 2>/dev/null) && break; done
[ -n "${'$'}S" ] || trouble NoTemp
trap 'rm -rf -- "${'$'}S"' EXIT
trap 'exit 1' HUP INT TERM PIPE
for v in ${'$'}(env | sed -n 's/^\(GIT_[A-Z0-9_]*\)=.*/\1/p'); do unset "${'$'}v"; done
mkdir "${'$'}S/home" "${'$'}S/refs" "${'$'}S/info" "${'$'}S/objects" "${'$'}S/objects/info"
printf '[safe]\n\tdirectory = *\n' > "${'$'}S/home/.gitconfig"
git config -f "${'$'}S/home/.gitconfig" include.path "${'$'}HOME/.gitconfig" 2>/dev/null
T=; timeout 5 true 2>/dev/null && T="timeout 30"
q() { HOME="${'$'}S/home" XDG_CONFIG_HOME="${'$'}{XDG_CONFIG_HOME:-${'$'}HOME/.config}" GIT_OPTIONAL_LOCKS=0 git --no-pager "${'$'}@" 2>>"${'$'}S/err"; }
gd=${'$'}(q rev-parse --absolute-git-dir) || trouble Refused "${'$'}(tail -n 1 "${'$'}S/err")"
common=${'$'}(q rev-parse --git-common-dir)
common=${'$'}(cd -- "${'$'}common" && pwd -P)
bare=${'$'}(q rev-parse --is-bare-repository)
top=${'$'}(q rev-parse --show-toplevel) || top=
[ "${'$'}bare" != true ] && [ -z "${'$'}top" ] && top=${'$'}R
branch=${'$'}(q symbolic-ref -q --short HEAD)
head=${'$'}(q rev-parse -q --verify HEAD)
kind=${'$'}(q rev-parse --show-object-format); case ${'$'}kind in sha256) ;; *) kind=sha1;; esac
{
  [ ${'$'}kind = sha256 ] && printf '[core]\n\trepositoryformatversion = 1\n[extensions]\n\tobjectformat = sha256\n' || printf '[core]\n\trepositoryformatversion = 0\n'
  printf '[core]\n\tbare = false\n'
  for k in autocrlf eol filemode symlinks ignorecase precomposeunicode; do
    v=${'$'}(q config --get core.${'$'}k); case ${'$'}v in true|false|input|lf|crlf|native) printf '\t%s = %s\n' ${'$'}k ${'$'}v;; esac
  done
} > "${'$'}S/config"
echo "${'$'}{head:-ref: refs/heads/none}" > "${'$'}S/HEAD"
printf '%s\n' "${'$'}common/objects" > "${'$'}S/objects/info/alternates"
[ -f "${'$'}common/shallow" ] && cp -- "${'$'}common/shallow" "${'$'}S/shallow"
[ -f "${'$'}common/info/exclude" ] && cp -- "${'$'}common/info/exclude" "${'$'}S/info/exclude"
ignore=${'$'}(q config --path --get core.excludesFile) || ignore=${'$'}{XDG_CONFIG_HOME:-${'$'}HOME/.config}/git/ignore
[ -f "${'$'}ignore" ] || ignore=/dev/null
: > "${'$'}S/err"
g() {
  HOME="${'$'}S/none" XDG_CONFIG_HOME="${'$'}S/none" GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 GIT_DIR="${'$'}S" GIT_WORK_TREE="${'$'}{top:-${'$'}S/home}" \
  GIT_OPTIONAL_LOCKS=0 GIT_LITERAL_PATHSPECS=1 GIT_NO_LAZY_FETCH=1 GIT_TERMINAL_PROMPT=0 GIT_PAGER=cat LC_ALL=C.UTF-8 \
  ${'$'}T git --no-pager -c core.fsmonitor= -c core.hooksPath=/dev/null -c core.quotePath=false -c core.excludesFile="${'$'}ignore" \
    -c core.bigFileThreshold=20m -c log.mailmap=false -c gc.auto=0 -c maintenance.auto=false "${'$'}@"
  c=${'$'}?; [ ${'$'}c = 124 ] && : > "${'$'}S/slow"; return ${'$'}c
}
none=${'$'}(g hash-object -t tree /dev/null)
base=${'$'}{head:-${'$'}none}
cd -- "${'$'}{top:-${'$'}S/home}" || trouble OwnerBlocked "${'$'}(id -un)"
"""

        /** A copy, so that neither the real index nor its lock is ever touched while an agent works. */
        private const val INDEX = """
[ -f "${'$'}gd/index" ] && cp -p -- "${'$'}gd/index" "${'$'}S/index"
# Puts new files into the copy as empty ones, so that git compares them like all others. Not with `git add`: that looks
# at everything else too, and in a submodule it runs what the submodule's own configuration names.
known() {
  xargs -0 sh -c 'for f; do case ${'$'}f in */) ;; *) if [ -L "${'$'}f" ] || [ ! -d "${'$'}f" ]; then printf "100644 %s 0\t%s\0" "${'$'}0" "${'$'}f"; fi;; esac; done' "${'$'}(g hash-object -t blob /dev/null)" |
    g update-index -z --index-info 2>>"${'$'}S/err"
}
for f in "${'$'}gd"/sharedindex.*; do [ -f "${'$'}f" ] && cp -p -- "${'$'}f" "${'$'}S/"; done
"""

        private const val OVERVIEW = """
mark branch; printf '%s\n' "${'$'}branch"
mark head; printf '%s\n' "${'$'}head"
mark bare; printf '%s\n' "${'$'}bare"
mark now; date +%s
if [ "${'$'}bare" != true ]; then
$INDEX
mark conflicts; g ls-files -u -z | head -c $LIST_BYTES
n=${'$'}(g ls-files -o --exclude-standard 2>>"${'$'}S/err" | wc -l)
if [ "${'$'}n" -gt $NEW_FILES ]; then mark toomany; echo ${'$'}n
elif [ "${'$'}n" -gt 0 ]; then
  g ls-files -o -z --exclude-standard | known
  mark names; g ls-files -o -z --exclude-standard 2>/dev/null | head -c $LIST_BYTES
fi
mark files; g diff $FLAGS --raw --numstat -z "${'$'}base" -- 2>>"${'$'}S/err" | head -c $LIST_BYTES
fi
"""

        private fun hash(id: String) = id.also { require(it.matches(Regex("[0-9a-f]{40,64}"))) }

        /** A merge is shown as what it brought into the branch it was made on. */
        private fun range(id: String) = "to=${hash(id)}; from=\$(g rev-parse -q --verify \"\$to^1\" 2>/dev/null) || from=\$none"

        private fun log(from: String, skip: Int) =
            "\n[ -n \"$from\" ] && { mark log; g log --no-show-signature --no-ext-diff --no-textconv --no-color --ignore-submodules=dirty --raw -M -n $COMMITS --skip=$skip " +
                "--format='C%H%x1f%ct%x1f%P%x1f%an%x1f%s' \"$from\" -- 2>>\"\$S/err\" | " +
                "awk '/^:/{n++;next} /^C/{if(h!=\"\")print n+0 \"\\037\" h; h=\$0; n=0} END{if(h!=\"\")print n+0 \"\\037\" h}'; }\n"

        fun script(folder: String, body: String, nonce: String): String {
            val said = "mark() { printf '\\n\\001$nonce:%s\\n' \"\$1\"; }\ntrouble() { mark trouble; echo \"\$1 \$2\"; mark end; exit 0; }\n"
            val inner = said + "P=${'$'}1 R=${'$'}2\n" + OPEN + "\nmark top; printf '%s\\n' \"\${top:-\$gd}\"\n" + body +
                "\n[ -s \"\$S/err\" ] && { mark err; tail -c 600 \"\$S/err\"; }\n[ -f \"\$S/slow\" ] && mark slow\nmark end\n"
            return """
${Tmux.ENV}
$said
P=${shellQuote(folder)}
B=${shellQuote(inner)}
cd -- "${'$'}P" 2>/dev/null || trouble NoFolder
command -v git >/dev/null 2>&1 || trouble NoGit
unset CDPATH
R=${'$'}(pwd -P)
P=${'$'}R
while [ ! -e "${'$'}R/.git" ] && [ -n "${'$'}R" ] && [ "${'$'}R" != / ]; do R=${'$'}{R%/*}; done
[ -e "${'$'}R/.git" ] || { [ -f "${'$'}P/HEAD" ] && [ -d "${'$'}P/objects" ] && R=${'$'}P; } || trouble NoRepository
if [ "${'$'}(id -u)" = 0 ]; then
  owner() { stat -c "%${'$'}1" -- "${'$'}2" 2>/dev/null || ls -ldn -- "${'$'}2" 2>/dev/null | awk 'NR==1{print ${'$'}3}'; }
  G=; [ -f "${'$'}R/.git" ] && G=${'$'}(sed -n 's/^gitdir: //p' "${'$'}R/.git" | head -n 1)
  case ${'$'}G in ''|/*) ;; *) G=${'$'}R/${'$'}G;; esac
  # The first owner who is not root: whoever can write there could have prepared what git reads.
  for f in "${'$'}R/.git" "${'$'}R" "${'$'}G"; do
    [ -e "${'$'}f" ] || continue
    u=${'$'}(owner u "${'$'}f"); [ -n "${'$'}u" ] || trouble NoSwitch '?'
    [ "${'$'}u" = 0 ] && continue
    n=${'$'}(owner U "${'$'}f"); a=${'$'}(owner g "${'$'}f")
    HOME=${'$'}({ getent passwd "${'$'}u" 2>/dev/null || awk -F: -v u="${'$'}u" '${'$'}3==u' /etc/passwd; } | head -n 1 | cut -d: -f6); export HOME; unset XDG_CONFIG_HOME
    mark as; echo "${'$'}n"
    # The owner can read the environment of what runs as him: nothing of root's goes along, a token least of all.
    only() { env -i HOME="${'$'}HOME" PATH="${'$'}PATH" "${'$'}@"; }
    case ${'$'}n in UNKNOWN|[0-9]*|'') known=;; *) known=1;; esac
    if [ -n "${'$'}known" ] && command -v runuser >/dev/null 2>&1; then only runuser -u "${'$'}n" -- sh -c "${'$'}B" sh "${'$'}P" "${'$'}R"
    elif command -v setpriv >/dev/null 2>&1 && setpriv --help 2>&1 | grep -q reuid; then only setpriv --reuid="${'$'}u" --regid="${'$'}a" --clear-groups sh -c "${'$'}B" sh "${'$'}P" "${'$'}R"
    elif [ -n "${'$'}known" ] && command -v su >/dev/null 2>&1; then only P="${'$'}P" R="${'$'}R" B="${'$'}B" su -s /bin/sh "${'$'}n" -c 'exec sh -c "${'$'}B" sh "${'$'}P" "${'$'}R"'
    else trouble NoSwitch "${'$'}{n:-${'$'}u}"; fi
    exit 0
  done
fi
sh -c "${'$'}B" sh "${'$'}P" "${'$'}R"
exit 0
"""
        }

        /** What a login shell prints comes before the first mark and is left out. */
        fun sections(output: String, nonce: String): Map<String, String> =
            output.split("\n\u0001$nonce:").drop(1).associate { it.substringBefore('\n') to it.substringAfter('\n', "") }

        fun parseLog(text: String): List<Commit> = text.lines().mapNotNull { line ->
            val f = line.split('\u001f', limit = 6)
            if (f.size < 6 || !f[1].startsWith("C")) return@mapNotNull null
            Commit(f[1].drop(1), f[2].toLongOrNull() ?: 0, f[3].split(' ').filter { it.isNotEmpty() }, f[4], f[5], f[0].toIntOrNull() ?: 0)
        }

        /** Reads `--raw --numstat -z`; true when the list was longer than what was sent. */
        fun parseFiles(text: String): Pair<List<ChangedFile>, Boolean> {
            val fields = text.split('\u0000')
            val whole = text.isEmpty() || text.endsWith("\u0000")
            val found = LinkedHashMap<String, ChangedFile>()
            var i = 0
            // The last field is empty, or a name cut in half.
            val end = fields.size - 1
            while (i < end) {
                val field = fields[i++]
                if (field.startsWith(":")) {
                    val letter = field.substringAfterLast(' ').firstOrNull() ?: break
                    val two = letter == 'R' || letter == 'C'
                    if (i + (if (two) 1 else 0) >= end) break
                    val first = fields[i++]
                    val path = if (two) fields[i++] else first
                    val change = when (letter) {
                        'A', 'C' -> Change.New
                        'D' -> Change.Deleted
                        'R' -> Change.Renamed
                        'T' -> Change.Kind
                        else -> Change.Changed
                    }
                    found[path] = ChangedFile(path, change, first.takeIf { letter == 'R' }, repository = field.startsWith(":160000") || field.split(' ').getOrNull(1) == "160000")
                } else {
                    val f = field.split('\t', limit = 3)
                    if (f.size < 3) break
                    val path = if (f[2].isNotEmpty()) f[2] else {
                        if (i + 1 >= end) break
                        i++
                        fields[i++]
                    }
                    found[path]?.let { found[path] = it.copy(added = f[0].toIntOrNull(), removed = f[1].toIntOrNull()) }
                }
            }
            return found.values.toList() to !whole
        }

        private val HUNK = Regex("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@ ?(.*)$")

        fun parseDiff(text: String, start: DiffPart.Position, stamp: String): DiffPart {
            // git ends lines with \n only; a \r inside belongs to the text.
            val capped = text.length >= DIFF_BYTES / 4 && text.toByteArray().size >= DIFF_BYTES
            val all = (if (text.isEmpty()) emptyList() else text.removeSuffix("\n").split('\n')).let { if (capped) it.dropLast(1) else it }.take(PART_LINES + 1)
            val taken = all.take(PART_LINES)
            val more = capped || all.size > PART_LINES
            var (_, old, new, inside) = start
            var binary = false
            val lines = ArrayList<DiffLine>()
            for (raw in taken) {
                val cut = raw.length > LINE_BYTES / 4 && raw.toByteArray().size > LINE_BYTES
                val rest = raw.drop(1)
                val hunk = if (raw.startsWith("@@")) HUNK.find(raw) else null
                when {
                    hunk != null -> {
                        inside = true
                        old = hunk.groupValues[1].toInt()
                        new = hunk.groupValues[2].toInt()
                        lines += DiffLine(LineKind.Hunk, hunk.groupValues[3], old, new)
                    }
                    !inside -> if (raw.startsWith("Binary files ")) binary = true
                    else if (raw.startsWith("old mode ") || raw.startsWith("new mode ")) lines += DiffLine(LineKind.Note, raw)
                    raw.startsWith("+") -> lines += DiffLine(LineKind.Added, rest, null, new++, cut)
                    raw.startsWith("-") -> lines += DiffLine(LineKind.Removed, rest, old++, null, cut)
                    raw.startsWith(" ") -> lines += DiffLine(LineKind.Same, rest, old++, new++, cut)
                    raw.startsWith("\\") -> lines += DiffLine(LineKind.Note, "\\")
                    // The next file's header, when a rename was asked for by both names.
                    raw.startsWith("diff ") -> inside = false
                }
            }
            return DiffPart(lines, binary, more, DiffPart.Position(start.line + taken.size, old, new, inside), stamp)
        }
    }
}
