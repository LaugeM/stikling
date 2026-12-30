package app.stikling.core.edits

import app.stikling.core.measurements.text
import app.stikling.core.plantform.PlantFormChecks
import app.stikling.core.plantform.updatedPast
import app.stikling.core.plants.CollectionNumberPlan
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.setEdits
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.JsonPrimitive

/** Only called for the freshly recomputed, confirmed plan. The transaction also checks both complete source lists. */
fun CollectionNumberPlan.numberEdits(
    originals: Map<RecordKey, RawRecord>, role: CollectionRole, ctx: WriteContext,
): List<RecordWrite.Edit> {
    require(role == CollectionRole.Editor)
    val used = mutableSetOf<String>()
    return (plants + cuttings).map { line ->
        val row = originals.getValue(line.key)
        require(row.key == line.key && row.key.space == ctx.space && used.add(line.code))
        val data = EditBase.of(row, row, EditAnswers(), ctx).row.data
        check(PlantFormChecks.number(data.text("collectionNumber")) == null)
        RecordWrite.Edit(line.key, data.setEdits("collectionNumber", JsonPrimitive(line.code)) +
            data.setEdits("updatedAt", JsonPrimitive(updatedPast(data, ctx))))
    }
}
