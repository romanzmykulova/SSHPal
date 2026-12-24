package cz.netbite.sshpal.monitor

import android.content.Context
import cz.netbite.sshpal.R
import cz.netbite.sshpal.data.CheckEntity

/** Something that needs a person. [unit] offers service actions, [check] leads to the check behind it. */
data class Problem(val level: Level, val title: String, val detail: String, val unit: String? = null, val command: String? = null, val check: Long? = null)

/** Everything wrong on the server, worst first. */
fun problemsOf(context: Context, state: MonitorState, checks: List<CheckEntity> = emptyList()): List<Problem> = buildList {
    state.machine?.let { m ->
        if (m.loadLevel >= Level.Warn) add(
            Problem(m.loadLevel, context.getString(R.string.load), context.getString(R.string.load_detail, "%.1f".format(m.load.second), m.cores), command = "top"),
        )
        if (m.memLevel >= Level.Warn) add(
            Problem(m.memLevel, context.getString(R.string.memory), context.getString(R.string.percent_used, m.memPercent), command = "ps aux --sort=-rss | head -n 20"),
        )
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
