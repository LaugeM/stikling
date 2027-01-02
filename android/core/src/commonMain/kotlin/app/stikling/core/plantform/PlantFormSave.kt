package app.stikling.core.plantform

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditsDontFit
import app.stikling.core.photos.PhotoWrites
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.propagations.BatchFormRules
import app.stikling.core.propagations.PotChoice
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.hasValue
import app.stikling.core.today.GoodMonthKind
import app.stikling.core.today.PlantLogPhoto
import app.stikling.core.today.Places
import app.stikling.core.today.ProblemWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

/** What stops the form from being saved, and the field it is about when it is about one: its name, or an own field's id. */
data class PlantFormError(val problem: FormProblem, val field: String? = null, /** The number the text names, when it names one. */ val number: Int? = null)

sealed interface PlantFormOutcome {
    /** Everything to save, in one go. */
    data class Save(val records: List<RawRecord>, val offer: SpeciesLikesOffer? = null) : PlantFormOutcome
    data class Refused(val errors: List<PlantFormError>) : PlantFormOutcome
    /** The new plant is stored already just as the form has it, so this is the same form once more. */
    data object SavedBefore : PlantFormOutcome
    /** The plant is no longer in the collection. */
    data object Gone : PlantFormOutcome
}

/** `PlantForm.SaveAsync`: turns a form into the records to save, from the records as they are now. */
object PlantFormSave {
    /** Text the web stores as it was typed. Here the spaces around it go, since a phone's keyboard adds them. */
    private val texts = setOf("nickname", "genus", "species", "cultivar", "nameNote", "livesWith", "notes", "sitterNote", "arrivalNote", "collectionNumber")
    internal val lists = setOf("tags", "needsAHand", "traits", "arrivalProblems", "rootingAids")

    fun plan(
        draft: PlantFormDraft, now: PlantFormRecords, photos: List<StoredPhoto>, role: CollectionRole, ctx: WriteContext, danish: Boolean,
        /** What the person has answered about a plant that was changed or deleted while the form was open. */
        answers: EditAnswers = EditAnswers(),
        /** A pot's name as the history has it, in centimetres. */
        potName: (PotChoice) -> String,
    ): PlantFormOutcome {
        require(role == CollectionRole.Editor) { "role" }
        val stored = now.storedPlant(draft.id)
        if (draft.isNew && stored != null) {
            // An earlier try saved it, and what was typed since then must not be lost
            val edit = now.edit(draft.id) ?: return PlantFormOutcome.Gone
            val outcome = plan(draft.continued(edit, null), now, photos, role, ctx, danish, answers, potName)
            val same = outcome is PlantFormOutcome.Save &&
                outcome.records.all { it.key == stored.key && it.data - "updatedAt" == now.storedPlant(draft.id)?.data.orEmpty() - "updatedAt" }
            return if (same) PlantFormOutcome.SavedBefore else outcome
        }
        if (draft.isNew) return write(draft, null, now, photos, role, ctx, danish, potName)
        // A form kept from before the app remembered the record has only what is stored to go by
        val row = draft.openedRow ?: stored?.data?.takeUnless { it.hasValue("deletedAt") } ?: return PlantFormOutcome.Gone
        val nothingNewer = stored?.data == draft.openedRow && draft.madeFrom == null

        // What is wrong in the form itself comes before any question
        val today = ctx.now.toLocalDateTime(ctx.zone).date
        val errors = mutableListOf<PlantFormError>()
        val opened = RawRecord.read(ctx.space, RecordKinds.plants.name, row.toString())
        if (!nothingNewer) {
            val typed = fieldChanges(draft, plantAsRead(opened).data, now, danish, today, errors)
            errors += problems(PlantRow.defaults + plantAsRead(opened).data + typed, draft.id, today)
            if (errors.isNotEmpty()) return PlantFormOutcome.Refused(errors)
        }
        val base = EditBase.of(stored, opened, answers, ctx)
        if (nothingNewer) return write(draft, base, now, photos, role, ctx, danish, potName)
        val records = now.replacing(base.row)
        val newer = requireNotNull(records.edit(draft.id))
        val fields = draft.ownFields.mapNotNull { (id, text) -> now.fields.firstOrNull { it.id == id }?.let { id to it.value(text, danish) } }.toMap()
        fun known(form: PlantFormDraft) = place(form, now.places, role, ctx)?.takeIf { it.writes.isEmpty() }?.id
        val merged = try {
            draft.withKnownPlace(::known).copy(madeFrom = draft.madeFrom?.withKnownPlace(draft, ::known))
                .onto(newer, answers, fields, { id -> now.places.find(id)?.id }) { problems(newer.values + it, draft.id, today) }
        } catch (e: EditsDontFit) {
            return PlantFormOutcome.Refused(e.reasons.filterIsInstance<PlantFormError>())
        }
        return write(merged, base, records, photos, role, ctx, danish, potName, draft)
    }

