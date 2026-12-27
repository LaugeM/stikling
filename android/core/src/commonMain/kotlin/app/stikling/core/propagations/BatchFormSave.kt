package app.stikling.core.propagations

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditsDontFit
import app.stikling.core.storage.webField
import app.stikling.core.photos.PhotoWrites
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.plantform.*
import app.stikling.core.pots.PotWrites
import app.stikling.core.sellers.SellerKind
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.PlantLogPhoto
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishWrites
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** `PropagationForm.SaveAsync`: turns a form into the records to save, from the records as they are now. */
object BatchFormSave {
    /** What the form works with on top of what [PlantFormRecords] always reads. A save needs the photos too, since a wish has some. */
    val kinds: List<RecordKind> = listOf(RecordKinds.wishes, RecordKinds.seedLots, RecordKinds.crosses)
    val kindsToSave: List<RecordKind> = kinds + RecordKinds.photos

    private val texts = setOf("nickname", "genus", "species", "cultivar", "nameNote", "notes", "sitterNote", "arrivalNote", "collectionNumber", "experiment")

    /** Decided on their own, from what was typed or picked. */
    private val apart = setOf("placeId", "sellerId", "source", "containerPotId", "container")

    fun plan(
        draft: BatchFormDraft, now: PlantFormRecords, photos: List<StoredPhoto>, role: CollectionRole, ctx: WriteContext,
        potName: (PotChoice) -> String,
        /** The genus and species a plant goes by now, from the list of names. */
        currentName: (String?, String?) -> Pair<String?, String?> = { genus, species -> genus to species },
        /** What the person has answered about a propagation that was changed or deleted while the form was open. */
        answers: EditAnswers = EditAnswers(),
    ): PlantFormOutcome {
        require(BatchFormRules.canEdit(role)) { "role" }
        val today = ctx.now.toLocalDateTime(ctx.zone).date
        val stored = now.raw(RecordKinds.propagations).firstOrNull { it.key.id == draft.id }
        if (draft.isNew && stored != null) {
            if (stored.data.batchPresent("deletedAt")) return PlantFormOutcome.Gone
            // An earlier try saved it, and what was typed since then must not be lost
            val edit = BatchFormLoader(now::rows, ctx.zone).load(BatchFormRequest(draft.id), role, today, "en")?.let(BatchFormDraft::of)
                ?: return PlantFormOutcome.Gone
            val outcome = plan(draft.continued(edit, null), now, photos, role, ctx, potName, currentName, answers)
            val same = outcome is PlantFormOutcome.Save &&
                outcome.records.all { it.key == stored.key && it.data - "updatedAt" == stored.data - "updatedAt" }
            return if (same) PlantFormOutcome.SavedBefore else outcome
        }

        val errors = mutableListOf<PlantFormError>()
        for (key in draft.form.typed.keys) if (draft.isWrong(key, now.settings.units)) errors += PlantFormError(PlantFormProblem.NotANumber, key)
        if (draft.isNew) return write(draft, null, errors, now, photos, role, ctx, potName, currentName)

        // What is wrong in the form itself comes before any question
        errors += BatchFormChecks.problems(draft.form.values, today, draft.dryWrong, true, 0)
        if (errors.isNotEmpty()) return PlantFormOutcome.Refused(errors)
        val opened = RawRecord.read(ctx.space, RecordKinds.propagations.name, requireNotNull(draft.row).toString())
        val base = EditBase.of(stored, opened, answers, ctx)
        if (base.row.data == draft.row && draft.madeFrom == null) return write(draft, base, errors, now, photos, role, ctx, potName, currentName)
        val newer = requireNotNull(now.replacing(base.row).batch(BatchFormRequest(draft.id), ctx.now, "en"))
        val merged = try {
            draft.withKnownPlace { form -> PlantFormSave.place(form, now.places, role, ctx)?.takeIf { it.writes.isEmpty() }?.id }
                .onto(BatchFormDraft.of(newer), answers, { id -> now.places.find(id)?.id }) { BatchFormChecks.problems(it, today, false, true, newer.made) }
        } catch (e: EditsDontFit) {
            return PlantFormOutcome.Refused(e.reasons.filterIsInstance<PlantFormError>())
        }
        return write(merged, base, errors, now, photos, role, ctx, potName, currentName)
    }

