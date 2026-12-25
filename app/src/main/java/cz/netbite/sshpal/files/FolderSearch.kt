package cz.netbite.sshpal.files

import cz.netbite.sshpal.term.Tmux
import cz.netbite.sshpal.term.shellQuote
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream

/** Asks a server for its folders once, and finds among them on the phone. */
object FolderSearch {
    private const val MOST = 10_000

    /** The server stops by itself after this, with what it has. */
    const val SECONDS = 12
    private const val PACKED = "packed"
    private const val UNPACKED = 8 * 1024 * 1024

    /**
     * Prints the home folder and then folders, shallow ones first, so that a limit cuts off only deep ones. Names with
     * control characters are left out with everything in them: lines are what separates the names here.
     */
    fun script(root: String = "/"): String = "${Tmux.ENV}\nr=${shellQuote(root)}\n" + $$"""
        export LC_ALL=C
        end=$(( $(date +%s) + $${SECONDS - 4} ))
        T=; if timeout 4 true 2>/dev/null; then T="timeout 4"; elif timeout -t 4 true 2>/dev/null; then T="timeout -t 4"; fi
        N=; nice -n 19 true 2>/dev/null && N="nice -n 19"
        walk() {
          [ "$(date +%s)" -lt "$end" ] || return
          $T $N find "$1" -xdev -maxdepth "$2" -type d \( -name .git -o -name node_modules -o -name vendor -o -name lost+found -o -name '*[[:cntrl:]]*' \
            -o -path /proc -o -path /sys -o -path /dev -o -path /run \) -prune \
            -o -type d ! -path "$1" \( -name '.*' -o -path '/usr/share/*' -o -path '/usr/lib/*' -o -path '/usr/include/*' -o -path '/usr/src/*' \
            -o -path '/boot/*' -o -path '/snap/*' -o -path /nix/store -o -path /var/lib/docker -o -path /var/lib/containers \) -print -prune \
            -o -type d -print 2>/dev/null
        }
        list() {
          printf 'home\t%s\n' "$HOME" | head -n 1
          walk "$r" 3
          [ "$HOME" = / ] || walk "$HOME" 4
          for d in 4 5 6; do walk "$r" $d | awk -F/ -v d=$d -v r="$r" 'BEGIN { n = r == "/" ? 1 : split(r, x, "/") } NF - n >= d'; done
        }
        if command -v gzip >/dev/null 2>&1 && command -v base64 >/dev/null 2>&1; then echo $$PACKED; list | head -n $$MOST | gzip -c | base64; else list | head -n $$MOST; fi
        exit 0
    """.trimIndent()

    data class Found(val home: String?, val folders: List<String>)

    /** What arrived of a cut answer is used. */
    fun parse(output: String): Found {
        val text = if (output.startsWith(PACKED)) unpack(output.drop(PACKED.length)) else output
        var home: String? = null
        val folders = LinkedHashSet<String>()
        for (line in text.lineSequence()) when {
            line.startsWith("home\t") -> home = line.drop(5).takeIf { it.startsWith("/") }
            line.startsWith("/") && line.length > 1 && usable(line) -> folders += line
        }
        return Found(home, folders.toList())
    }

    private fun unpack(text: String): String {
        val clean = text.filterNot { it.isWhitespace() }.let { it.take(it.length / 4 * 4) }
        val out = ByteArrayOutputStream()
        runCatching {
            GZIPInputStream(ByteArrayInputStream(Base64.getDecoder().decode(clean))).use { input ->
                val buffer = ByteArray(16 * 1024)
                while (out.size() < UNPACKED) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
            }
        }
        return out.toString("UTF-8")
    }

    /** A folder with another name can be opened by hand, but nobody would recognise it in a list. */
    fun usable(path: String) = !Paths.unreadable(path) && path == Paths.shown(path)

    /** Whether [text] is a path from its beginning, not a part of a name. */
    fun isPath(text: String) = text.startsWith("/") || text == "~" || text.startsWith("~/")

    /**
     * Folders whose own name contains [text]: the same name first, then names that begin with it, then the rest. Among
     * equals the [known] ones in their order, then shallow before deep. An empty text gives the known ones.
     */
    fun find(text: String, known: List<String>, server: List<String>, limit: Int): List<String> {
        val query = text.trim().trimEnd('/')
        if (query.isEmpty()) return known.distinct().take(limit)
        val name = query.substringAfterLast('/')
        val above = query.substringBeforeLast('/', "").trim('/')
        val order = HashMap<String, Int>()
        known.forEach { order.putIfAbsent(it, order.size) }
        class Hit(val path: String, val match: Int, val rank: Int, val depth: Int)
        val hits = (order.keys.asSequence() + server.asSequence().filter { it !in order }).mapNotNull { path ->
            val own = path.trimEnd('/').substringAfterLast('/')
            val match = when {
                own.equals(name, ignoreCase = true) -> 0
                own.startsWith(name, ignoreCase = true) -> 1
                own.contains(name, ignoreCase = true) -> 2
                else -> return@mapNotNull null
            }
            if (above.isNotEmpty() && !path.trimEnd('/').dropLast(own.length).contains(above, ignoreCase = true)) return@mapNotNull null
            Hit(path, match, order[path] ?: Int.MAX_VALUE, path.count { it == '/' })
        }
        return hits.sortedWith(compareBy({ it.match }, { it.rank }, { it.depth }, { it.path.length }, { it.path })).take(limit).map { it.path }.toList()
    }

    /** Where the names that would complete [text] lie: "/srv/we" and "/srv/" both ask for "/srv". */
    fun above(text: String): String = text.substringBeforeLast('/', "").ifEmpty { if (text.startsWith("~")) "~" else "/" }

    /**
     * The next folder of a path that is being typed, written the way it was begun. [inside] knows the names of the
     * folders in a folder.
     */
    fun complete(text: String, inside: (String) -> List<String>, limit: Int): List<String> {
        if (text == "~") return names(inside("~"), "").map { "~/$it" }.take(limit)
        val folder = above(text)
        val begun = text.substringAfterLast('/')
        val beside = names(inside(folder), begun).filter { it != begun }.map { Paths.join(folder, it) }
        val below = if (begun.isEmpty()) emptyList() else names(inside(text), "").map { Paths.join(text, it) }
        return (beside + below).take(limit)
    }

    /** Hidden folders only for who begins with a dot. */
    private fun names(all: List<String>, begun: String): List<String> = all
        .filter { usable(it) && (begun.startsWith(".") || !it.startsWith(".")) && it.startsWith(begun, ignoreCase = true) }
        .sortedWith(compareBy({ !it.startsWith(begun) }, { it.lowercase() }))

    /** Only a shell understands "~". */
    fun absolute(path: String, home: String?): String? = when {
        path == "~" || path == "~/" -> home
        path.startsWith("~/") -> home?.let { Paths.join(it, path.drop(2)) }
        path.startsWith("/") -> path
        else -> null
    }
}
