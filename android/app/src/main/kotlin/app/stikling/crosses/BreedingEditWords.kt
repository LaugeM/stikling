package app.stikling.crosses

import app.stikling.core.crosses.*
import app.stikling.core.edits.EditUnit
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.edits.EditWords
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal val breedingDates = setOf("collectedOn", "pollinatedOn", "usedUpOn", "seedRipeOn", "sowBy", "testedOn")

internal fun fieldLabel(kind: SeedRecordKind, field: String): String = when {
    kind == SeedRecordKind.Pollen && field == "collectedOn" -> "PollenCollectedOn"
    kind == SeedRecordKind.Pollen && field == "genus" -> "PollenGenus"
    kind == SeedRecordKind.Pollen && field == "amount" -> "PollenAmount"
    else -> fieldLabels[field] ?: "NotSaid"
}

internal val breedingChoices = mapOf(
    "keptIn" to ("Kept" to listOf("Freezer", "Fridge", "Room")),
    "method" to ("Method" to listOf("Brush", "ByHand", "Other")),
    "outcome" to ("Outcome" to listOf("Took", "DidNotTake")),
    "amountUnit" to ("Unit" to listOf("Seeds", "Grams")),
    "seedAmountUnit" to ("Unit" to listOf("Seeds", "Grams")),
)

internal fun breedingOption(field: String, raw: String?): String? {
    val options = breedingChoices.getValue(field).second
    if (raw == null) return if (field.endsWith("Unit")) "Seeds" else null
    return options.getOrNull(raw.toIntOrNull() ?: -1) ?: options.firstOrNull { it == raw }
}

/** Format the *two candidate snapshots*, not the current draft. IDs are lookup keys, never labels. */
internal fun BreedingUi.editWords(kind: SeedRecordKind): EditWords = object : EditWords {
    override fun heading(unit: EditUnit) = unit.fields.map { t(fieldLabel(kind, it)) }.distinct().joinToString(" / ")
    override fun reason(reason: Any) = if (reason == "flowersPollinated" || reason == "podsSet")
        t("TypeCount", t(fieldLabel(kind, reason.toString()))) else t(errorKey(reason.toString()))

    override fun value(unit: EditUnit, values: JsonObject): String? {
        fun text(field: String) = values.word(field)?.takeIf(String::isNotBlank)
        fun parent(field: String): String? {
            val name = BreedingForms.parentNameField(field)
            return text(field)?.let { id ->
                BreedingForms.parentOptions(p, values, field, t("ParentGone"), w::parentElsewhere)
                    .firstOrNull { it.first == guid(id) }?.second ?: text(name) ?: t("ParentGone")
            } ?: text(name)
        }
        fun pretty(field: String): String? = when (field) {
            "podParentPlantId", "pollenParentPlantId", "fromPlantId" -> parent(field)
            "podParentName", "pollenParentName", "fromName" -> {
                val id = if (field == "fromName") "fromPlantId" else field.removeSuffix("Name") + "PlantId"
                if (id in unit.fields) null else text(field)
            }
            "sellerId" -> text(field)?.let { p.seller(it)?.data?.word("name") ?: text("source") ?: t("NotSaid") }
            "source" -> if ("sellerId" in unit.fields && text("sellerId") != null) null else text(field)
            "crossId" -> text(field)?.let {
                val id = BreedingForms.referenceId(values, field)
                p.crosses.firstOrNull { it.raw.key.id == id }?.fullName ?: t("NotFound")
            }
            "pollenId" -> text(field)?.let {
                val id = BreedingForms.referenceId(values, field)
                p.pollen.firstOrNull { it.raw.key.id == id }?.let { listOf(it.from.label, pollenLine(it)).filter(String::isNotBlank).joinToString(" · ") } ?: t("PollenNotFound")
            }
            "seedLotId" -> text(field)?.let {
                val id = BreedingForms.referenceId(values, field)
                p.lots.firstOrNull { it.raw.key.id == id }?.title ?: t("LotNotFound")
            }
            "pollenIsStored" -> t(if (text(field) == "true") "PollenStored" else "PollenFresh")
            "bagged", "amountIsAbout", "seedAmountIsAbout" -> text(field)?.let { t(if (it == "true") "Yes" else "No") }
            in breedingChoices -> breedingOption(field, text(field))?.let { t(breedingChoices.getValue(field).first + it) }
                ?: if (field == "outcome") t("OutcomeNotKnown") else null
            in breedingDates -> w.day(text(field))
            kind.quantityField() -> values.webField(field)?.takeUnless { it == JsonNull }?.let {
                BreedingForms.displayedAmount(values, field, w.language) ?: t("ErrAmount")
            }
            else -> if (field.endsWith("Id")) null else text(field)
        }
        return unit.fields.mapNotNull(::pretty).distinct().joinToString(" · ").ifBlank { null }
    }
}

/** A stale confirmation fails inside the collection lock. The page reloads, so a new confirmation
 * can show and capture the newer record without discarding the user's editing draft. */
internal fun BreedingUi.remove(kind: SeedRecordKind, shown: RawRecord, done: () -> Unit) = run({
    try { session.remove(kind, shown) }
    catch (e: CancellationException) { throw e }
    catch (e: Exception) { throw BreedingDeleteFailed(kind, e) }
}, done)
