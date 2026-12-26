package cz.netbite.sshpal.guide

import android.content.Context
import androidx.core.content.edit
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.Connections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Base64

/** A script the agent wrote for the administrator. [text] is what the person reads and, unchanged, what runs. */
data class Request(val name: String, val text: String, /** Bytes of a script too long to be read on a phone; its [text] was left on the server. */ val tooLong: Int? = null) {
    /** The agent's own first comment; its claim, not a fact. What is cut off says so, and stands whole in the script. */
    val why: String get() = visible(text.lines().firstOrNull { it.startsWith("#") && !it.startsWith("#!") }?.trimStart('#', ' ').orEmpty()).let { if (it.length > 300) it.take(300) + "…" else it }

    /** Something in it would not show, or show as something else: such a script is shown with marks and not offered to run. */
    val hides: Boolean get() = commands(text).let { from -> text.withIndex().any { (i, c) -> deceives(c, i < from) } }

    /** All of it, with a mark such as ⟨U+202E⟩ in the place of every sign that would not show, or pass for another. */
    val shown: String get() = commands(text).let { from -> buildString { text.forEachIndexed { i, c -> if (deceives(c, i < from)) append(mark(c)) else append(c) } } }

    companion object {
        private val HIDDEN = setOf(Character.FORMAT.toInt(), Character.SURROGATE.toInt(), Character.PRIVATE_USE.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt())
        private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,60}\\.sh")
        private const val BIGGEST = 64_000

        /** Letters that draw nothing. */
        private const val EMPTY = "\u3164\u115F\u1160\uFFA0\u2800\u034F\u00A0"

        /** Letters with a mark that everybody sees, but none that looks like a plain one: ı, ĸ and ſ. */
        private val ACCENTED = ('\u00C0'..'\u017E').toSet() - setOf('\u0131', '\u0138', '\u00D7', '\u00F7')

        private fun hidden(c: Char) = (c != '\n' && c != '\t' && c.isISOControl()) || Character.getType(c) in HIDDEN || c == '\uFFFD' || c in EMPTY

        /**
         * Commands may only hold what nobody can take for something else: a letter of another alphabet can look like a
         * plain one, and one that is written from the right turns the whole line around.
         */
        private fun deceives(c: Char, comment: Boolean) = hidden(c) || !comment && c.code > 0x7e && c !in ACCENTED

        /** Where the comment at the beginning ends, which may be in any language: before it nothing can be open yet. */
        private fun commands(text: String): Int {
            var at = 0
            for (line in text.split('\n')) {
                if (line.isNotBlank() && !line.startsWith("#")) return at
                at += line.length + 1
            }
            return text.length
        }

        private fun mark(c: Char) = "⟨U+%04X⟩".format(c.code)
        fun visible(text: String) = buildString { for (c in text) if (hidden(c)) append(mark(c)) else append(c) }

        /** Scripts without an answer yet, by name. Reads only; a link is not followed. */
        fun list() = $$"""
            for f in "$HOME"/for-admin/*.sh; do
              [ -f "$f" ] && [ ! -L "$f" ] && [ -r "$f" ] || continue
              r=${f%.sh}.result; [ -e "$r" ] && [ -z "$(find "$f" -newer "$r" 2>/dev/null)" ] && continue
              n=$(wc -c < "$f"); b=$(printf %s "${f##*/}" | base64 | tr -d '\n')
              if [ "$n" -gt $$BIGGEST ]; then printf 'long\t%s\t%s\n' "$b" "$n"; else printf 'request\t%s\t%s\n' "$b" "$(base64 < "$f" | tr -d '\n')"; fi
            done | head -n 10
        """.trimIndent()

