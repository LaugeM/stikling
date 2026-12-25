package app.stikling.core.propagations

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditShape
import app.stikling.core.edits.changedSinceMade
import app.stikling.core.edits.same
import app.stikling.core.plantform.FormDraft
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormError
import app.stikling.core.plantform.PlantFormSave
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.plantform.formText
import app.stikling.core.sync.string
import app.stikling.core.today.Places
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A parent that lives with someone else. It is a plant of its own, saved together with the propagation. */
@Serializable
data class OtherParent(val id: String, val fields: JsonObject) {
    val name get() = formText(fields["nickname"].string)
        ?: listOfNotNull(formText(fields["genus"].string), formText(fields["species"].string),
            formText(fields["cultivar"].string)?.let { "'$it'" }).joinToString(" ")
    val livesWith get() = formText(fields["livesWith"].string)

    companion object {
        /** Null while there is no name to know it by. */
        fun of(id: String, genus: String, species: String, cultivar: String, nickname: String, livesWith: String): OtherParent? {
            if (formText(genus) == null && formText(nickname) == null) return null
            val texts = mapOf("genus" to genus, "species" to species, "cultivar" to cultivar, "nickname" to nickname, "livesWith" to livesWith)
            return OtherParent(id, JsonObject(texts.mapValues { JsonPrimitive(formText(it.value)) } +
                mapOf("livesElsewhere" to JsonPrimitive(true), "origin" to JsonPrimitive("Unknown"))))
        }
    }
}

/**
 * What the form for a propagation holds while it is filled in: `PropagationForm`. The fields it shares with a plant's form
 * are in [form], under the names the record uses, so the two forms use the same boxes.
 */
