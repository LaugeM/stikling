package app.stikling.core.photos

import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.measurements.MeasurementAmount
import app.stikling.core.measurements.MeasurementEntries
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.measurements.OwnKindChoice
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray

/**
 * EntryComposer attaches all readings to the most recent new photo history entry, once, not once per photo.
 * Return a single atomic plan. The caller reads the role, subject and kinds under the same lock as the save.
 */
fun List<RecordWrite>.withPhotoMeasurements(
    context: WriteContext, role: CollectionRole, draft: MeasureDraft, ownKinds: List<RawRecord>, receiptId: String? = null,
): List<RecordWrite> {
    if (!draft.hasInput) return this
    require(role == CollectionRole.Editor)
    val latest = filterIsInstance<RecordWrite.New>().filter { it.record.key.kind == RecordKinds.timeline.name }
        .maxByOrNull { requireNotNull(timestamp(it.record.data.webField("occurredAt").string, context.zone)) }
    requireNotNull(latest) { "A measurement needs a new photo entry." }
    // A length typed in inches must not turn into a count after a sync changes the kind.
    val currentKinds = MeasurementForm.ownKinds(ownKinds, draft.danish).associateBy { it.id }
    require(draft.kinds.all { (key, typed) -> !draft.typed[key].isNullOrBlank() && currentKinds[key]?.length == typed.length })
    val fields = MeasurementForm.fields(emptyList(), emptyList(), draft).map { it.key }.toSet()
    require(draft.typed.all { (key, value) -> value.isBlank() || key in fields })
    // Give the first real measurement an ordinary, preassigned GUID. This is the submit's proof after
    // restart, not an extra field or a change to the wire format. It is persisted with the whole photo transaction.
    var first = receiptId?.let { requireNotNull(guid(it)) }
    val writing = context.copy(newId = { first?.also { first = null } ?: context.newId() })
    val measured = MeasurementEntries(writing, role, draft.danish).withNote(latest, draft, ownKinds)
    if (receiptId != null) require(measured.filterIsInstance<RecordWrite.New>().any {
        it.record.key.kind == RecordKinds.measurements.name && it.record.key.id == guid(receiptId)
    })
    return this + measured.drop(1) // the timeline entry itself is already in the photo plan
}

/** An unreadable or not-yet-loaded inbox is not evidence that leaving discards nothing. */
fun photoEntryNeedsConfirmation(loaded: Boolean, readFailed: Boolean, hasPhotos: Boolean, changed: Boolean): Boolean =
    !loaded || readFailed || hasPhotos || changed

/** Recovery proves the very measurement submit, not merely that the same photo was put on the same plant. */
fun photoEntrySaved(
    space: RecordSpace, type: SubjectType, subjectId: String, photoIds: List<String>, draft: MeasureDraft,
    receiptId: String?, photos: List<RawRecord>, entries: List<RawRecord>, measurements: List<RawRecord>, zone: TimeZone,
): Boolean {
    if (photoIds.isEmpty()) return false
    val wanted = photoIds.map { guid(it) ?: it }.toSet()
    fun RawRecord.onSubject() = key.space == space && !isDeleted() &&
        (guid(data.webField("subjectId").string) ?: data.webField("subjectId").string) == (guid(subjectId) ?: subjectId) &&
        data.webField("subjectType").string == type.name
    if (!wanted.all { id -> photos.any { it.key.kind == RecordKinds.photos.name && it.key.id == id && it.onSubject() } }) return false
    if (!draft.hasInput) {
        // Profile sheets with private draft photos have their own ownership proof. The shared
        // inbox also needs its own history receipt: another opening can choose these same photos.
        if (receiptId == null) return true
        val entry = entries.singleOrNull { it.key.kind == RecordKinds.timeline.name && it.key.id == guid(receiptId) && it.onSubject() }
            ?: return false
        val linked = entry.data.webField("photoIds") as? JsonArray ?: return false
        return linked.isNotEmpty() && linked.all { guid(it.string)?.let(wanted::contains) == true }
    }
    if (receiptId == null) return false
    val receipt = measurements.singleOrNull { it.key.kind == RecordKinds.measurements.name &&
        it.key.id == guid(receiptId) && it.onSubject() } ?: return false
    val entryId = guid(receipt.data.webField("entryId").string) ?: return false
    val entry = entries.singleOrNull { it.key.kind == RecordKinds.timeline.name && it.key.id == entryId && it.onSubject() } ?: return false
    // The receipt must be on the new history line containing the submitted photo(s), not on another day's reading.
    val linked = (entry.data.webField("photoIds") as? JsonArray).orEmpty().mapNotNull { guid(it.string) }.toSet()
    if (linked.isEmpty() || !wanted.containsAll(linked)) return false
    val own = draft.kinds.map { (id, kind) -> OwnKindChoice(id, kind.name, kind.length) }
    val units = MeasurementForm.fields(own, emptyList(), draft).associate { it.key to it.length }
    val expected = MeasurementForm.read(own, emptyList(), draft)
    if (expected.errors.isNotEmpty() || expected.values.isEmpty() ||
        expected.values.size != draft.typed.values.count { it.isNotBlank() }) return false
    // Compare exact decimal values in stored units (not floating point or localized strings).
    val actual = MeasurementForm.byEntry(measurements.filter { it.onSubject() }, zone, draft.danish)[entryId].orEmpty()
    return try {
        actual.all { units[it.key] == it.length } &&
            expected.values.associate { (it.kind?.name ?: it.ownKindId) to MeasurementAmount.readStored(it.value).display } ==
            actual.associate { it.key to MeasurementAmount.readStored(it.value).display }
    } catch (_: IllegalArgumentException) { false }
}