        fun read(output: String): List<Request> = output.lines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 3) return@mapNotNull null
            fun open(s: String) = runCatching { String(Base64.getDecoder().decode(s), Charsets.UTF_8) }.getOrNull()
            val name = open(f[1])?.takeIf(NAME::matches) ?: return@mapNotNull null
            if (f[0] == "long") return@mapNotNull f[2].trim().toIntOrNull()?.let { Request(name, "", tooLong = it) }
            if (f[0] != "request") return@mapNotNull null
            Request(name, open(f[2])?.trimEnd('\n')?.takeIf { it.isNotBlank() } ?: return@mapNotNull null)
        }

        /** Typed into the administrator's terminal: everything shows there and is kept for the agent. */
        fun line(text: String, sudo: Boolean): String {
            val file = "~/${Setup.FOLDER}/${Setup.fileOf(text)}"
            return "{ ${if (sudo) "sudo " else ""}bash $file; echo \$? > $file.exit; } 2>&1 | tee $file.log"
        }

        /** An earlier run of the same script must not answer for this one. */
        fun clear(text: String) = "rm -f \"\$HOME/${Setup.FOLDER}/${Setup.fileOf(text)}\".log \"\$HOME/${Setup.FOLDER}/${Setup.fileOf(text)}\".exit"

        /** What a script prints may look like anything, so how it goes is never read from there. */
        fun ask(text: String) = $$"""
            n=$${Setup.fileOf(text)}; f="$HOME/$${Setup.FOLDER}/$n"
            if [ -s "$f.exit" ]; then echo "ended $(head -c 4 "$f.exit")"
            elif [ ! -e "$f.log" ]; then echo waits
            elif command -v pgrep >/dev/null 2>&1 && ! pgrep -f "$n" >/dev/null; then echo cut
            else echo runs; fi
            tail -c 20000 "$f.log" 2>/dev/null; :
        """.trimIndent()

        /** @return null when that was no answer */
        fun read(output: String, errand: Errand): Pair<Errand, String>? {
            val word = output.substringBefore('\n').trim()
            val now = when {
                word == "waits" -> errand
                word == "runs" -> errand.copy(begun = true)
                word == "cut" -> errand.copy(begun = true, ended = true)
                word.startsWith("ended ") -> errand.copy(begun = true, ended = true, exit = word.drop(6).trim().toIntOrNull() ?: return null)
                else -> return null
            }
            return now to output.substringAfter('\n', "").trimEnd()
        }

        /** For the agent, beside its script. */
        fun answer(request: Request, answer: String): String {
            val coded = Base64.getEncoder().encodeToString((answer.trimEnd() + "\n").toByteArray())
            return "printf %s $coded | base64 -d > \"\$HOME/for-admin/${request.name.removeSuffix(".sh")}.result\" && echo answered"
        }

        /** It waits for an answer again. */
        fun unanswered(request: Request) = "rm -f \"\$HOME/for-admin/${request.name.removeSuffix(".sh")}.result\""
    }
}

/** One request on its way: agreed to by the person, running in the administrator's terminal. */
data class Errand(
    val agentsServer: Long, val request: Request,
    /** Its first line ran. */
    val begun: Boolean = false,
    val ended: Boolean = false,
    /** Null when it ended without one: stopped by hand, or the server restarted. */
    val exit: Int? = null,
    /** The agent has the result. */
    val told: Boolean = false,
) {
    /** The agent asked for it and waits for the result; otherwise the person changed what the agent may do. */
    val asked: Boolean get() = request.name.isNotEmpty()
}

/** Carries what the agent asks for to the administrator's terminal, after the person's yes, and the result back. */
class Requests(context: Context, private val connections: Connections, private val setups: Setups) {
    private val prefs = context.getSharedPreferences("setups", Context.MODE_PRIVATE)
    private val open = HashMap<Long, MutableStateFlow<List<Request>>>()
    private val errands = HashMap<Long, MutableStateFlow<Errand?>>()

    private fun openAt(id: Long) = open.getOrPut(id) { MutableStateFlow(emptyList()) }
    private fun errandAt(id: Long) = errands.getOrPut(id) {
        MutableStateFlow(prefs.getString("errand:$id", null)?.split('\t', limit = 3)?.takeIf { it.size == 3 }?.let { (server, name, text) -> server.toLongOrNull()?.let { Errand(it, Request(name, text)) } })
    }

    /** What waits at the agent's server. */
    fun waiting(serverId: Long): StateFlow<List<Request>> = openAt(serverId).asStateFlow()

