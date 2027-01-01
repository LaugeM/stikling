package app.stikling.core.propagations

import app.stikling.core.PropagationAge
import app.stikling.core.model.Propagation
import app.stikling.core.model.PropagationType
import app.stikling.core.model.RecordReader
import app.stikling.core.plantform.FormBatch
import app.stikling.core.plantform.NumberClash
import app.stikling.core.plantform.PlantFormChecks
import app.stikling.core.plantform.PlantFormRecords
import app.stikling.core.plants.DescribeConditions
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.describePlace
import app.stikling.core.rooms.WindowDirection
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.storage.select
import app.stikling.core.today.displayName
import kotlinx.datetime.LocalDate

data class BatchSeller(val id: String, val name: String)
data class BatchDuration(val days: Int?, val firstSign: Int?)
data class BatchProfileFacts(
    val clashes: List<NumberClash> = emptyList(),
    val seller: BatchSeller? = null,
    val conditions: DescribeConditions? = null,
    val windows: List<WindowDirection> = emptyList(),
)

fun Batch.duration(fallbackEnd: LocalDate? = null): BatchDuration? {
    if (propagation.isActive) return null
    val age = PropagationAge(started ?: return null)
    val first = if (propagation.type == PropagationType.Seed) firstSeedling else firstRoot
    val end = propagation.finishedOn ?: fallbackEnd
    return BatchDuration(end?.let(age::daysSinceStart), first?.let(age::daysSinceStart) ?: daysToRoot)
}

internal suspend fun PropagationLoader.profileFacts(batch: Batch, language: String): BatchProfileFacts {
    val (conditions, windows) = PlantReader(store, space, zone).describePlace(batch.standingId)
    val seller = if (batch.parentPlant == null && (batch.sellerId != null || batch.source != null)) {
        val rows = store.list(space, "sellers")
        batchSeller(rows, zone, batch.sellerId, batch.source)?.takeIf { it.isLiveForLinks() }?.let { row ->
            row.data.text("name")?.let { BatchSeller(row.key.id, it) }
        }
    } else null
    return BatchProfileFacts(numberClashes(batch, language), seller, conditions, windows)
}

private suspend fun PropagationLoader.numberClashes(batch: Batch, language: String): List<NumberClash> {
    val number = PlantFormChecks.number(batch.number) ?: return emptyList()
    suspend fun matching(kind: String) = store.select(space, kind) { row ->
        row.takeIf { it.key.id != batch.id && it.isLiveForLinks() &&
            PlantFormChecks.number(it.data.text("collectionNumber")) == number }
    }
    val plants = PlantFormRecords(space, zone, mapOf("plants" to matching("plants")), null).plants
    val reader = RecordReader(zone)
    val others = matching("propagations").mapNotNull { row ->
        val other = try { reader.decode<Propagation>(row.data) } catch (_: IllegalArgumentException) { null }
        other?.let { FormBatch(it.id, it.displayName(language), number) }
    }
    return PlantFormChecks.clashes(number, batch.id, plants, others, language)
}
