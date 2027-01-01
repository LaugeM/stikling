package app.stikling.core.propagations

import app.stikling.core.backup.plantName
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.Places
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** A read-only link. Never construct a destination from a name or from a conflicting wire id. */
data class BatchChild(val id: String, val name: String, val status: PlantStatus?, val statusWire: String?,
    val pottedWith: Boolean, val elsewhere: Boolean, val livesWith: String?, val room: String?)

internal fun batchChild(raw: RawRecord, space: RecordSpace, batchId: String, language: String, places: Places?): BatchChild? {
    val o = raw.data
    if (raw.key.space != space || raw.key.kind != RecordKinds.plants.name || !raw.isLiveForLinks() ||
        o.id("id") != raw.key.id || o.id("fromPropagationId") != batchId) return null
    return BatchChild(raw.key.id, o.plantName(raw.key.id, language), o.value("status", PlantStatus.Active),
        (o.webField("status") as? JsonPrimitive)?.contentOrNull, o.id("pottedWithPlantId") != null, (o.webField("livesElsewhere") as? JsonPrimitive)?.booleanOrNull == true,
        o.text("livesWith"), places?.nameOf(o.id("placeId")))
}

internal fun orderedBatchChildren(rows: List<BatchChild>, finished: Boolean, language: String): List<BatchChild> {
    val names = displayNameOrder(language)
    return rows.sortedWith { a, b ->
        val order = if (finished) (a.status != PlantStatus.Active).compareTo(b.status != PlantStatus.Active) else 0
        if (order != 0) order else names.compare(a.name, b.name)
    }
}

internal suspend fun PropagationLoader.childLinks(batch: Batch, language: String): List<BatchChild> =
    orderedBatchChildren(store.select(space, RecordKinds.plants.name) { batchChild(it, space, batch.id, language, batch.places) },
        !batch.propagation.isActive, language)

/** Same latest day as PropagationCareService.Latest, using the profile's already scoped, undeleted care rows. */
data class BatchWaterFacts(val watered: LocalDate?, val changed: LocalDate?, val interval: Int?, val offerReminder: Boolean)

fun batchWaterFacts(care: List<BatchCare>, medium: GrowingMedium, interval: Int?, active: Boolean, mayEdit: Boolean): BatchWaterFacts {
    fun latest(kind: PropagationCareKind) = care.asSequence().filter { it.kind == kind }.maxOfOrNull { it.day }
    val takesChanges = medium == GrowingMedium.Water || medium == GrowingMedium.CormRiser
    return BatchWaterFacts(latest(PropagationCareKind.Watered), latest(PropagationCareKind.ChangedWater),
        interval.takeIf { takesChanges }, takesChanges && interval == null && active && mayEdit)
}
