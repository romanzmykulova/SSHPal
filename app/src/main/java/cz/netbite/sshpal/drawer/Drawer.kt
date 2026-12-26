package cz.netbite.sshpal.drawer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.ConnectivityManager
import android.util.LruCache
import cz.netbite.sshpal.Settings
import cz.netbite.sshpal.files.Desk
import cz.netbite.sshpal.files.Desks
import cz.netbite.sshpal.files.FileException
import cz.netbite.sshpal.files.FileTrouble
import cz.netbite.sshpal.files.Found
import cz.netbite.sshpal.files.GitException
import cz.netbite.sshpal.files.Kind
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.files.Viewer
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.TmuxPlace
import cz.netbite.sshpal.term.TmuxSession
import cz.netbite.sshpal.term.TmuxWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.random.Random

/** Why something cannot be told to the window it came from. */
enum class Unreachable { NotConnected, OtherTmux, Gone, OtherProgram, Shell }

sealed interface Reached {
    data class Yes(val session: TmuxSession, val window: TmuxWindow) : Reached
    data class No(val why: Unreachable) : Reached
}

/**
 * What agents made on one server, newest first. It reads only while [watch] runs, which is while the terminal is on the
 * screen, and never opens, loads or runs anything by itself.
 */
class Drawer(private val context: Context, val desk: Desk, private val settings: Settings) {
    private val connection = desk.connection
    private val _things = MutableStateFlow(Pile.read(settings.drawer(connection.serverId)))
    val things: StateFlow<List<Thing>> = _things.asStateFlow()

    private val _landings = MutableStateFlow(0)

    /** Counts the moments something landed, not the things. */
    val landings: StateFlow<Int> = _landings.asStateFlow()

    private val _notHere = MutableStateFlow<Pair<String, String>?>(null)

    /**
     * The login user and the owner of the open tmux, when those are two. Files are read as the login user, and that is
     * root then: a name on that screen could make root read what its owner may not. So nothing is collected there.
     */
    val notHere: StateFlow<Pair<String, String>?> = _notHere.asStateFlow()

    private val lock = Mutex()
    private var sums = HashMap<Spot, String>()

    /** When a path was last asked for, on the phone's clock. */
    private val asked = HashMap<String, Long>()
    private val edited = HashSet<String>()

    /** Whether a version is a source that git keeps: asked once. */
    private val sources = HashMap<Pair<String, Long>, Boolean>()
    private var folderAt = 0L
    private var folderChanged = -1L
    private class Again(val spot: Spot, val panes: List<PaneText>, val at: Long)
    private var again: Again? = null

    suspend fun watch() = combine(connection.state, connection.windows) { state, windows ->
        windows.firstOrNull { it.active }?.let { Spot(it.id, it.place) }.takeIf { state == ConnState.Connected }
    }.distinctUntilChanged().collectLatest { window ->
        if (window == null) return@collectLatest
        while (true) {
            // Without a connection or file transfer there is nothing to find; the terminal says so itself.
            try { look(window) } catch (_: FileException) {} catch (_: GitException) {}
            delay(PACE)
        }
    }

    /** A number of a window means something only together with its tmux. */
    data class Spot(val window: String, val place: TmuxPlace?)

    suspend fun look(spot: Spot) = lock.withLock {
        val (window, place) = spot
        _notHere.value = place?.user?.let { (connection.look.value?.user ?: "root") to it }
        if (place?.user != null) return@withLock
        val nonce = Random.nextLong().toULong().toString(16)
        val said = connection.exec(PaneLook.script(place, window, sums[spot].orEmpty(), nonce)) ?: return@withLock
        val seen = PaneLook.parse(said.output, nonce) ?: return@withLock
        // An answer that comes late is about another tmux than the one open now.
        if (connection.place != place) return@withLock
        collect(spot, seen)
        sums[spot] = seen.sum
    }

    /** From here on names become questions to the server, asked as the login user: none for a tmux of somebody else. */
    internal suspend fun collect(spot: Spot, seen: PanesSeen) {
        val (window, place) = spot
        if (place?.user != null) return
        val home = seen.home
        val label = connection.windows.value.firstOrNull { it.id == window && it.place == place }?.label.orEmpty().take(80)
        val fresh = seen.panes
        val clock = System.nanoTime() / 1_000_000
        if (fresh != null) again = Again(spot, fresh, clock)
        // Once more after the screen came to rest: a file can be finished a moment after its name.
        val panes = fresh ?: again?.takeIf { it.spot == spot && clock - it.at > NOT_AGAIN }?.panes?.also { again = null }.orEmpty()
        val arrived = panes.flatMap { named(it, label, place, seen.now, home) } + agreed(home, seen)
        land(arrived)
    }

