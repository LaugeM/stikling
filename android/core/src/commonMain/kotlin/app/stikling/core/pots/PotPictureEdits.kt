package app.stikling.core.pots

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditShape
import app.stikling.core.photos.Crop
import app.stikling.core.photos.photoCaption
import app.stikling.core.photos.photoCrop
import app.stikling.core.plantform.formStamp
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.setEdits
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.sync.string
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

/** Only the visible bits of a frame participate in the question. Unknown framing metadata survives a save. */
object PotPictureEdits {
    fun caption(value: String?) = buildJsonObject { put("description", JsonPrimitive(value)) }
    fun frame(value: Crop?) = buildJsonObject { put("frame", (value ?: Crop()).stored(null)) }

    fun plan(pot: RawRecord?, photo: RawRecord?, potId: String, photoId: String, opened: JsonObject, typed: JsonObject,
             answers: EditAnswers, ctx: WriteContext, role: CollectionRole): List<RecordWrite> {
        require(role == CollectionRole.Editor && ctx.space.owner == RecordOwner.Collection)
        if (pot == null || photo == null || pot.isDeleted() || photo.isDeleted() || !PotWrites.belongsToPot(photo, potId))
            throw PotGoneException()
        require(pot.key.space == ctx.space && pot.key.kind == RecordKinds.pots.name && pot.key.id == potId)
        require(photo.key.space == ctx.space && photo.key.kind == RecordKinds.photos.name && photo.key.id == photoId)
        val field = opened.keys.single()
        require(typed.keys == opened.keys && field in setOf("description", "frame"))
        val newer = if (field == "description") caption(photo.data.webField(field).string) else frame(photo.data.photoCrop())
        val mine = if (field == "description") caption(photoCaption(typed.webField(field).string.orEmpty())) else frame(typed.photoCrop())
        val merged = EditShape().merge(opened, mine, newer, answers)
        if (merged == newer) return emptyList()
        val value = if (field == "description") merged.getValue(field) else (merged.photoCrop() ?: Crop()).stored(photo.data.webField(field))
        return listOf(RecordWrite.Edit(photo.key, photo.data.setEdits(field, value) +
            photo.data.setEdits("updatedAt", JsonPrimitive(formStamp(nextUpdatedPast(photo.data, ctx.now, ctx.zone))))))
    }
}
