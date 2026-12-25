package cz.netbite.sshpal.monitor

import cz.netbite.sshpal.term.shellQuote
import org.json.JSONArray
import java.time.OffsetDateTime

enum class Health { None, Starting, Good, Bad }

data class Container(
    /** docker or podman: the program that knows it. */
    val engine: String,
    val id: String,
    val name: String,
    val image: String,
    val ports: String,
    /** running, exited, restarting, paused, created, dead. */
    val state: String,
    val health: Health,
    val project: String,
    /** Seconds in this state; null when unknown. */
    val seconds: Long?,
    val exitCode: Int,
    val outOfMemory: Boolean,
    val restarts: Int,
) {
    val running: Boolean get() = state == "running" || state == "restarting" || state == "paused"

    /** Three restarts, the last one within ten minutes: an old count of something long repaired is no news. */
    val loops: Boolean get() = restarts >= 3 && (state == "restarting" || state == "running" && seconds != null && seconds < 600)

    val level: Level get() = when {
        loops || health == Health.Bad && state == "running" || state == "dead" -> Level.Bad
        else -> Level.Fine
    }

    /** [action] is a whole command of the engine, such as "restart". */
    fun command(action: String): String = "$engine $action ${if (name.isNotEmpty() && name.all { it.isLetterOrDigit() || it in "_.-" }) name else shellQuote(name)}"
}

enum class Refusal { NotAllowed, NotRunning, NoAnswer }

/** What the server said about its containers. */
data class Containers(
    val all: List<Container>,
    val refused: Map<String, Refusal> = emptyMap(),
    val engines: List<String> = emptyList(),
    val cores: Int = 1,
)

/** Percent of the machine's processors, and bytes. [limit] is all memory of the machine when the container has none of its own. */
data class Usage(val cpu: Double, val memory: Double, val limit: Double?)

/** One look at what all containers used. */
data class UsageSample(override val time: Long, override val at: Long, val names: Map<String, String>, val used: Map<String, Usage>) : Moment {
    fun busiest(): List<Pair<String, Double>> = used.map { (id, u) -> names[id].orEmpty() to u.cpu }.sortedByDescending { it.second }.take(3)
    fun largest(): List<Pair<String, Double>> = used.map { (id, u) -> names[id].orEmpty() to u.memory }.sortedByDescending { it.second }.take(3)
}

object ContainerReader {
    private const val T = "timeout \$limit"

    /** Homes of the programs outside the plain PATH, and old systems without a `timeout` that takes seconds first. */
    private const val BEGIN = "export LC_ALL=C; PATH=\$PATH:/usr/local/bin:/snap/bin; limit=10\n" +
        "timeout 1 true 2>/dev/null || timeout() { shift; \"\$@\"; }\n"

    /**
     * Prints a line for each engine that is there. `docker` may be podman under another name.
     * Podman makes its folders the first time a user runs it, so without them it is not asked at all.
     */
    private const val ENGINES = "engines() { d=\$(command -v docker) && ! { readlink -f \"\$d\"; head -c 300 \"\$d\" | tr -d '\\000'; } 2>/dev/null | grep -q podman && echo docker\n" +
        "command -v podman >/dev/null 2>&1 && { [ -d \"\${XDG_DATA_HOME:-\$HOME/.local/share}/containers/storage\" ] || { [ \"\$(id -u)\" = 0 ] && [ -d /var/lib/containers/storage ]; }; } && echo podman; }\n"

    /** Every value as JSON, so that no name can pass for two. */
    val STATES = BEGIN + ENGINES + """
        echo '## now'; date +%s; grep -c '^processor' /proc/cpuinfo
        for e in ${'$'}(engines); do echo "## ${'$'}e"
        out=${'$'}($T "${'$'}e" ps -a --no-trunc --format '[{{json .ID}},{{json .Names}},{{json .Image}},{{json .Status}},{{json .Ports}}]' 2>&1) || { printf 'error %s\n' "${'$'}(printf '%s\n' "${'$'}out" | tail -n 3 | tr '\n' ' ' | cut -c1-400)"; continue; }
        printf '%s\n' "${'$'}out" | grep '^\["' | sed 's/^/ps /'
        ids=${'$'}(printf '%s\n' "${'$'}out" | sed -n 's/^\["\([0-9a-f]\{12,64\}\)".*/\1/p')
        [ -n "${'$'}ids" ] && $T "${'$'}e" inspect --type container --format '[{{json .Id}},{{json .State.Status}},{{json .State.StartedAt}},{{json .State.FinishedAt}},{{json .State.ExitCode}},{{json .State.OOMKilled}},{{json .RestartCount}},{{json (index .Config.Labels "com.docker.compose.project")}}]' ${'$'}ids 2>/dev/null | sed 's/^/is /'
        done
    """.trimIndent() + "\n"

    /** Takes about two seconds and more with many containers: the engine measures each of them twice. */
    val USAGE = BEGIN + ENGINES + """
        limit=20; for e in ${'$'}(engines); do $T "${'$'}e" stats --no-stream --format '[{{json .ID}},{{json .CPUPerc}},{{json .MemUsage}}]' 2>/dev/null; done
    """.trimIndent() + "\n"

