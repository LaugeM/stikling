package app.stikling.core.pots

import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import kotlinx.serialization.json.JsonPrimitive

enum class PotDeleteMessage { JustPot, PotAndPhotos, UsedByPlants, UsedByBatches }

data class PotDeletePrompt(val message: PotDeleteMessage, val links: Int, val photoCount: Int) {
    val appendPhotoWarning get() = links > 0 && photoCount > 0
}

/** The confirm count is all direct links, not just the live uses counted in the library. */
fun LibraryRow.deletePrompt(): PotDeletePrompt {
    val linked = if (pot.isContainer) linkedBatches else linkedPlants
    val removing = photos.count { it !in keptPhotos }
    val message = when {
        linked > 0 && pot.isContainer -> PotDeleteMessage.UsedByBatches
        linked > 0 -> PotDeleteMessage.UsedByPlants
        removing > 0 -> PotDeleteMessage.PotAndPhotos
        else -> PotDeleteMessage.JustPot
    }
    return PotDeletePrompt(message, linked, removing)
}

/** Width across the clear opening, using the System.Decimal precision of both operands. */
fun LibraryPot.insideWidthCm(): String? {
    fun canonical(s: String?) = storedDecimal(s?.let(::JsonPrimitive))
    val top = canonical(topCm) ?: return null
    val rim = canonical(rimMm) ?: return null
    if (top.startsWith('-') || rim.startsWith('-')) return null
    val wall = rimWidthCm(rim)
    if (compareDecimal(top, wall) <= 0) return null
    return canonical(potWidthDifference(top, wall))
}
