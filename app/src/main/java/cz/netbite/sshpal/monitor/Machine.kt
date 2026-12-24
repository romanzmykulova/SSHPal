package cz.netbite.sshpal.monitor

import cz.netbite.sshpal.term.shellQuote

enum class Level { Fine, Info, Unknown, Warn, Bad }

data class Disk(val mount: String, val totalKb: Long, val usedKb: Long, val percent: Int)
data class Proc(val pid: Int, val user: String, val cpu: Double, val memKb: Long, val seconds: Long, val command: String)
data class ServiceState(val unit: String, val active: String, val sub: String) {
    val ok: Boolean get() = active == "active" || active == "activating" || active == "reloading"
}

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

        fun diskLevel(d: Disk): Level = level(d.percent.toDouble(), 85.0, 95.0)

        /** Reads only /proc and lists; nothing is installed or changed on the server. */
        fun script(services: List<String>): String = buildString {
            append("export LC_ALL=C\n")
            append("[ -r /proc/stat ] || { echo '## unsupported'; uname -s; exit 0; }\n")
            append("echo '## host'; uname -n\n")
            append("echo '## load'; cat /proc/loadavg; grep -c '^processor' /proc/cpuinfo\n")
            append("echo '## stat'; head -n 1 /proc/stat\n")
            append("echo '## mem'; grep -E '^(MemTotal|MemAvailable|SwapTotal|SwapFree):' /proc/meminfo\n")
            append("echo '## uptime'; cat /proc/uptime\n")
            append("echo '## disk'; df -P -k -x tmpfs -x devtmpfs -x squashfs -x overlay -x efivarfs 2>/dev/null | tail -n +2\n")
            append("if command -v systemctl >/dev/null 2>&1; then\n")
            append("echo '## failed'; systemctl list-units --failed --plain --no-legend --no-pager 2>/dev/null | awk '{print \$1}'\n")
            append("echo '## services'\n")
            services.forEach {
                append("systemctl show -p ActiveState -p SubState --value -- ${shellQuote(it)} 2>/dev/null | tr '\\n' ' '; echo ${shellQuote(it)}\n")
            }
            append("fi\n")
            append("echo '## top'; ps -eo pid=,user=,pcpu=,rss=,etimes=,args= --sort=-pcpu 2>/dev/null | head -n 8 | cut -c1-200\n")
            append("echo '## topmem'; ps -eo pid=,user=,pcpu=,rss=,etimes=,args= --sort=-rss 2>/dev/null | head -n 5 | cut -c1-200\n")
            append("echo '## claude'; ps -eo pid=,user=,pcpu=,rss=,etimes=,args= 2>/dev/null | ")
            append("awk '{ n = split(\$6, p, \"/\"); if (p[n] == \"claude\" || (p[n] == \"node\" && \$7 ~ /claude/)) print }' | cut -c1-200 | head -n 40\n")
        }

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
            return Machine(
                hostname = parts["host"]?.firstOrNull().orEmpty(),
                load = Triple(loads[0], loads[1], loads[2]),
                cores = (parts["load"]?.getOrNull(1)?.toIntOrNull() ?: 1).coerceAtLeast(1),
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
                processes = (parts["top"].orEmpty() + parts["topmem"].orEmpty()).mapNotNull(::parseProc).distinctBy { it.pid },
                claudes = parts["claude"].orEmpty().mapNotNull(::parseProc),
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
