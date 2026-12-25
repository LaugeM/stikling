package app.stikling.pots

import app.stikling.core.pots.PotWrites
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import kotlinx.coroutines.CancellationException

/** Makes containers for legacy propagation text after the full collection has been read. */
internal suspend fun RecordStore.adoptContainers(
    context: WriteContext,
    isCurrent: () -> Boolean,
    saved: () -> Unit,
) {
    saveWrites(isCurrent, saved, { IllegalStateException("A new container has nothing to change.") }) {
        val space = context.space
        val adopted = PotWrites.adoptContainers(
            listReadable(space, "propagations"),
            listReadable(space, "pots"),
            context,
            CollectionRole.Editor,
        )
        adopted.filter { isFree(it.record.key) } to Unit
    }
}

private suspend fun RecordStore.isFree(key: RecordKey): Boolean = try {
    find(key) == null
} catch (e: CancellationException) {
    throw e
} catch (_: IllegalArgumentException) {
    false
} catch (_: IllegalStateException) {
    false
}
