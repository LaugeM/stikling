package app.stikling.core.stats

import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.propagations.BatchFormChecks
import app.stikling.core.propagations.OutcomeFailure
import app.stikling.core.storage.*
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.math.*

data class ResultsRow(val batches:Int,val succeeded:Int,val failed:Int,val growing:Int,val days:List<Int>) {
    val decided get() = succeeded + failed
    val rate get() = if (decided == 0) null else succeeded.toDouble() / decided
    val percent get() = rate?.let(::webPercent)
    val showBar get() = decided >= 5
    val roundedDays get() = days.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
}
// The web formats the Double itself with P0. Multiplying it by 100 first can
// round a value just above or below a half to an artificial tie.
private fun webPercent(rate: Double): Int {
    val scaled = rate * 100
    val midpoint = floor(scaled) + 0.5
    if (scaled != midpoint) return round(scaled).toInt()

    // Compare 100 * rate with the midpoint using 64 + 32 + 4. Each power-of-two
    // scale is exact, and each subtraction is between values within a factor of two.
    val residual = ((rate * 64 - midpoint) + rate * 32) + rate * 4
    return when {
        residual > 0 -> ceil(midpoint).toInt()
        residual < 0 -> floor(midpoint).toInt()
        else -> round(midpoint).toInt() // A true tie rounds to the even integer.
    }
}

data class SplitRow(val code:Int,val row:ResultsRow)
data class AidRows(val code:Int,val with:ResultsRow,val without:ResultsRow)
data class FailureText(val total:Int,val reasons:List<Pair<OutcomeFailure?,Int>>,val mostlyAt:String?)
data class ResultsPage(
    val overall:ResultsRow?, val medium:List<SplitRow>,val type:List<SplitRow>,val aids:List<AidRows>,
    val drying:List<SplitRow>,val water:List<SplitRow>,val loss:FailureText?,val lossByMedium:Map<Int,FailureText>,
    val differences:Map<String,List<String>>, internal val readyInputs:List<RawRecord>,
) {
    val readyStartType get() = type.firstOrNull()?.code
    val readyStartMedium get() = medium.firstOrNull()?.code
    fun readyBy(typeCode:Int,mediumCode:Int,date:String?,today:LocalDate) = BatchFormChecks.readyBy(
        PropagationType.entries.getOrNull(typeCode)?.name ?: typeCode.toString(),
        GrowingMedium.entries.getOrNull(mediumCode)?.name ?: mediumCode.toString(),date,today,readyInputs)
}

internal fun List<Batch>.row() = ResultsRow(size,sumOf { it.succeeded },sumOf { it.failed },sumOf { it.growth },
    mapNotNull { it.days }.sorted())
internal fun Map<Int,List<Batch>>.split() = map { SplitRow(it.key,it.value.row()) }
    .sortedWith(compareByDescending<SplitRow> { it.row.batches }.thenBy { it.code })

