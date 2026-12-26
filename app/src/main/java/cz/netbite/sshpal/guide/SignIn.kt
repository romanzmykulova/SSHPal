package cz.netbite.sshpal.guide

import java.net.URI
import java.net.URLDecoder

/** What an agent printed for the person who signs in: the maker's page and, with some, a code to enter there. */
data class SignIn(
    val page: String?, val code: String?,
    /** It first asks in which way, and only the person knows which account he has. */
    val choose: Boolean = false,
) {
    companion object {
        private val ADDRESS = Regex("https://[!-~&&[^\"'<>`\\\\^{|}]]+")
        private val REST = Regex("\\s{0,4}[A-Za-z0-9%&=_.~/?#+:-]+\\s*")
        private val CODE = Regex("(?<![A-Za-z0-9/=_-])[A-Z0-9]{4,5}-[A-Z0-9]{4,6}(?![A-Za-z0-9_-])")

        private val WAYS = Regex("(?i)\\b(choose|select)\\b.*\\bsign-?in method\\b")

        /** Printed by the setup script right before; older text of the window does not count. */
        fun heading(agent: Agent) = "== Signing in to ${agent.label}"

        /** @param screen the window's text with wrapped lines joined, [width] cells wide; written by the server, so nothing in it is believed */
        fun read(agent: Agent, screen: String, width: Int): SignIn {
            if (heading(agent) !in screen) return SignIn(null, null)
            val lines = screen.substringAfterLast(heading(agent)).lines()
            val pages = lines.flatMapIndexed { i, line ->
                ADDRESS.findAll(line).map { found ->
                    var whole = found.value
                    // A program that breaks lines itself leaves the rest of a long address below.
                    var at = i
                    var here = line
                    while (whole.length > 30 && here.trimEnd().length in width - 4..width && (at > i || found.range.last == line.trimEnd().lastIndex)) {
                        val next = lines.getOrNull(at + 1)?.takeIf { REST.matches(it) } ?: break
                        whole += next.trim()
                        here = next
                        at++
                    }
                    whole.trimEnd('.', ',', ')', ';', ':')
                }.toList()
            }
            val code = if (agent.codeComesBack) null else lines.map { ADDRESS.replace(it, " ") }.flatMap { l -> CODE.findAll(l).map { it.value } }.lastOrNull()
            val page = pages.lastOrNull { isMakers(agent, it) }
            return SignIn(page, code, choose = page == null && lines.any(WAYS::containsMatchIn))
        }

        /** Only the maker's own sign-in pages: a server could print any address, also one that looks alike. */
        fun isMakers(agent: Agent, address: String): Boolean {
            if (address.length > 4000 || address.any { it !in '!'..'~' }) return false
            val uri = runCatching { URI(address) }.getOrNull() ?: return false
            if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in setOf(-1, 443)) return false
            val host = uri.host?.lowercase() ?: return false
            if (agent.pages.none { (h, path) -> host == h && uri.rawPath.orEmpty().ifEmpty { "/" }.startsWith(path) }) return false
            // Google signs in to programs of everybody: the answer has to go to the maker's page, not to somebody else's.
            if (host == "accounts.google.com") return uri.rawPath.startsWith("/o/oauth2/") && returnsTo(uri) == "antigravity.google"
            // This one goes on to an address it is given: only to its own page that signs a terminal in.
            return host != "cursor.com" || given(uri)?.startsWith("/loginDeepControl?") == true
        }

        private fun given(uri: URI): String? = uri.rawQuery?.split('&')?.filter { it.startsWith("redirect_uri=") }?.singleOrNull()
            ?.let { runCatching { URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrNull() }

        private fun returnsTo(uri: URI): String? = given(uri)?.let { runCatching { URI(it) }.getOrNull() }?.takeIf { it.scheme == "https" && it.rawUserInfo == null }?.host?.lowercase()

        /** What the page gave to copy: one word without breaks, and not the page's own address. */
        fun codeFrom(clipboard: String?): String? =
            clipboard?.trim()?.takeIf { t -> t.length in 6..4000 && t.all { it in '!'..'~' } && !t.startsWith("http", true) }
    }
}
