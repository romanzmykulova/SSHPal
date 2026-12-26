package cz.netbite.sshpal.guide

/** How the user who signed in becomes administrator. */
enum class Admin { Root, Sudo, None }

/** What there is on a server before anything is changed. */
data class ServerLook(
    val user: String,
    val home: String,
    val admin: Admin,
    /** As the system calls itself, for example "Ubuntu 24.04.3 LTS". */
    val system: String,
    /** Debian, Ubuntu and what is built from them. */
    val apt: Boolean,
    val musl: Boolean,
    val processor: String,
    val memoryKb: Long?,
    val freeKb: Long?,
    val tmux: Boolean,
    val curl: Boolean,
    val sessions: Int,
    val agents: Set<Agent>,
    /** The agent's user made here before, by its mark; else a name nobody has. */
    val ownUser: String,
    val ownUserThere: Boolean,
) {
    val memoryGb: Double? get() = memoryKb?.let { it / 1024.0 / 1024.0 }
    val fresh: Boolean get() = sessions == 0 && agents.isEmpty()

    enum class Hindrance { Alpine, Processor }

    /** What makes an agent impossible here, by the word of its maker. */
    fun hindrance(agent: Agent): Hindrance? = when {
        processor !in PROCESSORS -> Hindrance.Processor
        musl && !agent.musl -> Hindrance.Alpine
        else -> null
    }

    /** Providers sell "4 GB" and the system sees a little less. */
    fun small(agent: Agent): Boolean = agent.memoryGb != null && memoryGb != null && memoryGb!! < agent.memoryGb * 0.9

    /** The app installs only where this was tried: with apt, and with somebody who may use it when something is missing. */
    val canSetUp: Boolean get() = apt && (admin != Admin.None || (tmux && curl))

    companion object {
        /** In the description of the user the app makes, so that nobody else's account is ever taken for it. */
        const val MARK = "VPSBuddy agent"
        private val PROCESSORS = setOf("x86_64", "amd64", "aarch64", "arm64")
        private val NAME = Regex("[a-z_][a-z0-9_-]{0,30}")

        /** Reads only. No `sudo -n`: on some servers the attempt alone sends the administrator a mail. */
        fun script(): String = $$"""
            PATH="$PATH:/usr/local/bin:/usr/sbin:/sbin"; t=$(printf '\t')
            say() { printf '%s\t%s\n' "$1" "$2" | tr -d '\r' | head -n 1; }
            say user "$(id -un)"; say home "$HOME"
            if [ "$(id -u)" = 0 ]; then say admin root
            elif command -v sudo >/dev/null 2>&1 && id -nG | tr ' ' '\n' | grep -qxE 'sudo|wheel|admin'; then say admin sudo; fi
            say system "$(sed -n 's/^PRETTY_NAME=//p' /etc/os-release 2>/dev/null | tr -d '"')"
            command -v apt-get >/dev/null 2>&1 && [ -e /etc/debian_version ] && say apt yes
            for f in /lib/ld-musl-*; do [ -e "$f" ] && say musl yes; done
            say processor "$(uname -m)"
            say memory "$(awk '$1 == "MemTotal:" { print $2 }' /proc/meminfo 2>/dev/null)"
            say free "$(df -Pk "$HOME" 2>/dev/null | awk 'NR == 2 { print $4 }')"
            command -v curl >/dev/null 2>&1 && say curl yes
            command -v tmux >/dev/null 2>&1 && { say tmux yes; say sessions "$(tmux list-sessions 2>/dev/null | wc -l | tr -d ' ')"; }
            for a in claude codex agy grok; do
              for f in "$(command -v "$a" 2>/dev/null)" "$HOME/.local/bin/$a" "$HOME/.$a/bin/$a"; do [ -n "$f" ] && [ -x "$f" ] && { say agent "$a"; break; }; done
            done
            mine=$({ getent passwd 2>/dev/null || cat /etc/passwd; } | awk -F: '$5 ~ /^$$MARK(,|$)/ && $3 >= 1000 { print $1; exit }')
            if [ -n "$mine" ]; then say mine "$mine"; else
              for n in buddy buddy2 buddy3 buddy4 buddy5 buddy6 buddy7 buddy8 buddy9; do
                id "$n" >/dev/null 2>&1 || grep -q "^$n:" /etc/group || [ -e "/home/$n" ] || { say name "$n"; break; }
              done
            fi
            exit 0
        """.trimIndent()

        fun read(output: String): ServerLook? {
            val f = output.lines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to AuthorizedKeys.words(it[1]).take(120) } }
            fun one(name: String) = f.firstOrNull { it.first == name }?.second?.takeIf { it.isNotEmpty() }
            val user = one("user") ?: return null
            val mine = one("mine")?.takeIf(NAME::matches)
            return ServerLook(
                user, one("home").orEmpty(), when (one("admin")) { "root" -> Admin.Root; "sudo" -> Admin.Sudo; else -> Admin.None },
                one("system") ?: "Linux", one("apt") != null, one("musl") != null, one("processor").orEmpty(), one("memory")?.toLongOrNull(), one("free")?.toLongOrNull(),
                one("tmux") != null, one("curl") != null, one("sessions")?.toIntOrNull() ?: 0,
                f.filter { it.first == "agent" }.mapNotNull { (_, p) -> Agent.entries.firstOrNull { it.program == p } }.toSet(),
                mine ?: one("name")?.takeIf(NAME::matches) ?: "buddy", mine != null,
            )
        }
    }
}