@Serializable
data class BatchFormDraft(
    val form: PlantFormDraft,
    /** The whole record as the form opened it, which is what comes back if it was deleted since. Null for a new one. */
    val row: JsonObject? = null,
    val openedContainer: String? = null,
    val container: String? = null,
    val dryFirst: Boolean = false,
    val dryAmount: String = "1",
    val dryInDays: Boolean = false,
    /** The wish it was started from. One with the same name is found without it. */
    val wishId: String? = null,
    val markWishGot: Boolean = true,
    /** The number that came from the parent, so another parent can replace it. */
    val numberSuggested: String? = null,
    val otherParent: OtherParent? = null,
    /**
     * What the form started from, for one that was new when an earlier save of it went through and that was changed since.
     * Nothing says what that save held, so it can differ from both what is typed and what is stored.
     */
    val madeFrom: JsonObject? = null,
) : FormDraft<BatchFormDraft> {
    override val id get() = form.id
    override val isNew get() = form.isNew
    override val openedRow get() = row
    override val changed get() = form.changed || container != openedContainer || dryWrong || otherParent != null

    private val dryTime get() = dryAmount.trim().toIntOrNull()?.takeIf { it in 1..999 }
    /** It dried first, but for how long can't be read. */
    val dryWrong get() = dryFirst && dryTime == null
    val driedForHours get() = (form.values["driedForHours"] as? JsonPrimitive)?.intOrNull
    val parentId get() = form.choice("parentPlantId")
    val shows get() = BatchFormRules.visibility(form.values, row, form.seller)
    val minCount get() = BatchFormRules.minCount(form.values)

    fun edit(change: (PlantFormDraft) -> PlantFormDraft) = copy(form = change(form))

    /** False for a number box that isn't shown for the propagation as it is now. */
    fun asks(key: String) = when (key) {
        "waterChangeDays" -> shows.waterChange
        "cormSizeMm" -> shows.corm
        "seedsGerminated" -> shows.seeds
        else -> true
    }

    fun isWrong(key: String, units: PlantFormUnits) = asks(key) && form.isWrong(key, units)

    /** The cut end dried before it was started, for [amount] hours or days. */
    fun dry(first: Boolean = dryFirst, amount: String = dryAmount, inDays: Boolean = dryInDays): BatchFormDraft {
        val next = copy(dryFirst = first, dryAmount = amount, dryInDays = inDays)
        val hours = if (first) BatchFormRules.dryingHours(next.dryTime, inDays) else null
        return next.edit { it.copy(values = JsonObject(it.values + ("driedForHours" to JsonPrimitive(hours)))) }
    }

    private fun withDrying(): BatchFormDraft {
        val (amount, inDays) = driedForHours?.let(BatchFormRules::drying) ?: return copy(dryFirst = false, dryAmount = "1", dryInDays = false)
        return copy(dryFirst = true, dryAmount = amount.toString(), dryInDays = inDays)
    }

    private fun parent(data: BatchFormData) = parentId?.let { id ->
        otherParent?.takeIf { it.id == id }?.fields ?: data.plants.firstOrNull { it.key.id == id }?.data
    }

    /** True while the name is the parent's, which then says it. */
    fun nameCollapsed(data: BatchFormData) = BatchFormChoices.nameCollapsed(form.values, parent(data), false)

    /** The propagation that shows how it was done last time. Null when this one is started that way already. */
    fun lastTime(data: BatchFormData): JsonObject? = BatchFormChoices.lastTime(
        JsonObject(form.values + ("container" to JsonPrimitive(container))), data.propagations, data.zone)?.data

    /** The wish it is for, which is got once it is saved. */
    fun wish(data: BatchFormData, currentName: (String?, String?) -> Pair<String?, String?>): JsonObject? =
        if (isNew) BatchFormChoices.wishHere(form.values, data.wish, data.wishes, data.zone, currentName)?.data else null

    /** `PropagationForm.ParentChanged`: suggests the parent's next number, and fills in an empty name and place. */
    fun pickParent(id: String?, data: BatchFormData, places: Places): BatchFormDraft {
        val parent = edit { it.pick("parentPlantId", id) }.parent(data)
        val here = places.nameOf(form.placeId) ?: formText(form.newRoom)
        val number = form.choice("collectionNumber")
        val untouched = isNew && (PlantRecordRules.blank(number) || number == numberSuggested)
        val fields = BatchFormChoices.parentChanged(form.values, id, parent, isNew, numberSuggested, data.numbers, here, places).fields
        val next = form.copy(values = fields)
        val place = if (here == null) parent?.batchId("placeId")?.let(places::find)?.id else null
        return copy(form = if (place == null) next else next.pickPlace(place),
            numberSuggested = if (untouched) fields["collectionNumber"].string else numberSuggested)
    }

    fun addParent(parent: OtherParent, data: BatchFormData, places: Places) = copy(otherParent = parent).pickParent(parent.id, data, places)

    /** `PropagationForm.UseLastTime`: started the same way as [from]. */
    fun useLastTime(from: JsonObject, data: BatchFormData) = copy(
        form = form.copy(values = BatchFormChoices.useLastTime(form.values, from), typed = form.typed - "waterChangeDays"),
        container = data.containerOf(from),
    ).withDrying()

    override fun continued(stored: BatchFormDraft, sent: BatchFormDraft?): BatchFormDraft {
        val was = sent ?: copy(form = form.copy(values = form.opened), container = openedContainer).withDrying()
        val dried = Triple(dryFirst, dryAmount, dryInDays) != Triple(was.dryFirst, was.dryAmount, was.dryInDays)
        val next = stored.copy(
            form = form.continued(stored.form, sent?.form), container = if (container == was.container) stored.container else container,
            otherParent = otherParent.takeIf { it != sent?.otherParent },
        )
        val edit = if (dried) next.dry(dryFirst, dryAmount, dryInDays) else next
        return if (stored.row?.changedSinceMade() == true) edit.copy(madeFrom = edit.madeFrom(sent)) else edit
    }

    /** The parts a merge starts from. What is as it is stored starts there, and the rest as it was [sent], if that is known. */
    private fun madeFrom(sent: BatchFormDraft?): JsonObject {
        val stored = openedParts()
        val typed = typedParts()
        val first = sent?.typedParts()
        val differs = typed.keys.filter { !same(typed[it], stored[it]) }.toSet()
        val touched = differs + shape.groups.filter { group -> group.any { it in differs } }.flatten()
        return JsonObject(typed.mapValues { (key, _) ->
            // A list is put together with the stored one already
            if (key !in touched || key in PlantFormSave.lists) stored[key] ?: JsonNull
            else if (first == null) unknown else first[key] ?: JsonNull
        })
    }

    /** A room or a spot that was typed and is there by now is the same as picking it. */
    internal fun withKnownPlace(place: (PlantFormDraft) -> String?): BatchFormDraft {
        fun known(form: PlantFormDraft) = if (formText(form.newRoom) == null && formText(form.newSpot) == null) null else place(form)
        val start = madeFrom?.takeIf { it["newRoom"] != unknown }?.let { from ->
            known(form.copy(values = JsonObject(form.values + ("placeId" to (from["placeId"] ?: JsonNull))),
                newRoom = from["newRoom"].string, newSpot = from["newSpot"].string))
                ?.let { JsonObject(from + mapOf("placeId" to JsonPrimitive(it), "newRoom" to JsonNull, "newSpot" to JsonNull)) }
        }
        return copy(form = known(form)?.let(form::pickPlace) ?: form, madeFrom = start ?: madeFrom)
    }

    /**
     * What was changed here, put onto the propagation as it is stored now, which [stored] is the form for. Throws AskFirst
     * when the person has to choose between the two.
     */
    internal fun onto(stored: BatchFormDraft, answers: EditAnswers, errors: (JsonObject) -> List<PlantFormError>): BatchFormDraft {
        val merged = shape.merge(madeFrom ?: openedParts(), typedParts(), stored.openedParts(), answers, errors = errors)
        // A name that is still the stored one keeps its exact text, so it isn't taken for a new one
        fun name(key: String, now: String?) = merged[key].string.let { if (it == formText(now)) now else it }
        return stored.copy(
            form = stored.form.copy(values = JsonObject(stored.form.values + merged.filterKeys { it in stored.form.values }),
                seller = name("seller", stored.form.openedSeller), newRoom = merged["newRoom"].string, newSpot = merged["newSpot"].string),
            container = name("container", stored.openedContainer),
            otherParent = otherParent?.takeIf { it.id == merged["parentPlantId"].string },
        ).withDrying()
    }

    private fun openedParts() = parts(form.opened, form.openedSeller, openedContainer)
    private fun typedParts() = parts(form.values, form.seller, container, form.newRoom, form.newSpot)

    /** A seller and a container are compared by name, since the id only follows once it is saved. */
    private fun parts(values: JsonObject, seller: String?, container: String?, newRoom: String? = null, newSpot: String? = null) =
        JsonObject(values - setOf("sellerId", "source", "containerPotId") + mapOf("seller" to seller, "container" to container,
            "newRoom" to newRoom, "newSpot" to newSpot).mapValues { JsonPrimitive(formText(it.value)) })

    override fun followPhotos(oldest: LocalDate?, today: LocalDate) = edit { it.followPhotos("startedOn", oldest, today) }
    fun keepToday(today: LocalDate) = edit { it.keepToday(today, "startedOn") }

    companion object {
        /** Stands for a value nobody knows, which is like nothing that can be typed. */
        private val unknown = JsonPrimitive("\u0000")

        /** The names are the web's, as far as this form has the fields. A place is chosen with what was typed for a new one. */
        private val shape = EditShape(
            groups = listOf(
                listOf("genus", "species", "cultivar", "nameQualifier", "nameNote"),
                listOf("parentPlantId", "parentIsGuess", "seller"),
                listOf("medium", "soilMixId", "soilBatchId"),
                listOf("type", "seedsGerminated", "firstGerminatedOn", "cormSizeMm"),
                listOf("verdict", "verdictReason", "verdictRating"),
                listOf("attention", "attentionLater"),
                listOf("placeId", "newRoom", "newSpot"),
            ),
            sets = PlantFormSave.lists,
        )

        internal fun new(id: String, data: BatchFormData, request: BatchFormRequest, places: Places, today: LocalDate): BatchFormDraft {
            val fields = PropagationFormRow.read(data.fields, null, id, today, original = true)
            val place = fields.batchId("placeId")?.let(places::find)?.id
            val values = JsonObject(fields + ("placeId" to JsonPrimitive(place)))
            return BatchFormDraft(PlantFormDraft(id, true, values, values, data.sellerText, data.sellerText), null, data.containerText, data.containerText,
                wishId = request.wishId, numberSuggested = values["collectionNumber"].string)
        }

        internal fun of(stored: BatchFormData): BatchFormDraft {
            val original = requireNotNull(stored.original)
            val form = PlantFormDraft(original.key.id, false, stored.fields, stored.fields, stored.sellerText, stored.sellerText)
            return BatchFormDraft(form, original.data, stored.containerText, stored.containerText).withDrying()
        }
    }
}
