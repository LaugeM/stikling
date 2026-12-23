package app.stikling.core.propagations

import app.stikling.core.plantform.PlaceFormWrites
import app.stikling.core.plantform.PlantLookups
import app.stikling.core.pots.PotWrites
import app.stikling.core.sellers.SellerKind
import app.stikling.core.sellers.SellerWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import app.stikling.core.wishes.WishWrites
import kotlinx.serialization.json.*
import kotlinx.datetime.toLocalDateTime

/** References resolved during the save. Read the underlying records under the caller's collection lock. */
data class BatchFormReferences(
    val sellers: List<RawRecord>, val pots: List<RawRecord>, val places: Places,
    val lookups: PlantLookups, val parents: List<RawRecord>, val timeline: List<RawRecord>,
)

data class BatchFormSubmission(
    val fields: JsonObject, val sellerText: String?, val containerText: String?, val location: String?,
    val dryFirst: Boolean, val dryAmount: Int?, val dryInDays: Boolean, val markWishGot: Boolean = true,
)

data class BatchFormSaveResult(val writes: List<RecordWrite>, val wishAfterCommit: RawRecord?, val destination: String, val replace: Boolean)

object BatchFormSave {
    /** Build writes without committing them. Preserve the editable batch id across retries. */
    fun prepare(data: BatchFormData, input: BatchFormSubmission, id: String, context: WriteContext,
                role: CollectionRole, refs: BatchFormReferences, photos: List<PlantLogPhoto> = emptyList(),
                partialCreate: RawRecord? = null,
                currentName: (String?,String?) -> Pair<String?,String?> = { g,s -> g to s }): BatchFormSaveResult {
        require(BatchFormRules.canEdit(role))
        val new = data.original == null
        require(new || data.original.key.id == id)
        val issues = BatchFormChecks.problems(input.fields, context.now.toLocalDateTime(context.zone).date, data.inches,
            input.dryFirst && input.dryAmount !in 1..999, !new, data.plantsFromIt)
        require(issues.isEmpty()) { issues.joinToString { it.resource } }
        val clean = BatchFormRules.cleanup(input.fields,input.dryFirst,input.dryAmount,input.dryInDays,data.plantsFromIt,!new)
        val fields = clean.toMutableMap()
        val writes = mutableListOf<RecordWrite>()
        if (!clean.batchPresent("parentPlantId")) {
            val current = clean.batchId("sellerId")
            val initial = if (new && current == null) null else data.sellerText
            if (input.sellerText != initial || current == null && data.knownSeller) {
                val selected = SellerWrites(refs.sellers,context,role).choose(input.sellerText,SellerKind.Other,current)
                fields["source"] = JsonPrimitive(selected.source); fields["sellerId"] = JsonPrimitive(selected.sellerId)
                writes += selected.writes
            }
        }
        val currentPot = clean.batchId("containerPotId")
        val initialPot = if (new && currentPot == null) null else data.containerText
        if (input.containerText != initialPot || currentPot == null && data.knownContainer) {
            val selected = PotWrites.chooseContainer(input.containerText,currentPot,refs.pots,context,role)
            fields["container"] = JsonPrimitive(selected.name); fields["containerPotId"] = JsonPrimitive(selected.potId)
            writes += selected.writes
        }
        val place = PlaceFormWrites.placeId(input.location,clean.batchId("placeId"),refs.places,role,context)
        fields["placeId"] = JsonPrimitive(place.id)
        writes += place.writes
        val forms = PropagationFormWrites(context,role)
        writes += if (data.original == null) forms.create(id,JsonObject(fields),photos,partialCreate,refs.parents,refs.timeline)
            else forms.update(data.original,JsonObject(fields),refs.lookups).writes
        val wish = if (new && input.markWishGot) BatchFormChoices.wishHere(clean,data.wish,data.wishes,context.zone,currentName) else null
        return BatchFormSaveResult(writes,wish,if (new) "propagations/$id?made=true" else "propagations/$id",new)
    }

    /** Apply this separately after the batch commit. A failed wish never makes an already saved batch a failed save. */
    fun finishWish(wish: RawRecord, photos: List<RawRecord>, propagationId: String, context: WriteContext, role: CollectionRole) =
        WishWrites.markGot(wish,photos,null,propagationId,context,role)
}
