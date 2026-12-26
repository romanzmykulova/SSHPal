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
data class Request(val name: String, val text: String) {
    /** The agent's own first comment; its claim, not a fact. */
    val why: String get() = text.lines().firstOrNull { it.startsWith("#") && !it.startsWith("#!") }?.trimStart('#', ' ').orEmpty().take(300)

    /** Something in it would not show, or show as something else: such a script is not offered to run. */
    val hides: Boolean get() = text.any { c -> (c != '\n' && c != '\t' && c.isISOControl()) || Character.getType(c) in HIDDEN } || text.any { it == '\uFFFD' }

    companion object {
        private val HIDDEN = setOf(Character.FORMAT.toInt(), Character.SURROGATE.toInt(), Character.PRIVATE_USE.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt())
        private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,60}\\.sh")
        private const val BIGGEST = 16_000

        /** Scripts without an answer yet. Reads only. */
        fun list() = $$"""
            for f in "$HOME"/for-admin/*.sh; do
              [ -f "$f" ] && [ ! -L "$f" ] && [ "$(wc -c < "$f")" -le $$BIGGEST ] || continue
              r=${f%.sh}.result; [ -e "$r" ] && [ -z "$(find "$f" -newer "$r" 2>/dev/null)" ] && continue
              printf 'request\t%s\t%s\n' "$(printf %s "${f##*/}" | base64 | tr -d '\n')" "$(base64 < "$f" | tr -d '\n')"
            done | head -n 5
        """.trimIndent()

        fun read(output: String): List<Request> = output.lines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 3 || f[0] != "request") return@mapNotNull null
            fun open(s: String) = runCatching { String(Base64.getDecoder().decode(s), Charsets.UTF_8) }.getOrNull()
            Request(open(f[1])?.takeIf(NAME::matches) ?: return@mapNotNull null, open(f[2])?.trimEnd('\n')?.takeIf { it.isNotBlank() } ?: return@mapNotNull null)
        }

        /** Typed into the administrator's terminal: everything shows there and is kept for the agent. */
        fun line(text: String, sudo: Boolean): String {
            val file = "~/${Setup.FOLDER}/${Setup.fileOf(text)}"
            return "{ ${if (sudo) "sudo " else ""}bash $file; echo \"$ENDED \$?\"; } 2>&1 | tee $file.log"
        }

        fun ask(text: String) = "tail -c 20000 \"\$HOME/${Setup.FOLDER}/${Setup.fileOf(text)}.log\" 2>/dev/null; :"

        /** Exit code and what was printed, once it ended. */
        fun result(log: String): Pair<Int, String>? {
            val last = log.trimEnd().lines().last()
            val exit = last.takeIf { it.startsWith("$ENDED ") }?.substringAfter("$ENDED ")?.toIntOrNull() ?: return null
            return exit to log.trimEnd().removeSuffix(last).trimEnd()
        }

        /** For the agent, beside its script. */
        fun answer(request: Request, answer: String): String {
            val coded = Base64.getEncoder().encodeToString((answer.trimEnd() + "\n").toByteArray())
            return "printf %s $coded | base64 -d > \"\$HOME/for-admin/${request.name.removeSuffix(".sh")}.result\" && echo answered"
        }

        private const val ENDED = "vpsbuddy:exit"
    }
}

/** One request on its way: agreed to by the person, running in the administrator's terminal. */
data class Errand(val agentsServer: Long, val request: Request, val exit: Int? = null)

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
        val admin = setups.administratorOf(serverId) ?: return null
        if (request.hides) return null
        connections.open(admin)
        val state = withTimeoutOrNull(45_000) { connections.get(admin).state.first { it.hasLink || it is ConnState.Failed || it is ConnState.AskSecret } }
        if (state?.hasLink != true) return null
        val connection = connections.get(admin)
        if ("brought" !in connection.exec(Setup.bring(request.text))?.output.orEmpty().lines()) return null
        val root = connection.exec("id -u")?.output?.trim() == "0"
        // An earlier run of the same script must not answer for this one.
        connection.exec("rm -f \"\$HOME/${Setup.FOLDER}/${Setup.fileOf(request.text)}.log\"")
        connection.newWindow("", Request.line(request.text, sudo = !root), run = true)
        prefs.edit { putString("errand:$admin", "$serverId\t${request.name}\t${request.text}") }
        errandAt(admin).value = Errand(serverId, request)
        return admin
    }

    suspend fun refuse(serverId: Long, request: Request) {
        connections.get(serverId).exec(Request.answer(request, "The person said no. Nothing was run."))
        look(serverId)
    }

    /** Asks whether the errand ended, and then tells the agent. */
    suspend fun check(adminId: Long) {
        val errand = errandAt(adminId).value?.takeIf { it.exit == null } ?: return
        val (exit, printed) = Request.result(connections.get(adminId).exec(Request.ask(errand.request.text))?.output ?: return) ?: return
        connections.open(errand.agentsServer)
        val agents = connections.get(errand.agentsServer)
        withTimeoutOrNull(20_000) { agents.state.first { it.hasLink || it is ConnState.Failed } }
        agents.exec(Request.answer(errand.request, "It ran as administrator and ended with exit code $exit.\n\n$printed"))
        prefs.edit { remove("errand:$adminId") }
        errandAt(adminId).value = errand.copy(exit = exit)
    }

    fun done(adminId: Long) {
        prefs.edit { remove("errand:$adminId") }
        errandAt(adminId).value = null
    }
}
