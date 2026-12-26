package cz.netbite.sshpal.guide

/** A coding agent a person can put on a server. Names in plain text; the installers are the makers' own, unchanged. */
enum class Agent(
    val label: String,
    val maker: String,
    /** File name of the program, and where it lies under the home folder. */
    val program: String,
    val path: String,
    val installer: String,
    /** The shell the maker pipes the installer into, with switches the maker documents. */
    val shell: String,
    val login: String,
    /** Exit code 0 when somebody is signed in. */
    val signedIn: String,
    /** The maker's own minimum, null when none is stated. */
    val memoryGb: Int?,
    /** Runs where the C library is musl, as on Alpine. */
    val musl: Boolean,
    /** The person carries a code from the page to the terminal; false: from the terminal to the page. */
    val codeComesBack: Boolean,
    /** Pages of the maker where signing in begins, as host and beginning of the path. Nothing else gets a button. */
    val pages: List<Pair<String, String>>,
    /**
     * Where it reads standing instructions in every project, under the home folder. A file in the home folder itself is not
     * enough: inside a git repository Codex, Antigravity and Grok look no higher than the repository's root.
     */
    val rules: String,
) {
    Claude(
        "Claude Code", "Anthropic", "claude", ".local/bin/claude", "https://claude.ai/install.sh", "bash",
        "auth login", "auth status", 4, true, true,
        listOf("claude.com" to "/", "claude.ai" to "/", "platform.claude.com" to "/oauth/", "console.anthropic.com" to "/oauth/"),
        ".claude/rules/vpsbuddy.md",
    ),
    Codex(
        "Codex", "OpenAI", "codex", ".local/bin/codex", "https://chatgpt.com/codex/install.sh", "env CODEX_NON_INTERACTIVE=1 sh",
        "login --device-auth", "login status", 4, false, false,
        listOf("auth.openai.com" to "/", "chatgpt.com" to "/"),
        ".codex/AGENTS.md",
    ),
    Antigravity(
        "Antigravity", "Google", "agy", ".local/bin/agy", "https://antigravity.google/cli/install.sh", "bash",
        "login --no-browser", "login --status", null, false, true,
        listOf("accounts.google.com" to "/", "antigravity.google" to "/"),
        ".gemini/AGENTS.md",
    ),
    Grok(
        "Grok Build", "xAI", "grok", ".local/bin/grok", "https://x.ai/cli/unified/install.sh", "bash",
        "login --device-auth", "", null, false, false,
        // Cursor became a part of Grok Build in November 2026, and its accounts sign in on its own pages.
        listOf("cursor.com" to "/api/auth/login", "accounts.spacexsi.com" to "/", "auth.x.ai" to "/", "accounts.x.ai" to "/", "x.ai" to "/", "grok.com" to "/"),
        ".grok/rules/vpsbuddy.md",
    ),
}
