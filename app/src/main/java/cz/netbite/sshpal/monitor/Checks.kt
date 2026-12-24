package cz.netbite.sshpal.monitor

import cz.netbite.sshpal.data.CheckEntity
import cz.netbite.sshpal.ssh.ExecResult
import org.json.JSONArray
import org.json.JSONObject

/** How the answer of a check's command is read. */
enum class Reader {
    /** One line per thing: `ok|info|warn|bad <TAB> name <TAB> detail`. Carries tens of organizations in one command. */
    List,

    /** The first number in the output against two thresholds; the smaller threshold being "bad" means less is worse. */
    Number,

    /** Exit code 0 is fine, 1 a warning, anything else a problem. */
    ExitCode,

    /** The output has to contain the expected text. */
    Contains,

    /** Any output is a problem. */
    Silent,

    /** Only shown, never judged. */
    Show,
}

data class Row(val level: Level, val name: String, val detail: String)

object Checks {

    fun read(check: CheckEntity, result: ExecResult): List<Row> {
        val text = result.output.trim()
        val last = text.lines().lastOrNull { it.isNotBlank() }.orEmpty().trim().take(300)
        if (result.timedOut) return listOf(Row(Level.Unknown, check.name, NO_ANSWER))
        val reader = Reader.entries.firstOrNull { it.name == check.reader } ?: Reader.Show
        // A command that does not exist proves nothing about the thing it asks for.
        if (result.exit == 127 && reader != Reader.List) return listOf(Row(Level.Unknown, check.name, last))
        return when (reader) {
            Reader.List -> list(text).ifEmpty { listOf(Row(Level.Unknown, check.name, last.ifEmpty { EMPTY })) }
            Reader.ExitCode -> listOf(
                Row(
                    when (result.exit) {
                        0 -> Level.Fine
                        1 -> Level.Warn
                        null -> Level.Unknown
                        else -> Level.Bad
                    },
                    check.name, last,
                ),
            )
            Reader.Contains -> listOf(Row(if (text.contains(check.expect)) Level.Fine else Level.Bad, check.name, last))
            Reader.Silent -> listOf(
                Row(
                    // Silence after a failure means the question was never answered.
                    if (text.isNotEmpty()) Level.Bad else if (result.exit == 0) Level.Fine else Level.Unknown,
                    check.name, text.lines().first().take(300),
                ),
            )
            Reader.Show -> listOf(Row(Level.Info, check.name, last))
            Reader.Number -> {
                val number = Regex("""-?\d+(?:[.,]\d+)?""").find(text)?.value?.replace(',', '.')?.toDoubleOrNull()
                    ?: return listOf(Row(Level.Unknown, check.name, last.ifEmpty { EMPTY }))
                val shown = (if (number % 1.0 == 0.0) number.toLong().toString() else "%.1f".format(java.util.Locale.ROOT, number)) +
                    if (check.unit.isBlank()) "" else " ${check.unit}"
                listOf(Row(judge(number, check.warnAt, check.badAt), check.name, shown))
            }
        }
    }

    private fun judge(value: Double, warn: Double?, bad: Double?): Level {
        val lessIsWorse = warn != null && bad != null && bad < warn
        fun past(limit: Double?) = limit != null && if (lessIsWorse) value <= limit else value >= limit
        return if (past(bad)) Level.Bad else if (past(warn)) Level.Warn else Level.Fine
    }

    private fun list(text: String): List<Row> = text.lines().mapNotNull { line ->
        val f = line.split('\t')
        if (f.size < 2) return@mapNotNull null
        val level = when (f[0].trim().lowercase()) {
            "ok" -> Level.Fine
            "info" -> Level.Info
            "warn", "warning" -> Level.Warn
            "bad", "fail", "critical" -> Level.Bad
            "unknown" -> Level.Unknown
            else -> return@mapNotNull null
        }
        Row(level, f[1].trim(), f.drop(2).joinToString(" ").trim())
    }

    const val NO_ANSWER = "no answer in time"
    const val EMPTY = "empty answer"

    // --- copy and paste between phones ---

    fun export(checks: List<CheckEntity>): String {
        val array = JSONArray()
        for (c in checks) {
            array.put(
                JSONObject().put("name", c.name).put("command", c.command).put("reader", c.reader)
                    .putOpt("warnAt", c.warnAt).putOpt("badAt", c.badAt)
                    .apply { if (c.unit.isNotEmpty()) put("unit", c.unit) }
                    .apply { if (c.expect.isNotEmpty()) put("expect", c.expect) }
                    .put("everySeconds", c.everySeconds),
            )
        }
        return JSONObject().put("sshpalChecks", array).toString(1)
    }

    /** Null when [text] is not a set of checks. */
    fun import(text: String, workspaceId: Long): List<CheckEntity>? = runCatching {
        val array = JSONObject(text.trim()).getJSONArray("sshpalChecks")
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            CheckEntity(
                workspaceId = workspaceId,
                name = o.getString("name"),
                command = o.getString("command"),
                reader = Reader.valueOf(o.getString("reader")).name,
                warnAt = if (o.has("warnAt")) o.getDouble("warnAt") else null,
                badAt = if (o.has("badAt")) o.getDouble("badAt") else null,
                unit = o.optString("unit"),
                expect = o.optString("expect"),
                everySeconds = o.optInt("everySeconds", 60).coerceIn(10, 86_400),
            )
        }
    }.getOrNull()?.takeIf { it.isNotEmpty() }
}