    /**
     * Writes what the form changed onto [onto], which is null for a new plant and otherwise the one [now] has. [asked] is the
     * form as the person filled it in. It differs from [draft] when that was put together with a newer plant, and it says
     * what the form offered and what was ticked there.
     */
    private fun write(
        draft: PlantFormDraft, onto: EditBase?, now: PlantFormRecords, photos: List<StoredPhoto>, role: CollectionRole, ctx: WriteContext,
        danish: Boolean, potName: (PotChoice) -> String, asked: PlantFormDraft = draft,
    ): PlantFormOutcome {
        val stored = onto?.let { now.raw(RecordKinds.plants).first { it.key.id == draft.id } }
        val today = ctx.now.toLocalDateTime(ctx.zone).date
        val settings = now.settings

        val errors = mutableListOf<PlantFormError>()
        val base = stored?.data ?: JsonObject(emptyMap())
        val changes = fieldChanges(draft, base, now, danish, today, errors).toMutableMap()

        val placeWrites = mutableListOf<RecordWrite>()
        val place = place(draft, now.places, role, ctx)
        if (place == null) errors += PlantFormError(PlantFormProblem.PlaceGone, "placeId")
        else {
            placeWrites += place.writes
            if (draft.isNew || place.id != guidOrNull(draft.opened["placeId"])) changes["placeId"] = JsonPrimitive(place.id)
        }
        val checked = PlantRow(PlantRow.defaults + base + changes)
        errors += problems(checked.data, draft.id, today)
        if (errors.isNotEmpty()) return PlantFormOutcome.Refused(errors)

        val sellerWrites = mutableListOf<RecordWrite>()
        if (formText(draft.seller) != formText(draft.openedSeller)) {
            val choice = now.sellers(ctx).chooseFor(draft.seller, checked.text("origin").orEmpty(), PlantRow(base).id("sellerId"))
            sellerWrites += choice.writes
            changes["sellerId"] = JsonPrimitive(choice.sellerId)
            changes["source"] = JsonPrimitive(choice.source)
        }

        val plantWrites = if (stored == null) create(draft, JsonObject(changes), photos, role, ctx) else {
            val cameInside = asked.cameInside(now.places) && draft.cameInside(now.places, asked.opened)
            // A quarantine another device set while the form was open stays as it is
            if (cameInside && asked.backQuarantine && PlantRow(draft.opened).text("quarantinedSince") == null) {
                changes["quarantinedSince"] = JsonPrimitive(today.toString())
                changes["quarantineDays"] = JsonPrimitive(settings.quarantineDays)
            }
            onto.writes(edit(asked, cameInside, stored, JsonObject(changes),
                now.lookups(placeWrites.filterIsInstance<RecordWrite.New>().map { it.record }, potName), today, role, ctx) +
                PhotoWrites(ctx, role).add(stored, photos), ctx)
        }
        val saved = records(placeWrites + sellerWrites + plantWrites, listOfNotNull(now.storedPlant(draft.id)))
        val plant = saved.firstOrNull { it.key.kind == RecordKinds.plants.name && it.key.id == draft.id }
        val offer = plant?.let { SpeciesLikesOffer.after(stored?.data ?: draft.opened, it, now.raw(RecordKinds.plants)) }
        return PlantFormOutcome.Save(saved, offer)
    }

    private fun problems(plant: Map<String, JsonElement>, id: String, today: LocalDate) =
        PlantRecordRules.problems(PlantRow(plant), id, today).map { PlantFormError(it, about[it]) }

