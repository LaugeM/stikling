package app.stikling.core.leaves

import app.stikling.core.flowering.end
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.text
import app.stikling.core.model.DotNetText
import app.stikling.core.model.LooseDate
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.shelves.Variegation
import app.stikling.core.shelves.dayAt
import app.stikling.core.shelves.optionalChoice
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray

/** A leaf as it is stored. [rating] is null when a later version wrote one this version doesn't know. */
data class Leaf(
    val id: String, val subjectId: String?, val on: LocalDate, val rating: Variegation?, val note: String?,
    val timelineEntryId: String?, val createdAt: Instant,
) {
    companion object {
        /** Null for a deleted leaf and for one that can't be read, so one bad record doesn't hide the others. */
        fun read(row: RawRecord, zone: TimeZone): Leaf? = try {
            val data = row.data
            if (data.text("deletedAt") != null) null
            else Leaf(row.key.id, data.idAt("subjectId"), data.dayAt("on"), data.optionalChoice("rating", Variegation.entries),
                data.text("note"), data.idAt("timelineEntryId"),
                data.text("createdAt")?.let { requireNotNull(timestamp(it, zone)) } ?: MIN_INSTANT)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** A leaf in a log. [asCutting] is set for a leaf logged on the cutting a plant was potted up from. */
data class LoggedLeaf(val leaf: Leaf, val asCutting: Boolean)

/** The leaves a page shows, newest first. A cutting's leaves stay on it, and the plant it became reads them from there. */
object LeafLog {
    fun ofPropagation(propagationId: String, leaves: List<Leaf>) =
        leaves.filter { it.subjectId == propagationId }.map { LoggedLeaf(it, asCutting = false) }.newestFirst()

    /** The plant's own leaves and its cutting's from before it was potted up, or all of them when that day isn't known. */
    fun ofPlant(plant: RawRecord, leaves: List<Leaf>): List<LoggedLeaf> {
        val own = leaves.filter { it.subjectId == plant.key.id }.map { LoggedLeaf(it, asCutting = false) }
        val cutting = plant.data.idAt("fromPropagationId") ?: return own.newestFirst()
        val pottedUp = plant.data.text("acquiredOn")?.let { LooseDate(DotNetText.trim(it)).end }
        return (own + leaves.filter { it.subjectId == cutting && (pottedUp == null || it.on <= pottedUp) }
            .map { LoggedLeaf(it, asCutting = true) }).newestFirst()
    }

    private fun List<LoggedLeaf>.newestFirst() =
        sortedWith(compareByDescending<LoggedLeaf> { it.leaf.on }.thenByDescending { it.leaf.createdAt })

    /** The photos on the history line the leaf wrote. */
    fun photos(entry: RawRecord?): List<String> =
        (entry?.data?.webField("photoIds") as? JsonArray).orEmpty().mapNotNull { guid(it.string) }
}

/** What the leaves so far say about a plant losing its variegation. */
enum class LeafTrend {
    None,

    /** The newest leaf is plain green. */
    NewestReverted,

    /** Each of the last two leaves was less variegated than the one before. */
    LessTwice;

    companion object {
        /** Leaves with a rating this version doesn't know are ignored, and so is a step down from an all white leaf. */
        fun of(leaves: List<Leaf>): LeafTrend {
            val ratings = leaves.filter { it.rating != null }.sortedWith(compareBy({ it.on }, { it.createdAt })).map { it.rating!! }
            fun dropped(before: Variegation, after: Variegation) = before != Variegation.AllWhite && after < before
            return when {
                ratings.isEmpty() -> None
                ratings.last() == Variegation.Reverted -> NewestReverted
                ratings.size >= 3 && ratings.takeLast(3).zipWithNext().all { (a, b) -> dropped(a, b) } -> LessTwice
                else -> None
            }
        }
    }
}
