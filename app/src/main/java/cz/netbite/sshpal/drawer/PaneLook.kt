package cz.netbite.sshpal.drawer

import cz.netbite.sshpal.term.Elsewhere
import cz.netbite.sshpal.term.Tmux
import cz.netbite.sshpal.term.TmuxPlace

/** One pane of the open window. [began] is when its tmux started: ids mean nothing in another one. */
data class PaneText(val id: String, val window: String, val width: Int, val program: String, val began: Long, val folder: String, val text: String)

/** [home] is where `~` leads in a shell there; file transfer may begin elsewhere. */
data class PanesSeen(val now: Long, val uid: Int, val home: String, /** Null when nothing changed. */ val panes: List<PaneText>?, val sum: String)

/** Where a pane is now. */
data class PaneNow(val id: String, val window: String, val active: Boolean, val program: String, val began: Long)

/** Reads what the panes of one window show. Changes nothing. */
object PaneLook {
    private val ID = Regex("[@%][0-9]{1,9}")
    private const val NOW = "#{pane_id}\t#{window_id}\t#{pane_active}\t#{start_time}\t#{pane_width}\t#{pane_current_command}\t#{pane_current_path}"

    private fun begin(place: TmuxPlace?) = Tmux.ENV + (place?.let { "\n" + Elsewhere.prelude(it) } ?: "") + "\n"

    /** @param sum from the last reading: the text travels only when it is another one */
    fun script(place: TmuxPlace?, window: String, sum: String, nonce: String): String {
        require(ID.matches(window))
        return begin(place) + $$"""
            mark() { printf '\n\001$$nonce:%s\n' "$1"; }
            all=$(tmux list-panes -t '$$window' -F '#{pane_id} #{pane_active}#{window_zoomed_flag}' </dev/null 2>/dev/null | head -n 12 | while read -r p a; do
              [ "$a" = 01 ] && continue
              mark pane; tmux -u display-message -p -t "$p" '$$NOW' </dev/null
              mark text; tmux -u capture-pane -p -e -J -t "$p" </dev/null | head -c 120000
            done)
            s=$(printf %s "$all" | cksum | tr -cd '0-9 ' | tr ' ' -)
            mark head; echo "$(date +%s) $(id -u) $s"
            mark home; printf '%s\n' "$HOME"
            [ "$s" = '$${sum.filter { it.isDigit() || it == '-' }}' ] || printf '%s\n' "$all"
            mark end
        """.trimIndent()
    }

    fun parse(output: String, nonce: String): PanesSeen? {
        val parts = output.split("\n\u0001$nonce:").drop(1).map { it.substringBefore('\n') to it.substringAfter('\n', "") }
        if (parts.lastOrNull()?.first != "end") return null
        val head = parts.firstOrNull { it.first == "head" }?.second?.trim()?.split(' ') ?: return null
        val now = head.getOrNull(0)?.toLongOrNull() ?: return null
        val uid = head.getOrNull(1)?.toIntOrNull() ?: return null
        val home = parts.firstOrNull { it.first == "home" }?.second?.trimEnd('\n')?.takeIf { it.startsWith("/") } ?: return null
        val panes = parts.zipWithNext().filter { it.first.first == "pane" && it.second.first == "text" }.mapNotNull { (about, text) ->
            val f = about.second.removeSuffix("\n").split('\t', limit = 7)
            if (f.size < 7 || !ID.matches(f[0]) || !ID.matches(f[1])) null
            else PaneText(f[0], f[1], f[4].toIntOrNull() ?: 80, f[5], f[3].toLongOrNull() ?: 0, f[6], text.second)
        }
        return PanesSeen(now, uid, home, panes.takeIf { parts.any { p -> p.first == "pane" } }, head.getOrNull(2).orEmpty())
    }

    fun where(place: TmuxPlace?, pane: String): String {
        require(ID.matches(pane))
        return begin(place) + "tmux -u display-message -p -t '$pane' '$NOW'"
    }

    fun parseWhere(output: String, pane: String): PaneNow? = output.split('\n').firstNotNullOfOrNull { line ->
        val f = line.split('\t', limit = 7)
        if (f.size == 7 && f[0] == pane && ID.matches(f[1])) PaneNow(f[0], f[1], f[2] == "1", f[5], f[3].toLongOrNull() ?: 0) else null
    }
}
