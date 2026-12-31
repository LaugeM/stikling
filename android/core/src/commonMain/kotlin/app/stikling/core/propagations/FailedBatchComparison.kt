package app.stikling.core.propagations

import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.MIN_DAY
import app.stikling.core.model.PropagationCareKind
import app.stikling.core.model.Propagation
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.mentioning
import app.stikling.core.storage.select
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.number
import kotlinx.serialization.json.*
import kotlin.math.abs
import kotlin.math.roundToInt

/** Observations about a failed batch, not explanations for the failure. No records are written. */
sealed interface FailedBatchFact {
    data class Medium(val here: GrowingMedium, val same: Int, val most: GrowingMedium, val count: Int) : FailedBatchFact
    data class Aid(val name: String, val usedHere: Boolean, val rootedWith: Int) : FailedBatchFact
    data class Month(val here: Int, val around: Int, val most: Int, val count: Int) : FailedBatchFact
    data class Water(val here: Int?, val usual: Int, val compared: Int) : FailedBatchFact
}

data class FailedBatchComparison(val batchId: String, val rooted: Int, val facts: List<FailedBatchFact>) {
    companion object { const val minimumRooted = 3 }
}

private data class Sample(
    val id: String, val rooted: LocalDate?,
    val medium: GrowingMedium?, val aids: Set<String>?, val start: LocalDate?, val end: LocalDate?,
) {
    val changesWater get() = medium?.let { PropagationCareKind.ChangedWater in PropagationCareWrites.kindsFor(it) } == true
}

/** As on web, missing setup choices use their model defaults; unknown ones cannot support an observation. */
private fun JsonObject.sample(p: Propagation, rooted: LocalDate?): Sample {
    val rawAids = webField("rootingAids")
    val aids = when (rawAids) {
        null, JsonNull -> emptySet()
        is JsonArray -> try {
            // StoredJson.WithoutNulls drops a null list member but preserves the other aids beside it.
            JsonObject(mapOf("rootingAids" to JsonArray(rawAids.filterNot { it == JsonNull }))).batchList("rootingAids").toSet()
        } catch (_: IllegalArgumentException) { null }
        else -> null
    }
    return Sample(p.id, rooted, value("medium", GrowingMedium.Water), aids,
        p.startedOn.takeUnless { it == MIN_DAY }, p.finishedOn)
}

private fun <T : Comparable<T>> List<T>.most(): Map.Entry<T, Int> = groupingBy { it }.eachCount().entries
    .minWith(compareByDescending<Map.Entry<T, Int>> { it.value }.thenBy { it.key })

/** Snapshot of one failure and its rooted peers. The list loader already has the whole collection before filtering. */
internal class FailedBatchGroup private constructor(private val failed: Sample, private val peers: List<Sample>) {
    companion object {
        fun from(rows: List<Pair<Propagation, JsonObject>>): Map<String, FailedBatchGroup> {
            val failedTypes = rows.mapNotNull { (p, fields) ->
                if (p.stage == PropagationStage.Failed) fields.value("type", PropagationType.Cutting) else null
            }.toSet()
            if (failedTypes.isEmpty()) return emptyMap()
            val failed = mutableListOf<Pair<PropagationType, Sample>>()
            val rooted = mutableMapOf<PropagationType, MutableList<Sample>>()
            for ((p, fields) in rows) {
                val type = fields.value("type", PropagationType.Cutting)?.takeIf(failedTypes::contains) ?: continue
                val stage = fields.value("stage", PropagationStage.Started) ?: continue
                val root = fields.day("rootedOn")
                if (stage == PropagationStage.Failed) failed += type to fields.sample(p, root)
                else if (stage == PropagationStage.Rooted || root != null || p.pottedUpCount > 0) {
                    rooted.getOrPut(type) { mutableListOf() } += fields.sample(p, root)
                }
            }
            return failed.associate { (type, sample) -> sample.id to FailedBatchGroup(sample, rooted[type].orEmpty()) }
        }
    }

