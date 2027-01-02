package app.stikling.core.crosses

import app.stikling.core.catalogueprint.botanicalName
import app.stikling.core.model.*
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.PlantNames
import app.stikling.core.propagations.Batch
import app.stikling.core.propagations.value
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isWebField
import app.stikling.core.storage.webField
import app.stikling.core.sync.string
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** The same facts as PropagationCard and PlantTile when shown under a cross or seed lot.
 * Only presentation: an unfamiliar record still keeps its original link. */
data class SeedlingCardFacts(
    val subtitle: String?, val batch: Batch?, val favourite: Boolean, val quarantine: Boolean,
    val dormant: Boolean, val spare: String?,
)

private enum class CardSpare { CuttingsToSpare, UpForSwap }

fun BreedingPages.cardFacts(row: RawRecord, today: LocalDate, everyday: EverydayNameBook?): SeedlingCardFacts {
    val o = row.data
    fun text(k: String) = o.webField(k).string
    val isBatch = row.key.kind == "propagations"
    val q = text("nameQualifier")?.let { DotNetEnum.parse(it, NameQualifier.entries) }
    val botanical = if (text("nickname").isNullOrBlank()) null else
        botanicalName(text("genus"), text("species"), text("cultivar"), q, text("nameNote"))
    val subtitle = botanical ?: everyday?.of(text("genus"), PlantNames.speciesToLookUp(text("species"), q?.name), text("cultivar"))
    // Match the ordinary batch list's tolerant handling of future stage/type/medium values.
    val batch = if (!isBatch) null else try {
        val safe = JsonObject(o.filterKeys { k -> listOf("stage", "type", "medium").none { k.isWebField(it) } } + mapOf(
            "stage" to JsonPrimitive((o.value("stage", PropagationStage.Started) ?: PropagationStage.Started).name),
            "type" to JsonPrimitive((o.value("type", PropagationType.Cutting) ?: PropagationType.Other).name),
            "medium" to JsonPrimitive((o.value("medium", GrowingMedium.Water) ?: GrowingMedium.Other).name),
        ))
        RecordReader(zone).decode<Propagation>(safe)?.let {
            Batch(it, o, emptyList(), emptyList(), null, null, false, null, today, language, everyday)
        }
    } catch (_: IllegalArgumentException) { null }
    val inCollection = !isBatch && o.value("status", PlantStatus.Active) == PlantStatus.Active &&
        o.webField("livesElsewhere") != JsonPrimitive(true) && row.ref("pottedWithPlantId") == null
    return SeedlingCardFacts(subtitle, batch, !isBatch && o.webField("favourite") == JsonPrimitive(true),
        !isBatch && text("quarantinedSince") != null, inCollection && text("dormantSince") != null,
        text("spare")?.takeIf { inCollection }?.let { DotNetEnum.parse(it, CardSpare.entries)?.name })
}
