package app.stikling.core.storage

import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncKinds
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.latestSettings
import app.stikling.core.sync.pickedSettings
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What a sign-in moves and what can be removed from the device after it. Only a space of the same
 * owner can be emptied into another.
 */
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

    /** Every space with at least one record, read or not. */
    suspend fun recordSpaces(): Set<RecordSpace>

    /** The people whose collection lists are kept here. */
    suspend fun people(): Set<String>

    /** What the server may not have, of every kind, whether this version knows it or not. */
    suspend fun onlyHere(space: RecordSpace): OnlyHere

    /**
     * Delete everything stored about one person in one transaction, and leave a receipt for their
     * own space, each of their collections and each of the [media] spaces. The receipts say which
     * images and files are still to be freed, also after the process has stopped. When a record is
     * only here and isn't among the [accepted], nothing is deleted and the answer is false.
     *
     * [uploads] are the entries of the upload lists that go too. They are kept with the receipts.
     */
    suspend fun removePerson(
        personId: String, media: Set<RecordSpace>,
        accepted: Set<WaitingItem> = emptySet(), uploads: Set<WaitingItem> = emptySet(),
    ): Boolean

    /** The spaces of [removePerson] whose images and files may still be here. */
    suspend fun removals(): Set<RecordSpace>

    /** The upload entries the person chose to lose in this space. */
    suspend fun removedUploads(space: RecordSpace): Set<WaitingItem>

    suspend fun removalDone(space: RecordSpace)
}

/** Something that may be only here. It gets a new mark when it is changed or queued again. */
data class WaitingItem(val key: RecordKey, val mark: String)

/**
 * The mark an upload is noted with when the server turned it away for its record, which it refuses.
 * It has both marks, so the note no longer counts once the record is accepted or either is new.
 */
fun waitingFor(uploadMark: String, recordMark: String) = "$uploadMark $recordMark"

/** Why a space can't be removed without asking. A record is counted once. */
data class OnlyHere(
    /** Records still on the change list. */
    val changes: List<WaitingItem> = emptyList(),
    /** Records on the change list that can't be read, so they can't be sent either. */
    val unreadable: List<WaitingItem> = emptyList(),
    /** Records whose last change the server turned away or refuses. */
    val turnedAway: List<WaitingItem> = emptyList(),
    /** The ones in [turnedAway] that only a role holds back. Sync sends them once the role allows it. */
    val blocked: Set<WaitingItem> = emptySet(),
    /**
     * The ones in [blocked] and [media] the server turned down from a helper, since it knows them as someone
     * else's. Only an editor can send them.
     */
    val disowned: Set<WaitingItem> = emptySet(),
    /** Photos and files the server turned away. The bytes may be gone since. */
    val media: List<WaitingItem> = emptyList(),
    /** Entries the server refused. They may have been sent or queued again since. */
    val refusedUploads: Set<WaitingItem> = emptySet(),
) {
    val records get() = changes + unreadable + turnedAway

    private val turnedAwayMarks by lazy { turnedAway.associate { it.key to it.mark } }

    /** Whether a sync could still send this entry of the upload list. */
    fun canBeSent(upload: WaitingItem): Boolean {
        if (upload in refusedUploads) return false
        val record = turnedAwayMarks[upload.key] ?: return true
        return upload.copy(mark = waitingFor(upload.mark, record)) !in refusedUploads
    }
}

/** Even two members of the same collection have independent edits, cursors and upload lists. */
fun signedInCollection(personId: String, id: String) = RecordSpace(RecordOwner.Collection, "${personId}_$id")

/** The person a space belongs to. Null for what was saved with no account. */
val RecordSpace.personId: String?
    get() = when (owner) {
        RecordOwner.Person -> id.takeIf { this != MainSpaces.person }
        RecordOwner.Collection -> id.substringBefore('_', "").ifEmpty { null }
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

/**
 * Fold the settings saved while signed out into the person's own record, which must already hold
 * what the server has. A signed-out record can be sparse, so it never replaces the whole record.
 * As in a pull, one that is not newer than the person's record is discarded. Only the settings
 * picked in a newer one go onto the person's copy, with a stamp past both, even when this clock is
 * behind. A record from a restored web backup holds every field, and [pickedSettings] says which
 * of them count. With no record of the person's own, the signed-out one moves as it is. Returns the rows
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
        for (edit in patch(base, pickedSettings(record.data, base), emptyList())) {
            edits += edit
            base = own.edit(edits).data
        }
    }
    if (edits.isNotEmpty()) {
        val newest = newer.maxOf { stamp(it, zone) }
        val stampAt = maxOf(SyncRules.nextUpdatedAt(newest, now), newest + 100.nanoseconds,
            nextUpdatedPast(own.data, now, zone))
        val updated = JsonPrimitive(RecordStamp.text(stampAt))
        checkNotNull(edit(own.key, edits + base.setEdits("updatedAt", updated)))
    }
    return moveSignedOut(source, person, zone, discard = true)
}

private fun stamp(record: RawRecord, zone: TimeZone): Instant =
    RecordStamp.read(record.data, zone)?.updatedAt ?: Instant.DISTANT_PAST

private fun patch(base: JsonObject, from: Map<String, JsonElement>, path: List<JsonStep>): List<JsonEdit> {
    val edits = mutableListOf<JsonEdit>()
    for ((name, value) in from) {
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
