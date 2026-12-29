package app.stikling.core.edits

import app.stikling.core.plantform.formStamp
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isDeletedToAll
import app.stikling.core.storage.isDeletedToOne
import app.stikling.core.storage.setEdits
import app.stikling.core.storage.webField
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.sync.updatedToPass
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The record a form is saved onto. It is what is stored now, or a deleted one the person wants back, which is stored whole
 * again with what the form changed.
 */
class EditBase private constructor(val row: RawRecord, val comesBack: Boolean) {
    /** [writes] as they are, except that a record that comes back is stored whole. */
    fun writes(writes: List<RecordWrite>, context: WriteContext): List<RecordWrite> {
        if (!comesBack) return writes
        val edits = writes.filter { it is RecordWrite.Edit && it.key == row.key }.flatMap { (it as RecordWrite.Edit).edits }
        var back = row.editToSave(edits)
        // Nothing was changed in the form, but the record has to be newer than its deletion
        if (back.data.webField("updatedAt") == row.data.webField("updatedAt"))
            back = back.editToSave(back.data.setEdits("updatedAt", JsonPrimitive(formStamp(nextUpdatedPast(back.data, context.now, context.zone)))))
        return listOf(RecordWrite.New(back)) + writes.filterNot { it is RecordWrite.Edit && it.key == row.key }
    }

    companion object {
        /**
         * [stored] is the record as it is now, null when it isn't there at all, and [opened] is the one the form read. A
         * deleted one is asked about with [AskFirst] until the person has said it may come back.
         */
        fun of(stored: RawRecord?, opened: RawRecord, answers: EditAnswers, context: WriteContext): EditBase {
            require(stored == null || stored.key == opened.key) { "The records are not the same one." }
            if (stored != null && !stored.data.isGone()) return EditBase(stored, comesBack = false)
            val into = stored?.takeIf { it.key.kind in SyncRules.mergeableKinds }?.data?.webField("mergedIntoId") as? JsonPrimitive
            if (into != null && into != JsonNull) throw AskFirst(EditQuestion.Merged(into.content))
            if (!answers.bringBack) throw AskFirst(EditQuestion.Deleted)

            // Sync leaves only the id and dates of a deleted record, so everything else comes from the one the form read
            val whole = if (stored == null || stored.isStripped()) opened else stored
            val stamp = updatedToPass(*listOfNotNull(opened.data, stored?.data).toTypedArray(), now = context.now, zone = context.zone)
            val name = stored?.takeIf { whole === opened }?.data?.webField("name")?.takeIf { it != JsonNull }
            // A pull can supply a creator that wasn't known when the correction opened.
            val creator = stored?.takeIf { whole === opened && it.key.kind in setOf("timeline", "careLogs") }
                ?.data?.webField("createdBy")?.takeUnless { it == JsonNull }
            val live = whole.edit(buildList {
                addAll(whole.data.setEdits("deletedAt", JsonNull))
                stamp?.let { addAll(whole.data.setEdits("updatedAt", JsonPrimitive(it))) }
                creator?.let { addAll(whole.data.setEdits("createdBy", it)) }
                name?.let { addAll(whole.data.setEdits("name", it)) }
            })
            return EditBase(live, comesBack = true)
        }

        private val kept = listOf("id", "createdAt", "updatedAt", "deletedAt", "name", "createdBy")

        /**
         * The copy sync leaves of a deletion. An own kind keeps its name in it, and a pull writes who added it on every
         * record of the kinds a helper may add.
         */
        private fun RawRecord.isStripped() = data.keys.all { key -> kept.any { key.equals(it, ignoreCase = true) } }
    }
}

/** Deleted to the web or to sync. Saving onto a record the server has as deleted would only look saved. */
internal fun JsonObject.isGone() = isDeletedToAll() || isDeletedToOne()

/**
 * Whether a record was changed after it was made. For a form for something new whose first save went through without the
 * form hearing about it, since what is stored is then either that save or a change made somewhere else.
 */
internal fun JsonObject.changedSinceMade(): Boolean {
    // Both dates are read alike, so the time zone makes no difference to the time between them
    fun at(name: String) = timestamp(webField(name).string, TimeZone.UTC)
    val made = at("createdAt") ?: return true
    val changed = at("updatedAt") ?: return true
    // The first save dates both alike. A device whose clock is behind dates its change only a tick later
    return changed != made
}