    /** What was typed and picked, apart from the place and the seller. What can't be read is added to [errors]. */
    private fun fieldChanges(
        draft: PlantFormDraft, base: JsonObject, now: PlantFormRecords, danish: Boolean, today: LocalDate, errors: MutableList<PlantFormError>,
    ): Map<String, JsonElement> {
        // A box that isn't shown can't be put right. Its last value that could be read is kept, as on the web.
        val units = now.settings.units.copy(danish = danish)
        for (key in draft.typed.keys) if (draft.asks(key, now::selfWatering) && draft.isWrong(key, units)) errors += PlantFormError(PlantFormProblem.NotANumber, key)
        val changes = changes(draft, base, today)
        // They are put together with the newer ones already when the plant was changed somewhere else
        val fieldBase = if (draft.isNew && draft.copyOf != null) draft.opened else base
        val fields = ownFields(draft, now, fieldBase, danish, errors) ?: draft.values["ownFields"]?.takeIf {
            draft.isNew && draft.copyOf != null || !draft.isNew && it != draft.opened["ownFields"]
        }
        return if (fields == null) changes else changes + ("ownFields" to fields)
    }

    private fun guidOrNull(value: JsonElement?) = PlantRow(mapOf("placeId" to (value ?: JsonNull))).id("placeId")

    /** Only what differs from how the form opened, worked into the plant as it is stored now. */
    private fun changes(draft: PlantFormDraft, stored: JsonObject, today: LocalDate): Map<String, JsonElement> = buildMap {
        val opened = PlantRow(draft.opened)
        val values = PlantRow(draft.values)
        for ((key, value) in draft.values) {
            if (key == "placeId" || key == "ownFields") continue
            if (key in texts) {
                val text = formText(values.text(key))
                // A new plant is written whole, also with the name it got from its parent
                if (draft.isNew || text != formText(opened.text(key))) put(key, JsonPrimitive(text))
                continue
            }
            if (!draft.isNew && value == draft.opened[key]) continue
            put(key, when (key) {
                in lists -> if (draft.isNew) listElements(key, values.elements(key)) else merged(key, opened.elements(key), values.elements(key), PlantRow(stored).elements(key))
                "goodMonths" -> GoodMonthKind.entries.fold(if (draft.isNew) value else stored[key] ?: JsonNull) { map: JsonElement, kind ->
                    val months = draft.goodMonths(kind)
                    if (months == PlantFormDraft.months(draft.opened, kind.name)) map else PlantFormDraft.withMonths(map, kind.name, months)
                }
                else -> value
            })
        }
        if ("outerPotId" in this && this["outerPotId"] == JsonNull) {
            put("waterInOuterPot", JsonPrimitive(false))
            put("outerPotWatering", JsonNull)
        }
        if ("wateringFeedId" in this) put("wateringFeedEvery", draft.values["wateringFeedEvery"] ?: JsonNull)
        if (values.whole("dryWeightGrams") != opened.whole("dryWeightGrams") || values.whole("wateredWeightGrams") != opened.whole("wateredWeightGrams")) {
            val after = PlantRow(stored + this)
            val weighed = after.whole("dryWeightGrams") != null || after.whole("wateredWeightGrams") != null
            put("weighedOn", JsonPrimitive(today.toString().takeIf { weighed }))
        }
    }

    /** The stored words without the ones taken off in the form, and with the ones put on. */
    internal fun merged(opened: List<String>, now: List<String>, stored: List<String>): JsonArray =
        merged("", opened.map(::JsonPrimitive), now.map(::JsonPrimitive), stored.map(::JsonPrimitive))

    private val enumLists = mapOf(
        "arrivalProblems" to ArrivalProblemName.entries.map { it.name },
        "rootingAids" to BatchFormRules.rootingAids,
    )

    /** A known enum number reads as its name. An unknown value stays exactly as it was stored. */
    private fun listElement(key: String, value: JsonElement): JsonElement {
        val primitive = value as? JsonPrimitive ?: return value
        val names = enumLists[key] ?: return value
        val number = if (primitive.isString) primitive.content.trim().toIntOrNull() else primitive.intOrNull
        if (number != null) return names.getOrNull(number)?.let(::JsonPrimitive) ?: value
        if (primitive.isString) {
            val name = names.firstOrNull { it.equals(primitive.content, ignoreCase = key == "rootingAids") }
            if (name != null) return JsonPrimitive(name)
        }
        return value
    }

    /** The identity used when a form list is compared with the list it opened with. */
    internal fun listKey(key: String, value: JsonElement): String {
        val normalized = listElement(key, value)
        val primitive = normalized as? JsonPrimitive ?: return "json:$normalized"
        return PlantRecordRules.labelKey(primitive.contentOrNull ?: normalized.toString())
    }

