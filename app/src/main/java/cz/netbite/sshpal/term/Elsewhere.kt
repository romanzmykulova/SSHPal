package cz.netbite.sshpal.term

/**
 * A tmux server that a plain `tmux` of the login user does not reach: another socket of the same user, or another
 * user's tmux when the login user is root. [user] is set only for the latter.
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
 * Finds every tmux of the server. Whoever connects to a tmux does what its server says, up to running a command. So:
 * a tmux of another user is only ever touched as that user, never as root, and a socket counts only when every folder
 * above it belongs to its owner or to root, so that nobody else can put another one in its place.
 */
object Elsewhere {
    private const val SAFE_PATH = "^/[A-Za-z0-9_./@:+-]+$"
    private const val GONE = "this tmux is gone"

    /** `safe socket uid` and `as uid name command…`; the latter hands over the terminal and nothing of root's environment. */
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
        as() {
          u_=$1; n_=$2; shift 2
          if [ "$u_" = "$(id -u)" ]; then command "$@"; return; fi
          h_=$({ getent passwd "$u_" 2>/dev/null || awk -F: -v u="$u_" '$3==u' /etc/passwd; } | head -n 1 | cut -d: -f6)
          if setpriv --help 2>&1 | grep -q -e --init-groups; then set -- setpriv --reuid="$u_" --regid="$(id -g "$n_")" --init-groups "$@"
          elif command -v runuser >/dev/null 2>&1; then set -- runuser -u "$n_" -- "$@"
          else set -- su -s /bin/sh "$n_" -c 'exec "$@"' sh "$@"; fi
          env -i HOME="${h_:-/}" PATH="$PATH" TERM="${TERM:-xterm-256color}" COLORTERM=truecolor LANG="${LANG:-C.UTF-8}" "$@"
        }
    """.trimIndent()

    /** Put before every command, it makes `tmux` mean the one at [place]. Checked every time: a folder can be gone by now. */
    fun prelude(place: TmuxPlace): String {
        val socket = shellQuote(place.socket)
        val rootOnly = if (place.user == null) "" else "[ \"\$(id -u)\" = 0 ] && "
        return HELPERS + "\n" + rootOnly + "safe $socket ${place.uid} || { echo ${shellQuote("${place.socket}: $GONE")}; exit 1; }\n" +
            "tmux() { as ${place.uid} ${shellQuote(place.user.orEmpty())} tmux -S $socket \"\$@\"; }"
    }

    /** Reads only. What a tmux answers is marked line by line, so that none can pretend to be another one. */
    fun script(): String = "${Tmux.ENV}\n$HELPERS\n" + $$"""
        t=$(printf '\t')
        uid=$(id -u); echo "me$t$(id -un)"; echo "now$t$(date +%s)"
        T=; timeout 3 true 2>/dev/null && T="timeout 3"
        d=$($T tmux display-message -p '#{socket_path}' 2>/dev/null)
        [ -n "$d" ] || d=$($T tmux list-sessions 2>&1 | sed -n 's/^no server running on //p; s/^error connecting to \(.*\) (.*/\1/p' | head -n 1)
        [ -n "$d" ] || d=${TMUX_TMPDIR:-/tmp}/tmux-$uid/default
        echo "usual$t$d"
        {
          echo "$d"
          awk '$4 == "00010000" && $8 ~ /\/tmux-[0-9]+\/[^\/]+$/ { print $8 }' /proc/net/unix
          cat /proc/[0-9]*/environ | tr '\0' '\n' | sed -n 's/^TMUX=\(\/.*\),[0-9]*,[0-9]*$/\1/p'
          for f in "${TMUX_TMPDIR:-/tmp}"/tmux-*/* /tmp/tmux-*/*; do echo "$f"; done
        } 2>/dev/null | grep -E '$$SAFE_PATH' | grep -v '/\.\.*/' | sort -u | head -n 60 | while read -r s; do
          o=$(stat -c '%u %U' -- "$s" 2>/dev/null); u=${o%% *}; n=${o#* }
          if [ -z "$o" ] || { [ "$u" != "$uid" ] && [ "$uid" != 0 ]; }; then
            [ "$uid" = 0 ] && continue
            u=${s%/*}; u=${u##*/tmux-}; case $u in ''|*[!0-9]*|"$uid") continue;; esac
            grep -qF " $s" /proc/net/unix 2>/dev/null && echo "locked$t$({ getent passwd "$u" 2>/dev/null || awk -F: -v u="$u" '$3==u' /etc/passwd; } | head -n 1 | cut -d: -f1)"
            continue
          fi
          safe "$s" "$u" || continue
          [ "$u" = "$uid" ] || [ "$n" != UNKNOWN ] || continue
          echo "at$t$s$t$u$t$n"
          (as "$u" "$n" $T tmux -S "$s" -u list-sessions -F "$$FORMAT") </dev/null 2>/dev/null | head -n 200 | sed 's/^/=/'
        done
        for p in /proc/[0-9]*; do
          { read -r c < "$p/comm"; } 2>/dev/null || continue
          case $c in claude|codex) ;; *) continue;; esac
          [ "$(stat -c %u "$p" 2>/dev/null)" = "$uid" ] || continue
          tr '\0' '\n' < "$p/environ" 2>/dev/null | grep -q '^TMUX=' && continue
          set -- $(sed 's/.*) //' "$p/stat" 2>/dev/null); [ "${5:-0}" != 0 ] || continue
          echo "outside$t$c$t$(readlink "$p/cwd" | head -n 1)"
        done
        ls -t "$HOME"/.claude/projects/*/*.jsonl 2>/dev/null | grep -v '/agent-[^/]*$' | head -n 40 | while read -r f; do
          w=$(head -c 200000 "$f" | grep -o '"cwd":"/[^"\\]*"' | head -n 1 | cut -d'"' -f4)
          [ -d "$w" ] && echo "talk$t$(stat -c %Y -- "$f")$t$w"
        done | awk -F'\t' '!seen[$3]++' | head -n 5
        exit 0
    """.trimIndent()

    /** As the app always asks, and since when the server runs. */
    private const val FORMAT = Tmux.SESSION_FORMAT + "\t#{start_time}"

    fun parse(output: String, own: (TmuxState) -> List<TmuxSession>, session: (String) -> TmuxSession?): Look? {
        var user: String? = null
        var usual = ""
        var now = 0L
        val places = LinkedHashMap<TmuxPlace?, MutableList<String>>()
        val locked = LinkedHashSet<String>()
        val outside = LinkedHashSet<Outside>()
        val talks = mutableListOf<Talk>()
        var current: MutableList<String>? = null
        for (line in output.lines()) {
            if (line.startsWith("=")) {
                current?.add(line.drop(1))
                continue
            }
            val f = line.split('\t')
            when (f[0]) {
                "me" -> user = f.getOrNull(1)
                "now" -> now = f.getOrNull(1)?.toLongOrNull() ?: 0
                "usual" -> usual = f.getOrNull(1).orEmpty()
                "at" -> f.getOrNull(2)?.toIntOrNull()?.let { uid ->
                    val place = if (f[1] == usual) null else TmuxPlace(f[1], uid, f.getOrNull(3)?.takeIf { it != user })
                    current = places.getOrPut(place) { mutableListOf() }
                }
                "locked" -> f.getOrNull(1)?.takeIf { it.isNotBlank() }?.let(locked::add)
                "outside" -> if (f.size == 3) outside += Outside(f[1], f[2])
                "talk" -> if (f.size == 3) talks += Talk(f[2], f[1].toLongOrNull() ?: 0)
            }
        }
        val found = places.mapNotNull { (place, lines) ->
            val sessions = own(TmuxState(99.0, lines.mapNotNull(session), now))
            if (sessions.isEmpty()) null else Found(place, sessions, lines.firstNotNullOfOrNull { it.split('\t').getOrNull(7)?.toLongOrNull() })
        }
        return user?.let { Look(it, usual, now, found, locked.toList(), outside.toList(), talks) }
    }
}
