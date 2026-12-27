package app.stikling.core.sellers

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditShape
import app.stikling.core.edits.same
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.formText
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.setEdits
import app.stikling.core.storage.webField
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What the form for a seller holds. */
data class SellerForm(val name: String?, val kind: SellerKind, val notes: String?)

/** How the form for a seller goes together with what was stored while it was open, as `SellerService.SaveAsync` does it. */
object SellerEdits {
    /** Every field stands on its own, as on the web. */
    private val shape = EditShape()

    /**
     * What was [typed] since the form was [opened], put onto the seller as it is [stored] now. Throws AskFirst when the
     * person has to choose. [other] is true when the seller was merged into another one, which [stored] then is. What that
     * one has nothing in was never cleared by anybody, so what was typed there goes in without a question.
     */
    fun merged(opened: SellerForm, typed: SellerForm, stored: SellerForm, other: Boolean, answers: EditAnswers): SellerForm {
        if (!other && opened == stored) return typed
        val mine = parts(typed)
        val newer = parts(stored)
        val was = JsonObject(parts(opened).mapValues { (field, value) ->
            if (other && same(newer[field], JsonNull) && !same(mine[field], value)) newer.getValue(field) else value
        })
        val merged = shape.merge(was, mine, newer, answers)
        // What is as it is stored keeps the exact way it is written there
        fun from(field: String) = if (merged[field] == newer[field]) stored else typed
        return SellerForm(from("name").name, from("kind").kind, from("notes").notes)
    }

    /**
     * The seller to save onto when it isn't on the list any more. [stored] is what is left of it, and [opened] the seller as
     * the form read it. Throws AskFirst until the person has said it may come back.
     */
    fun deleted(stored: RawRecord?, opened: RawRecord, answers: EditAnswers, context: WriteContext): EditBase {
        // One that was merged into a seller that is deleted too has nowhere to go on, so it is like any deleted one
        val own = stored?.takeIf { it.data.webField("mergedIntoId").let { into -> into != null && into != JsonNull } }
            ?.let { it.edit(it.data.setEdits("mergedIntoId", JsonNull)) } ?: stored
        return EditBase.of(own, opened, answers, context)
    }

    private fun parts(form: SellerForm) = JsonObject(mapOf(
        "name" to JsonPrimitive(form.name?.let(::spaced)), "kind" to JsonPrimitive(form.kind.name), "notes" to JsonPrimitive(formText(form.notes)),
    ))

    /** Without the extra spaces a name is stored without. */
    private fun spaced(name: String) = name.map { if (DotNetText.isWhiteSpace(it)) ' ' else it }.joinToString("").split(' ')
        .filter { it.isNotEmpty() }.joinToString(" ")
}