    /** Tidies text entries as before, but does not discard a non-text entry from a newer version. */
    internal fun listElements(key: String, values: List<JsonElement>): JsonArray {
        val result = mutableListOf<JsonElement>()
        val strings = mutableSetOf<String>()
        for (raw in values) {
            val value = listElement(key, raw)
            val primitive = value as? JsonPrimitive
            if (primitive?.isString == true) {
                val text = PlantRecordRules.labels(listOf(primitive.content)).firstOrNull() ?: continue
                if (strings.add(PlantRecordRules.labelKey(text))) result += JsonPrimitive(text)
            } else result += value
        }
        return JsonArray(result)
    }

    /** The stored entries without the ones taken off in the form, and with the ones put on. */
    internal fun merged(key: String, opened: List<JsonElement>, now: List<JsonElement>, stored: List<JsonElement>): JsonArray {
        fun keys(values: List<JsonElement>) = values.map { listKey(key, it) }.toSet()
        val off = keys(opened) - keys(now)
        val on = now.filter { listKey(key, it) !in keys(opened) }
        return listElements(key, stored.filter { listKey(key, it) !in off } + on)
    }

    /** Tidied as the web's `TagPicker` does it, for the traits too, which the saved plant's own rules leave alone. */
    internal fun words(names: List<String>) = JsonArray(PlantRecordRules.labels(names).map(::JsonPrimitive))

    /** Null when no own field was changed. A field that was removed while the form was open is left alone. */
    private fun ownFields(draft: PlantFormDraft, now: PlantFormRecords, stored: JsonObject, danish: Boolean, errors: MutableList<PlantFormError>): JsonObject? {
        if (draft.ownFields.isEmpty()) return null
        val values = (stored["ownFields"] as? JsonObject).orEmpty().toMutableMap()
        for ((id, typed) in draft.ownFields) {
            val field = now.fields.firstOrNull { it.id == id } ?: continue
            val problem = field.problem(typed, danish)
            if (problem != null) {
                errors += PlantFormError(problem, id)
                continue
            }
            val value = field.value(typed, danish)
            if (value == null) values.remove(id) else values[id] = JsonPrimitive(value)
        }
        return JsonObject(values)
    }

    /** Null when the picked place is no longer there. */
    internal fun place(draft: PlantFormDraft, places: Places, role: CollectionRole, ctx: WriteContext): PlaceFormResult? {
        val was = PlantRow(draft.opened).id("placeId")
        val picked = draft.placeId
        if (formText(draft.newRoom?.replace('/', ' ')) != null) return PlaceFormWrites.placeId(draft.newRoom, was, places, role, ctx)
        if (picked == null) return PlaceFormResult(null, null, emptyList())
        if (!draft.isNew && picked == was && formPlace(draft.newSpot) == null) return PlaceFormResult(was, null, emptyList())
        val found = places.find(picked) ?: return null
        if (formPlace(draft.newSpot) != null) return PlaceFormWrites.addPlace(draft.newSpot, found.id, places, role, ctx)
        return PlaceFormResult(found.id, null, emptyList())
    }

    private fun create(draft: PlantFormDraft, fields: JsonObject, photos: List<StoredPhoto>, role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        val ids = startingWith(draft.id, ctx)
        val taken = photos.map { PlantLogPhoto(it.id, it.taken(ctx.now, ctx.zone).first) }
        val writes = FullPlantFormWrites.create(fields, taken, role, ids)
        if (photos.isEmpty()) return writes
        return photoRecords(writes.filterIsInstance<RecordWrite.New>().first().record, photos, role, ctx) + writes
    }

    /** The plant's own id comes first when it is written, and the form has it already. */
    internal fun startingWith(id: String, ctx: WriteContext): WriteContext {
        var first = true
        return ctx.copy(newId = { if (first) id.also { first = false } else ctx.newId() })
    }

    /** The records of the photos taken for a new [subject]. Its own writes have their history and the cover. */
    internal fun photoRecords(subject: RawRecord, photos: List<StoredPhoto>, role: CollectionRole, ctx: WriteContext) =
        PhotoWrites(ctx, role).add(subject, photos).filter { it is RecordWrite.New && it.record.key.kind == RecordKinds.photos.name }