    /** [onto] is the propagation the form is saved onto, null for a new one, and [errors] is what is wrong already. */
    private fun write(
        draft: BatchFormDraft, onto: EditBase?, errors: MutableList<PlantFormError>, now: PlantFormRecords, photos: List<StoredPhoto>,
        role: CollectionRole, ctx: WriteContext, potName: (PotChoice) -> String,
        currentName: (String?, String?) -> Pair<String?, String?>,
    ): PlantFormOutcome {
        val today = ctx.now.toLocalDateTime(ctx.zone).date
        val form = draft.form
        val stored = onto?.row
        val base = stored?.data ?: JsonObject(emptyMap())
        val changes = changes(form, base).toMutableMap()
        val place = PlantFormSave.place(form, now.places, role, ctx)
        if (place == null) errors += PlantFormError(PlantFormProblem.PlaceGone, "placeId")
        else if (draft.isNew || place.id != form.opened.batchId("placeId")) changes["placeId"] = JsonPrimitive(place.id)

        val checked = JsonObject(base + changes)
        val plants = now.raw(RecordKinds.plants)
        val made = plants.count { !it.data.batchPresent("deletedAt") && it.data.batchId("fromPropagationId") == draft.id }
        errors += BatchFormChecks.problems(checked, today, draft.dryWrong, !draft.isNew, made)
        if (errors.isNotEmpty()) return PlantFormOutcome.Refused(errors)

        val parentId = checked.batchId("parentPlantId")
        val parent = draft.otherParent?.takeIf { new -> new.id == parentId && plants.none { it.key.id == new.id } }?.let {
            FullPlantFormWrites.create(it.fields, emptyList(), role, PlantFormSave.startingWith(it.id, ctx))
        }.orEmpty()
        val sellerWrites = if (parentId != null) emptyList() else chooseSeller(form, checked, now, ctx, changes)
        val containerWrites = chooseContainer(draft, checked, now, role, ctx, changes)

        val forms = PropagationFormWrites(ctx, role)
        val fields = JsonObject(changes)
        val known = plants + parent.filterIsInstance<RecordWrite.New>().map { it.record }.filter { it.key.kind == RecordKinds.plants.name }
        val placeWrites = place?.writes.orEmpty()
        val writes = buildList<RecordWrite> {
            addAll(placeWrites)
            addAll(parent)
            addAll(sellerWrites)
            addAll(containerWrites)
            if (onto == null) {
                val batch = forms.create(draft.id, fields, photos.map { PlantLogPhoto(it.id, it.taken(ctx.now, ctx.zone).first) }, parents = known)
                val record = batch.filterIsInstance<RecordWrite.New>().first { it.record.key.kind == RecordKinds.propagations.name }.record
                addAll(PlantFormSave.photoRecords(record, photos, role, ctx))
                addAll(batch)
            } else {
                addAll(onto.writes(forms.update(onto.row, onto.row, fields, known, now.lookups(placeWrites.map { it.record }, potName)).writes +
                    PhotoWrites(ctx, role).add(onto.row, photos), ctx))
            }
            if (draft.isNew && draft.markWishGot) addAll(gotWish(draft, fields, now, role, ctx, currentName))
        }
        return PlantFormOutcome.Save(PlantFormSave.records(writes,
            listOfNotNull(stored) + now.raw(RecordKinds.wishes) + now.rows(RecordKinds.photos.name)))
    }

    /** Only what differs from how the form opened, worked into the propagation as it is stored now. A new one is written whole. */
    private fun changes(form: PlantFormDraft, stored: JsonObject): Map<String, JsonElement> = buildMap {
        for ((key, value) in form.values) {
            if (key in apart && (key == "placeId" || !form.isNew)) continue
            if (key in texts) {
                val text = formText(form.text(key))
                if (form.isNew || text != formText(form.opened.batchText(key))) put(key, JsonPrimitive(text))
            } else if (form.isNew || value != form.opened[key]) put(key, when {
                key !in PlantFormSave.lists -> value
                form.isNew -> PlantFormSave.listElements(key, PlantRow(form.values).elements(key))
                else -> PlantFormSave.merged(key, PlantRow(form.opened).elements(key),
                    PlantRow(form.values).elements(key), (stored.webField(key) as? JsonArray).orEmpty())
            })
        }
        // A batch of soil belongs to its mix
        if ("soilMixId" in this) form.values["soilBatchId"]?.let { put("soilBatchId", it) }
    }

    /** A name that was only text before is tied to the seller it names, as the web does it. */
    private fun chooseSeller(form: PlantFormDraft, checked: JsonObject, now: PlantFormRecords, ctx: WriteContext, changes: MutableMap<String, JsonElement>): List<RecordWrite> {
        val current = checked.batchId("sellerId")
        val typed = form.isNew && current == null || formText(form.seller) != formText(form.openedSeller)
        if (!typed && current != null) return emptyList()
        val choice = now.sellers(ctx).choose(if (typed) form.seller else checked.batchText("source"), SellerKind.Other, current)
        if (!typed && (choice.sellerId == null || choice.writes.isNotEmpty())) return emptyList()
        changes["sellerId"] = JsonPrimitive(choice.sellerId)
        changes["source"] = JsonPrimitive(choice.source)
        return choice.writes
    }

    private fun chooseContainer(draft: BatchFormDraft, checked: JsonObject, now: PlantFormRecords, role: CollectionRole, ctx: WriteContext,
                                changes: MutableMap<String, JsonElement>): List<RecordWrite> {
        val current = checked.batchId("containerPotId")
        val typed = draft.isNew && current == null || draft.container != draft.openedContainer
        if (!typed && current != null) return emptyList()
        val choice = PotWrites.chooseContainer(if (typed) draft.container else checked.batchText("container"), current, now.raw(RecordKinds.pots), ctx, role)
        if (!typed && (choice.potId == null || choice.writes.isNotEmpty())) return emptyList()
        changes["containerPotId"] = JsonPrimitive(choice.potId)
        changes["container"] = JsonPrimitive(choice.name)
        return choice.writes
    }

    /** The wish it is for is got now. One that can't be read must not stop the propagation from being saved. */
    private fun gotWish(draft: BatchFormDraft, fields: JsonObject, now: PlantFormRecords, role: CollectionRole, ctx: WriteContext,
                        currentName: (String?, String?) -> Pair<String?, String?>): List<RecordWrite> = try {
        val wishes = now.raw(RecordKinds.wishes)
        BatchFormChoices.wishHere(fields, wishes.firstOrNull { it.key.id == draft.wishId }, wishes, ctx.zone, currentName)
            ?.let { WishWrites.markGot(it, now.rows(RecordKinds.photos.name), null, draft.id, ctx, role).writes }.orEmpty()
    } catch (_: IllegalArgumentException) { emptyList() }
}
