package app.stikling.core.plantform

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditShape
import app.stikling.core.model.PlantStatus
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * What the sheet on a plant's page says about how it left: `PlantDetail.OpenStatus`. [opened] is what is stored and
 * [values] what is chosen now, under the names the record uses. Only what differs is saved.
 */
@Serializable
data class PlantDeparture(
    val opened: JsonObject, val values: JsonObject = opened,
    val hasPot: Boolean = false, val hasOuterPot: Boolean = false,
    /** The price as it was typed. One that isn't a number stays here until it is put right. */
    val typedPrice: String? = null,
    /** The language the price was typed in. */
    val danish: Boolean = false,
) {
    private val row get() = PlantRow(values)

    val status get() = row.status
    fun text(key: String) = row.text(key).orEmpty()
    fun choice(key: String) = row.text(key)
    /** What the price box shows, in the person's language. */
    fun priceBox(danish: Boolean) = typedPrice ?: PlantFormUnits(danish = danish).boxed(PRICE, values[PRICE])
    val priceProblem: PlantFormProblem? get() {
        if (status != PlantStatus.Sold) return null
        val value = if (typedPrice == null) values[PRICE] else PlantFormUnits(danish = danish).read(PRICE, typedPrice) ?: return PlantFormProblem.NotANumber
        return PlantFormProblem.SoldPriceNegative.takeIf { ((value as? JsonPrimitive)?.doubleOrNull ?: 0.0) < 0 }
    }

    /** The cause is only asked for when it died or was thrown out for pests. */
    val asksCause get() = status == PlantStatus.Died && choice("leftBecause").let { it == null || it == LeftBecauseName.Pests.name }

    /** `Labels.PotsTakenChoices` for one plant. Empty when it has no pots. */
    val potChoices get() = if (!hasPot && !hasOuterPot) emptyList() else listOfNotNull(PotsTakenName.None.name,
        PotsTakenName.Inner.name.takeIf { hasPot }, PotsTakenName.All.name.takeIf { hasOuterPot })

    /** `Plant.Fit`: the choice as far as the plant's pots allow. */
    val potsTaken get() = when {
        row.potsTaken == PotsTakenName.All.name && hasOuterPot -> PotsTakenName.All.name
        row.potsTaken != PotsTakenName.None.name && hasPot -> PotsTakenName.Inner.name
        else -> PotsTakenName.None.name
    }

    private fun with(key: String, value: JsonElement) = copy(values = JsonObject(values + (key to value)))
    fun to(status: PlantStatus) = with("status", JsonPrimitive(status.name))
    fun write(key: String, text: String) = with(key, if (text.isEmpty()) JsonNull else JsonPrimitive(text))
    fun pick(key: String, name: String?) = with(key, JsonPrimitive(name))
    fun price(text: String, danish: Boolean) = PlantFormUnits(danish = danish).read(PRICE, text)
        .let { (if (it == null) this else with(PRICE, it)).copy(typedPrice = text, danish = danish) }

    /** What to save. The status is always there, since the plant can have come back in the meantime. */
    val changes: JsonObject get() = JsonObject(values.filter { (key, value) -> key == "status" || value != opened[key] })

    /**
     * What to save onto the plant as it is [stored] now. Throws AskFirst when another device has said something else about
     * how it left since the sheet opened, and [answers] don't say which to keep.
     */
    fun changesOnto(stored: PlantDeparture, answers: EditAnswers): JsonObject =
        stored.copy(values = shape.merge(opened, values, stored.opened, answers)).changes

    companion object {
        private const val PRICE = "soldPrice"
        private val keys = setOf("status", "causeOfDeath", "leftBecause", "getAgain", "getAgainWhy", "leftTo", "leftFor", PRICE, "potsTaken")

        // How it left is chosen as one, so it never gets half of it from each side
        private val shape = EditShape(groups = listOf(keys.toList()))

        internal fun of(plant: JsonObject): PlantDeparture {
            val row = PlantRow(plant)
            return PlantDeparture(JsonObject(PlantRow.defaults.filterKeys { it in keys } + plant.filterKeys { it in keys }),
                hasPot = row.id("innerPotId") != null, hasOuterPot = row.id("outerPotId") != null)
        }

        /** Null when the plant holds something this version can't read, so it can't be changed here. */
        fun read(plant: JsonObject): PlantDeparture? = plant.takeIf(PlantRecordRules::readable)?.let(::of)

        val back = JsonObject(mapOf("status" to JsonPrimitive(PlantStatus.Active.name)))
    }
}
