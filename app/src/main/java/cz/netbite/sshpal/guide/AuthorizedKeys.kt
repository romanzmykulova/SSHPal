package cz.netbite.sshpal.guide

import cz.netbite.sshpal.term.shellQuote

/** Puts a public key among those that open an account. Adds one line at most and never touches the others. */
object AuthorizedKeys {
    sealed interface Said {
        data object Added : Said
        data object There : Said

        /** Signed in, but the server lets nothing run before the password is changed. */
        data object PasswordExpired : Said
        data class Failed(val words: String) : Said
    }

    /** One line of key type, key and a name; anything else could smuggle in a second line or options. */
    private val LINE = Regex("(ssh-[a-z0-9]+|ecdsa-[a-z0-9-]+) [A-Za-z0-9+/]+=* ?[^\\p{Cntrl}]*")

    fun script(publicLine: String): String {
        val line = publicLine.trim()
        require(LINE.matches(line)) { "not a public key" }
        val key = line.split(' ')[1]
        return """
            line=${shellQuote(line)}
            key=${shellQuote(key)}
        """.trimIndent() + "\n" + $$"""
            [ -n "$HOME" ] && [ -d "$HOME" ] || { echo "$$FAILED no home folder"; exit 1; }
            d=$HOME/.ssh f=$HOME/.ssh/authorized_keys
            has() { grep -v '^[[:space:]]*#' "$f" 2>/dev/null | grep -qF -- "$key"; }
            if has; then echo "$$THERE"; exit 0; fi
            umask 077
            [ -d "$d" ] || new=1
            mkdir -p "$d" && { [ -e "$f" ] || : > "$f"; } || { echo "$$FAILED"; exit 1; }
            # Whoever else may write here could let himself in, so the server ignores such a file.
            chmod go-w "$d" "$f"
            [ -z "${new:-}" ] || ! command -v restorecon >/dev/null 2>&1 || restorecon -R "$d"
            end=
            [ ! -s "$f" ] || [ -z "$(tail -c 1 "$f")" ] || end='
            '
            printf '%s%s\n' "$end" "$line" >> "$f"
            if has; then echo "$$ADDED"; else echo "$$FAILED"; exit 1; fi
        """.trimIndent()
    }

    fun read(output: String): Said {
        val lines = output.lines()
        return when {
            lines.any { it == ADDED } -> Said.Added
            lines.any { it == THERE } -> Said.There
            expired(output) -> Said.PasswordExpired
            else -> Said.Failed(words(output.replace(FAILED, "")))
        }
    }

    /** sshd's own sentence, never translated: "Your password has expired. Password change required but no TTY available." */
    fun expired(output: String) = output.contains("password has expired", true) || output.contains("password change required", true)

    /** The server's words for a person: short and without anything that could draw on the screen. */
    fun words(output: String) = output.replace(Regex("\\p{C}+"), " ").replace(Regex(" {2,}"), " ").trim().take(300)

    private const val ADDED = "vpsbuddy:added"
    private const val THERE = "vpsbuddy:there"
    private const val FAILED = "vpsbuddy:failed"
}
