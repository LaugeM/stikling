package app.stikling.core.propagations

import app.stikling.core.shelves.HistoryShelfPhoto
import app.stikling.core.shelves.shelfHistory
import app.stikling.core.plantform.LineageNotes
import app.stikling.core.model.historyLines
import app.stikling.core.model.timelineFields
import app.stikling.core.plants.ProfileGeneration
import app.stikling.core.plants.batchProfileGeneration
import app.stikling.core.plants.correctableEntry
import app.stikling.core.plants.measuredEntry
import app.stikling.core.plants.storedMentions
import app.stikling.core.plants.writtenByApp
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.forSubject
import app.stikling.core.storage.mentioning
import app.stikling.core.care.TimelineKind
import app.stikling.core.measurements.EntryMeasure
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.model.PropagationCareKind
import app.stikling.core.model.TimelineEvent
import app.stikling.core.sync.*
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

data class BatchEntry(
    val id: String,
    val day: LocalDate?,
    val occurred: Instant?,
    val created: Instant?,
    val text: String?,
    val kind: TimelineKind?,
    val event: TimelineEvent?,
    val lines: List<JsonObject>,
    val measures: List<EntryMeasure> = emptyList(),
    val hasPhotos: Boolean = false,
    /** Whether this person may delete it. */
    val canChange: Boolean = false,
    /** The day a note comes back, also after it is ticked Done. */
    val comesBackOn: LocalDate? = null,
    /** Whether it has come back and been ticked Done. */
    val cameBack: Boolean = false,
    /** The mentions as they are stored, for a correction to keep with the text. */
    val mentions: List<JsonObject> = emptyList(),
    val pictureIds: List<String> = emptyList(),
) {
    val isMeasured get() = measuredEntry(kind, event)
    val canCorrect get() = canChange && day != null && correctableEntry(kind, event)
}

data class BatchCare(
    val day: LocalDate,
    val created: Instant?,
    val kind: PropagationCareKind?,
    val moisture: Int?,
    val feed: String?,
)

data class BatchHistory(
    val entries: List<BatchEntry>,
    val care: List<BatchCare>,
    val failedComparison: FailedBatchComparison? = null,
    val shelfPhotos: List<HistoryShelfPhoto> = emptyList(),
    val generation: ProfileGeneration? = null,
    val origin: LineageNotes.Fact? = null,
    val children: List<BatchChild> = emptyList(),
    val profile: BatchProfileFacts = BatchProfileFacts(),
)

/**
 * Only load the history when a profile opens. Photos have their own dated strip. [person] and [role] decide which
 * entries can be changed.
 */
suspend fun PropagationLoader.history(
    batch: Batch, danish: Boolean = false, person: String? = null, role: CollectionRole = CollectionRole.Viewer,
): BatchHistory {
    val photos = batch.photos.mapTo(mutableSetOf()) { it.id }
    val measures = MeasurementForm.byEntry(store.mentioning(space, RecordKinds.measurements.name, batch.id), zone, danish,
        MeasurementForm.kindNames(store.list(space, RecordKinds.ownMeasureKinds.name)))
    val entries = store.forSubject(space, RecordKinds.timeline.name, batch.id).mapNotNull { raw ->
        val entry = batchEntry(raw, batch.id, person, role) ?: return@mapNotNull null
        val ids = photoIds(raw)
        if (entry.text == null && entry.lines.isEmpty() && ids.isNotEmpty() && ids.none { it in photos } && raw.key.id !in measures) {
            return@mapNotNull null
        }
        val visible = ids.filterNotNull().filter { it in photos }.distinct()
        entry.copy(measures = measures[raw.key.id].orEmpty(), hasPhotos = visible.isNotEmpty(), pictureIds = visible)
    }.sortedWith(compareByDescending<BatchEntry> { it.occurred }.thenByDescending { it.created })

    val careRows = batch.failedGroup?.careRows(this) ?: store.mentioning(space, RecordKinds.propagationCareLogs.name, batch.id)
    val care = careRows.mapNotNull { raw ->
        val data = raw.data
        if (data.batchPresent("deletedAt") || data.id("propagationId") != batch.id) return@mapNotNull null
        BatchCare(data.day("occurredOn") ?: return@mapNotNull null, timestamp(data.text("createdAt"), zone),
            data.value("kind", PropagationCareKind.Watered), data.int("moisture"), data.text("feedName"))
    }.sortedWith(compareByDescending<BatchCare> { it.day }.thenByDescending { it.created })
    val language = if (danish) "da" else "en"
    val profile = profileFacts(batch, language)
    return BatchHistory(
        entries, care,
        failedComparison = batch.failedGroup?.comparison(careRows),
        shelfPhotos = shelfHistory(store, space, zone, app.stikling.core.care.SubjectType.Propagation, batch.id),
        generation = batchProfileGeneration(batch, language),
        children = profile.children,
        profile = profile,
        origin = if (batch.parentId == null) null else LineageNotes.read(store, space, language).propagation(batch.id).fact,
    )
}

/** One entry of a propagation as it is stored now, or null when it is gone. */
suspend fun PropagationLoader.entry(
    batchId: String, entryId: String, danish: Boolean, person: String?, role: CollectionRole,
): BatchEntry? {
    val raw = store.find(RecordKey(space, RecordKinds.timeline.name, entryId)) ?: return null
    val entry = batchEntry(raw, batchId, person, role) ?: return null
    val measures = MeasurementForm.byEntry(store.mentioning(space, RecordKinds.measurements.name, batchId), zone, danish,
        MeasurementForm.kindNames(store.list(space, RecordKinds.ownMeasureKinds.name)))
    val hasPhotos = photoIds(raw).filterNotNull().any { id ->
        store.find(RecordKey(space, RecordKinds.photos.name, id))?.let { !it.data.batchPresent("deletedAt") } == true
    }
    return entry.copy(measures = measures[raw.key.id].orEmpty(), hasPhotos = hasPhotos)
}

/** The entry itself, without its photos and measurements. */
private fun PropagationLoader.batchEntry(raw: RawRecord, batchId: String, person: String?, role: CollectionRole): BatchEntry? {
    val data = timelineFields(raw.data)
    if (!data.ownEntry() || data.id("subjectId") != batchId) return null
    val occurred = timestamp(data.text("occurredAt"), zone)
    val kind = data.value("kind", TimelineKind.Created)
    val event = TimelineEvent.entries.find { it.name.equals(data.text("event"), true) }
    // As on the web, the line a propagation started with has nothing to open either
    val canChange = kind != TimelineKind.Created && !writtenByApp(data, kind, event) &&
        HelperSync.maySend(raw.key.kind, raw.json, person.orEmpty(), role)
    return BatchEntry(raw.key.id, occurred?.toLocalDateTime(zone)?.date, occurred,
        timestamp(data.text("createdAt"), zone), data.text("text"), kind, event,
        historyLines(data), canChange = canChange,
        comesBackOn = data.day("comesBackOn").takeIf { kind == TimelineKind.Note },
        cameBack = kind == TimelineKind.Note &&
            data.day("comesBackOn") != null && data.day("cameBackDoneOn") != null,
        mentions = storedMentions(data))
}

private fun photoIds(raw: RawRecord) = (timelineFields(raw.data)["photoIds"] as? JsonArray).orEmpty().map { guid(it.string) }
