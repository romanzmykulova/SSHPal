package cz.netbite.sshpal.guide

import cz.netbite.sshpal.term.shellQuote
import java.security.MessageDigest

/** One thing setup does, for the list the person says yes to. */
enum class SetupStep { Tools, User, KeepRunning, Rights, Install, Note, SignIn }

/** Why a step stopped, as the script reports it. */
enum class Stop { Packages, User, Key, Rights, Download, Installer, Memory, Missing, SignIn, Interrupted, Other }

/** How far the script is, by its own word. */
data class Progress(val step: SetupStep?, val stop: Stop?, val done: Boolean) {
    companion object {
        /** @param text the answer to [Setup.ask]; null: it has not begun */
        fun read(text: String): Progress? {
            val lines = text.trim().lines()
            val words = lines.first().split(' ').takeIf { it.size in 1..3 } ?: return null
            val step = SetupStep.entries.firstOrNull { it.name == words.getOrNull(1) }
            return when (words[0]) {
                "at" -> step?.let { Progress(it, Stop.Interrupted.takeIf { "idle" in lines.drop(1) }, false) }
                "stopped" -> Progress(step, Stop.entries.firstOrNull { it.name == words.getOrNull(2) } ?: Stop.Other, false)
                "done" -> Progress(null, null, true)
                else -> null
            }
        }
    }
}

/**
 * What setup does, as two scripts: [admin] prepares the server as its administrator and is missing when there is nothing
 * to prepare; [agent] runs as the user the agent will work as, and alone fetches anything of the maker's. What the person
 * reads on the screen is exactly what runs.
 */
data class Setup(val agent: Agent, val steps: List<SetupStep>, val user: String, val ownUser: Boolean, val admin: String?, val asAgent: String) {

    val shown: String get() = listOfNotNull(admin, asAgent).joinToString("\n\n")

