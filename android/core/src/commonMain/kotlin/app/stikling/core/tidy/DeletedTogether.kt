package app.stikling.core.tidy

import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isWebField
import app.stikling.core.storage.setEdits
import app.stikling.core.storage.webField
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** How far apart a photo and its entry can be deleted and still have gone in the same step, `RemovedRules.SameStep`. */
internal val sameStep = 1.minutes

/**
 * `TimelineService.SetSameDeletionAsync`. A deletion is dated after the version it was made from, so one of [deletions]
 * can be hours ahead of the others when a fast clock wrote that version. They all get the latest of their times then,
 * since putting a photo back finds its entry by when they were deleted. [already] are rows that were deleted just before
 * them, which are written again only when they have to move.
 */
internal fun deletedTogether(
    deletions: List<RecordWrite.Edit>, c: WriteContext, already: List<RawRecord> = emptyList(),
): List<RecordWrite.Edit> {
    fun at(text: String?): Pair<String, Instant>? = text?.let { timestamp(it, c.zone)?.let { at -> it to at } }
    val going = deletions.map { it to at(it.deletedAt()) }
    val gone = already.mapNotNull { row ->
        at(row.data.webField("deletedAt").string)?.takeIf { it.second >= c.now - sameStep }?.let { row to it }
    }
    val (text, latest) = (going.mapNotNull { it.second } + gone.map { it.second }).maxByOrNull { it.second } ?: return deletions
    fun early(at: Instant) = latest - at > sameStep
    val stamp = JsonPrimitive(text)
    return going.map { (edit, own) -> if (own != null && early(own.second)) edit.copy(edits = edit.edits.map { it.dated(stamp) }) else edit } +
        gone.filter { early(it.second.second) }.map { (row, _) ->
            RecordWrite.Edit(row.key, row.data.setEdits("updatedAt", stamp) + row.data.setEdits("deletedAt", stamp))
        }
}

private fun JsonEdit.fieldName() = (path.singleOrNull() as? JsonStep.Field)?.name

private fun RecordWrite.Edit.deletedAt() =
    edits.filterIsInstance<JsonEdit.Set>().lastOrNull { it.fieldName() == "deletedAt" && it.value != JsonNull }?.value.string

private fun JsonEdit.dated(stamp: JsonPrimitive): JsonEdit {
    val name = fieldName()
    return if (this is JsonEdit.Set && name != null && (name.isWebField("updatedAt") || name.isWebField("deletedAt"))) copy(value = stamp) else this
}
