package cz.netbite.sshpal.monitor

import cz.netbite.sshpal.term.shellQuote

enum class Level { Fine, Info, Unknown, Warn, Bad }

data class Disk(val mount: String, val totalKb: Long, val usedKb: Long, val percent: Int)
data class Proc(val pid: Int, val user: String, val cpu: Double, val memKb: Long, val seconds: Long, val command: String)
data class ServiceState(val unit: String, val active: String, val sub: String) {
    val ok: Boolean get() = active == "active" || active == "activating" || active == "reloading"
}

/** What a process used just now, in percent of the whole machine; `ps` only knows the average of its whole life. */
data class Busy(val pid: Int, val percent: Double, val name: String)

/** Who keeps memory on the disk. */
data class Swapped(val name: String, val kb: Long)

/** MariaDB or MySQL. The counters are null when this user may not ask the database. */
data class Database(
    val residentKb: Long,
    val swapKb: Long,
    val unit: String,
    val running: Int? = null,
    val connections: Int? = null,
    val maxConnections: Int? = null,
    val longestSeconds: Int? = null,
    val cacheHitPercent: Double? = null,
)

/** Why a machine is slow although its processor looks idle. */
data class Pressure(
    /** Share of the last minute in which some work waited for this; null on kernels that do not tell. */
    val cpu: Double?, val io: Double?, val memory: Double?,
    /** Jiffies since boot spent waiting for disks, and taken by the host of a virtual machine. */
    val waitTicks: Long, val stealTicks: Long,
    /** Pages read back from swap since boot. */
    val swapInPages: Long,
    /** Processes stuck waiting for a disk right now. */
    val stuck: Int,
    val swapped: List<Swapped>,
    val ioWaitPercent: Int? = null, val stealPercent: Int? = null, val swapInKbPerSecond: Long? = null,
)

