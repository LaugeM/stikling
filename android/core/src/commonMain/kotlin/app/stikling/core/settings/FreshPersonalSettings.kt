package app.stikling.core.settings

import app.stikling.core.storage.*
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncKinds
import app.stikling.core.sync.SyncServer
import app.stikling.core.sync.latestSettings
import app.stikling.core.sync.settingsReady
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone

/** The actual GET response, not the winner of a timestamp-based pull. Never changes the cache or its queue. */
suspend fun SyncServer.readPersonalSettings(space: RecordSpace, zone: TimeZone): RawRecord? {
    require(space.owner == RecordOwner.Person && space != MainSpaces.person)
    return getSettings()?.let { json ->
        checkNotNull(RecordStamp.read(json, zone)) { "Unreadable personal settings." }
        RawRecord.read(space, SyncKinds.SETTINGS, json)
    }
}

class PersonalSettingsConflict : IllegalStateException("Conflicting personal settings.")

/** Used serially for one login. A receipt proves exactly which server copy our pending edit was
 * based on. No receipt (e.g. after restart) is permission to wait for sync, never to guess. */
class FreshPersonalSettings {
    private var lastServer: RawRecord? = null
    private var lastWrite: RawRecord? = null

    suspend fun save(
        db: RecordStore, context: WriteContext, fetch: suspend () -> RawRecord?,
        change: SettingsWrites.() -> RecordWrite,
    ): Boolean {
        require(context.space != MainSpaces.person)
        val remote = fetch()
        require(remote == null || remote.key.space == context.space && remote.key.kind == SyncKinds.SETTINGS)
        return db.withPullLock {
            check(db.settingsReady(context.space))
            val local = db.latestSettings(context.space, context.zone)
            val pending = db.pending(context.space, setOf(SyncKinds.SETTINGS), 2, null)
            if (pending.any { it.unreadable || it.key != local?.key }) throw PersonalSettingsConflict()
            val base = when {
                local == null -> remote
                local.same(remote) -> remote
                // Permit a second tap before our first write uploads only when neither input fork changed.
                local.same(lastWrite) && lastServer.same(remote) -> local
                pending.isNotEmpty() || remote == null -> throw PersonalSettingsConflict()
                // A clean older cache is not a base: patch the real server JSON, including unknown fields.
                // A newer clean cache could have arrived while GET was in flight. Don't move it backwards.
                local.key == remote.key && (RecordStamp.read(local.json, context.zone)?.updatedAt ?:
                    kotlin.time.Instant.DISTANT_PAST) < checkNotNull(RecordStamp.read(remote.json, context.zone)).updatedAt -> remote
                else -> throw PersonalSettingsConflict()
            }
            val result = when (val write = SettingsWrites(context, base).change()) {
                is RecordWrite.New -> write.record
                is RecordWrite.Edit -> {
                    if (write.edits.none { edit ->
                        val name = (edit.path.singleOrNull() as? JsonStep.Field)?.name
                        name != null && !name.isWebField("createdAt") && !name.isWebField("updatedAt")
                    }) return@withPullLock false
                    checkNotNull(base).editToSave(write.edits)
                }
            }
            db.saveLocal(listOf(result))
            lastServer = remote
            lastWrite = result
            true
        }
    }

    /** Display our unacknowledged choices only while their precise remote base is unchanged. */
    fun forDisplay(local: RawRecord?, remote: RawRecord?): RawRecord? =
        if (local != null && local.same(lastWrite) && lastServer.same(remote)) local else remote ?: local

    // Object/map equality loses field order; the web reads the last alternate spelling.
    private fun RawRecord?.same(other: RawRecord?) =
        this?.key == other?.key && this?.json == other?.json
}
