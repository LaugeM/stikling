package app.stikling.core.propagations

import app.stikling.core.PropagationAge
import app.stikling.core.model.PropagationType
import app.stikling.core.plantform.NumberClash
import app.stikling.core.plantform.PlantFormChecks
import app.stikling.core.plantform.PlantFormRecords
import app.stikling.core.plants.DescribeConditions
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.describePlace
import app.stikling.core.rooms.WindowDirection
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.storage.select
import app.stikling.core.storage.RawRecord
import kotlinx.datetime.LocalDate

data class BatchSeller(val id: String, val name: String)
data class BatchDuration(val days: Int?, val firstSign: Int?)
data class BatchProfileFacts(
    val children: List<BatchChild> = emptyList(),
    val clashes: List<NumberClash> = emptyList(),
    val seller: BatchSeller? = null,
    val conditions: DescribeConditions? = null,
    val windows: List<WindowDirection> = emptyList(),
    val setup: CuttingSetup = CuttingSetup(),
)

fun Batch.duration(fallbackEnd: LocalDate? = null): BatchDuration? {
    if (propagation.isActive) return null
    val age = PropagationAge(started ?: return null)
    val first = if (propagation.type == PropagationType.Seed) firstSeedling else firstRoot
    val end = propagation.finishedOn ?: fallbackEnd
    return BatchDuration(end?.let(age::daysSinceStart), first?.let(age::daysSinceStart) ?: daysToRoot)
}

internal suspend fun PropagationLoader.profileFacts(batch: Batch, language: String): BatchProfileFacts {
    val (conditions, windows) = PlantReader(store, space, zone).describePlace(batch.standingId, batch.placeRows)
    val seller = if (batch.parentPlant == null && (batch.sellerId != null || batch.source != null)) {
        val rows = store.list(space, "sellers")
        batchSeller(rows, zone, batch.sellerId, batch.source)?.takeIf { it.isLiveForLinks() }?.let { row ->
            row.data.text("name")?.let { BatchSeller(row.key.id, it) }
        }
    } else null

    // Find children and other plants with the same number in one pass.
    val number = batch.number
    val matches = mutableListOf<RawRecord>()
    val children = store.select(space, "plants") { row ->
        if (number != null && row.isLiveForLinks() && row.data.id("id") == row.key.id &&
            PlantFormChecks.number(row.data.text("collectionNumber")) == number) matches.add(row)
        batchChild(row, space, batch.id, language, batch.places)
    }
    val plants = PlantFormRecords(space, zone, mapOf("plants" to matches), null).plants
    val clashes = PlantFormChecks.clashes(number, batch.id, plants, batch.sameNumber, language)
    return BatchProfileFacts(orderedBatchChildren(children, !batch.propagation.isActive, language),
        clashes, seller, conditions, windows, cuttingSetup(batch, language))
}
