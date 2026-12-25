package app.stikling.core.promises

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditQuestion
import app.stikling.core.edits.EditShape
import app.stikling.core.edits.isGone
import app.stikling.core.model.PromiseState
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.setEdits
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** [isNew] is also true for a deleted promise that came back. */
data class PromiseFormSaved(val writes: List<RecordWrite>, val isNew: Boolean)

/**
 * Saves the form for a promise. What another device changed while the form was open is kept, and what both changed is
 * asked about with [AskFirst], as is a promise that was deleted. One that was settled meanwhile is refused.
 */
class PromiseFormSave(
    private val context: WriteContext, private val role: CollectionRole, private val stored: PromiseRecords, private val today: LocalDate,
) {
    /**
     * [card] and [row] are as the form was opened on them, and [row] is null for a new promise. [again] is the id of a new
     * promise that an earlier save of the same form may have stored already.
     */
    fun save(
        card: PromiseCard, draft: PromiseCardDraft, row: PromiseCardRow?, again: String? = null, answers: EditAnswers = EditAnswers(),
    ): PromiseFormSaved {
        val writes = PromiseWrites(context, role, stored)
        if (row == null) {
            val made = again?.let { id -> stored.promises.firstOrNull { it.key.id == id } }
            if (made != null && made.data.isGone() && !answers.bringBack) throw AskFirst(EditQuestion.Deleted)
            return PromiseFormSaved(card.save(writes, draft, today, again = made?.key?.id), isNew = true)
        }
        require(row in card.rows)
        val opened = RawRecord.read(context.space, "promises", row.opened.toString())
        val base = EditBase.of(stored.promises.firstOrNull { it.key == opened.key }, opened, answers, context)
        val read = PromiseCardLoader.read(listOf(base.row.data), context.zone, CollectionRole.Editor, card.of, card.subjectId, card.asksCount)
        val newer = read.rows.singleOrNull() ?: throw PromiseRefused.Stale()
        if (!newer.canEdit) throw PromiseRefused.Settled()
        // The form has no word for a state that a newer version of the app wrote, so it can't ask about it
        if (newer.promise.state == null && row.promise.state != null) throw PromiseRefused.Stale()

        val now = card.copy(rows = listOf(newer))
        val merged = merged(card, row.draft(), draft, newer.draft(), answers)
        if (!base.comesBack) return PromiseFormSaved(now.save(writes, merged, today, newer), isNew = false)
        // Saved as the restoring of a deleted one, which makes sure that there is still enough of what was promised
        val gone = base.row.edit(base.row.data.setEdits("deletedAt", JsonPrimitive(requireNotNull(base.row.data.text("updatedAt")))))
        val restoring = PromiseWrites(context, role, stored.copy(promises = stored.promises.filterNot { it.key == gone.key } + gone))
        return PromiseFormSaved(base.writes(now.save(restoring, merged, today, newer), context), isNew = true)
    }

    private fun merged(card: PromiseCard, opened: PromiseCardDraft, mine: PromiseCardDraft, newer: PromiseCardDraft, answers: EditAnswers): PromiseCardDraft {
        fun json(draft: PromiseCardDraft) = buildJsonObject {
            put("to", draft.to)
            if (card.asksCount) put("count", draft.count)
            put("price", draft.price?.let { storedDecimal(JsonPrimitive(it)) })
            put("state", draft.state.name)
            put("note", draft.note)
        }
        if (json(opened) == json(newer)) return mine
        val values = EditShape().merge(json(opened), json(mine), json(newer), answers)
        fun text(field: String) = values[field]?.jsonPrimitive?.contentOrNull
        return PromiseCardDraft(text("to"), values["count"]?.jsonPrimitive?.intOrNull, text("price"),
            PromiseState.valueOf(requireNotNull(text("state"))), text("note"))
    }
}
