package app.stikling.core.edits

import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.guid
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext

/**
 * Call under the same pull lock as the local transaction. The primary new record is the receipt
 * for this opening of a creation sheet. Its history and other records keep their ordinary ids
 * and are saved with it. An edited or even stripped/tombstoned receipt still counts: replay
 * must neither duplicate nor bring back a record another device subsequently changed.
 */
suspend fun RecordStore.createFromSheet(
    context: WriteContext, kind: RecordKind, opening: String,
    build: suspend (WriteContext) -> List<RecordWrite>,
): List<RecordWrite> {
    val key = RecordKey(context.space, kind.name, requireNotNull(guid(opening)))
    if (find(key) != null) return emptyList()
    val ids = generateSequence(key.id) { context.newId() }.iterator()
    val writes = build(context.copy(newId = ids::next))
    check(writes.count { it is RecordWrite.New && it.record.key == key } == 1)
    return writes
}
