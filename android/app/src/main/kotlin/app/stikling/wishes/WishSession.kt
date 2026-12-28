package app.stikling.wishes

import app.stikling.ActiveRecords
import app.stikling.core.orders.OrderPageLoader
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
import app.stikling.storage.saveWrites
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
     * Put an open wish on an order on the way, as one item of it. The records are read again inside
     * the pull lock. True when the wish is on the order, also when it was on it already. The wish
     * itself is not marked got, which waits for the unpacking.
     */
    suspend fun addToOrder(wishId: String, orderId: String): Boolean = write {
        val ctx = context()
        val link = WishScreenActions.addToOrder(wishId, orderId, OrderPageLoader(store, ctx).records().rows, ctx, role)
        link.writes to (link.itemId != null)
    }.second

    private suspend fun <T> write(build: suspend () -> Pair<List<RecordWrite>, T>) =
        store.saveWrites(isCurrent, saved, ::WishGoneException, build)
}