    /** What runs at the administrator's. */
    fun errand(adminId: Long): StateFlow<Errand?> = errandAt(adminId).asStateFlow()

    suspend fun look(serverId: Long) {
        if (setups.administratorOf(serverId) == null) return
        openAt(serverId).value = Request.read(connections.get(serverId).exec(Request.list())?.output ?: return)
    }

    /** After the person's yes. Returns the administrator's server when it runs there; null when that one cannot be reached. */
    suspend fun agree(serverId: Long, request: Request): Long? {
        if (request.hides || request.text.isBlank()) return null
        return carry(serverId, request)
    }

    /** Whether the agent there may do everything; null when nobody answers. */
    suspend fun mayAll(serverId: Long): Boolean? {
        connections.open(serverId)
        val connection = connections.get(serverId)
        withTimeoutOrNull(45_000) { connection.state.first { it.hasLink || it is ConnState.Failed || it is ConnState.AskSecret } }
        return when (connection.exec(Rights.ASK)?.output?.trim()) { "all" -> true; "asks" -> false; else -> null }
    }

    /** The person's own change of what the agent may do. It goes the same way, and nobody waits for a result. */
    suspend fun change(serverId: Long, script: String): Long? = carry(serverId, Request("", script))

    private suspend fun carry(serverId: Long, request: Request): Long? {
        val admin = setups.administratorOf(serverId) ?: return null
        connections.open(admin)
        val state = withTimeoutOrNull(45_000) { connections.get(admin).state.first { it.hasLink || it is ConnState.Failed || it is ConnState.AskSecret } }
        if (state?.hasLink != true) return null
        val connection = connections.get(admin)
        if ("brought" !in connection.exec(Setup.bring(request.text))?.output.orEmpty().lines()) return null
        val root = connection.exec("id -u")?.output?.trim() == "0"
        connection.exec(Request.clear(request.text))
        connection.runAsMyself(Request.line(request.text, sudo = !root))
        val errand = Errand(serverId, request)
        prefs.edit { putString("errand:$admin", "$serverId\t${request.name}\t${request.text}") }
        errandAt(admin).value = errand
        // From now on it does not ask any more, whatever becomes of this phone: a second yes would run it twice.
        if (errand.asked) tell(errand, "It is running as administrator now. How it ended will stand here.")
        return admin
    }

    suspend fun refuse(serverId: Long, request: Request) {
        connections.get(serverId).exec(Request.answer(request, "The person said no. Nothing was run."))
        look(serverId)
    }

    /** Asks how the errand goes, and tells the agent when it ended; again until the agent's server has heard it. */
    suspend fun check(adminId: Long) {
        val errand = errandAt(adminId).value?.takeIf { !it.told } ?: return
        val (now, printed) = Request.read(connections.get(adminId).exec(Request.ask(errand.request.text))?.output ?: return, errand) ?: return
        if (errandAt(adminId).value != errand) return
        errandAt(adminId).value = now
        if (!now.ended) return
        val how = if (now.exit != null) "It ran as administrator and ended with exit code ${now.exit}." else "It ran as administrator and was stopped before its end. What it did until then stays."
        if (now.asked && !tell(now, "$how\n\n$printed")) return
        prefs.edit { remove("errand:$adminId") }
        if (errandAt(adminId).value == now) errandAt(adminId).value = now.copy(told = true)
    }

    private suspend fun tell(errand: Errand, answer: String): Boolean {
        connections.open(errand.agentsServer)
        val agents = connections.get(errand.agentsServer)
        withTimeoutOrNull(20_000) { agents.state.first { it.hasLink || it is ConnState.Failed || it is ConnState.AskSecret || it is ConnState.AskTrust } }
        return "answered" in agents.exec(Request.answer(errand.request, answer))?.output.orEmpty().lines()
    }

    /** The person has seen it, or waits no longer. One that never began may be asked for again. */
    suspend fun done(adminId: Long) {
        val errand = errandAt(adminId).value ?: return
        prefs.edit { remove("errand:$adminId") }
        errandAt(adminId).value = null
        if (errand.asked && !errand.begun) connections.get(errand.agentsServer).exec(Request.unanswered(errand.request))
    }
}