    /** Read care once: the profile's own diary plus just the water changes needed for this comparison. */
    suspend fun careRows(loader: PropagationLoader): List<RawRecord> {
        val ids = if (failed.changesWater) peers.filter { it.changesWater }.mapTo(mutableSetOf()) { it.id } else emptySet()
        if (ids.size < FailedBatchComparison.minimumRooted) {
            return loader.store.mentioning(loader.space, RecordKinds.propagationCareLogs.name, failed.id)
        }
        return loader.store.select(loader.space, RecordKinds.propagationCareLogs.name) { row ->
            val fields = row.data
            val owner = fields.id("propagationId")
            row.takeIf { !fields.batchPresent("deletedAt") && (owner == failed.id ||
                (owner in ids && fields.value("kind", PropagationCareKind.Watered) == PropagationCareKind.ChangedWater)) }
        }
    }

    fun comparison(care: List<RawRecord>): FailedBatchComparison = compare(failed, peers, care)
}

private fun compare(failed: Sample, peers: List<Sample>, care: List<RawRecord>): FailedBatchComparison {
    val count = peers.size
    if (count < FailedBatchComparison.minimumRooted) return FailedBatchComparison(failed.id, count, emptyList())
    val facts = buildList {
        val media = peers.mapNotNull { it.medium }
        if (failed.medium != null && media.size == count) {
            val same = media.count { it == failed.medium }
            if (same <= count * 0.25) {
                val most = media.most()
                add(FailedBatchFact.Medium(failed.medium, same, most.key, most.value))
            }
        }
        if (failed.aids != null && peers.none { it.aids == null }) for (aid in PropagationFormRow.aids) {
            val with = peers.count { aid in it.aids.orEmpty() }
            val here = aid in failed.aids
            if ((here && with <= count * 0.25) || (!here && with >= count * 0.75)) add(FailedBatchFact.Aid(aid, here, with))
        }
        // Do not turn a missing start date into a recorded January start.
        val month = failed.start?.month?.number
        val months = peers.mapNotNull { it.start?.month?.number }
        if (month != null && months.size == count) {
            val around = months.count { abs(it - month) <= 1 || abs(it - month) == 11 }
            if (around <= count * 0.25) {
                val most = months.most()
                add(FailedBatchFact.Month(month, around, most.key, most.value))
            }
        }
        if (failed.changesWater) {
            val waterPeers = peers.filter { it.changesWater }
            if (waterPeers.size >= FailedBatchComparison.minimumRooted) waterFact(failed, waterPeers, care)?.let(::add)
        }
    }
    return FailedBatchComparison(failed.id, count, facts)
}

private fun waterFact(failed: Sample, peers: List<Sample>, care: List<RawRecord>): FailedBatchFact.Water? {
    val changes = care.mapNotNull { raw -> with(raw.data) {
        if (batchPresent("deletedAt") || value("kind", PropagationCareKind.Watered) != PropagationCareKind.ChangedWater) return@mapNotNull null
        val id = id("propagationId") ?: return@mapNotNull null
        day("occurredOn")?.let { id to it }
    } }.groupBy({ it.first }, { it.second })
    // WaterChangeLog.DaysBetween: duration divided by distinct logged days, not the mean of successive date gaps.
    fun gap(sample: Sample, end: LocalDate?): Double? {
        val start = sample.start ?: return null
        val days = changes[sample.id]?.toSet() ?: return null
        val span = start.daysUntil(end ?: days.max())
        return if (span > 0) span.toDouble() / days.size else null
    }
    val gaps = peers.mapNotNull { gap(it, it.rooted ?: it.end) }.sorted()
    if (gaps.size < FailedBatchComparison.minimumRooted) return null
    val middle = gaps.size / 2
    val usual = if (gaps.size % 2 == 0) (gaps[middle - 1] + gaps[middle]) / 2 else gaps[middle]
    val usualDays = usual.roundToInt()
    if (failed.id !in changes) {
        val ran = failed.start?.let { start -> failed.end?.let(start::daysUntil) } ?: return null
        return if (ran >= usual * 2 && usualDays >= 2) FailedBatchFact.Water(null, usualDays, gaps.size) else null
    }
    val here = gap(failed, failed.end) ?: return null
    val far = here >= usual * 1.5 || here * 1.5 <= usual
    return if (far && abs(here.roundToInt() - usualDays) >= 2) FailedBatchFact.Water(here.roundToInt(), usualDays, gaps.size) else null
}
