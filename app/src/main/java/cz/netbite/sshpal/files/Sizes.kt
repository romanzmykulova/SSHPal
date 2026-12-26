package cz.netbite.sshpal.files

import androidx.compose.runtime.mutableStateMapOf
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.shellQuote

/** What a folder takes on the disk. */
sealed interface FolderSize {
    data class Exact(val bytes: Long) : FolderSize

    /** Counting took too long; it is more than this. */
    data class Over(val bytes: Long) : FolderSize

    /** Not known, and no part of the truth is given for the whole: no rights, or too long for even a useful lower limit. */
    data object Unknown : FolderSize
}

/** Counts folders with `du`, one at a time, each for a few seconds at most. Kept in memory until the list is read again. */
class Sizes(private val connection: ServerConnection) {
    private val known = mutableStateMapOf<String, FolderSize>()

    operator fun get(path: String): FolderSize? = known[path]

    fun forget(folder: String) {
        known.keys.removeAll { Paths.parent(it) == folder }
    }

    /** False when nobody answered, which says nothing about the folder. */
    suspend fun count(path: String): Boolean {
        val said = connection.exec(script(path), SECONDS * 1000L + 9_000) ?: return false
        if (said.exit == null && !said.timedOut) return false
        known[path] = parse(said.output)
        return true
    }

    companion object {
        const val SECONDS = 6
        private const val WORTH_SAYING = 1L shl 30
        private val NOWHERE = setOf("proc", "sys", "dev", "run")

        /** Not files on a disk, but what the kernel answers. */
        fun countable(path: String) = Paths.steps(path).getOrNull(1)?.let(Paths::name) !in NOWHERE

        /**
         * Without `-s`, du prints each folder as it finishes, so what is done when the time is up is a lower limit:
         * for every depth the sum of what is finished there and not yet part of a folder above. Files that vanish meanwhile
         * do not matter; anything else du could not read makes the sum worthless. The "/" follows a link.
         */
        fun script(path: String): String = "d=${shellQuote(path.trimEnd('/') + "/")}\n" + $$"""
            export LC_ALL=C
            T=; if timeout $$SECONDS true 2>/dev/null; then T="timeout $$SECONDS"; elif timeout -t $$SECONDS true 2>/dev/null; then T="timeout -t $$SECONDS"; fi
            [ -n "$T" ] || { echo unknown; exit 0; }
            N=; nice -n 19 true 2>/dev/null && N="nice -n 19"
            ionice -c 3 true 2>/dev/null && N="$N ionice -c 3"
            { $T $N du -xk "$d"; echo "ended $?"; } 2>&1 | awk '
              /^ended [0-9]+$/ { code = $2; next }
              /^[0-9]+\t/ {
                size = $1; sub(/^[0-9]+\t/, ""); last = size
                n = split($0, x, "/"); if (n > deep) deep = n
                for (i = n + 1; i <= deep; i++) s[i] = 0
                s[n] += size; next
              }
              /^du: / && !/No such file or directory$/ { bad = 1 }
              END {
                for (i in s) sum += s[i]
                if (last != "" && (code == 0 || (code == 1 && !bad))) printf "exact %.0f\n", last
                else if (code == 1) print "unknown"
                else printf "over %.0f\n", sum
              }'
            exit 0
        """.trimIndent()

        fun parse(output: String): FolderSize {
            val (what, kilobytes) = output.lines().last().split(' ').let { it[0] to it.getOrNull(1)?.toLongOrNull() }
            return when {
                kilobytes == null -> FolderSize.Unknown
                what == "exact" -> FolderSize.Exact(kilobytes * 1024)
                what == "over" && kilobytes * 1024 >= WORTH_SAYING -> FolderSize.Over(kilobytes * 1024)
                else -> FolderSize.Unknown
            }
        }
    }
}
