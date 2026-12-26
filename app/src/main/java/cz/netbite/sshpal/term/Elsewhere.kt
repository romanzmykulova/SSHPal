package cz.netbite.sshpal.term

/**
 * A tmux server that a plain `tmux` of the login user does not reach: another socket of the same user, or another
 * user's tmux when the login user is root. [user] is set only for the latter, and only for people to read.
 */
data class TmuxPlace(val socket: String, val uid: Int, val user: String?)

/** Sessions found at a [place]; null is the login user's usual tmux. */
data class Found(val place: TmuxPlace?, val sessions: List<TmuxSession>, val since: Long?)

/** A program that runs in a terminal of its own and therefore cannot be joined. */
data class Outside(val program: String, val folder: String)

/** A folder with earlier Claude conversations, last used [at]. */
data class Talk(val folder: String, val at: Long)

/** What there is on the server besides the sessions that show anyway, and where was looked. */
data class Look(
    val user: String,
    /** The usual socket of the login user. */
    val socket: String,
    val now: Long,
    val places: List<Found>,
    /** Users with a running tmux that only they or root can join. */
    val locked: List<String>,
    val outside: List<Outside>,
    val talks: List<Talk>,
) {
    fun at(place: TmuxPlace?) = places.firstOrNull { it.place == place }
}

/**
 * Finds the tmux servers of a machine.
 *
 * Whoever connects to a tmux does what its server says, up to running a command, and everything a tmux, a process or a
 * folder is called may have been chosen by somebody hostile. Therefore:
 * - The tmux of another user is only ever touched as that user. It counts only in his own folder, `/tmp/tmux-<uid>`.
 * - An own socket counts in the own folder of that kind, or when a process of the login user, in the same view of the
 *   file system, names it and the tmux it names holds it open. That a socket belongs to root does not say who listens.
 * - Every folder above a socket belongs to its owner or to root, so that nobody else can put another one in its place.
 * - What others wrote is marked line by line or left out when it has control characters; ids are checked in [Tmux].
 */
object Elsewhere {
    private const val GONE = "this tmux is gone"

    /**
     * `safe socket uid`, and `as uid command…`, which hands over the terminal and nothing of root's environment.
     * The name and the group come from the user list, never from what was found.
     */
    private val HELPERS = $$"""
        safe() (
          f=$1 u=$2
          [ -S "$f" ] && [ ! -L "$f" ] && [ "$(stat -c %u -- "$f" 2>/dev/null)" = "$u" ] || exit 1
          while [ "$f" != / ]; do
            f=${f%/*}; [ -n "$f" ] || f=/
            [ ! -L "$f" ] || exit 1
            set -- $(stat -c '%u %a' -- "$f" 2>/dev/null)
            [ "$1" = 0 ] || [ "$1" = "$u" ] || exit 1
            case $2 in [1357]???) ;; *[2367]|*[2367]?) exit 1;; esac
          done
        )
        person() { { getent passwd "$1" 2>/dev/null || awk -F: -v u="$1" '$3==u' /etc/passwd; } | head -n 1; }
        as() {
          u_=$1; shift
          if [ "$u_" = "$(id -u)" ]; then if [ -n "$T" ]; then $T "$@"; else command "$@"; fi; return; fi
          [ "$(id -u)" = 0 ] || return 1
          e_=$(person "$u_"); n_=${e_%%:*}; g_=$(printf '%s\n' "$e_" | cut -d: -f4); h_=$(printf '%s\n' "$e_" | cut -d: -f6)
          case $n_ in ''|-*) return 1;; esac
          case $g_ in ''|*[!0-9]*) return 1;; esac
          [ "$(id -u "$n_" 2>/dev/null)" = "$u_" ] || return 1
          if setpriv --help 2>&1 | grep -q -e --init-groups; then set -- setpriv --reuid="$u_" --regid="$g_" --init-groups "$@"
          elif command -v runuser >/dev/null 2>&1; then set -- runuser -u "$n_" -- "$@"
          else set -- su -s /bin/sh "$n_" -c 'exec "$@"' sh "$@"; fi
          $T env -i HOME="${h_:-/}" PATH="$PATH" TERM="${TERM:-xterm-256color}" COLORTERM=truecolor LANG="${LANG:-C.UTF-8}" "$@"
        }
        T=; timeout -s KILL 5 true 2>/dev/null && T="timeout -s KILL 5"
    """.trimIndent()

