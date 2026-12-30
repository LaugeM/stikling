package app.stikling.core.edits

import app.stikling.core.plants.CollectionNumberPlan
import app.stikling.core.plants.collectionNumberPlan
import app.stikling.core.storage.KindSnapshot
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.select
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext

data class NumberPreview(val stamp: String, val plan: CollectionNumberPlan)
sealed interface NumberResult {
    data class Saved(val plants: Int, val cuttings: Int, val refreshNeeded: Boolean = false) : NumberResult
    data class Changed(val preview: NumberPreview) : NumberResult
}

/** The two taps in Settings. A changed inventory needs another explicit tap; a failed check writes nothing. */
class CollectionNumberFlow(
    private val store: RecordStore, private val context: () -> WriteContext,
    private val checkEditor: () -> Unit, private val witness: (KindSnapshot, CollectionNumberPlan) -> String,
    private val commit: suspend (KindSnapshot, List<RecordWrite.Edit>, () -> Unit) -> Boolean,
) {
    private suspend fun source(space: RecordSpace) = KindSnapshot(space,
        listOf("plants", "propagations").associateWith { kind -> store.select(space, kind) { it.textOnly() } })

    private fun KindSnapshot.preview(language: String, ctx: WriteContext): NumberPreview {
        val plan = collectionNumberPlan(space, kinds.getValue("plants"), kinds.getValue("propagations"), language, ctx.zone)
        return NumberPreview(witness(this, plan), plan)
    }

    suspend fun open(language: String): NumberPreview = store.withPullLock {
        checkEditor()
        val ctx = context()
        source(ctx.space).preview(language, ctx).also { checkEditor() }
    }

    suspend fun apply(stamp: String, language: String): NumberResult = store.withPullLock {
        checkEditor()
        val ctx = context()
        val snapshot = source(ctx.space)
        val now = snapshot.preview(language, ctx)
        checkEditor()
        if (now.stamp != stamp) return@withPullLock NumberResult.Changed(now)
        val edits = now.plan.numberEdits(snapshot.byKey, CollectionRole.Editor, ctx)
        if (commit(snapshot, edits, checkEditor))
            NumberResult.Saved(now.plan.plants.size, now.plan.cuttings.size)
        else {
            // A writer outside the pull lock inserted or changed a row inside the final check.
            checkEditor()
            NumberResult.Changed(source(ctx.space).preview(language, ctx)).also { checkEditor() }
        }
    }
}
