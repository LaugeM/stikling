package app.stikling.core.propagations

import app.stikling.core.measurements.webField
import app.stikling.core.plantform.FormProblem
import app.stikling.core.plantform.PlantFormError
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import kotlinx.datetime.LocalDate
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.*

/** What is wrong with a propagation. A number that can't be read and a place that is gone are the same as for a plant. */
enum class BatchFormProblem : FormProblem {
    NameNeeded, QualifierNeedsSpecies, QualifierNeedsGenus, NumberNotValid, CountsNegative, StartWithOne, CountBelowUsed,
    RootedBeforeStart, SignBeforeStart, SignFuture, CameUpNegative, CameUpMoreThanSown, SeedBeforeSown, SeedFuture, CormSize,
    DormantFuture, SwapNegative, WaterChangeDays, DryTime, PottedUpBelowPlants,
}

data class BatchReadyBy(val compared: Int, val usual: Int?, val slowest: Int?, val startBy: LocalDate?, val safeStartBy: LocalDate?)

/** What the form says is wrong, in the order the web says it. The writers check again what is written. */
object BatchFormChecks {
    fun problems(fields: JsonObject, today: LocalDate, dryInvalid: Boolean, editing: Boolean, plantsFromIt: Int): List<PlantFormError> = buildList {
        fun problem(what: BatchFormProblem, field: String? = null, number: Int? = null) { add(PlantFormError(what,field,number)) }
        val type = fields.batchText("type") ?: "Cutting"
        val stageFields = listOf("pottedUpCount","failedCount","givenAwayCount","splitOffCount").map { it to (fields.batchCount(it) ?: 0) }
        val initial = fields.batchCount("initialCount") ?: 1
        val qualifier = fields.batchText("nameQualifier")
        val genus = fields.batchText("genus")
        if (fields.batchText("nickname").isNullOrBlank() && genus.isNullOrBlank() && qualifier != "Unknown") problem(BatchFormProblem.NameNeeded, "genus")
        if (qualifier in listOf("Cf","Aff") && fields.batchText("species").isNullOrBlank()) problem(BatchFormProblem.QualifierNeedsSpecies, "nameQualifier")
        if (qualifier == "Sp" && genus.isNullOrBlank()) problem(BatchFormProblem.QualifierNeedsGenus, "nameQualifier")
        val code = PlantRecordRules.collectionNumber(fields.batchText("collectionNumber"))
        if (code != null && (code.length > 24 || !shape.matches(code))) problem(BatchFormProblem.NumberNotValid, "collectionNumber")
        stageFields.firstOrNull { it.second < 0 }?.let { problem(BatchFormProblem.CountsNegative, it.first) }
        if (initial < 1) problem(BatchFormProblem.StartWithOne, "initialCount")
        else if (initial < stageFields.sumOf { it.second }) problem(BatchFormProblem.CountBelowUsed, "initialCount",stageFields.sumOf { it.second })
        fun date(key: String) = fields.batchText(key)?.let(LocalDate::parse)
        val start = date("startedOn") ?: LocalDate(1,1,1)
        if (date("rootedOn")?.let { it < start } == true) problem(BatchFormProblem.RootedBeforeStart, "rootedOn")
        // The web asks about the two together. Here each says it at its own box.
        val signs = listOf("firstRootOn","firstLeafOn").mapNotNull { key -> date(key)?.let { key to it } }
        for ((key, day) in signs) if (day < start) problem(BatchFormProblem.SignBeforeStart, key)
        for ((key, day) in signs) if (day > today) problem(BatchFormProblem.SignFuture, key)
        if (type == "Seed") {
            val up = fields.batchCount("seedsGerminated")
            if (up != null && up < 0) problem(BatchFormProblem.CameUpNegative, "seedsGerminated")
            else if (up != null && up > initial) problem(BatchFormProblem.CameUpMoreThanSown, "seedsGerminated")
            val day = date("firstGerminatedOn")
            if (day != null && day < start) problem(BatchFormProblem.SeedBeforeSown, "firstGerminatedOn")
            if (day != null && day > today) problem(BatchFormProblem.SeedFuture, "firstGerminatedOn")
        }
        if (type == "Corm") storedDecimal(fields.webField("cormSizeMm"))?.let { size ->
            if (compareDecimal(size,"0") <= 0 || compareDecimal(size,"200") > 0) problem(BatchFormProblem.CormSize, "cormSizeMm")
        }
        if (date("dormantSince")?.let { it > today } == true) problem(BatchFormProblem.DormantFuture)
        if ((fields.batchCount("spareCount") ?: 0) < 0) problem(BatchFormProblem.SwapNegative, "spareCount")
        val days = fields.batchCount("waterChangeDays")
        if (days != null && days !in 1..60 && (fields.batchText("medium") ?: "Water") in listOf("Water","CormRiser")) problem(BatchFormProblem.WaterChangeDays, "waterChangeDays",60)
        if (dryInvalid) problem(BatchFormProblem.DryTime, "driedForHours")
        if (editing && stageFields.first().second < plantsFromIt) problem(BatchFormProblem.PottedUpBelowPlants, "pottedUpCount",plantsFromIt)
    }

    private val shape = Regex("[0-9]{1,6}(?:[a-z]+[0-9]*)?(?:-[a-z]+[0-9]*)*")

    /** The ready-by sheet only answers after a future date was picked. */
    fun readyBy(type: String, medium: String, text: String?, today: LocalDate, rows: List<RawRecord>): BatchReadyBy? {
        val target = text?.takeIf { it.length == 10 }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.takeIf { it > today } ?: return null
        val days = rows.mapNotNull { row ->
            val p = row.data
            if (p.batchPresent("deletedAt") || (p.batchText("type") ?: "Cutting") != type || (p.batchText("medium") ?: "Water") != medium) return@mapNotNull null
            val rooted = p.batchText("rootedOn")?.let(LocalDate::parse) ?: return@mapNotNull null
            val started = p.batchText("startedOn")?.let(LocalDate::parse) ?: LocalDate(1,1,1)
            started.daysUntil(rooted).coerceAtLeast(0)
        }
        if (days.size < 3) return BatchReadyBy(days.size,null,null,null,null)
        val usual = ((days.sumOf { it.toLong() } * 2 + days.size) / (2L * days.size)).toInt()
        val slowest = days.max()
        return BatchReadyBy(days.size,usual,slowest,target.plus(-usual,DateTimeUnit.DAY),target.plus(-slowest,DateTimeUnit.DAY))
    }
}