    private fun edit(
        asked: PlantFormDraft, cameInside: Boolean, stored: RawRecord, changes: JsonObject, lookups: PlantLookups,
        today: LocalDate, role: CollectionRole, ctx: WriteContext,
    ): List<RecordWrite> {
        val writes = FullPlantFormWrites.edit(stored, changes, lookups, role, ctx).toMutableList()
        if (asked.offersTransition && asked.trackTransition) {
            val saved = stored.edit(writes.filterIsInstance<RecordWrite.Edit>().flatMap { it.edits })
            val row = PlantRow(saved.data)
            // Another device may have started following the move already, or the newer medium was kept
            if (row.inCollection && row.medium == asked.medium && !(row.day("transitionSince") != null && !row.transitionSettled))
                writes += PlantActionWrites.startTransition(saved, today, asked.medium.name, null, lookups, role, ctx)
        }
        if (cameInside && asked.backChecked) writes += plantCheck(stored.key.id, today, ctx)
        return writes
    }

    /** `PestService.StartPlantCheck`: the plant was looked over and nothing was found. */
    internal fun plantCheck(plantId: String, day: LocalDate, ctx: WriteContext, note: String? = null) = ProblemWrites.newRecord(ctx, RecordKinds.pestTreatments.name) {
        put("caseId", "00000000-0000-0000-0000-000000000000"); put("planRound", 0); put("plantId", plantId); put("kind", "Checked")
        put("occurredOn", day.toString())
        listOf("what", "recipeId").forEach { put(it, JsonNull) }
        put("ingredients", JsonArray(emptyList()))
        put("method", JsonNull); put("notes", note?.let(::JsonPrimitive) ?: JsonNull)
        listOf("mentions", "nextDueOn", "onTrap").forEach { put(it, JsonNull) }
        put("newTrap", false); put("planStepId", JsonNull); put("isRelease", false); put("skipped", false)
        listOf("treatedPlantIds", "daysBeforeEating").forEach { put(it, JsonNull) }
    }

    /** One record for each key, with the edits worked in, so it is all saved or none of it. */
    internal fun records(writes: List<RecordWrite>, stored: List<RawRecord>): List<RawRecord> {
        val records = LinkedHashMap<RecordKey, RawRecord>()
        for (write in writes) when (write) {
            is RecordWrite.New -> records[write.record.key] = write.record
            is RecordWrite.Edit -> records[write.key] = (records[write.key] ?: requireNotNull(stored.firstOrNull { it.key == write.key }) { "record" }).editToSave(write.edits)
        }
        return records.values.toList()
    }

    private val about = mapOf(
        PlantFormProblem.NameNeeded to "genus", PlantFormProblem.QualifierNeedsSpecies to "nameQualifier",
        PlantFormProblem.QualifierNeedsGenus to "nameQualifier", PlantFormProblem.NumberNotValid to "collectionNumber",
        PlantFormProblem.OwnParent to "parentPlantId", PlantFormProblem.ReservoirFill to "reservoirFillCm",
        PlantFormProblem.PriceNegative to "pricePaid", PlantFormProblem.AcquiredFuture to "acquiredOn",
        PlantFormProblem.SamePot to "outerPotId", PlantFormProblem.QuarantineFuture to "quarantinedSince",
        PlantFormProblem.QuarantineDays to "quarantineDays", PlantFormProblem.WaterAt to "waterAt", PlantFormProblem.Count to "count",
        PlantFormProblem.WeightRange to "dryWeightGrams", PlantFormProblem.DryBelowWatered to "dryWeightGrams",
        PlantFormProblem.LowestTemperature to "lowestTemperature",
    )
}

/**
 * `PlantForm.CameInside`: the plant stood outdoors when the form opened and is now put indoors, so pests are asked about.
 * [from] is how the form opened, for a form that has been put together with a newer plant since.
 */
fun PlantFormDraft.cameInside(places: Places, from: JsonObject = opened): Boolean {
    val was = PlantRow(from)
    if (isNew || was.text("quarantinedSince") != null || !places.isOutdoors(was.id("placeId"))) return false
    val typed = formPlace(newRoom)
    if (typed == null) return placeId?.let(places::find)?.let { !places.isOutdoors(it.id) } == true
    // A place that doesn't exist yet is indoors, unless it's a new spot in an outdoor room
    fun same(a: String, b: String) = formTextKey(formPlace(a)) == formTextKey(b)
    val room = places.currentRooms.firstOrNull { same(it.name, typed.substringBefore(" / ")) } ?: return true
    val spot = typed.substringAfter(" / ", "")
    val found = if (spot.isEmpty()) room else places.spotsIn(room.id).firstOrNull { same(it.name, spot) }
    return !places.isOutdoors((found ?: room).id)
}
