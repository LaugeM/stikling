package app.stikling.core.storage

import app.stikling.core.sync.SyncKinds
import app.stikling.core.sync.SyncRules
import kotlinx.datetime.TimeZone

/** The one write across spaces. Only the signed-out space of the same owner can be emptied. */
interface SignInStore : RecordStore {
    /**
     * Merge all kinds, including tombstones, in one transaction. Copy the media first under both
     * space locks. A change with no source record left identifies media still to remove on retry.
     */
    suspend fun moveSignedOut(target: RecordSpace, zone: TimeZone)
}

fun RecordSpace.signedOutSource(): RecordSpace =
    (if (owner == RecordOwner.Person) MainSpaces.person else MainSpaces.collection).also { require(it != this) }

val RecordKey.hasMedia: Boolean
    get() = space == MainSpaces.collection && (kind == SyncKinds.PHOTOS || kind == SyncKinds.FILES)

/** Use the same winner as a pull. An existing newer copy keeps its change mark, if any. */
fun RawRecord.forSignIn(target: RecordSpace, current: RawRecord?, zone: TimeZone): RawRecord? {
    if (current != null && !SyncRules.shouldApplyPull(json, current.json, zone)) return null
    return RawRecord.read(target, key.kind, json)
}