    companion object {
        /** Holds the scripts and how far they are; in the home folder of whoever runs them. */
        const val FOLDER = ".vpsbuddy"

        /**
         * @param publicLine opens the agent's own user for this phone
         * @param all that user may do everything, like the administrator
         */
        fun plan(look: ServerLook, agent: Agent, ownUser: Boolean, publicLine: String?, all: Boolean = false): Setup {
            val own = ownUser && look.admin != Admin.None && publicLine != null
            val tools = !look.tmux || !look.curl
            val steps = buildList {
                if (tools) add(SetupStep.Tools)
                if (own) { add(SetupStep.User); add(SetupStep.KeepRunning) }
                if (own && all) add(SetupStep.Rights)
                add(SetupStep.Install)
                if (own) add(SetupStep.Note)
                add(SetupStep.SignIn)
            }
            return Setup(
                agent, steps, if (own) look.ownUser else look.user, own,
                if (tools || own) adminScript(tools, look.ownUser.takeIf { own }, publicLine, all) else null, agentScript(agent, note = own),
            )
        }

        /** The name carries the content: another script never takes the place of one that was read. */
        fun fileOf(script: String) = "setup-" + MessageDigest.getInstance("SHA-256").digest(script.toByteArray()).take(6).joinToString("") { "%02x".format(it) } + ".sh"

        /** Puts [script] on the server without running it. */
        fun bring(script: String): String {
            val file = fileOf(script)
            // As one quoted word: an agent wrote some of these, and no line in them may end it and run right here, unseen.
            return "umask 077; mkdir -p \"\$HOME/$FOLDER\" && printf '%s\\n' ${shellQuote(script)} > \"\$HOME/$FOLDER/$file\" && echo brought"
        }

        /** The one line typed into the terminal. */
        fun line(script: String, sudo: Boolean) = (if (sudo) "sudo " else "") + "sh ~/$FOLDER/${fileOf(script)}"

        /** Prints how far a script is, without changing anything. */
        fun ask(script: String) = fileOf(script).let { "cat \"\$HOME/$FOLDER/$it.state\" 2>/dev/null && command -v pgrep >/dev/null 2>&1 && { pgrep -f $it >/dev/null || echo idle; }; :" }

        private val HEAD = $$"""
            state=$0.state
            at() { echo "at $1" > "$state"; printf '\n== %s\n' "$2"; }
            stopped() { echo "stopped $1 $2" > "$state"; printf '\n!! %s\nThe app says what you can do.\n' "$3"; exit 1; }
        """.trimIndent()

        private fun adminScript(tools: Boolean, user: String?, publicLine: String?, all: Boolean): String = buildString {
            append("#!/bin/sh\n# Prepares this server as its administrator. Running it again does no harm.\n\n")
            append(
                $$"""
                # Works on by itself when the phone loses the connection; what it says is shown here and kept in a file.
                if [ "$1" != go ]; then
                  : > "$0.log"; chmod 600 "$0.log"
                  setsid sh "$0" go > "$0.log" 2>&1 < /dev/null &
                  tail -n +1 -f --pid=$! "$0.log"; exit
                fi
                """.trimIndent(),
            )
            append("\n").append(HEAD).append("\n")
            append(": > \"\$state\"; chmod 644 \"\$state\"\n")
            if (tools) append(
                "\n" + $$"""
                at Tools "Installing tmux, which keeps your work going when the phone is off, and curl, which downloads"
                export DEBIAN_FRONTEND=noninteractive NEEDRESTART_SUSPEND=1
                # A new server is often busy updating itself: wait for it.
                n=0
                until apt-get update; do n=$((n + 1)); [ $n -lt 10 ] || { echo "Going on with the list that is there."; break; }; sleep 15; done
                apt-get -o DPkg::Lock::Timeout=600 install -y tmux curl ca-certificates || stopped Tools Packages "The packages could not be installed."
                """.trimIndent() + "\n",
            )
            if (user != null) {
                append(
                    "\n" + $$"""
                    u=$$user
                    at User "Making the user $u for the agent"
                    has=$(getent passwd "$u" | cut -d: -f5 | cut -d, -f1)
                    if ! getent passwd "$u" >/dev/null; then
                      useradd -m -s /bin/bash -c '$${ServerLook.MARK}' -p '*' "$u" || stopped User User "The user $u could not be made."
                    elif [ "$has" != '$${ServerLook.MARK}' ]; then stopped User User "A user $u is here already and is not the agent's."; fi
                    # Everything in its folder is done as that user, never as the administrator.
                    as_user() { runuser -u "$u" -- env -i HOME="$(getent passwd "$u" | cut -d: -f6)" PATH=/usr/local/bin:/usr/bin:/bin sh -s; }
                    cd /
                    # Whatever an agent of this name was allowed before: it begins as an ordinary user.
                    rm -f "/etc/sudoers.d/vpsbuddy-$u"
                    as_user <<'MARK'
                    rm -f "$HOME/$${Rights.MARK}"
                    MARK
                    as_user <<'KEY' || stopped User Key "The key of your phone could not be added."
                    """.trimIndent() + "\n" + AuthorizedKeys.script(publicLine!!) + "\nKEY\n",
                )
                append(
                    "\n" + $$"""
                    at KeepRunning "Letting its work go on after you leave, also after a restart"
                    if command -v loginctl >/dev/null 2>&1; then loginctl enable-linger "$u" || echo "This system does not offer it. Going on."; fi
                    """.trimIndent() + "\n",
                )
                if (all) append("\nat Rights \"Letting it do everything on this server, like the administrator\"\nno() { stopped Rights Rights \"\$1\"; }\n" + Rights.GIVE + "\n")
            }
            append("\necho done > \"\$state\"\nprintf '\\nThe server is prepared.\\n'")
        }

        /** The same words for all four agents, each finds them where it looks in every project: [Agent.rules]. */
        val NOTE = """
            # About this server
            You work as a user of your own. The person you work for may never have used a terminal: explain in plain words,
            and ask before anything that costs money or cannot be undone.

            Programs, files and services of your own go into this home folder; ports from 1024 up are open to you, and
            `systemctl --user` keeps a service running.

            Some things need the administrator: installing packages, ports 80 and 443, the firewall. Whether you may do them
            yourself is the person's choice, and it can change at any time. Look whether the file `~/.vpsbuddy/all-rights`
            exists:

            - It exists: you may do everything. Use `sudo`, it asks for no password. Say what you are going to do first.
            - It does not exist: you have no such rights; do not try to get around it. Write one shell script to
              `~/for-admin/<short-name>.sh`: the first line a comment that says in one plain sentence what it does and why,
              then only the commands needed, safe to run twice, in plain English letters: the app refuses others, because
              they can look like something else. A new server has no list of packages yet: `apt-get update` comes before
              the first `apt-get install`. Tell the person that it waits there. The app shows it to them
              word by word; when they agree it runs as root, and what it printed is written to
              `~/for-admin/<short-name>.result`. Never put passwords or keys into it.

            Files made for the person to look at or keep (pictures, pages, documents, tables) go into `~/for-me`: the app
            shows them on the phone. Make either folder when it is missing, and do not mix them up: `~/for-admin` is what
            you ask for, `~/for-me` is what you deliver.
        """.trimIndent()

        private fun agentScript(a: Agent, note: Boolean): String = "#!/bin/sh\n# Installs ${a.label} for the user you see here, and starts signing in. Running it again does no harm.\n" + HEAD + "\n" + $$"""
            p=$HOME/$${a.path}

            at Install "Installing $${a.label} from $${a.maker}"
            if [ -x "$p" ]; then echo "It is here already."; else
              f=$(mktemp) || stopped Install Other "There is no room for a temporary file."
              curl -fsSL --proto '=https' --retry 3 -o "$f" $${a.installer} || stopped Install Download "$${a.maker}'s installer could not be downloaded."
              $${a.shell} "$f"; r=$?; rm -f "$f"
              [ $r != 137 ] || stopped Install Memory "The server ran out of memory."
              [ $r = 0 ] || stopped Install Installer "$${a.maker}'s installer stopped."
              [ -x "$p" ] || stopped Install Missing "The installer finished, but $${a.label} is not where it should be."
            fi

            $${if (note) NOTE_STEP else ""}
            at SignIn "Signing in to $${a.label}, with your own account"
            $${signIn(a)} || stopped SignIn SignIn "Nobody signed in."

            echo done > "$state"
            cd && exec "$p"
        """.trimIndent().replace(NOTE_STEP, noteStep(a))

        private const val NOTE_STEP = "#note"

        /** Rules somebody wrote before are never touched. */
        private fun noteStep(a: Agent) = $$"""
            at Note "Leaving $${a.label} a note about what it may do here"
            if [ -e "$HOME/$${a.rules}" ]; then echo "It has rules already; they stay as they are."
            else mkdir -p "$HOME/$${a.rules.substringBeforeLast('/')}" && cat > "$HOME/$${a.rules}" <<'NOTE' || stopped Note Other "The note could not be written."
        """.trimIndent() + "\n" + NOTE + "\nNOTE\nfi\n"

        private fun signIn(a: Agent): String {
            val check = if (a.signedIn.isNotEmpty()) "\"\$p\" ${a.signedIn} >/dev/null 2>&1" else "[ -s \"\$HOME/.${a.program}/auth.json\" ]"
            return "$check || \"\$p\" ${a.login}"
        }
    }
}
