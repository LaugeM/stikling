package app.stikling.edits

import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Me
import app.stikling.core.sync.Membership
import app.stikling.core.sync.PullResponse
import app.stikling.core.sync.PushResponse
import app.stikling.core.sync.SyncEngine
import app.stikling.core.sync.SyncRecord
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.SyncServer
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Another device deletes the main collection's records with these [ids] by kind, and this one syncs. The deletions are
 * what the server keeps of them and go through a real pull. [by] is who the server says added them.
 */
internal suspend fun RecordStore.deletedElsewhere(ids: Map<String, String>, by: String, at: Instant) {
    val changed = mapOf("updatedAt" to JsonPrimitive("$at"), "deletedAt" to JsonPrimitive("$at"))
    val records = ids.map { (kind, id) ->
        val here = checkNotNull(find(RecordKey(MainSpaces.collection, kind, id))).data
        SyncRecord(kind, SyncRules.asStored(kind, JsonObject(here + changed).toString(), TimeZone.UTC), createdBy = by)
    }
    val server = object : SyncServer {
        override suspend fun getMe() = Me(by, listOf(Membership("home", "Home", CollectionRole.Editor)))
        override suspend fun pull(collectionId: String, after: Long) = PullResponse(records, 1, more = false)
        override suspend fun push(collectionId: String, records: List<SyncRecord>) = PushResponse(emptyList(), emptyList())
        override suspend fun getSettings(): String? = null
        override suspend fun putSettings(settings: String, first: Boolean): String? = settings
    }
    val run = SyncEngine(this, server, TimeZone.UTC, collectionSpace = { MainSpaces.collection }) { at }.syncAll()
    check(run.collections.getValue("home").received == records.size) { "The deletions didn't get here." }
}