    /**
     * Put before every command, it makes `tmux` mean the one at [place]. Checked every time: a folder can be gone by
     * now. `T` limits the time of every call, as the login user's own process: what runs as somebody else can be stopped
     * by him. Whoever opens a terminal has to empty it. A tmux client hands its output over to the server, and that one
     * can hold it open for ever; so it only gets a pipe that ends with a `cat` of ours.
     */
    fun prelude(place: TmuxPlace): String {
        val socket = shellQuote(place.socket)
        val who = if (place.user == null) "[ \"\$(id -u)\" = ${place.uid} ]" else "[ \"\$(id -u)\" = 0 ] && [ ${place.uid} != 0 ]"
        return "$HELPERS\n{ $who && safe $socket ${place.uid}; } || { printf '%s\\n' ${shellQuote("${place.socket}: $GONE")}; exit 1; }\n" +
            "tmux() {\n" +
            "if [ -z \"\$T\" ]; then as ${place.uid} tmux -S $socket \"\$@\"; return; fi\n" +
            "{ r_=\$( { { as ${place.uid} tmux -S $socket \"\$@\" 3>&- 4>&-; echo \$? >&3; } | \$T cat >&4 3>&-; } 3>&1 ); } 4>&1\n" +
            "return \"\${r_:-1}\"\n}"
    }

    /** Reads only. The part another user could slow down comes last: what was said until then counts. */
    fun script(): String = "${Tmux.ENV}\n$HELPERS\n" + $$"""
        [ -z "$T" ] || T="timeout -s KILL 3"
        uid=$(id -u); ns=$(readlink /proc/self/ns/mnt 2>/dev/null)
        say() { printf '%s' "$1"; shift; for x_; do printf '\t%s' "$x_"; done; printf '\n'; }
        plain() { case $1 in ''|*[[:cntrl:]]*) return 1;; esac; }
        # A program with the rights of its caller only: a setuid one runs with an environment and a name of somebody else's choice.
        mine() {
          [ "$(sed -n 's/^Uid:[^0-9]*//p' "/proc/$1/status" 2>/dev/null | tr '\t' ' ')" = "$uid $uid $uid $uid" ] && [ "$(readlink "/proc/$1/ns/mnt" 2>/dev/null)" = "$ns" ]
        }
        listens() { [ ! -r /proc/net/unix ] || awk -v s="$1" '$4 == "00010000" && $8 == s { f = 1 } END { exit !f }' /proc/net/unix; }
        holds() {
          for i_ in $(awk -v s="$2" '$4 == "00010000" && $8 == s { print $7 }' /proc/net/unix 2>/dev/null); do
            ls -l "/proc/$1/fd" 2>/dev/null | grep -qF "socket:[$i_]" && return 0
          done
          return 1
        }
        show() {
          listens "$1" && safe "$1" "$2" || return 0
          say at "$1" "$2" "$3"
          as "$2" tmux -S "$1" -u list-sessions -F "$$FORMAT" </dev/null 2>/dev/null | $T head -c 60000 | sed 's/^/=/'
          printf '\n'
        }
        say me "$(id -un)" "$uid"; say now "$(date +%s)"
        d=$($T tmux display-message -p '#{socket_path}' 2>/dev/null)
        [ -n "$d" ] || d=$($T tmux list-sessions 2>&1 | sed -n 's/^no server running on //p; s/^error connecting to \(.*\) (.*/\1/p' | head -n 1)
        [ -n "$d" ] || d=${TMUX_TMPDIR:-/tmp}/tmux-$uid/default
        plain "$d" && say usual "$d"
        # All of them in one reading: somebody else may have thousands of processes to be waded through.
        own=$(grep -s '^Uid:' /proc/[0-9]*/status | awk -v u="$uid" '$2 == u && $3 == u && $4 == u && $5 == u { split($1, a, "/"); print a[3] }')
        for p in $own; do
          p=/proc/$p
          { read -r c < "$p/comm"; } 2>/dev/null || continue
          case $c in claude|codex) ;; *) continue;; esac
          mine "${p#/proc/}" || continue
          tr '\0' '\n' < "$p/environ" 2>/dev/null | grep -q '^TMUX=' && continue
          set -- $(sed 's/.*) //' "$p/stat" 2>/dev/null); [ "${5:-0}" != 0 ] || continue
          w=$(readlink "$p/cwd" 2>/dev/null); plain "$w" && say outside "$c" "$w"
        done | head -n 20
        ls -t "$HOME"/.claude/projects/*/*.jsonl 2>/dev/null | grep -v '/agent-[^/]*$' | head -n 40 | while read -r f; do
          w=$(head -c 200000 "$f" | grep -o '"cwd":"/[^"\\]*"' | head -n 1 | cut -d'"' -f4)
          plain "$w" && [ -d "$w" ] && say talk "$(stat -c %Y -- "$f")" "$w"
        done | awk -F'\t' '!seen[$3]++' | head -n 5
        {
          printf '%s\n' "$d"
          for f in "${TMUX_TMPDIR:-/tmp}/tmux-$uid"/* "/tmp/tmux-$uid"/*; do [ -S "$f" ] && printf '%s\n' "$f"; done | head -n 20
          for p in $own; do printf '/proc/%s/environ\n' "$p"; done | xargs grep -ls 'TMUX=/' 2>/dev/null | while read -r f; do
            p=${f#/proc/}; p=${p%/environ}; mine "$p" || continue
            v=$(tr '\0' '\n' < "$f" 2>/dev/null | sed -n 's/^TMUX=//p' | head -n 1)
            v=${v%,*}; q=${v##*,}; s=${v%,*}
            case $q in ''|*[!0-9]*) continue;; esac
            plain "$s" && printf '%s %s\n' "$s" "$q"
          done | sort -u | while read -r s q; do
            case $(readlink "/proc/$q/exe" 2>/dev/null) in */tmux*) ;; *) continue;; esac
            mine "$q" && holds "$q" "$s" && printf '%s\n' "$s"
          done | head -n 20
        } 2>/dev/null | grep -E '^/[A-Za-z0-9_./@:+-]+$' | awk '!seen[$0]++' | while read -r s; do show "$s" "$uid" ''; done
        if [ "$uid" = 0 ]; then
          # Only folders that belong to the user in their name; anybody can make thousands of others.
          # Users from the list come first, so that folders of numbers nobody has cannot use up the places.
          printf '%s\n' /tmp/tmux-[1-9]* | grep -E '^/tmp/tmux-[1-9][0-9]{0,9}$' | xargs stat -c '%u %n' 2>/dev/null |
            awk '$2 == "/tmp/tmux-" $1 { print $1 }' | { { getent passwd 2>/dev/null || cat /etc/passwd; } | cut -d: -f3 | sed 's/^/known /'; cat; } |
            awk '$1 == "known" { k[$2] = 1; next } k[$1] { print; next } { rest[++n] = $1 } END { for (i = 1; i <= n && i <= 50; i++) print rest[i] }' | while read -r u; do
            n=$(person "$u" | cut -d: -f1); plain "$n" || continue
            awk -v d="/tmp/tmux-$u/" '$4 == "00010000" && index($8, d) == 1 { print $8 }' /proc/net/unix 2>/dev/null |
              grep -E '^/[A-Za-z0-9_./@:+-]+$' | sort -u | while read -r s; do [ -S "$s" ] && printf '%s\n' "$s"; done | head -n 5 | while read -r s; do show "$s" "$u" "$n"; done
          done
        else
          awk '$4 == "00010000" && $8 ~ /^\/tmp\/tmux-[0-9]+\/[^\/]+$/ { split($8, a, "/"); print substr(a[3], 6) }' /proc/net/unix 2>/dev/null | sort -u | head -n 20 | while read -r u; do
            [ "$u" = "$uid" ] && continue
            n=$(person "$u" | cut -d: -f1); plain "$n" && say locked "$n"
          done
        fi
        exit 0
    """.trimIndent()