/** One reading of a Linux machine. */
data class Machine(
    val hostname: String,
    val load: Triple<Double, Double, Double>,
    val cores: Int,
    /** Jiffies since boot: busy and total. A percentage needs two readings. */
    val cpuTicks: Pair<Long, Long>,
    val memTotalKb: Long,
    val memAvailableKb: Long,
    val swapTotalKb: Long,
    val swapFreeKb: Long,
    val uptimeSeconds: Long,
    val disks: List<Disk>,
    /** Null when the machine has no systemd. */
    val failedUnits: List<String>?,
    val services: List<ServiceState>,
    val processes: List<Proc>,
    val claudes: List<Proc>,
    val cpuPercent: Int? = null,
    val pressure: Pressure = Pressure(null, null, null, 0, 0, 0, 0, emptyList()),
    val database: Database? = null,
    /** Busiest first. */
    val busy: List<Busy> = emptyList(),
    /** The server hides the processes of others from this user. */
    val ownOnly: Boolean = false,
    val network: List<Flow> = emptyList(),
    val diskActivity: List<Flow> = emptyList(),
    val sensors: List<Sensor> = emptyList(),
    /** The server's own clock since its start, in finer steps than [uptimeSeconds]. */
    val clock: Double = 0.0,
) {
    val memPercent: Int get() = percent(memTotalKb - memAvailableKb, memTotalKb)
    val swapPercent: Int get() = percent(swapTotalKb - swapFreeKb, swapTotalKb)
    val loadPercent: Int get() = (load.first / cores * 100).toInt()

    val loadLevel: Level get() = level(load.second / cores, 1.5, 3.0)
    val memLevel: Level get() = level(memPercent.toDouble(), 90.0, 96.0)

    companion object {
        fun percent(part: Long, whole: Long): Int = if (whole <= 0) 0 else (part * 100 / whole).toInt()

        fun level(value: Double, warn: Double, bad: Double): Level = when {
            value >= bad -> Level.Bad
            value >= warn -> Level.Warn
            else -> Level.Fine
        }

        /** Some work waited for memory or a disk in this share of the last minute. */
        fun memoryPressureLevel(p: Double?): Level = level(p ?: 0.0, 10.0, 30.0)
        fun ioPressureLevel(p: Double?): Level = level(p ?: 0.0, 25.0, 60.0)
        fun stealLevel(p: Int?): Level = level((p ?: 0).toDouble(), 10.0, 25.0)
        fun swapInLevel(kb: Long?): Level = level((kb ?: 0).toDouble(), 1024.0, 10_240.0)
        fun databaseSwapLevel(kb: Long): Level = level(kb.toDouble(), 262_144.0, 1_048_576.0)
        fun longQueryLevel(s: Int?): Level = level((s ?: 0).toDouble(), 30.0, 300.0)

        fun diskLevel(d: Disk): Level = level(d.percent.toDouble(), 85.0, 95.0)

        /** Reads only /proc and lists; nothing is installed or changed on the server. */
        fun script(services: List<String>): String = buildString {
            append("export LC_ALL=C\n")
            append("[ -r /proc/stat ] || { echo '## unsupported'; uname -s; exit 0; }\n")
            append("echo '## host'; uname -n; [ -r /proc/1/stat ] || echo '## own'\n")
            append("echo '## load'; cat /proc/loadavg; grep -c '^processor' /proc/cpuinfo\n")
            append("echo '## stat'; head -n 1 /proc/stat\n")
            append("echo '## mem'; grep -E '^(MemTotal|MemAvailable|SwapTotal|SwapFree):' /proc/meminfo\n")
            append("echo '## uptime'; cat /proc/uptime\n")
            append(Flows.SCRIPT)
            append("echo '## disk'; df -P -k -x tmpfs -x devtmpfs -x squashfs -x overlay -x efivarfs 2>/dev/null | tail -n +2\n")
            append("if command -v systemctl >/dev/null 2>&1; then\n")
            append("echo '## failed'; systemctl list-units --failed --plain --no-legend --no-pager 2>/dev/null | awk '{print \$1}'\n")
            append("echo '## services'\n")
            services.forEach {
                append("systemctl show -p ActiveState -p SubState --value -- ${shellQuote(it)} 2>/dev/null | tr '\\n' ' '; echo ${shellQuote(it)}\n")
            }
            append("fi\n")
            append("echo '## pressure'; for k in cpu io memory; do echo \"\$k \$(sed -n 's/^some.* avg60=\\([0-9.]*\\).*/\\1/p' /proc/pressure/\$k 2>/dev/null)\"; done\n")
            append("grep -E '^pswpin ' /proc/vmstat\n")
            append("echo '## swapped'; cat /proc/[0-9]*/status 2>/dev/null | awk '/^Name:/ { n = \$2 } /^VmSwap:/ { s[n] += \$2 } END { for (n in s) if (s[n] > 10240) print s[n], n }' | sort -rn | head -n 6\n")
            append("db=\$(pgrep -xo 'mariadbd|mysqld' 2>/dev/null)\n")
            append("if [ -n \"\$db\" ]; then echo '## db'; awk '/^VmRSS:/ { print \"rss\", \$2 } /^VmSwap:/ { print \"swap\", \$2 }' /proc/\$db/status\n")
            append("sed -n 's|.*/\\([^/]*\\)\\.service\$|unit \\1|p' /proc/\$db/cgroup | head -n 1\n")
            append("sql=\$(command -v mariadb || command -v mysql); [ -n \"\$sql\" ] && timeout 3 \"\$sql\" -N -B -e \"SHOW GLOBAL STATUS WHERE Variable_name IN ('Threads_running','Threads_connected','Innodb_buffer_pool_reads','Innodb_buffer_pool_read_requests'); SHOW GLOBAL VARIABLES LIKE 'max_connections'; SELECT 'longest', COALESCE(MAX(TIME),0) FROM information_schema.PROCESSLIST WHERE COMMAND = 'Query'\" 2>/dev/null\n")
            append("fi\n")
            append(BUSY)
            append("all=\$(ps -eo state=,pid=,user=,pcpu=,rss=,etimes=,args= 2>/dev/null | cut -c1-204); each() { printf '%s\\n' \"\$all\" | sed 's/^[^ ]* *//'; }\n")
            append("echo '## pressure'; echo \"stuck \$(printf '%s\\n' \"\$all\" | grep -c '^D')\"\n")
            append("echo '## top'; each | awk -v top=\"\$(echo \"\$busy\" | head -n 8 | awk '{ printf \" %s\", \$2 }') \" 'index(top, \" \" \$1 \" \")'\n")
            append("echo '## topmem'; each | sort -k4,4rn | head -n 5\n")
            append("echo '## claude'; each | ")
            append("awk '{ n = split(\$6, p, \"/\"); if (p[n] == \"claude\" || (p[n] == \"node\" && \$7 ~ /claude/)) print }' | head -n 40\n")
        }

        /** Two looks at every process, a second apart. The name in brackets may hold spaces and brackets of its own. */
        private val BUSY = """
            snap() { cut -d' ' -f1 /proc/uptime; cat /proc/[0-9]*/stat 2>/dev/null; }
            busy=${'$'}({ snap; echo =; sleep 1; snap; } | awk -v hz="${'$'}(getconf CLK_TCK 2>/dev/null || echo 100)" '
            /^=${'$'}/ { late = 1; clock = 0; next }
            !clock { t[late + 0] = ${'$'}1; clock = 1; next }
            { rest = ${'$'}0; sub(/^.*\) /, "", rest); i = index(${'$'}0, "("); n = substr(${'$'}0, i + 1, length(${'$'}0) - length(rest) - i - 2)
              split(rest, f, " "); c = f[12] + f[13]
              if (!late) was[${'$'}1] = c; else if (c > was[${'$'}1]) { used[${'$'}1] = c - was[${'$'}1]; name[${'$'}1] = n } }
            END { s = t[1] - t[0]; if (s > 0) for (p in used) printf "%.1f %s %s\n", used[p] * 100 / hz / s, p, name[p] }' | sort -rn | head -n 40)
            echo '## busy'; echo "${'$'}busy"
        """.trimIndent() + "\n"

        fun parse(output: String): Machine? {
            val parts = LinkedHashMap<String, MutableList<String>>()
            var current: MutableList<String>? = null
            for (line in output.lines()) {
                if (line.startsWith("## ")) current = parts.getOrPut(line.drop(3).trim()) { mutableListOf() }
                else if (line.isNotBlank()) current?.add(line.trim())
            }
            val loads = parts["load"]?.firstOrNull()?.split(' ')?.mapNotNull { it.toDoubleOrNull() } ?: return null
            if (loads.size < 3) return null
            val mem = parts["mem"].orEmpty().associate { l ->
                l.substringBefore(':') to (l.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0)
            }
            val ticks = parts["stat"]?.firstOrNull()?.split(Regex("\\s+"))?.drop(1)?.mapNotNull { it.toLongOrNull() }.orEmpty()
            // user nice system idle iowait irq softirq steal; guest time is already inside user
            val total = ticks.take(8).sum()
            val idle = (ticks.getOrNull(3) ?: 0) + (ticks.getOrNull(4) ?: 0)
            val cores = (parts["load"]?.getOrNull(1)?.toIntOrNull() ?: 1).coerceAtLeast(1)
            val busy = parts["busy"].orEmpty().mapNotNull { l ->
                val f = l.split(' ', limit = 3)
                if (f.size < 3) null else Busy(f[1].toIntOrNull() ?: return@mapNotNull null, (f[0].toDoubleOrNull() ?: 0.0) / cores, f[2])
            }
            val now = busy.associate { it.pid to it.percent }
            fun processes(part: String) = parts[part].orEmpty().mapNotNull(::parseProc).map { if (parts["busy"] == null) it else it.copy(cpu = now[it.pid] ?: 0.0) }
            return Machine(
                hostname = parts["host"]?.firstOrNull().orEmpty(),
                load = Triple(loads[0], loads[1], loads[2]),
                cores = cores,
                cpuTicks = (total - idle) to total,
                memTotalKb = mem["MemTotal"] ?: 0,
                memAvailableKb = mem["MemAvailable"] ?: 0,
                swapTotalKb = mem["SwapTotal"] ?: 0,
                swapFreeKb = mem["SwapFree"] ?: 0,
                uptimeSeconds = parts["uptime"]?.firstOrNull()?.substringBefore('.')?.toLongOrNull() ?: 0,
                disks = parts["disk"].orEmpty().mapNotNull(::parseDisk).distinctBy { it.mount },
                failedUnits = parts["failed"],
                services = parts["services"].orEmpty().mapNotNull { l ->
                    val f = l.split(Regex("\\s+"))
                    if (f.size < 3) null else ServiceState(f.last(), f[0], f[1])
                },
                processes = (processes("top") + processes("topmem")).distinctBy { it.pid },
                claudes = processes("claude"),
                busy = busy,
                ownOnly = "own" in parts,
                pressure = parsePressure(parts, ticks),
                database = parts["db"]?.let(::parseDatabase),
                network = Flows.network(parts["net"].orEmpty()),
                diskActivity = Flows.disks(parts["io"].orEmpty()),
                sensors = Flows.sensors(parts["heat"].orEmpty()),
                clock = parts["uptime"]?.firstOrNull()?.substringBefore(' ')?.toDoubleOrNull() ?: 0.0,
            )
        }

        private fun values(lines: List<String>) = lines.associate { l ->
            l.split(Regex("\\s+"), 2).let { it[0] to it.getOrElse(1) { "" } }
        }

        private fun parsePressure(parts: Map<String, List<String>>, ticks: List<Long>): Pressure {
            val v = values(parts["pressure"].orEmpty())
            return Pressure(
                v["cpu"]?.toDoubleOrNull(), v["io"]?.toDoubleOrNull(), v["memory"]?.toDoubleOrNull(),
                ticks.getOrElse(4) { 0 }, ticks.getOrElse(7) { 0 }, v["pswpin"]?.toLongOrNull() ?: 0, v["stuck"]?.toIntOrNull() ?: 0,
                parts["swapped"].orEmpty().mapNotNull { l -> l.substringBefore(' ').toLongOrNull()?.let { Swapped(l.substringAfter(' '), it) } },
            )
        }

        private fun parseDatabase(lines: List<String>): Database {
            val v = values(lines)
            val asked = v["Innodb_buffer_pool_read_requests"]?.toDoubleOrNull()
            val missed = v["Innodb_buffer_pool_reads"]?.toDoubleOrNull()
            return Database(
                v["rss"]?.toLongOrNull() ?: 0, v["swap"]?.toLongOrNull() ?: 0, v["unit"] ?: "mariadb",
                v["Threads_running"]?.toIntOrNull(), v["Threads_connected"]?.toIntOrNull(), v["max_connections"]?.toIntOrNull(), v["longest"]?.toIntOrNull(),
                if (asked != null && missed != null && asked > 0) (1 - missed / asked) * 100 else null,
            )
        }

        /** What only two readings can tell. */
        fun compare(before: Machine, after: Machine, seconds: Double): Machine {
            val total = after.cpuTicks.second - before.cpuTicks.second
            if (total <= 0 || seconds <= 0) return after
            fun share(a: Long, b: Long) = ((b - a) * 100 / total).toInt().coerceIn(0, 100)
            val p = after.pressure
            val apart = after.clock - before.clock
            return after.copy(
                network = Flows.rates(before.network, after.network, apart),
                diskActivity = Flows.rates(before.diskActivity, after.diskActivity, apart),
                sensors = after.sensors.map { s -> s.copy(before = before.sensors.firstOrNull { it.name == s.name }?.celsius) },
                cpuPercent = cpuPercent(before.cpuTicks, after.cpuTicks),
                pressure = p.copy(
                    ioWaitPercent = share(before.pressure.waitTicks, p.waitTicks), stealPercent = share(before.pressure.stealTicks, p.stealTicks),
                    swapInKbPerSecond = ((p.swapInPages - before.pressure.swapInPages) * 4 / seconds).toLong().coerceAtLeast(0),
                ),
            )
        }

        private fun parseDisk(line: String): Disk? {
            val f = line.split(Regex("\\s+"), 6)
            if (f.size < 6 || !f[0].startsWith("/") && !f[0].contains(':')) return null
            return Disk(f[5], f[1].toLongOrNull() ?: 0, f[2].toLongOrNull() ?: 0, f[4].trimEnd('%').toIntOrNull() ?: 0)
        }

        private fun parseProc(line: String): Proc? {
            val f = line.split(Regex("\\s+"), 6)
            if (f.size < 6) return null
            return Proc(
                f[0].toIntOrNull() ?: return null, f[1], f[2].toDoubleOrNull() ?: 0.0,
                f[3].toLongOrNull() ?: 0, f[4].toLongOrNull() ?: 0, f[5],
            )
        }

        /** Share of processor time between two readings. */
        fun cpuPercent(before: Pair<Long, Long>, after: Pair<Long, Long>): Int? {
            val total = after.second - before.second
            return if (total <= 0) null else ((after.first - before.first) * 100 / total).toInt().coerceIn(0, 100)
        }
    }
}
