package app.stikling.compare

import android.os.Bundle
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.edits.sheetOwner
import app.stikling.moving.TransferDraft
import app.stikling.plantform.FormPlace
import app.stikling.plantform.LocalFormPlace
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

private fun token() = UUID.randomUUID().toString()
private fun valid(s: String?) = s?.takeIf { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }

/** A FIFO disk worker. A new activity without saved navigation drops any abandoned process's
 * directories; a restored activity retains only its own saved visits. No paste is kept in a Bundle. */
internal class CompareDrafts(private val root: File) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "compare-drafts").apply { isDaemon = true } }
    private val io = worker.asCoroutineDispatcher()
    private val sessions = mutableMapOf<String, CompareSession>()

    @Synchronized fun start(saved: Bundle?): CompareSession {
        val id = valid(saved?.getString("id")) ?: token()
        val session = sessions.getOrPut(id) { CompareSession(this, root.resolve(id), id, saved?.getBundle("visits")) }
        val alive = sessions.keys.toSet()
        later { root.listFiles()?.filterNot { it.name in alive }?.forEach { it.deleteRecursively() } }
        return session
    }
    @Synchronized fun detach(session: CompareSession, finished: Boolean) {
        if (sessions[session.id] === session) {
            sessions.remove(session.id)
            if (finished) session.clear()
        }
    }
    @Synchronized fun forget(space: RecordSpace) = sessions.values.forEach { it.forget(space) }
    internal fun later(work: () -> Unit) { worker.execute { work() } }
    internal suspend fun <T> read(work: () -> T): T = withContext(io) { work() }
    // The rare OS save-state checkpoint waits for the last edit, not each keystroke.
    internal fun checkpoint() { worker.submit {}.get() }
}

/** The routing metadata is enough to retire even a covered, not-yet-recomposed visit after restore. */
internal class CompareSession(private val disk: CompareDrafts, private val folder: File, val id: String, restored: Bundle?) {
    private data class Route(val place: String?, val space: String, val person: String, val owner: String)
    private val routes = mutableMapOf<String, Route>()
    private val open = mutableMapOf<String, CompareVisit>()
    init {
        restored?.keySet()?.forEach { key ->
            val v = restored.getBundle(key)
            if (valid(key) != null && v != null) {
                val space = v.getString("space"); val person = v.getString("person"); val owner = v.getString("owner")
                if (space != null && person != null && owner != null) routes[key] = Route(v.getString("place"), space, person, owner)
            }
        }
        val keep = routes.keys.toSet()
        disk.later { folder.listFiles()?.filterNot { it.name in keep }?.forEach { it.deleteRecursively() } }
    }
    @Synchronized fun saved(): Bundle {
        disk.checkpoint()
        return Bundle().apply {
            putString("id", id)
            putBundle("visits", Bundle().also { all ->
                routes.forEach { (key, route) -> all.putBundle(key, Bundle().apply {
                    putString("place", route.place); putString("space", route.space); putString("person", route.person); putString("owner", route.owner)
                }) }
            })
        }
    }
    @Synchronized fun visit(key: String, active: ActiveRecords, place: FormPlace?): CompareVisit {
        require(valid(key) != null)
        val route = Route(place?.name, active.space.id, active.person.id, active.sheetOwner)
        // A privilege boundary starts a fresh buffer even when the navigation token survives.
        keepOwner(route.owner)
        if (routes[key]?.let { it != route } == true) drop(key)
        val generation = routes.getOrPut(key) { route }
        return open.getOrPut(key) {
            CompareVisit(disk, folder.resolve(key), key, route.owner) { closeGeneration(key, generation) }
        }
    }
    // A late disposal from an older role must not remove the replacement visit.
    @Synchronized private fun closeGeneration(key: String, expected: Route) {
        if (routes[key] === expected) drop(key)
    }
    @Synchronized fun keepOwner(owner: String?) =
        routes.filterValues { it.owner != owner }.keys.toList().forEach(::drop)
    @Synchronized fun closeRoute(key: String) {
        if (key in routes) drop(key)
    }
    @Synchronized private fun drop(key: String) {
        routes.remove(key); open.remove(key)?.retire()
        disk.later { folder.resolve(key).deleteRecursively(); folder.delete() /* empty only */ }
    }
    @Synchronized fun clear(place: FormPlace? = null) =
        routes.filterValues { place == null || it.place == place.name }.keys.toList().forEach(::drop)
    @Synchronized fun forget(space: RecordSpace) = routes.filterValues {
        (space.owner == RecordOwner.Collection && it.space == space.id) || (space.owner == RecordOwner.Person && it.person == space.id)
    }.keys.toList().forEach(::drop)
}

/** The last value wins while the disk worker is busy. Lifecycle checkpoints and reads share its
 * FIFO, closing a visit retires the buffers before queueing deletion behind any outstanding write. */
internal class CompareBuffer(private val disk: CompareDrafts, private val file: TransferDraft) {
    private var queued = false
    private var closed = false
    private var pending: String? = null
    private var last: String? = null
    val failed = MutableStateFlow(false)

    @Synchronized fun set(value: String) {
        if (closed) return
        last = value; pending = value
        if (!queued) { queued = true; disk.later(::flush) }
    }
    private fun flush() {
        while (true) {
            val next = synchronized(this) {
                val p = pending; pending = null
                if (p == null || closed) { queued = false; return }
                p
            }
            failed.value = try { if (next.isEmpty()) file.clear() else file.save(next); false } catch (_: Exception) { true }
        }
    }
    suspend fun load(): String = synchronized(this) { last } ?: disk.read { file.load().orEmpty() }
    @Synchronized fun retry() { last?.let(::set) }
    @Synchronized fun retire() { closed = true; pending = null; last = null }
}

internal class CompareVisit(disk: CompareDrafts, dir: File, key: String, owner: String, val forget: () -> Unit) {
    val input = CompareBuffer(disk, TransferDraft(File(dir, "input"), key, owner))
    val answer = CompareBuffer(disk, TransferDraft(File(dir, "reply"), key, owner))
    fun retire() { input.retire(); answer.retire() }
}

internal val LocalCompareVisit = compositionLocalOf<CompareVisit?> { null }

/** Owned by a navigation slot, independently of whether records, or this particular role, are
 * currently drawn. Popping the slot closes its persisted route even during an account refresh. */
internal class CompareRoute(private val session: CompareSession, private val key: String) {
    fun close() = session.closeRoute(key)

    @Composable fun visit(active: ActiveRecords): CompareVisit {
        val place = LocalFormPlace.current
        return remember(this, active.sheetOwner, place) { session.visit(key, active, place) }
    }
}

@Composable
internal fun rememberCompareRoute(): CompareRoute {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val activity = LocalActivity.current as? MainActivity
    val session = activity?.compareSession ?: remember(app) { app.comparisonDrafts.start(null) }
    val key = rememberSaveable { token() }
    return remember(session, key) { CompareRoute(session, key) }
}
