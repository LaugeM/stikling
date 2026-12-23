package app.stikling.wishes

import app.stikling.ActiveRecords
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishFallbacks
import app.stikling.core.wishes.WishScreenActions
import app.stikling.core.wishes.WishScreenData
import app.stikling.core.wishes.WishScreenLoader
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone

/** A wish the screen was going to change is not stored any more. */
internal class WishGoneException : Exception()

/**
 * The reads and writes of the wishlist for one collection. Every write reads the records again,
 * builds the web's records with the rules in `:core` and saves them all in one go, under the pull
 * lock, only while the same sign-in and collection are still open. It holds no Android and no
 * texts, so it is tested with the in-memory store.
 */
internal class WishSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val clock: Clock,
    private val zone: TimeZone,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
    private val newId: () -> String = { Uuid.random().toString() },
) {
    private val space = active.space
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
    private val loader = WishScreenLoader(store, space, zone)

    private fun context() = WriteContext(space, clock.now(), zone, createdBy = active.personId, newId = newId)

    suspend fun load(language: String, fallbacks: WishFallbacks): WishScreenData =
        loader.load(language, fallbacks)

    /** Put a got wish back on the open list. The wish is read again inside the pull lock. */
    suspend fun putBack(id: String) {
        write {
            val wish = store.find(RecordKey(space, RecordKinds.wishes.name, id)) ?: throw WishGoneException()
            WishScreenActions.putBack(wish, context(), role) to Unit
        }
    }

    /**
     * Builds the writes from what is stored now and saves them in one transaction, so a failure
     * leaves nothing half done and the screen can simply be tried again.
     */
    private suspend fun <T> write(build: suspend () -> Pair<List<RecordWrite>, T>): Pair<List<RecordWrite>, T> {
        val result = store.withPullLock {
            check(isCurrent()) { "The collection was closed." }
            val result = build()
            val changed = linkedMapOf<RecordKey, RawRecord>()
            for (write in result.first) when (write) {
                is RecordWrite.New -> changed[write.record.key] = write.record
                is RecordWrite.Edit -> {
                    val base = changed[write.key] ?: store.find(write.key) ?: throw WishGoneException()
                    changed[write.key] = base.edit(write.edits)
                }
            }
            check(isCurrent()) { "The collection was closed." }
            if (changed.isNotEmpty()) store.saveLocal(changed.values.toList())
            result
        }
        if (result.first.isNotEmpty()) saved()
        return result
    }
}