    private suspend fun named(pane: PaneText, label: String, place: TmuxPlace?, now: Long, home: String): List<Thing> {
        val shell = pane.program in SHELLS
        val hints = withContext(Dispatchers.Default) { Finder.find(Seen(pane.text, pane.width, pane.folder, home, shell)) }
        edited += hints.edited
        edited -= hints.files.filterValues { it == Named.Made }.keys
        val origin = Origin(pane.id, pane.window, label, pane.program, pane.began, place?.socket)
        val links = hints.links.map { Thing(it, Sort.Link, now, origin = origin) }
        val clock = System.nanoTime() / 1_000_000
        val ask = hints.files.keys.filter { clock - (asked[it] ?: -NOT_AGAIN) >= NOT_AGAIN }
        if (ask.isEmpty()) return links
        if (asked.size > 5000) asked.clear()
        val uploads = Regex("/sshpal-[0-9]+(-[A-Za-z0-9]+)?/[^/]+$")
        val there = desk.files.find(ask).filter { (path, f) ->
            f.kind == Kind.File && !Off.limits(f.real) && !uploads.containsMatchIn(f.real) && f.size > 0 && f.changed > now - RECENT && Sort.of(f.real) == Sort.of(path)
        }
        val ready = there.filterValues { settled(it, now) }
        (ask - (there.keys - ready.keys)).forEach { asked[it] = clock }
        val sources = sourcesAmong(ready.filter { (path, f) -> Sort.of(f.real).alsoSource && known(f) == null && path !in edited }.values)
        val files = ready.filter { (path, f) -> !Sort.of(f.real).alsoSource || (path !in edited && f.real !in edited && f.real !in sources) }
            .map { (path, f) -> Thing(f.real, Sort.of(f.real), f.changed, f.size, named = path.takeIf { it != f.real }, origin = origin) }
        return links + files.sortedByDescending { it.at }.take(AT_ONCE)
    }

    private fun known(f: Found) = _things.value.firstOrNull { it.target == f.real }

    /** Still being written otherwise. A clock that is ahead must not hold a file back for ever. */
    private fun settled(f: Found, now: Long) = f.changed <= now - SETTLED || f.changed > now + 60

    private suspend fun sourcesAmong(files: Collection<Found>): Set<String> {
        for ((folder, inside) in files.filter { (it.real to it.changed) !in sources }.groupBy { Paths.parent(it.real) ?: "/" }) {
            val committed = try { desk.git.committed(folder, inside.map { Paths.name(it.real) }) } catch (_: GitException) { null }
            // Where git does not answer nobody knows, and noise is worse than a missed file.
            inside.forEach { sources[it.real to it.changed] = committed == null || Paths.name(it.real) in committed }
        }
        return files.filter { sources[it.real to it.changed] == true }.map { it.real }.toSet()
    }

    /** New files in the folder a person told the agent to use. */
    private suspend fun agreed(home: String, seen: PanesSeen): List<Thing> {
        val clock = System.nanoTime() / 1_000_000
        if (folderAt != 0L && clock - folderAt < FOLDER_PACE) return emptyList()
        val named = Paths.join(home, FOLDER)
        val there = desk.files.find(listOf(home, named))
        val it = there[named]
        // The home folder may lie behind a link, the agreed one may not.
        val folder = Paths.join(there[home]?.real ?: return emptyList(), FOLDER)
        // Every other look reads it anyway: a file changed in place does not change its folder.
        val due = it != null && (it.changed != folderChanged || clock - folderAt > 4 * FOLDER_PACE)
        folderAt = clock
        if (it == null || !due || it.kind != Kind.Folder || it.real != folder || it.uid != seen.uid || it.othersWrite) return emptyList()
        val files = desk.files.list(folder).filter { f -> f.kind == Kind.File && !f.link && !f.hidden && f.size > 0 && !Paths.unreadable(f.name) && !Off.limits(Paths.join(folder, f.name)) }
        val (ready, late) = files.partition { f -> f.changed <= seen.now - SETTLED || f.changed > seen.now + 60 }
        folderChanged = if (late.isEmpty()) it.changed else -1
        return ready.sortedByDescending { f -> f.changed }.take(50).map { f -> Thing(Paths.join(folder, f.name), Sort.of(f.name), f.changed, f.size) }
    }

    private fun land(arrived: List<Thing>) {
        if (arrived.isEmpty()) return
        val (list, news) = Pile.land(_things.value, arrived)
        if (list != _things.value) keep(list)
        if (news > 0) _landings.value++
    }

    private fun keep(list: List<Thing>) {
        _things.value = list
        settings.saveDrawer(connection.serverId, Pile.write(list))
    }

    /** Chosen by the person in Files; that is an answer to every rule about names. */
    suspend fun add(path: String) {
        val f = desk.files.find(listOf(path))[path] ?: throw FileException(FileTrouble.NotThere)
        if (f.kind != Kind.File) throw FileException(FileTrouble.Special)
        val others = _things.value.filter { it.target != f.real }
        keep(Pile.land(others, listOf(Thing(f.real, Sort.of(f.real), f.changed, f.size, named = path.takeIf { it != f.real }, seen = true))).first)
    }

