package app.stikling.core.plants

import app.stikling.core.care.CareKind
import app.stikling.core.orders.OrderPageAmounts
import app.stikling.core.stock.storedDecimal
import app.stikling.core.today.HarvestUnit
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonPrimitive

/** The last harvest, even in an earlier year, and amounts for this calendar year through [today].
 * The diary has already selected this plant's non-deleted care in this collection. No second read. */
fun PlantPage.harvestOn(today: LocalDate): PlantHarvest? {
    var last: LocalDate? = null
    var count = 0
    var grams: String? = "0"
    var pieces: String? = "0"
    for (group in diary) {
        for (entry in group.entries) {
            if (entry !is DiaryCare || entry.kind != CareKind.Harvested) continue
            if (last == null || group.day > last) last = group.day
            if (entry.ownKindId != null || group.day.year != today.year || group.day > today) continue
            count++
            val amount = entry.harvestAmount ?: continue
            // Use the *stored* unit, not the diary's historical display fallback for a missing unit.
            when (entry.storedHarvestUnit) {
                HarvestUnit.Grams -> grams = total(grams, amount)
                HarvestUnit.Pieces -> pieces = total(pieces, amount)
                null -> Unit
            }
        }
    }
    return last?.let { PlantHarvest(it, count, grams, pieces) }
}

/** Amounts are canonical, exact decimals in storage units; null if that total could not be read. */
data class PlantHarvest(val last: LocalDate, val count: Int, val grams: String?, val pieces: String?)

private fun total(previous: String?, amount: String): String? {
    if (previous == null) return null
    return try {
        storedDecimal(JsonPrimitive(amount))?.let { OrderPageAmounts.add(previous, it) }
    } catch (_: IllegalArgumentException) {
        // Do not show a partial total as if it were the whole harvest.
        null
    }
}
