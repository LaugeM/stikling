package app.stikling.sellers

import app.stikling.core.sellers.SellerWrites
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import kotlinx.coroutines.CancellationException

/**
 * Makes a seller for each name written in "Where from" that has none, as the web app does. Only call it for a collection
 * that is here as a whole, and for someone who can edit it. A seller made here gets the id its name makes and the time
 * now, so it would win over a copy on the server that has been renamed, merged or deleted and hasn't come yet.
 */
internal suspend fun RecordStore.adoptSellers(context: WriteContext, isCurrent: () -> Boolean, saved: () -> Unit) {
    saveWrites(isCurrent, saved, { IllegalStateException("A new seller has nothing to change.") }) {
        val space = context.space
        val writer = SellerWrites(listReadable(space, "sellers"), context, CollectionRole.Editor)
        val adopted = writer.adoptSources(listReadable(space, "plants"), listReadable(space, "propagations"))
        adopted.writes.filter { it is RecordWrite.New && isFree(it.record.key) } to Unit
    }
}

// A stored seller that can't be read isn't in the list above, and a new one must not take its place
private suspend fun RecordStore.isFree(key: RecordKey): Boolean = try {
    find(key) == null
} catch (e: CancellationException) {
    throw e
} catch (_: IllegalArgumentException) {
    false
} catch (_: IllegalStateException) {
    false
}
