package cz.netbite.sshpal.monitor

/** What went through a network interface or a disk: received or read, and sent or written. Bytes since the start, and per second. */
data class Flow(
    val name: String,
    val inBytes: Long,
    val outBytes: Long,
    /** False for what runs on top of another one, or its bytes would count twice. */
    val counts: Boolean = true,
    /** Null until a second reading. */
    val inRate: Double? = null,
    val outRate: Double? = null,
)

/** The whole machine; null when nothing is known. */
fun List<Flow>.total(name: String = ""): Flow? = filter { it.counts }.takeIf { it.isNotEmpty() }?.let { all ->
    Flow(
        name, all.sumOf { it.inBytes }, all.sumOf { it.outBytes }, true,
        all.mapNotNull { it.inRate }.takeIf { it.isNotEmpty() }?.sum(), all.mapNotNull { it.outRate }.takeIf { it.isNotEmpty() }?.sum(),
    )
}

data class Sensor(val chip: String, val label: String, val celsius: Double, /** As the sensor itself tells it. */ val critical: Double? = null, /** The reading before. */ val before: Double? = null) {
    val name: String get() = if (label.isEmpty()) chip else "$chip $label"

    /** Mainboard chips report inputs that nothing is connected to, often near 100 °C: listed, but never the hottest and never a problem. */
    val trusted: Boolean get() = !chip.matches(Regex("(nct|it8|w83|f718|sch5).*"))

    val level: Level get() {
        // Small ARM boards such as the Raspberry Pi slow down at 85 and name no limit of use. Without any limit 102, as some processors are built to sit at 95 to 100 under load.
        val limit = if (chip == "cpu_thermal") 85.0 else critical ?: 102.0
        // Two readings in a row: one short peak is normal. Amber comes 5 °C before the limit.
        return if (!trusted) Level.Fine else Machine.level(minOf(celsius, before ?: return Level.Fine), limit - 5, limit)
    }
}

/** Traffic, disk activity and temperature, read from files only; the shell starts two small programs for all of it. */
object Flows {
    val SCRIPT = """
        up=; for d in /sys/class/net/*; do
        [ -e "${'$'}d/device" ] && [ ! -e "${'$'}d/master/device" ] || continue
        a=; b=; { read -r a < "${'$'}d/ifindex"; read -r b < "${'$'}d/iflink"; } 2>/dev/null
        [ "${'$'}a" = "${'$'}b" ] && up="${'$'}up ${'$'}{d##*/}"; done
        echo '## net'; echo "hardware${'$'}up"; r=/proc/net/route; [ -r ${'$'}r ] || r=
        awk 'FILENAME == "/proc/net/route" { if (${'$'}2 == "00000000") print "route", ${'$'}1; next }
        FNR > 2 { i = match(${'$'}0, /:[^:]*${'$'}/); n = substr(${'$'}0, 1, i - 1); sub(/^ +/, "", n); split(substr(${'$'}0, i + 1), f, " "); if (n != "lo" && n !~ /^veth/) print "if", f[1], f[9], n }' ${'$'}r /proc/net/dev 2>/dev/null
        echo '## io'; awk -v disks="${'$'}(echo /sys/block/*/device)" 'index(" " disks " ", " /sys/block/" ${'$'}3 "/device ") && ${'$'}3 !~ /^(sr|fd)/ { print ${'$'}6, ${'$'}10, ${'$'}3 }' /proc/diskstats 2>/dev/null
        echo '## heat'
        for z in /sys/class/thermal/thermal_zone*; do t=; n=; { read -r t < "${'$'}z/temp"; read -r n < "${'$'}z/type"; } 2>/dev/null; [ -n "${'$'}t" ] && echo "${'$'}t - ${'$'}n"; done
        for h in /sys/class/hwmon/hwmon*; do n=; { read -r n < "${'$'}h/name"; } 2>/dev/null
        [ "${'$'}n" = drivetemp ] && continue
        for f in "${'$'}h"/temp*_input; do t=; c=; l=; { read -r t < "${'$'}f"; read -r c < "${'$'}{f%_input}_crit"; read -r l < "${'$'}{f%_input}_label"; } 2>/dev/null
        [ -n "${'$'}t" ] && echo "${'$'}t ${'$'}{c:--} ${'$'}n|${'$'}l"; done; done
    """.trimIndent() + "\n"
    // drivetemp is left out: on some hard disks each question puts off the sleep, and nobody asked for that.

