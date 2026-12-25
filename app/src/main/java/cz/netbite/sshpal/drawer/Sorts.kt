package cz.netbite.sshpal.drawer

import java.net.IDN
import java.net.URI

/** What a thing in the drawer is, by its name. Source code is none of these: that is in "Changes here". */
enum class Sort(vararg val endings: String) {
    Picture("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "avif"),
    Drawing("svg"),
    Page("html", "htm"),
    Text("md", "markdown"),
    Pdf("pdf"),
    Table("csv", "tsv", "xlsx", "ods"),
    Document("docx", "odt", "rtf", "pptx", "odp", "epub"),
    Media("mp4", "webm", "mov", "mp3", "wav", "ogg", "m4a"),
    Archive("zip", "tgz", "gz", "xz", "7z", "rar", "apk"),
    Link,
    Other;

    /** Agents also keep their sources and notes in such files, so that one exists and is new says little. */
    val alsoSource: Boolean get() = this == Page || this == Text || this == Table || this == Drawing

    companion object {
        private val BY_ENDING = entries.flatMap { s -> s.endings.map { it to s } }.toMap()
        val ENDINGS: String = BY_ENDING.keys.sortedByDescending { it.length }.joinToString("|")

        fun of(path: String): Sort = BY_ENDING[path.substringAfterLast('/').substringAfterLast('.', "").lowercase()] ?: Other
    }
}

/** What never lands in the drawer by itself, whoever names it. */
object Off {
    private val SYSTEM = listOf("/proc", "/sys", "/dev", "/etc", "/boot", "/run/secrets", "/var/run/secrets")
    private val FOLDERS = setOf(
        ".ssh", ".gnupg", ".aws", ".azure", ".kube", ".docker", ".gcloud", "gcloud", ".password-store", ".git", "keyrings", ".mozilla", ".config/gh", "private", "secrets", ".secrets",
    )
    private val NAMES = Regex(
        """^(\.env.*|.*\.env|id_(rsa|dsa|ecdsa|ed25519).*|g?shadow-?.*|passwd-?|\.netrc|\.pgpass|\.my\.cnf|\.git-credentials|\.htpasswd|\.npmrc|\.pypirc|wp-config.*|.*\.(pem|key|p12|pfx|jks|keystore|kdbx?|ppk|ovpn|asc|gpg))$""",
        RegexOption.IGNORE_CASE,
    )
    private val WORDS = Regex("""(secret|passw|credential|private[-_ .]?key|api[-_ .]?key|(^|[-_ .])(token|recovery|seed)s?([-_ .]|$))""", RegexOption.IGNORE_CASE)

    fun limits(given: String): Boolean {
        // On a Mac /etc and /tmp lie there.
        val path = if (given.startsWith("/private/")) given.removePrefix("/private") else given
        val steps = path.split('/').filter { it.isNotEmpty() }
        val name = steps.lastOrNull() ?: return true
        return !path.startsWith("/") || SYSTEM.any { path == it || path.startsWith("$it/") } ||
            steps.dropLast(1).any { it.lowercase() in FOLDERS || WORDS.containsMatchIn(it) } || NAMES.matches(name) || WORDS.containsMatchIn(name)
    }
}

object Links {
    private val KEYS = Regex("""(^|[?&;#/_.-])(token|access_token|id_token|key|api_?key|secret|sig|signature|password|passwd|pwd|auth|code|session|sid|jwt|state|code_challenge|x-amz-[a-z]+)=""", RegexOption.IGNORE_CASE)

    /** The address as it will be asked for, letters of other alphabets in the host spelled out; null for anything but the web. */
    fun real(address: String): String? {
        if (address.length > 2000 || address.any { it <= ' ' || it == '\\' || it.isISOControl() }) return null
        val scheme = address.substringBefore("://", "").lowercase()
        if (scheme != "http" && scheme != "https") return null
        val rest = address.substringAfter("://")
        val end = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
        val authority = rest.take(end)
        // "https://bank.example@evil.example" is evil.example.
        if ('@' in authority || authority.isEmpty()) return null
        val port = Regex(":[0-9]{1,5}$").find(authority)?.value.orEmpty()
        val host = authority.removeSuffix(port)
        val plain = if (host.startsWith("[")) host else runCatching { IDN.toASCII(host) }.getOrNull()?.lowercase() ?: return null
        val tail = buildString { rest.drop(end).forEach { c -> if (c.code < 128) append(c) else c.toString().toByteArray().forEach { append("%%%02X".format(it.toInt() and 0xff)) } } }
        val made = "$scheme://$plain$port$tail"
        return made.takeIf { runCatching { !URI(made.replace("|", "%7C").replace("^", "%5E").replace("{", "%7B").replace("}", "%7D")).host.isNullOrEmpty() }.getOrDefault(false) }
    }

    /** Addresses that let somebody in are opened from the terminal, not kept in a list. */
    fun secret(address: String) = KEYS.containsMatchIn(address)

    fun host(address: String) = address.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
}
