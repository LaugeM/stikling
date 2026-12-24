package app.stikling.core.pots

import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import app.stikling.core.sync.guid
import kotlinx.serialization.json.JsonPrimitive

enum class PotDeleteMessage { JustPot, PotAndPhotos, UsedByPlants, UsedByBatches }

data class PotDeletePrompt(val message: PotDeleteMessage, val links: Int, val photoCount: Int) {
    val appendPhotoWarning get() = links > 0 && photoCount > 0
}

/** The confirm count is all direct links, not just the live uses counted in the library. */
fun LibraryRow.deletePrompt(): PotDeletePrompt {
    val linked = if (pot.isContainer) linkedBatches else linkedPlants
    val message = when {
        linked > 0 && pot.isContainer -> PotDeleteMessage.UsedByBatches
        linked > 0 -> PotDeleteMessage.UsedByPlants
        photos.isNotEmpty() -> PotDeleteMessage.PotAndPhotos
        else -> PotDeleteMessage.JustPot
    }
    return PotDeletePrompt(message,linked,photos.size)
}

enum class PotPhotoRemoval { DeleteNewPhotoNow, DeleteOldPhotoAfterSave }

/** A photo added in this form is removed immediately. An original photo survives cancellation. */
fun potPhotoRemoval(photoId: String, addedIds: Collection<String>): PotPhotoRemoval {
    val chosen = requireNotNull(guid(photoId))
    return if (addedIds.any { guid(it) == chosen }) PotPhotoRemoval.DeleteNewPhotoNow else PotPhotoRemoval.DeleteOldPhotoAfterSave
}

/** Width across the clear opening, using the System.Decimal precision of both operands. */
fun LibraryPot.insideWidthCm(): String? {
    fun canonical(s: String?) = storedDecimal(s?.let(::JsonPrimitive))
    val top = canonical(topCm) ?: return null
    val rim = canonical(rimMm) ?: return null
    if (top.startsWith('-') || rim.startsWith('-')) return null
    // A millimetre on each side subtracts one fifth of a centimetre from the outside width.
    val pieces = rim.split('.')
    val fracSize = pieces.getOrNull(1).orEmpty().length + 1
    var carry = 0
    val doubled = buildString {
        for (c in pieces.joinToString("").reversed()) {
            val n = 2 * c.digitToInt() + carry
            append(n % 10); carry = n / 10
        }
        if (carry != 0) append(carry)
    }.reversed().padStart(fracSize + 1,'0')
    val wall = canonical(doubled.dropLast(fracSize) + "." + doubled.takeLast(fracSize))!!
    if (compareDecimal(top,wall) <= 0) return null
    val scale = maxOf(top.substringAfter('.',"").length,wall.substringAfter('.',"").length)
    fun digits(n: String) = n.substringBefore('.') + n.substringAfter('.',"").padEnd(scale,'0')
    val a = digits(top); val b = digits(wall).padStart(a.length,'0')
    var borrow = 0
    val difference = buildString {
        for (i in a.indices.reversed()) {
            val d = a[i].digitToInt() - b[i].digitToInt() - borrow
            append(if (d < 0) d + 10 else d); borrow = if (d < 0) 1 else 0
        }
    }.reversed()
    return canonical(if (scale == 0) difference else difference.dropLast(scale) + "." + difference.takeLast(scale))
}
