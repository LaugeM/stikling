package app.stikling.core.propagations

import app.stikling.core.measurements.webField
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import kotlinx.datetime.LocalDate
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.*

data class BatchFormIssue(val resource: String, val number: Int? = null)
data class BatchReadyBy(val compared: Int, val usual: Int?, val slowest: Int?, val startBy: LocalDate?, val safeStartBy: LocalDate?)

/** The ordered messages on submit. The underlying writers remain the authority for record writes. */
object BatchFormChecks {
    fun problems(fields: JsonObject, today: LocalDate, inches: Boolean, dryInvalid: Boolean, editing: Boolean, plantsFromIt: Int): List<BatchFormIssue> = buildList {
        fun problem(key: String, number: Int? = null) { add(BatchFormIssue(key,number)) }
        val type = fields.batchText("type") ?: "Cutting"
        val stageFields = listOf("pottedUpCount","failedCount","givenAwayCount","splitOffCount").map { fields.batchCount(it) ?: 0 }
        val initial = fields.batchCount("initialCount") ?: 1
        val qualifier = fields.batchText("nameQualifier")
        val genus = fields.batchText("genus")
        if (fields.batchText("nickname").isNullOrBlank() && genus.isNullOrBlank() && qualifier != "Unknown") problem("batch_form_propagations_err_need_name")
        if (qualifier in listOf("Cf","Aff") && fields.batchText("species").isNullOrBlank()) problem("batch_form_plants_err_qualifier_needs_species")
        if (qualifier == "Sp" && genus.isNullOrBlank()) problem("batch_form_plants_err_qualifier_needs_genus")
        val code = PlantRecordRules.collectionNumber(fields.batchText("collectionNumber"))
        if (code != null && (code.length > 24 || !shape.matches(code))) problem("batch_form_plants_number_not_valid")
        if (stageFields.any { it < 0 }) problem("batch_form_propagations_err_counts_negative")
        if (initial < 1) problem("batch_form_propagations_err_start_with_one")
        else if (initial < stageFields.sum()) problem("batch_form_propagations_err_count_lower_than_used",stageFields.sum())
        fun date(key: String) = fields.batchText(key)?.let(LocalDate::parse)
        val start = date("startedOn") ?: LocalDate(1,1,1)
        if (date("rootedOn")?.let { it < start } == true) problem("batch_form_propagations_err_rooted_before_start")
        val signs = listOfNotNull(date("firstRootOn"),date("firstLeafOn"))
        if (signs.any { it < start }) problem("batch_form_propagations_err_sign_before_start")
        if (signs.any { it > today }) problem("batch_form_propagations_err_sign_future")
        if (type == "Seed") {
            val up = fields.batchCount("seedsGerminated")
            if (up != null && up < 0) problem("batch_form_propagations_err_came_up_negative")
            else if (up != null && up > initial) problem("batch_form_propagations_err_came_up_more_than_sown")
            val day = date("firstGerminatedOn")
            if (day != null && day < start) problem("batch_form_propagations_err_seed_before_sown")
            if (day != null && day > today) problem("batch_form_propagations_err_seed_future")
        }
        if (type == "Corm") storedDecimal(fields.webField("cormSizeMm"))?.let { size ->
            if (compareDecimal(size,"0") <= 0 || compareDecimal(size,"200") > 0) problem(if (inches) "batch_form_propagations_err_corm_size_inches" else "batch_form_propagations_err_corm_size")
        }
        if (date("dormantSince")?.let { it > today } == true) problem("batch_form_propagations_err_dormant_future")
        if ((fields.batchCount("spareCount") ?: 0) < 0) problem("batch_form_propagations_err_swap_negative")
        val days = fields.batchCount("waterChangeDays")
        if (days != null && days !in 1..60 && (fields.batchText("medium") ?: "Water") in listOf("Water","CormRiser")) problem("batch_form_propagations_err_water_change_days",60)
        if (dryInvalid) problem("batch_form_propagations_dry_message")
        if (editing && stageFields.first() < plantsFromIt) problem("batch_form_propagations_potted_up_below_plants",plantsFromIt)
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
