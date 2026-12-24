package app.stikling.core.propagations

import app.stikling.core.model.timelineFields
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
)

data class BatchCare(
    val day: LocalDate,
    val created: Instant?,
    val kind: PropagationCareKind?,
    val moisture: Int?,
    val feed: String?,
)

data class BatchHistory(val entries: List<BatchEntry>, val care: List<BatchCare>)

/** Only load the history when a profile opens. Photos have their own dated strip. */
suspend fun PropagationLoader.history(batch: Batch, danish: Boolean = false): BatchHistory {
    val photos = batch.photos.mapTo(mutableSetOf()) { it.id }
    val measures = MeasurementForm.byEntry(store.mentioning(space, RecordKinds.measurements.name, batch.id), zone, danish)
    val entries = store.mentioning(space, RecordKinds.timeline.name, batch.id).mapNotNull { raw ->
        val data = timelineFields(raw.data)
        if (!data.ownEntry() || data.id("subjectId") != batch.id) return@mapNotNull null
        val ids = data["photoIds"] as? JsonArray
        val text = data.text("text")
        val lines = (data["lines"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        if (text == null && lines.isEmpty() && !ids.isNullOrEmpty() && ids.none { guid(it.string) in photos } && raw.key.id !in measures) {
            return@mapNotNull null
        }
        val occurred = timestamp(data.text("occurredAt"), zone)
        BatchEntry(raw.key.id, occurred?.toLocalDateTime(zone)?.date, occurred,
            timestamp(data.text("createdAt"), zone), text, data.value("kind", TimelineKind.Created),
            TimelineEvent.entries.find { it.name.equals(data.text("event"), true) }, lines,
            measures[raw.key.id].orEmpty())
    }.sortedWith(compareByDescending<BatchEntry> { it.occurred }.thenByDescending { it.created })

    val care = store.mentioning(space, RecordKinds.propagationCareLogs.name, batch.id).mapNotNull { raw ->
        val data = raw.data
        if (data.batchPresent("deletedAt") || data.id("propagationId") != batch.id) return@mapNotNull null
        BatchCare(data.day("occurredOn") ?: return@mapNotNull null, timestamp(data.text("createdAt"), zone),
            data.value("kind", PropagationCareKind.Watered), data.int("moisture"), data.text("feedName"))
    }.sortedWith(compareByDescending<BatchCare> { it.day }.thenByDescending { it.created })
    return BatchHistory(entries, care)
}
