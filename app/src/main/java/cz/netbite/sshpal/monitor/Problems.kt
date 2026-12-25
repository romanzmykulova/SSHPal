package cz.netbite.sshpal.monitor

import android.content.Context
import cz.netbite.sshpal.R
import cz.netbite.sshpal.data.CheckEntity

/** Something that needs a person. [unit] offers service actions, [check] leads to the check behind it. */
data class Problem(val level: Level, val title: String, val detail: String, val unit: String? = null, val command: String? = null, val check: Long? = null, val container: Container? = null)

/** Everything wrong on the server, worst first. */
fun problemsOf(context: Context, state: MonitorState, checks: List<CheckEntity> = emptyList()): List<Problem> = buildList {
    state.machine?.let { m ->
        if (m.loadLevel >= Level.Warn) add(
            Problem(m.loadLevel, context.getString(R.string.load), context.getString(R.string.load_detail, "%.1f".format(m.load.second), m.cores), command = "top"),
        )
        if (m.memLevel >= Level.Warn) add(
            Problem(m.memLevel, context.getString(R.string.memory), context.getString(R.string.percent_used, m.memPercent), command = "ps aux --sort=-rss | head -n 20"),
        )
        val p = m.pressure
        m.database?.let { db ->
            val swapped = Machine.databaseSwapLevel(db.swapKb)
            if (swapped >= Level.Warn) add(
                Problem(swapped, context.getString(R.string.database_in_swap), context.getString(R.string.database_in_swap_detail, size(db.swapKb)), unit = db.unit),
            )
            val slow = Machine.longQueryLevel(db.longestSeconds)
            if (slow >= Level.Warn) add(
                Problem(slow, context.getString(R.string.long_query), context.getString(R.string.long_query_detail, db.longestSeconds), command = "mariadb -e 'SHOW FULL PROCESSLIST'"),
            )
        }
        fun signal(level: Level, title: Int, detail: String, command: String) {
            if (level >= Level.Warn) add(Problem(level, context.getString(title), detail, command = command))
        }
        signal(Machine.memoryPressureLevel(p.memory), R.string.memory_pressure, context.getString(R.string.waited, p.memory ?: 0.0), "vmstat 1 10")
        signal(Machine.swapInLevel(p.swapInKbPerSecond), R.string.swapping, context.getString(R.string.swapping_detail, size(p.swapInKbPerSecond ?: 0)), "vmstat 1 10")
        signal(Machine.ioPressureLevel(p.io), R.string.disk_pressure, context.getString(R.string.waited, p.io ?: 0.0), "ps -eo state,pid,user,args | grep '^D'")
        signal(Machine.stealLevel(p.stealPercent), R.string.steal, context.getString(R.string.steal_detail, p.stealPercent ?: 0), "vmstat 1 10")
        for (d in m.disks) {
            val level = Machine.diskLevel(d)
            if (level >= Level.Warn) add(
                Problem(
                    level, context.getString(R.string.disk_name, d.mount),
                    context.getString(R.string.disk_detail, d.percent, size(d.totalKb - d.usedKb)),
                    command = "du -xh --max-depth=2 ${cz.netbite.sshpal.term.shellQuote(d.mount)} 2>/dev/null | sort -rh | head -n 30",
                ),
            )
        }
        val watched = m.services.filter { !it.ok }
        watched.forEach { add(Problem(Level.Bad, it.unit, context.getString(R.string.service_is, it.sub), unit = it.unit)) }
        m.failedUnits?.filter { f -> watched.none { sameUnit(it.unit, f) } }?.forEach {
            add(Problem(Level.Bad, it, context.getString(R.string.unit_failed), unit = it))
        }
    }
    state.machine?.sensors?.filter { it.level >= Level.Warn }?.maxByOrNull { it.celsius }?.let {
        add(Problem(it.level, context.getString(R.string.too_hot), context.getString(R.string.too_hot_detail, it.name, it.celsius), command = "top"))
    }
    state.containers?.all?.filter { it.level >= Level.Warn }?.forEach {
        val detail = when {
            it.loops -> context.getString(R.string.container_loops, it.restarts)
            it.state == "dead" -> context.getString(R.string.container_dead)
            else -> context.getString(R.string.container_unhealthy)
        }
        add(Problem(it.level, it.name, detail, container = it))
    }
    for ((id, result) in state.results) {
        val name = checks.firstOrNull { it.id == id }?.name
        for (row in result.rows) {
            if (row.level < Level.Unknown) continue
            val title = if (name == null || name == row.name) row.name else "$name · ${row.name}"
            add(Problem(row.level, title, detailText(context, row.detail), check = id))
        }
    }
}.sortedByDescending { it.level }

private fun sameUnit(a: String, b: String) = a.removeSuffix(".service") == b.removeSuffix(".service")

fun detailText(context: Context, detail: String): String = when (detail) {
    Checks.NO_ANSWER -> context.getString(R.string.no_answer)
    Checks.EMPTY -> context.getString(R.string.empty_answer)
    else -> detail
}

fun size(kb: Long): String = when {
    kb >= 1024L * 1024 * 1024 -> "%.1f TB".format(kb / 1024.0 / 1024 / 1024)
    kb >= 10L * 1024 * 1024 -> "${kb / 1024 / 1024} GB"
    kb >= 1024 * 1024 -> "%.1f GB".format(kb / 1024.0 / 1024)
    else -> "${kb / 1024} MB"
}