    /** As the app always asks, and since when the server runs. */
    private const val FORMAT = Tmux.SESSION_FORMAT + "\t#{start_time}"

    /** [sessions] reads the answer of the tmux at a place. */
    fun parse(output: String, sessions: (TmuxPlace?, List<String>, Long) -> List<TmuxSession>): Look? {
        var user: String? = null
        var me = -1
        var usual = ""
        var now = 0L
        val places = LinkedHashMap<TmuxPlace?, MutableList<String>>()
        val locked = LinkedHashSet<String>()
        val outside = LinkedHashSet<Outside>()
        val talks = mutableListOf<Talk>()
        var current: MutableList<String>? = null
        // Not lines(): that also breaks at a carriage return, which a tmux may put into its answer.
        for (line in output.split('\n')) {
            if (line.startsWith("=")) {
                current?.add(line.drop(1))
                continue
            }
            val f = line.split('\t')
            when (f[0]) {
                "me" -> if (user == null && f.size == 3) { user = f[1]; me = f[2].toIntOrNull() ?: -1 }
                "now" -> now = f.getOrNull(1)?.toLongOrNull() ?: 0
                "usual" -> usual = f.getOrNull(1).orEmpty()
                "at" -> {
                    val uid = f.getOrNull(2)?.toIntOrNull()?.takeIf { f.size == 4 && it >= 0 }
                    current = when {
                        uid == null -> null
                        uid == me -> places.getOrPut(if (f[1] == usual) null else TmuxPlace(f[1], uid, null)) { mutableListOf() }
                        me == 0 && f[3].isNotEmpty() -> places.getOrPut(TmuxPlace(f[1], uid, f[3])) { mutableListOf() }
                        else -> null
                    }
                }
                "locked" -> f.getOrNull(1)?.takeIf { it.isNotBlank() }?.let(locked::add)
                "outside" -> if (f.size == 3) outside += Outside(f[1], f[2])
                "talk" -> if (f.size == 3) talks += Talk(f[2], f[1].toLongOrNull() ?: 0)
            }
        }
        val found = places.mapNotNull { (place, lines) ->
            val own = sessions(place, lines, now)
            if (own.isEmpty()) null else Found(place, own, lines.firstNotNullOfOrNull { it.split('\t').getOrNull(7)?.toLongOrNull() })
        }
        return user?.let { Look(it, usual, now, found, locked.toList(), outside.toList(), talks) }
    }
}
