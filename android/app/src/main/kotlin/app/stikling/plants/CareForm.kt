package app.stikling.plants

import app.stikling.core.care.CareKind
import app.stikling.core.model.OwnCareKind
import app.stikling.core.plants.CareChoice
import app.stikling.core.plants.DiaryCare
import app.stikling.core.plants.PlantPage
import app.stikling.core.today.HarvestUnit
import app.stikling.core.today.PlantCareEntry
import app.stikling.core.care.WateringForm
import app.stikling.core.today.WateringForms
import java.math.BigDecimal
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** What was typed as a number: comma or dot. Null when it isn't one. */
internal fun typedNumber(text: String): BigDecimal? =
    text.trim().takeIf { Regex("""\d{1,12}([.,]\d{0,15})?""").matches(it) }?.replace(',', '.')?.toBigDecimalOrNull()

/** The number as it is saved, or null for an empty field. Zero water is no water, as on the web. */
private fun saved(text: String): String? =
    typedNumber(text)?.stripTrailingZeros()?.toPlainString()

/**
 * What is typed in the care form. It has the rules of the web's care sheet: which fields belong to the kind, and what
 * is cleared when another one is picked. A day of null is today, also when midnight passes while the form is open.
 */
@Serializable
internal data class CareForm(
    /** The name of a [CareKind], [RESERVOIR], or the id of a kind of the person's own. */
    val choice: String,
    val kind: CareKind,
    val ownName: String? = null,
    val day: LocalDate? = null,
    val moisture: Int? = null,
    val level: Int? = null,
    val feedId: String? = null,
    val feedName: String? = null,
    /** Picks the products one by one instead of a feed. */
    val other: Boolean = false,
    val doses: List<JsonObject> = emptyList(),
    /** The amount typed for each of [doses]. */
    val amounts: List<String> = emptyList(),
    val water: String = "",
    val millilitres: Boolean = false,
    val readings: Boolean = false,
    val ec: String = "",
    val ph: String = "",
    val harvest: String = "",
    /** Null for a unit from a newer version, which stays with its amount until another one is picked. */
    val harvestUnit: HarvestUnit? = HarvestUnit.Grams,
    val notes: String = "",
) {
    val isReservoir get() = choice == RESERVOIR
    val isOwn get() = ownName != null
    val takesProducts get() = !isReservoir && (kind == CareKind.Fertilised || kind == CareKind.ToppedUp)
    val isHarvest get() = kind == CareKind.Harvested && !isOwn && !isReservoir
    val isMoisture get() = kind == CareKind.MoistureReading && !isReservoir

    fun showsProducts(feeds: List<CareChoice>) = takesProducts && (feeds.isEmpty() || other || doses.isNotEmpty())

    val waterWrong get() = water.isNotBlank() && typedNumber(water) == null
    val ecWrong get() = wrong(ec, 20)
    val phWrong get() = wrong(ph, 14)
    val harvestWrong get() = harvest.isNotBlank() && (typedNumber(harvest)?.signum() ?: 0) <= 0
    fun amountWrong(i: Int) = amounts[i].isNotBlank() && typedNumber(amounts[i]) == null

    val ready get() = !(isMoisture && moisture == null || isReservoir && level == null || waterWrong || ecWrong || phWrong ||
        harvestWrong || amounts.indices.any(::amountWrong))

    /** The water in litres, or null when there is none. */
    val litres get() = saved(water)?.toBigDecimal()?.takeIf { it.signum() > 0 }
        ?.let { if (millilitres) it.movePointLeft(3) else it }?.stripTrailingZeros()?.toPlainString()

    fun pick(kind: CareKind) = copy(choice = kind.name, kind = kind, ownName = null).cleared()
    fun pick(own: OwnCareKind) = copy(choice = own.id, ownName = own.name.trim(),
        kind = own.countsAs?.takeIf { it == CareKind.Watered || it == CareKind.Fertilised } ?: CareKind.Rotated).cleared()
    fun pickReservoir() = copy(choice = RESERVOIR, kind = CareKind.Rotated, ownName = null).cleared()

    private fun cleared(): CareForm {
        var form = this
        if (!isMoisture) form = form.copy(moisture = null)
        if (!isReservoir) form = form.copy(level = null)
        if (!isHarvest) form = form.copy(harvest = "")
        if (!takesProducts) form = form.copy(feedId = null, feedName = null, other = false, doses = emptyList(),
            amounts = emptyList(), water = "", readings = false, ec = "", ph = "")
        return form
    }

    /** Puts the products of a feed in at its doses. Picking it again takes them out. */
    fun toggleFeed(feed: CareChoice) =
        if (feedId == feed.id) copy(feedId = null, feedName = null, doses = emptyList(), amounts = emptyList(), other = false)
        else copy(feedId = feed.id, feedName = feed.name, other = false).with(feed.doses)

    fun toggleOther() = if (other) copy(other = false)
        else copy(other = true, feedId = null, feedName = null, doses = emptyList(), amounts = emptyList())

    fun has(product: CareChoice) = doses.any { it["productId"] == product.doses.single()["productId"] }

    fun toggleProduct(product: CareChoice): CareForm {
        val at = doses.indexOfFirst { it["productId"] == product.doses.single()["productId"] }
        if (at < 0) return with(doses + product.doses, amounts)
        val left = copy(doses = doses.filterIndexed { i, _ -> i != at }, amounts = amounts.filterIndexed { i, _ -> i != at })
        // Taking everything out of a feed leaves nothing of it to log
        return if (left.doses.isEmpty()) left.copy(feedId = null, feedName = null) else left
    }

    private fun with(doses: List<JsonObject>, typed: List<String> = emptyList()) = copy(doses = doses,
        amounts = typed + doses.drop(typed.size).map { (it["amount"] as? JsonPrimitive)?.contentOrNull.orEmpty() })

    fun amount(i: Int, text: String) = copy(amounts = amounts.mapIndexed { at, old -> if (at == i) text else old })

    /** A number of grams means something else in pieces, so another unit starts over. */
    fun unit(unit: HarvestUnit) = if (unit == harvestUnit) this else copy(harvestUnit = unit, harvest = "")

    /** [doses] with the amounts that were typed. */
    val typedDoses get() = doses.mapIndexed { i, dose ->
        JsonObject(dose + ("amount" to (saved(amounts[i])?.let { JsonUnquotedLiteral(it) } ?: JsonNull)))
    }

    /** What is saved. Only for a form that is [ready]. */
    fun entry(today: LocalDate) = PlantCareEntry(
        occurredOn = day ?: today, kind = kind, moisture = moisture,
        products = if (takesProducts) typedDoses else emptyList(), feedId = feedId, feedName = feedName,
        waterLitres = litres, ec = saved(ec), ph = saved(ph),
        ownKindId = choice.takeIf { isOwn }, ownKindName = ownName, reservoirLevel = level,
        harvestAmount = saved(harvest), harvestUnit = harvestUnit.takeIf { harvest.isNotBlank() },
        notes = notes.ifBlank { null },
    )

    companion object {
        const val RESERVOIR = "reservoir"

        fun new(page: PlantPage): CareForm {
            val kind = WateringForms.doneKind(page.form)
            return CareForm(kind.name, kind, harvestUnit = page.lastHarvestUnit)
        }

        /** The form for correcting an entry. What was done and its products stay as they were. */
        fun of(log: DiaryCare) = CareForm(
            choice = if (log.isReservoirReading) RESERVOIR else log.ownKindId ?: log.kind?.name.orEmpty(),
            kind = log.kind ?: CareKind.Rotated, ownName = log.ownName.takeIf { log.ownKindId != null && !log.isReservoirReading },
            day = log.day, moisture = log.moisture, level = log.reservoirLevel, water = log.waterLitres.orEmpty(),
            readings = true, ec = log.ec.orEmpty(), ph = log.ph.orEmpty(), harvest = log.harvestAmount.orEmpty(),
            harvestUnit = if (log.harvestAmount == null) HarvestUnit.Grams else log.harvestUnit, notes = log.notes.orEmpty(),
        )

        /** The kinds that can be picked. How full a reservoir is only makes sense for a plant that has one. */
        fun offersReservoir(form: WateringForm) = form == WateringForm.Reservoir

        private fun wrong(text: String, most: Int) =
            text.isNotBlank() && typedNumber(text).let { it == null || it > most.toBigDecimal() }
    }
}
