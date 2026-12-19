package app.stikling.core.plants

import app.stikling.core.care.CareKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

data class PlantHistory(val notes: List<PlantNote>, val care: List<PlantCare>)
data class PlantNote(val id: String, val at: Instant?, val text: String)
data class PlantCare(
    val id: String,
    val day: LocalDate?,
    val kind: CareKind? = null,
    val customName: String? = null,
    val moisture: Int? = null,
    val reservoir: Int? = null,
    val feed: String? = null,
    val notes: String? = null,
    val lookedOver: Boolean = false,
)

internal suspend fun PlantReader.readHistory(id: String, zone: TimeZone): PlantHistory {
    val visits = mutableListOf<PlantCare>()
    val notes = live(RecordKinds.timeline) { key, data ->
        if (data.plantId() != id) return@live null
        val at = timestamp(data.text("occurredAt"), zone)
        // A visit is a generated change line. Its English fallback isn't a personal note.
        if (data.text("event") == "LookedOver") {
            visits += PlantCare("visit-$key", at?.toLocalDateTime(zone)?.date, lookedOver = true)
            return@live null
        }
        when (data.text("kind")) {
            "Note", "Photo" -> data.text("text")?.let { PlantNote(key, at, it) }
            else -> null
        }
    }.sortedByDescending { it.at }
    val care = live(RecordKinds.careLogs) { key, data ->
        if (guid(data.text("plantId")) != id) return@live null
        val kind = CareKind.entries.firstOrNull { it.name.equals(data.text("kind"), true) }
        PlantCare(
            key, data.day("occurredOn"), kind, data.text("ownKindName"),
            (data["moisture"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..10 },
            (data["reservoirLevel"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..100 },
            data.text("feedName"), data.text("notes"),
        )
    }
    return PlantHistory(notes, (care + visits).sortedByDescending { it.day })
}
