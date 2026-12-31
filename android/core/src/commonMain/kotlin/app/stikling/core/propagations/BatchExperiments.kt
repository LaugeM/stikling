package app.stikling.core.propagations

import app.stikling.core.model.DotNetText
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.PropagationType
import kotlin.math.roundToInt
import app.stikling.core.names.PlantNames
import app.stikling.core.today.sortName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import kotlinx.datetime.daysUntil

enum class ExperimentFactor { Medium, Type, Plant, StartMonth, RootingAids, Drying, Place }

/** A read-only view over the filtered batches: selecting for labels still uses the original flat list. */
class BatchExperiment internal constructor(val name: String, val started: LocalDate, val batches: List<Batch>) {
    private fun barDays(row: Batch) = row.daysToRoot ?: row.days.takeIf { row.propagation.isActive }
    private val longest = maxOf(1, batches.maxOf { barDays(it) ?: 0 })
    fun barShare(row: Batch): Float? = barDays(row)?.let { it.toFloat() / longest }

    val differences: List<ExperimentFactor> = ExperimentFactor.entries.filter { factor ->
        when (factor) {
            ExperimentFactor.Plant -> batches.varies { it.genusKey() } ||
                batches.filter { it.genusKey() != null }.groupBy { it.genusKey() }.values.any { group ->
                    group.varies { b -> PlantNames.speciesToLookUp(b.propagation.species, b.propagation.nameQualifier?.name)?.key() }
                }
            ExperimentFactor.StartMonth -> {
                val last = batches.maxOf { it.propagation.startedOn }
                (started.year != last.year || started.month != last.month) && started.daysUntil(last) > 14
            }
            else -> batches.varies { it.factorKey(factor) }
        }
    }

    private val byMedium = batches.groupBy { it.propagation.medium }
    val oneMedium: Boolean get() = byMedium.size == 1
    val eachHasOwnMedium: Boolean get() = byMedium.size == batches.size
    private fun keys(rows: List<Batch>) = labels.associateWith { f -> rows.mapTo(mutableSetOf()) { it.factorKey(f) } }
    private val allKeys = keys(batches)
    private val mediumKeys = byMedium.filterValues { it.size > 1 }.mapValues { keys(it.value) }

    /** Source order: distinguish first by place, then type, plant, aids, drying and start month. */
    fun distinguishingFactor(row: Batch): ExperimentFactor? {
        if (eachHasOwnMedium) return null
        val peers = mediumKeys[row.propagation.medium] ?: allKeys
        return labels.firstOrNull { f ->
            val key = row.factorKey(f)
            key != null && (f != ExperimentFactor.RootingAids || !row.experimentAids.isNullOrEmpty()) &&
                peers.getValue(f).size > 1
        }
    }

    private companion object {
        val labels = listOf(ExperimentFactor.Place, ExperimentFactor.Type, ExperimentFactor.Plant,
            ExperimentFactor.RootingAids, ExperimentFactor.Drying, ExperimentFactor.StartMonth)
    }
}

private fun String.key(): String? = DotNetText.trim(this).ifEmpty { null }?.let(DotNetText::lower)
private fun Batch.genusKey() = propagation.genus?.key()
private inline fun List<Batch>.varies(key: (Batch) -> String?) = mapNotNull(key).distinct().size > 1
private fun Batch.factorKey(f: ExperimentFactor): String? = when (f) {
    ExperimentFactor.Medium -> propagation.medium.name
    ExperimentFactor.Type -> propagation.type.name
    ExperimentFactor.Plant -> genusKey()
    ExperimentFactor.StartMonth -> propagation.startedOn.month.number.toString()
    ExperimentFactor.RootingAids -> experimentAids?.joinToString(",")
    ExperimentFactor.Drying -> when { (dryingHours ?: 0) <= 0 -> "0"; dryingHours!! < 24 -> "1"; else -> "2" }
    ExperimentFactor.Place -> experimentPlaceId
}

fun List<Batch>.experiments(language: String): List<BatchExperiment> =
    filter { it.experiment != null }.groupBy { DotNetText.ignoreCaseKey(it.experiment!!) }.values.map { group ->
        val first = group.minWith(compareBy<Batch> { it.propagation.startedOn }.thenBy { it.propagation.createdAt })
        BatchExperiment(first.experiment!!, first.propagation.startedOn, group.sortedWith(
            compareBy<Batch> { it.daysToRoot == null }.thenBy { it.daysToRoot ?: 0 }
                .thenBy { it.propagation.startedOn }.thenBy { it.displayName.sortName(language) }))
    }.sortedWith(compareByDescending<BatchExperiment> { it.started }.thenBy { it.name.sortName(language) })

/** Prepared on the worker. LazyColumn can request an item by index without registering every group on the UI thread. */
sealed class BatchListItem(val key: String) {
    class Heading(val experiment: BatchExperiment) : BatchListItem("experiment:${experiment.name}")
    class Entry(val batch: Batch, val experiment: BatchExperiment?) : BatchListItem(batch.id)
}

class BatchRows(val rows: List<Batch>, language: String) {
    val items: List<BatchListItem> = buildList {
        for (group in rows.experiments(language)) {
            add(BatchListItem.Heading(group))
            group.batches.forEach { add(BatchListItem.Entry(it, group)) }
        }
        rows.forEach { if (it.experiment == null) add(BatchListItem.Entry(it, null)) }
    }
}

data class MediumResult(
    val medium: GrowingMedium, val rooted: Int, val total: Int, val averageDays: Int?, val photo: BatchPhoto?,
)

data class ExperimentResult(
    val name: String, val seeds: Boolean, val running: Boolean, val rows: List<MediumResult>,
)

/** The share picture includes finished batches and batches hidden by search. */
fun PropagationList.experimentResult(name: String, language: String): ExperimentResult? {
    val key = DotNetText.ignoreCaseKey(name)
    val group = all.filter { it.experiment?.let(DotNetText::ignoreCaseKey) == key }
        .experiments(language).singleOrNull() ?: return null
    val rows = group.batches.groupBy { it.propagation.medium }.map { (medium, batches) ->
        val days = batches.mapNotNull { it.daysToRoot }
        val rooted = batches.sumOf {
            if (it.daysToRoot == null) 0 else (it.propagation.startedCount - it.propagation.failedCount).coerceAtLeast(0)
        }
        // The group is already sorted with the quickest rooted batches first.
        MediumResult(medium, rooted, batches.sumOf { it.propagation.startedCount },
            days.takeIf { it.isNotEmpty() }?.average()?.roundToInt(), batches.firstNotNullOfOrNull { it.chosenCover })
    }.sortedWith(compareByDescending<MediumResult> { if (it.total > 0) it.rooted.toDouble() / it.total else 0.0 }
        .thenBy { it.averageDays ?: Int.MAX_VALUE }.thenBy { it.medium.name.sortName(language) })
    return ExperimentResult(group.name, group.batches.all { it.propagation.type == PropagationType.Seed },
        group.batches.any { it.propagation.isActive }, rows)
}
