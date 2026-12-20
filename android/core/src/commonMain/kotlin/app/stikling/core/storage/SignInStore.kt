package app.stikling.core.storage

import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncKinds
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.latestSettings
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The one write across spaces. Only a space of the same owner can be emptied into another. */
interface SignInStore : RecordStore {
    /**
     * Merge all kinds, including tombstones, in one transaction. Copy the media first under both
     * space locks. A change with no source record left identifies media still to remove on retry.
     * A stored row that can't be read stays where it is. Returns how many stayed. With [discard]
     * the readable rows are only removed, for ones already folded into a record in the target.
     */
    suspend fun moveSignedOut(source: RecordSpace, target: RecordSpace, zone: TimeZone, discard: Boolean = false): Int

    /** The keys of the readable records of these kinds. A row that can't be read is left out. */
    suspend fun readableKeys(space: RecordSpace, kinds: Set<String>): List<RecordKey>
}

fun checkMove(source: RecordSpace, target: RecordSpace) {
    require(source != target && source.owner == target.owner) { "A move needs two spaces of one owner." }
}

val RecordKey.hasMedia: Boolean
    get() = space.owner == RecordOwner.Collection && (kind == SyncKinds.PHOTOS || kind == SyncKinds.FILES)

/** Use the same winner as a pull. An existing newer copy keeps its change mark, if any. */
fun RawRecord.forSignIn(target: RecordSpace, current: RawRecord?, zone: TimeZone): RawRecord? {
    if (current != null && !SyncRules.shouldApplyPull(json, current.json, zone)) return null
    return RawRecord.read(target, key.kind, json)
}

private val stampFields = setOf("id", "createdAt", "updatedAt")

/**
 * Fold the settings saved while signed out into the person's own record, which must already hold
 * what the server has. A signed-out record can be sparse, so it never replaces the whole record.
 * As in a pull, one that is not newer than the person's record is discarded. Only the fields a
 * newer one holds go onto the person's copy, with a stamp past both, even when this clock is
 * behind. With no record of the person's own, the signed-out one moves as it is. Returns the rows
 * left unread.
 */
suspend fun SignInStore.adoptSettings(person: RecordSpace, zone: TimeZone, now: Instant): Int {
    val source = MainSpaces.person
    val own = latestSettings(person, zone) ?: return moveSignedOut(source, person, zone)
    val signedOut = try {
        list(source, SyncKinds.SETTINGS)
    } catch (_: IllegalArgumentException) {
        // One unreadable row hides the rest. Leave them all, since a sparse record must not move whole.
        return 1
    }
    val ownStamp = stamp(own, zone)
    val newer = signedOut.filter { stamp(it, zone) > ownStamp }.sortedBy { stamp(it, zone) }
    var base = own.data
    val edits = mutableListOf<JsonEdit>()
    for (record in newer) {
        for (edit in patch(base, record.data, emptyList())) {
            edits += edit
            base = own.edit(edits).data
        }
    }
    if (edits.isNotEmpty()) {
        val newest = newer.maxOf { stamp(it, zone) }
        val stampAt = maxOf(SyncRules.nextUpdatedAt(newest, now), newest + 100.nanoseconds)
        val updated = JsonPrimitive(RecordStamp.text(stampAt))
        checkNotNull(edit(own.key, edits + JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), updated)))
    }
    return moveSignedOut(source, person, zone, discard = true)
}

private fun stamp(record: RawRecord, zone: TimeZone): Instant =
    RecordStamp.read(record.data, zone)?.updatedAt ?: Instant.DISTANT_PAST

private fun patch(base: JsonObject, from: JsonObject, path: List<JsonStep>): List<JsonEdit> {
    val edits = mutableListOf<JsonEdit>()
    for ((name, value) in from) {
        if (path.isEmpty() && name in stampFields) continue
        val here = path + JsonStep.Field(name)
        val existing: JsonElement? = base[name]
        when {
            existing == value -> {}
            existing is JsonObject && value is JsonObject -> edits += patch(existing, value, here)
            else -> edits += JsonEdit.Set(here, value)
        }
    }
    return edits
}