    fun log(c: Container): String = BEGIN + "$T ${c.engine} logs --tail 20 ${shellQuote(c.id)} 2>&1 | tail -c 12000\n"

    private val escapes = Regex("\u001b(\\[[0-9;?]*[ -/]*[@-~]|\\][^\u0007\u001b]*(\u0007|\u001b\\\\)?|.)")

    fun cleanLog(text: String): String = text.replace(escapes, "").replace("\r\n", "\n").substringAfterLastCr().filter { it == '\n' || it == '\t' || !it.isISOControl() }.trimEnd()

    /** Of a line drawn over again and again only its last state. */
    private fun String.substringAfterLastCr() = split('\n').joinToString("\n") { it.trimEnd('\r').substringAfterLast('\r') }

    private fun json(line: String): JSONArray? = runCatching { JSONArray(line) }.getOrNull()

    /** The server may write anything into a name: a line break or a direction mark would break the row it stands in. */
    private fun plain(s: String) = s.filter { !it.isISOControl() && it.category != CharCategory.FORMAT }.trim()

    fun parse(output: String): Containers? {
        val parts = LinkedHashMap<String, MutableList<String>>()
        var current: MutableList<String>? = null
        for (line in output.lines()) if (line.startsWith("## ")) current = parts.getOrPut(line.drop(3)) { mutableListOf() } else current?.add(line)
        val now = parts["now"]?.firstOrNull()?.toLongOrNull() ?: return null
        val cores = parts["now"]?.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val refused = LinkedHashMap<String, Refusal>()
        val all = (parts - "now").flatMap { (engine, lines) ->
            lines.firstOrNull { it.startsWith("error ") }?.let { refused[engine] = refusal(it) }
            val details = lines.filter { it.startsWith("is ") }.mapNotNull { json(it.drop(3)) }.associateBy { it.optString(0) }
            lines.filter { it.startsWith("ps ") }.mapNotNull { json(it.drop(3)) }.map { ps -> container(engine, ps, details[ps.optString(0)], now) }
        }.distinctBy { it.id }
        return Containers(all.sortedBy { it.name.lowercase() }, refused, (parts - "now").keys.toList(), cores)
    }

    private fun refusal(error: String): Refusal = when {
        error.contains("permission denied", ignoreCase = true) -> Refusal.NotAllowed
        error.contains("cannot connect", ignoreCase = true) || error.contains("failed to connect", ignoreCase = true) -> Refusal.NotRunning
        else -> Refusal.NoAnswer
    }

    private fun container(engine: String, ps: JSONArray, more: JSONArray?, now: Long): Container {
        val status = ps.optString(3)
        // Without the details, as when it was removed in between, the words of the list have to do.
        val state = more?.optString(1)?.lowercase() ?: when {
            status.startsWith("Up") -> if ("(Paused)" in status) "paused" else "running"
            status.startsWith("Restarting") -> "restarting"
            status.startsWith("Created") -> "created"
            else -> "exited"
        }
        val since = more?.optString(if (state == "running" || state == "paused") 2 else 3)?.let { t -> runCatching { OffsetDateTime.parse(t).toEpochSecond() }.getOrNull() }
        return Container(
            engine, ps.optString(0), plain(ps.optString(1).removePrefix("/")), plain(ps.optString(2)), plain(ps.optString(4)),
            // Podman says stopped for what it has just ended.
            if (state == "stopped") "exited" else state,
            when {
                "unhealthy" in status -> Health.Bad
                "healthy" in status -> Health.Good
                "starting" in status -> Health.Starting
                else -> Health.None
            },
            more?.optString(7).orEmpty().let(::plain),
            // Year 1 stands for never.
            since?.takeIf { it > 0 }?.let { (now - it).coerceAtLeast(0) },
            more?.optInt(4) ?: 0, more?.optBoolean(5) ?: false, more?.optInt(6) ?: 0,
        )
    }

    /** By id, shortened as the engine prints it. */
    fun parseUsage(output: String, cores: Int): Map<String, Usage> = output.lines().mapNotNull { l ->
        val a = json(l.trim()) ?: return@mapNotNull null
        val cpu = a.optString(1).trimEnd('%').toDoubleOrNull() ?: return@mapNotNull null
        val (used, limit) = a.optString(2).split('/').map(::bytes).let { it.getOrNull(0) to it.getOrNull(1) }
        a.optString(0).take(12) to Usage(cpu / cores, used ?: return@mapNotNull null, limit?.takeIf { it > 0 })
    }.toMap()

    /** "2.352MiB" of Docker and "2.4MB" of Podman, which counts by thousands. */
    fun bytes(text: String): Double? {
        val m = Regex("([0-9.]+)\\s*([kKMGTP]?)(i?)B").matchEntire(text.trim()) ?: return null
        val step = if (m.groupValues[3].isEmpty()) 1000.0 else 1024.0
        val power = "KMGTP".indexOf(m.groupValues[2].uppercase()).takeIf { m.groupValues[2].isNotEmpty() }?.plus(1) ?: 0
        return m.groupValues[1].toDoubleOrNull()?.let { v -> (0 until power).fold(v) { a, _ -> a * step } }
    }
}

val Container.short: String get() = id.take(12)
