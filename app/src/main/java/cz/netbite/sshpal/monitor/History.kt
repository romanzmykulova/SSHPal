package cz.netbite.sshpal.monitor

/** A point on the time axis of a chart: wall clock and elapsed milliseconds. */
interface Moment {
    val time: Long
    val at: Long
}

/** One reading kept for the charts, with what was behind it. Times are wall clock and elapsed milliseconds. */
data class Sample(
    override val time: Long,
    override val at: Long,
    /** Shares of the whole machine; null for the first reading after a pause, which has nothing to compare with. */
    val cpu: Int?,
    val load: Double,
    val memory: Int,
    val swap: Int,
    val disks: Map<String, Int>,
    val busiest: List<Used>,
    val largest: List<Used>,
    val swapped: List<Used>,
    val network: List<Flow> = emptyList(),
    val diskActivity: List<Flow> = emptyList(),
    /** Of the hottest sensor, in °C. */
    val heat: Double? = null,
) : Moment

/** A program and its part: percent of the machine's processors, or kilobytes. */
data class Used(val name: String, val amount: Double)

object History {
    /** Readings further apart than this are two stretches of watching, not one line. */
    const val PAUSE = 30_000L

    /** Two hours of an open monitor. */
    const val KEPT = 1_200

    fun add(old: List<Sample>, m: Machine, time: Long, at: Long): List<Sample> = old.takeLast(KEPT - 1) + Sample(
        time, at, m.cpuPercent, m.load.first, m.memPercent, m.swapPercent, m.disks.associate { it.mount to it.percent },
        // Workers of one service count together.
        m.busy.groupBy { it.name }.map { (name, all) -> Used(name, all.sumOf { it.percent }) }.sortedByDescending { it.amount }.take(3),
        m.processes.sortedByDescending { it.memKb }.take(3).map { Used(programOf(it.command), it.memKb.toDouble()) },
        m.pressure.swapped.take(3).map { Used(it.name, it.kb.toDouble()) },
        m.network.filter { it.counts }, m.diskActivity, m.hottest?.celsius,
    )

    /**
     * Places on the time axis from 0 to 1. A pause takes a fixed narrow strip, or ten minutes of watching
     * would shrink to a line after a night in the pocket.
     */
    fun places(samples: List<Moment>): List<Float> {
        if (samples.size < 2) return samples.map { 1f }
        val steps = samples.zipWithNext { a, b -> b.at - a.at }
        val watched = steps.filter { it <= PAUSE }.sum().coerceAtLeast(1)
        val strip = watched * 0.04
        var x = 0.0
        val raw = listOf(0.0) + steps.map { x += if (it <= PAUSE) it.toDouble() else strip; x }
        return raw.map { (it / raw.last()).toFloat() }
    }
}

/** Without its arguments, which may hold secrets and are not kept. */
fun programOf(command: String): String = command.substringBefore(' ').trimEnd(':').substringAfterLast('/')

fun shortCommand(command: String): String {
    val program = programOf(command)
    val rest = command.substringAfter(' ', "")
    return if (rest.isEmpty()) program else "$program $rest"
}