internal fun results(prop:List<JsonObject>, places:List<JsonObject>, care:List<JsonObject>, timeline:List<JsonObject>, zone:TimeZone):ResultsPage {
    val bs = prop.filterNot { it.gone(zone) }.map { it.readBatch("en") }
    val directory = Places(places.filter { !it.gone(zone) || it.idAt("mergedIntoId") != null }.map { row ->
        Place(id=row.id(), createdAt=row.at("createdAt",zone), deletedAt=if (row.gone(zone)) row.at("deletedAt",zone) else null,
            mergedIntoId=row.idAt("mergedIntoId"))
    })
    val medium = bs.groupBy { it.medium }; val type = bs.groupBy { it.type }
    val aids = Aid.entries.map { it.ordinal to bs.partition { b -> it.ordinal in b.aids } }
        .filter { it.second.first.isNotEmpty() }.sortedByDescending { it.second.first.size }
    val dried = bs.groupBy { it.dryGroup }.takeIf { bs.any { it.dryGroup > 0 } }.orEmpty().toSortedList()
    val changes = care.filter { !it.gone(zone) && enumCode<PropagationCareKind>(it.webField("kind"),0) == PropagationCareKind.ChangedWater.ordinal }
        .groupBy({ it.idAt("propagationId") }, { it.date("occurredOn") ?: MIN_DAY })
    val water = bs.filter { it.medium == GrowingMedium.Water.ordinal || it.medium == GrowingMedium.CormRiser.ordinal }.mapNotNull { b ->
        val days = changes[b.id]?.distinct() ?: return@mapNotNull null
        val span = b.start.daysUntil(b.root ?: b.finish ?: days.max())
        if (span <= 0) return@mapNotNull null
        val gap = span.toDouble()/days.size
        (if (gap < 3.5) 0 else if (gap < 7.5) 1 else 2) to b
    }.groupBy({it.first},{it.second}).takeIf { it.size >= 2 }.orEmpty().toSortedList()
    val events = timeline.filterNot { it.gone(zone) }.map { it.event(zone) }.filter { it.failed }.groupBy { it.subject }
    val dimensions = listOf("Medium","Type","Plant","StartMonth","RootingAids","Drying","Place")
    fun differing(groups:List<List<Batch>>, about:String):List<String> = dimensions.filter { dim ->
        if (dim == about) return@filter false
        val tops = groups.mapNotNull { group ->
            val counts = group.mapNotNull { b -> when(dim) {
                "Medium" -> b.medium.toString(); "Type" -> b.type.toString()
                "Plant" -> b.genus?.trim()?.lowercase()?.ifEmpty { null }
                "StartMonth" -> b.start.month.ordinal.toString()
                "RootingAids" -> b.aids.distinct().sorted().joinToString(",")
                "Drying" -> b.dryGroup.toString(); else -> directory.find(b.place)?.id
            } }.groupingBy { it }.eachCount()
            val n = counts.values.maxOrNull() ?: return@mapNotNull null
            counts.filterValues { it == n }.keys
        }
        tops.indices.any { i -> (i+1 until tops.size).any { j ->
            tops[i].none { a -> tops[j].any { b -> if (dim != "StartMonth") a == b else
                abs(a.toInt()-b.toInt()).let { min(it,12-it) <= 1 } } }
        } }
    }
    val acrossAids = aids.flatMap { differing(listOf(it.second.first,it.second.second),"RootingAids") }.toSet()
    return ResultsPage(bs.takeIf { it.isNotEmpty() }?.row(),medium.split(),type.split(),
        aids.map { (id,g) -> AidRows(id,g.first.row(),g.second.row()) },dried.map { SplitRow(it.first,it.second.row()) },
        water.map { SplitRow(it.first,it.second.row()) },loss(bs,events,zone),
        medium.mapNotNull { (k,g) -> loss(g,events,zone)?.let { k to it } }.toMap(),
        mapOf("Medium" to differing(medium.values.toList(),"Medium"),"RootingAids" to dimensions.filter { it in acrossAids },
            "Drying" to differing(dried.map { it.second },"Drying"),"WaterChanges" to differing(water.map { it.second },"WaterChanges")),
        bs.map { b ->
            // The existing form helper reads these exact names. This view never leaves memory.
            val view=buildJsonObject {
                put("id",b.id);put("type",PropagationType.entries.getOrNull(b.type)?.name ?: b.type.toString())
                put("medium",GrowingMedium.entries.getOrNull(b.medium)?.name ?: b.medium.toString())
                put("startedOn",b.start.toString());put("rootedOn",b.root?.toString())
            }
            RawRecord.read(RecordSpace(RecordOwner.Collection,"stats-view"),"propagations",view.toString(),view)
        })
}

private fun Map<Int,List<Batch>>.toSortedList() = toList().sortedBy { it.first }

private fun loss(bs:List<Batch>,events:Map<String?,List<Event>>,zone:TimeZone):FailureText? {
    val counts = mutableMapOf<OutcomeFailure?,Int>(); val stages = mutableMapOf<String,Int>()
    fun add(r:OutcomeFailure?,n:Int) { if (n > 0) counts[r]=(counts[r] ?: 0)+n }
    for (b in bs.filter { it.failed > 0 }) {
        // FailureResults processes oldest losses first, preserving the web repository's
        // newest-created-first order for losses that occurred at the same instant.
        val entries = events[b.id].orEmpty().sortedWith(compareBy<Event> { it.at }.thenByDescending { it.createdAt })
        val units = entries.map { e -> e.units?.coerceAtLeast(0) ?: Regex("^([0-9]+) failed").find(e.text.orEmpty())
            ?.groupValues?.get(1)?.toIntOrNull() ?: 1 }.toMutableList()
        var excess = units.sum() - b.failed
        for (i in entries.indices.sortedBy { entries[it].reason != null }) {
            if (excess <= 0) break
            val cut = min(excess,units[i]); units[i]-=cut; excess-=cut
        }
        for ((i,e) in entries.withIndex()) {
            val day = e.at.day(zone); val stage = when {
                b.root != null && day >= b.root -> "AfterRooting"
                b.first != null && day >= b.first -> "WhileRooting"
                else -> "BeforeRooting"
            }
            add(e.reason,units[i]); if (units[i] > 0) stages[stage]=(stages[stage] ?: 0)+units[i]
        }
        add(null,b.failed-units.sum())
    }
    val order = stages.entries.sortedByDescending { it.value }
    val main = order.firstOrNull()?.takeIf { it.value != order.getOrNull(1)?.value }?.key
    val reasons = counts.toList().sortedWith(compareBy<Pair<OutcomeFailure?,Int>> { it.first == null }.thenByDescending { it.second }.thenBy { it.first?.ordinal })
    return if (counts.isEmpty()) null else FailureText(counts.values.sum(), reasons,main)
}
