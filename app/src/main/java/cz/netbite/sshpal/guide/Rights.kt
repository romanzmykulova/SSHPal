package cz.netbite.sshpal.guide

/**
 * Whether the agent's own user may do everything on the server, like the administrator. The person decides, and can take
 * it back. The right itself is a file of sudo's; the mark in the agent's home folder only tells the agent.
 */
object Rights {
    private const val MARK = "${Setup.FOLDER}/all-rights"

    /** Answered by the agent's user, who could have put the mark there himself; sudo is not asked for nothing, it reports that. */
    const val ASK = "[ -e \"\$HOME/$MARK\" ] && sudo -n true 2>/dev/null && echo all || echo asks"

    /** @param user checked against the mark of the users this app makes before anything is changed */
    fun script(user: String, all: Boolean): String {
        require(ServerLook.NAME.matches(user)) { "not a user name" }
        val head = if (all) "Lets the user $user do everything on this server, like the administrator." else "Takes the administrator's rights back from the user $user."
        val done = if (all) "From now on \$u may do everything on this server." else "\$u is an ordinary user again. What it changed while it was allowed to stays as it is."
        return "#!/bin/sh\n# $head\n" + $$"""
            no() { echo "$1"; exit 1; }
            u=$$user
            [ "$(getent passwd "$u" | cut -d: -f5 | cut -d, -f1)" = '$${ServerLook.MARK}' ] || no "The user $u is not the agent's."
        """.trimIndent() + "\n" + (if (all) GIVE else TAKE) + "\necho \"$done\""
    }

    private val AS_AGENT = $$"""
        f=/etc/sudoers.d/vpsbuddy-$u
        cd /
        as_agent() { runuser -u "$u" -- env -i HOME="$(getent passwd "$u" | cut -d: -f6)" PATH=/usr/local/bin:/usr/bin:/bin "$@"; }
    """.trimIndent()

    /** Expects the user in `u` and a `no` that says why and stops. */
    val GIVE = AS_AGENT + "\n" + $$"""
        command -v sudo >/dev/null 2>&1 || DEBIAN_FRONTEND=noninteractive apt-get -o DPkg::Lock::Timeout=600 install -y sudo || no "The program sudo could not be installed."
        # A mistake in such a file could lock everybody out of sudo, so it is checked before it goes there.
        t=$(mktemp) && echo "$u ALL=(ALL:ALL) NOPASSWD: ALL" > "$t" && visudo -c -f "$t" >/dev/null && install -m 440 "$t" "$f"; r=$?; rm -f "$t"
        [ $r = 0 ] || no "The right could not be written down."
        as_agent sudo -n true || { rm -f "$f"; no "This server does not let $u become administrator."; }
        as_agent sh -c 'umask 077; mkdir -p "$HOME/$${Setup.FOLDER}" && : > "$HOME/$$MARK"'
    """.trimIndent()

    private val TAKE = AS_AGENT + "\n" + $$"""
        rm -f "$f"; [ ! -e "$f" ] || no "The right could not be taken back."
        as_agent sh -c 'rm -f "$HOME/$$MARK"'
        if as_agent sudo -n true 2>/dev/null; then no "$u still may do everything, by another rule than this app's. This shows it: sudo -l -U $u"; fi
        g=$(id -nG "$u" | tr ' ' '\n' | grep -xE 'root|sudo|wheel|admin|docker|lxd|incus-admin|disk' | tr '\n' ' ')
        [ -z "$g" ] || no "$u can still become administrator, as a member of: $g"
    """.trimIndent()
}