    private val virtual = Regex("(docker|br-|virbr|vmbr|cni|flannel|cali|tun|tap|wg|tailscale|ppp|bond|team|dummy|ifb|sit|vnet|podman).*")

    fun network(lines: List<String>): List<Flow> {
        val hardware = lines.firstOrNull { it.startsWith("hardware") }?.split(' ')?.drop(1)?.toSet().orEmpty()
        val route = lines.filter { it.startsWith("route ") }.map { it.drop(6) }.toSet()
        val all = lines.filter { it.startsWith("if ") }.mapNotNull { l ->
            val f = l.split(' ', limit = 4)
            if (f.size < 4) null else Flow(f[3], f[1].toLongOrNull() ?: return@mapNotNull null, f[2].toLongOrNull() ?: return@mapNotNull null)
        }.distinctBy { it.name }
        // A container has no hardware of its own; there the way out counts, or else whatever does not look stacked.
        val counted = all.map { it.name }.toSet().let { names ->
            (hardware intersect names).ifEmpty { route intersect names }.ifEmpty { names.filterNot(virtual::matches).toSet() }
        }
        return all.map { it.copy(counts = it.name in counted) }
    }

    fun disks(lines: List<String>): List<Flow> = lines.mapNotNull { l ->
        val f = l.split(' ', limit = 3)
        // The kernel counts sectors of 512 bytes here whatever the disk's own size of them.
        if (f.size < 3) null else Flow(f[2], (f[0].toLongOrNull() ?: return@mapNotNull null) * 512, (f[1].toLongOrNull() ?: return@mapNotNull null) * 512)
    }.filter { it.inBytes + it.outBytes > 0 }

    fun sensors(lines: List<String>): List<Sensor> {
        val all = lines.mapNotNull { l ->
            val f = l.split(' ', limit = 3)
            if (f.size < 3) return@mapNotNull null
            // Broken sensors say 0, -273 or 127.
            val t = f[0].toDoubleOrNull()?.div(1000)?.takeIf { it > 1 && it < 126 } ?: return@mapNotNull null
            Sensor(f[2].substringBefore('|').trim().replace('-', '_'), f[2].substringAfter('|', "").trim(), t, f[1].toDoubleOrNull()?.div(1000)?.takeIf { it in 60.0..125.0 }) to ('|' in f[2])
        }
        // The kernel offers some sensors in both places.
        val chips = all.filter { it.second }.map { it.first.chip }.toSet()
        return all.filter { (s, chip) -> chip || s.chip !in chips && !(s.chip == "x86_pkg_temp" && "coretemp" in chips) }.map { it.first }
            .groupBy { it.name }.values.flatMap { same -> same.mapIndexed { i, s -> if (i == 0) s else s.copy(label = "${s.label} ${i + 1}".trim()) } }
            .sortedByDescending { it.celsius }
    }

    /** What happened between two readings. A counter that went back was started anew. */
    fun rates(before: List<Flow>, after: List<Flow>, seconds: Double): List<Flow> {
        if (seconds <= 0) return after
        val old = before.associateBy { it.name }
        return after.map { f ->
            val was = old[f.name]?.takeIf { it.inBytes <= f.inBytes && it.outBytes <= f.outBytes } ?: return@map f
            f.copy(inRate = (f.inBytes - was.inBytes) / seconds, outRate = (f.outBytes - was.outBytes) / seconds)
        }
    }
}

/** The hottest sensor that can be believed. */
val Machine.hottest: Sensor? get() = sensors.filter { it.trusted }.maxByOrNull { it.celsius }

fun amount(bytes: Double): String {
    var v = bytes
    val units = listOf("B", "KB", "MB", "GB", "TB", "PB")
    var u = 0
    while (v >= 1000 && u < units.lastIndex) { v /= 1024; u++ }
    return (if (u == 0 || v >= 9.95) "%.0f" else "%.1f").format(v) + " " + units[u]
}
