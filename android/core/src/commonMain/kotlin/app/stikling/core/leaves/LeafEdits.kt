package app.stikling.core.leaves

import app.stikling.core.care.SubjectType
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.FormEdits
import app.stikling.core.measurements.edit
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.text
import app.stikling.core.photos.PhotoWrites
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.plantform.formText
import app.stikling.core.shelves.LeafWrites
import app.stikling.core.shelves.Variegation
import app.stikling.core.shelves.dayAt
import app.stikling.core.shelves.optionalChoice
import app.stikling.core.shelves.subjectType
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the leaf form holds. [rating] is null until one is picked. */
@Serializable
data class LeafForm(val on: String, val rating: Variegation?, val note: String? = null) {
    companion object {
        fun of(leaf: RawRecord) = LeafForm(leaf.data.dayAt("on").toString(),
            leaf.data.optionalChoice("rating", Variegation.entries), leaf.data.text("note"))
    }
}

enum class LeafError { InFuture, NoRating }

/** Logs a leaf with its photos, and corrects one that may have been changed or deleted elsewhere while its form was open. */
class LeafEdits(private val context: WriteContext, private val role: CollectionRole) {
    private val writes = LeafWrites(context, role)

    /**
     * [subject] is the plant or propagation as it is stored now. The photos belong to the leaf's own history line, and the
     * newest becomes the cover when there is none.
     */
    fun add(subject: RawRecord, form: LeafForm, photos: List<StoredPhoto>): List<RecordWrite> {
        val type = when (subject.key.kind) {
            RecordKinds.plants.name -> SubjectType.Plant
            RecordKinds.propagations.name -> SubjectType.Propagation
            else -> throw IllegalArgumentException("A leaf is logged on a plant or a propagation.")
        }
        require(subject.key.space == context.space && subject.data.text("deletedAt") == null) { "The subject is deleted." }
        val leaf = writes.add(type, subject.key.id, requireNotNull(form.rating), LocalDate.parse(form.on), form.note, photos.map { it.id })
        val stored = PhotoWrites(context, role).add(subject, photos)
            .filterNot { it is RecordWrite.New && it.record.key.kind == RecordKinds.timeline.name }
        return stored + leaf
    }

    /** [opened] is the leaf as the form read it, [stored] as it is now and [entries] the history of its plant or propagation. */
    fun edit(stored: RawRecord?, opened: RawRecord, form: LeafForm, entries: List<RawRecord>, answers: EditAnswers): List<RecordWrite> {
        val today = context.now.toLocalDateTime(context.zone).date
        val base = EditBase.of(stored, opened, answers, context)
        val merged = edits.merge(LeafForm.of(opened), form, LeafForm.of(base.row), answers) {
            buildList {
                if (it.rating == null) add(LeafError.NoRating)
                if (LocalDate.parse(it.on) > today) add(LeafError.InFuture)
            }
        }
        val rating = requireNotNull(merged.rating)
        val day = LocalDate.parse(merged.on)
        val changes = writes.editLeaf(base.row, entries, day, rating, merged.note)
        if (!base.comesBack || changes.any { it is RecordWrite.Edit && it.key.kind == RecordKinds.timeline.name }) {
            return base.writes(changes, context)
        }
        // Its line went away with it, so it gets a new one
        val type = requireNotNull(base.row.data.subjectType())
        val line = writes.add(type, requireNotNull(base.row.data.idAt("subjectId")), rating, day, merged.note, emptyList()).first() as RecordWrite.New
        val linked = edit(base.row, buildJsonObject {
            put("on", day.toString()); put("rating", rating.name); put("note", JsonPrimitive(formText(merged.note)))
            put("timelineEntryId", line.record.key.id)
        }, context)
        return base.writes(listOf(linked), context) + line
    }

    private companion object {
        val edits = FormEdits(LeafForm.serializer())
    }
}
