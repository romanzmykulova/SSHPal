package cz.netbite.sshpal.drawer

import org.json.JSONArray
import org.json.JSONObject

/** The pane something was named in. [began] is when that tmux started. */
data class Origin(val pane: String, val window: String, val label: String, val program: String, val began: Long, val socket: String?)

/** One thing in the drawer: a file by its real path, or a link. Never its content. */
data class Thing(
    val target: String,
    val sort: Sort,
    /** When the file was changed or the link was first seen, by the server's clock, in seconds. */
    val at: Long,
    val size: Long = 0,
    val version: Int = 1,
    /** As it was named, when a link on the server leads elsewhere. */
    val named: String? = null,
    val origin: Origin? = null,
    val seen: Boolean = false,
    /** Taken off the list; remembered so that the same version does not come back. */
    val gone: Boolean = false,
) {
    val isLink: Boolean get() = sort == Sort.Link
    val name: String get() = if (isLink) Links.host(target) else target.substringAfterLast('/')
}

/** The list itself: plain values in, plain values out. */
object Pile {
    private const val KEPT = 100
    private const val REMEMBERED = 300

    /** The new list and how many things in it are new or a new version. */
    fun land(before: List<Thing>, arrived: List<Thing>): Pair<List<Thing>, Int> {
        val all = before.associateByTo(LinkedHashMap()) { it.target }
        var news = 0
        for (thing in arrived.distinctBy { it.target }) {
            val old = all[thing.target]
            if (old != null && (thing.isLink || (old.at == thing.at && old.size == thing.size))) {
                // The agreed folder does not say who wrote a file; the screen may say it later.
                if (old.origin == null && thing.origin != null && !old.gone) all[thing.target] = old.copy(origin = thing.origin)
                continue
            }
            all[thing.target] = if (old == null) thing else thing.copy(version = old.version + 1, origin = thing.origin ?: old.origin, named = thing.named ?: old.named)
            if (!thing.seen) news++
        }
        val (gone, here) = all.values.sortedByDescending { it.at }.partition { it.gone }
        // What no longer fits is remembered too, or it would land again at once.
        val dropped = here.drop(KEPT).map { it.copy(gone = true, origin = null) }
        return here.take(KEPT) + (gone + dropped).sortedByDescending { it.at }.take(REMEMBERED) to news
    }

    fun write(things: List<Thing>): String = JSONArray().apply {
        things.forEach { t ->
            put(JSONObject().put("t", t.target).put("s", t.sort.name).put("a", t.at).put("z", t.size).put("v", t.version).putOpt("n", t.named).put("e", t.seen).put("g", t.gone).apply {
                t.origin?.let { o -> put("o", JSONObject().put("p", o.pane).put("w", o.window).put("l", o.label).put("c", o.program).put("b", o.began).putOpt("s", o.socket)) }
            })
        }
    }.toString()

    fun read(text: String?): List<Thing> = runCatching {
        val all = JSONArray(text ?: return emptyList())
        (0 until all.length()).mapNotNull { i ->
            val t = all.getJSONObject(i)
            val origin = t.optJSONObject("o")?.let { Origin(it.getString("p"), it.getString("w"), it.getString("l"), it.getString("c"), it.getLong("b"), if (it.has("s")) it.getString("s") else null) }
            Thing(
                t.getString("t"), Sort.entries.firstOrNull { it.name == t.getString("s") } ?: return@mapNotNull null, t.getLong("a"), t.getLong("z"), t.getInt("v"),
                if (t.has("n")) t.getString("n") else null, origin, t.getBoolean("e"), t.getBoolean("g"),
            )
        }
    }.getOrDefault(emptyList())
}