    fun allSeen() { if (_things.value.any { !it.seen }) keep(_things.value.map { it.copy(seen = true) }) }
    fun remove(thing: Thing) = keep(_things.value.map { if (it.target == thing.target) it.copy(gone = true, seen = true, origin = null) else it })
    fun clear() = keep(_things.value.map { it.copy(gone = true, seen = true, origin = null) })

    // --- previews --------------------------------------------------------------------------------

    sealed interface Preview {
        class Picture(val bitmap: Bitmap) : Preview
        data object None : Preview
    }

    /** In memory only. */
    private val previews = LruCache<String, Preview>(60)
    private val twoAtOnce = Semaphore(2)

    fun previewKnown(thing: Thing): Preview? = previews[key(thing)]
    private fun key(t: Thing) = "${t.at} ${t.size} ${t.target}"

    suspend fun preview(thing: Thing): Preview? {
        if (thing.sort != Sort.Picture || Off.limits(thing.target)) return Preview.None
        previews[key(thing)]?.let { return it }
        val metered = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
        if (thing.size > (if (metered) SMALL else LARGE)) return if (metered) null else Preview.None
        return twoAtOnce.withPermit {
            try {
                // It could have become a link since it landed; asked before and after, so that a change in between shows.
                fun same(f: Found?) = f != null && f.real == thing.target && f.kind == Kind.File && f.size <= LARGE
                if (!same(desk.files.find(listOf(thing.target))[thing.target])) return@withPermit Preview.None
                val piece = desk.files.read(thing.target, LARGE)
                if (!piece.whole || !same(desk.files.find(listOf(thing.target))[thing.target])) return@withPermit Preview.None
                (withContext(Dispatchers.Default) { small(piece.bytes) }?.let { Preview.Picture(it) } ?: Preview.None).also { previews.put(key(thing), it) }
            } catch (_: FileException) {
                null
            }
        }
    }

    // --- back to the agent ------------------------------------------------------------------------

    /** Finds the pane again and brings it to the front of its window. Only that pane: never another one instead. */
    suspend fun reach(origin: Origin): Reached {
        fun no(why: Unreachable) = Reached.No(why)
        val place = connection.place
        if (connection.state.value != ConnState.Connected) return no(Unreachable.NotConnected)
        if (place?.socket != origin.socket || place?.user != null) return no(Unreachable.OtherTmux)
        val said = connection.exec(PaneLook.where(place, origin.pane)) ?: return no(Unreachable.NotConnected)
        val now = PaneLook.parseWhere(said.output, origin.pane)
        if (now == null || now.began != origin.began) return no(Unreachable.Gone)
        if (now.program != origin.program) return no(if (now.program in SHELLS) Unreachable.Shell else Unreachable.OtherProgram)
        val overview = connection.overview() ?: return no(Unreachable.NotConnected)
        // The open session first: the same window can be in several.
        val (session, window) = overview.sessions.sortedByDescending { it.first.name == connection.session.value }
            .firstNotNullOfOrNull { (s, inside) -> inside.firstOrNull { it.id == now.window && it.place == place }?.let { s to it } } ?: return no(Unreachable.Gone)
        if (!now.active) connection.exec(cz.netbite.sshpal.term.Tmux("", place).selectPane(now.id))
        if (connection.place != place) return no(Unreachable.OtherTmux)
        return Reached.Yes(session, window)
    }

    companion object {
        /** In the home folder; the agent makes it, not the app. */
        const val FOLDER = "for-me"
        val SHELLS = setOf("bash", "zsh", "sh", "fish", "dash", "ksh", "ash", "-bash", "-zsh", "-sh")
        private const val PACE = 4_000L
        private const val NOT_AGAIN = 7_000L
        private const val FOLDER_PACE = 12_000L
        private const val SETTLED = 2

        /** An agent works through the night, and the person looks in the morning. */
        private const val RECENT = 12 * 3600L
        private const val AT_ONCE = 20
        const val LARGE = 8 * 1024 * 1024
        const val SMALL = 300 * 1024
        private const val PIXELS = 50_000_000L
        private const val SIDE = 192

        /** The beginning of a picture says how large it will be: one that would fill the memory is not unpacked. */
        fun small(bytes: ByteArray): Bitmap? = try {
            if (!Viewer.isPicture(bytes)) null
            else ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                val (w, h) = info.size.width to info.size.height
                if (w.toLong() * h > PIXELS) throw IllegalArgumentException("too large")
                decoder.setTargetSampleSize((minOf(w, h) / SIDE).coerceAtLeast(maxOf(w, h) / (SIDE * 6)).coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}

class Drawers(private val context: Context, private val desks: Desks, private val settings: Settings) {
    private val all = HashMap<Long, Drawer>()

    fun get(serverId: Long): Drawer {
        val desk = desks.get(serverId)
        return all[serverId]?.takeIf { it.desk === desk } ?: Drawer(context, desk, settings).also { all[serverId] = it }
    }
}
