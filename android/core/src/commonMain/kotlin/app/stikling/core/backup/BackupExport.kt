package app.stikling.core.backup

import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import kotlin.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Reads every kind of record off the device into a backup. */
object BackupExport {
    /**
     * Everything the device stores, deleted records too, so a restore doesn't bring back what was
     * deleted elsewhere. Settings come from the person's space and every other list from the
     * collection's.
     *
     * The records go in as they are. The images and the attached files are written beside data.json
     * afterwards, by their ids.
     */
    suspend fun export(
        store: RecordStore,
        collection: RecordSpace,
        person: RecordSpace,
        exportedAt: Instant,
    ): BackupFile {
        require(collection.owner == RecordOwner.Collection)
        require(person.owner == RecordOwner.Person)

        val lists = LinkedHashMap<String, List<JsonObject>>()
        for (list in BackupLists.all) {
            lists[list.property] = store.list(list.space(collection, person), list.kind.name).map { it.data }
        }
        val other = linkedMapOf<String, JsonArray>()
        for (kind in store.kinds(collection) - BackupLists.all.map { it.kind.name }.toSet()) {
            require(kind !in setOf("version", "app", "exportedAt"))
            other[kind] = JsonArray(store.list(collection, kind).map { it.data })
        }
        return BackupFile(exportedAt = exportedAt, lists = lists, unknown = other)
    }
}
