package app.stikling.core.plantform

import app.stikling.core.care.WateringForm
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditShape
import app.stikling.core.edits.changedSinceMade
import app.stikling.core.names.NameInUse
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.Plant
import app.stikling.core.propagations.PotUpSheetRules
import app.stikling.core.sync.string
import app.stikling.core.today.GoodMonthKind
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** What a form holds while it is filled in, as far as the screen around it needs to know. */
interface FormDraft<D> {
    val id: String
    val isNew: Boolean

    /** True once leaving would lose something. */
    val changed: Boolean

    /** The record as the form opened it, for a form that can be filled in again when the record is deleted meanwhile. */
    val openedRow: JsonObject? get() = null

    /** This form for a new record, once the record turns out to be stored. See [PlantFormDraft.continued]. */
    fun continued(stored: D, sent: D?): D

    /** Moves the day it began back to the [oldest] photo, while the person hasn't picked a day. */
    fun followPhotos(oldest: LocalDate?, today: LocalDate): D
}

/**
 * What the form for a plant holds while it is filled in: `PlantForm`. It is saved with the screen as it is, so it holds
 * only text. [opened] is the plant as the form started and [values] is the plant as it is now, both under the names the
 * record uses. What differs is what the person changed, and nothing else is ever written to a plant that is edited.
 */
@Serializable
data class PlantFormDraft(
    /** The plant's id, also for a new one, so that saving the same form twice can't make two plants. */
    override val id: String,
    override val isNew: Boolean,
    val opened: JsonObject,
    val values: JsonObject,
    val openedSeller: String? = null,
    val seller: String? = null,
    /** Text for a new room, or a new spot in the picked room. Null when none is being made. */
    val newRoom: String? = null,
    val newSpot: String? = null,
    /** Number boxes as they were typed, by field. One that isn't a number stays here until it is put right. */
    val typed: Map<String, String> = emptyMap(),
    /** The person's own fields that were changed, by id. */
    val ownFields: Map<String, String> = emptyMap(),
    val quarantineTouched: Boolean = false,
    /** A pot suggests a medium until the person has picked one. */
    val mediumPicked: Boolean = false,
    val backQuarantine: Boolean = false,
    val backChecked: Boolean = false,
    val trackTransition: Boolean = true,
    /** The day it was got when that follows the photos. */
    val dayFromPhotos: String? = null,
    val keepsDay: Boolean = false,
    /** The whole record as the form opened it, which is what comes back if it was deleted since. Null for a new one. */
    override val openedRow: JsonObject? = null,
    /**
     * What the form started from, for one that was new when an earlier save of it went through and that was changed since.
     * Nothing says what that save held, so it can differ from both what is typed and what is stored.
     */
    val madeFrom: JsonObject? = null,
    /** Template context is saved with the draft, never in the new plant's record. */
    val copyOf: String? = null,
    val copyDate: String? = null,
    val fromInbox: Boolean = false,
    /** These choices belong to the form, never the plant record. */
    val wishId: String? = null,
    val markWishGot: Boolean = true,
) : FormDraft<PlantFormDraft> {
    private val row get() = PlantRow(values)
    private val before get() = PlantRow(opened)

    override val changed get() = values != opened || formText(seller) != formText(openedSeller) || formText(newRoom) != null ||
        formText(newSpot) != null || typed.isNotEmpty() || ownFields.isNotEmpty() || backQuarantine || backChecked || (isNew && !markWishGot)

    fun text(key: String) = row.text(key).orEmpty()
    /** A picked value, or null when there is none. */
    fun choice(key: String) = row.text(key)
    fun flag(key: String) = row.flag(key)
    fun names(key: String) = row.formTexts(key)
    fun whole(key: String) = row.whole(key)
    fun day(key: String) = row.day(key)
    fun shown(key: String, units: PlantFormUnits) = typed[key] ?: units.shown(key, values[key])
    val placeId get() = row.id("placeId")
    val medium get() = row.medium
    val origin get() = row.text("origin") ?: PlantOriginName.Unknown.name
    val inQuarantine get() = row.text("quarantinedSince") != null
    val hasArrival get() = choice("arrivedIn") != null || names("arrivalProblems").isNotEmpty() || formText(row.text("arrivalNote")) != null
    val asksHowRaised get() = origin != PlantOriginName.Propagated.name && origin != PlantOriginName.GrownFromSeed.name
    val asksParent get() = origin == PlantOriginName.Propagated.name || origin == PlantOriginName.GrownFromSeed.name || choice("parentPlantId") != null
    val asksArrival get() = formText(seller) != null || origin in outside
    val isBought get() = origin == PlantOriginName.Purchased.name

    /** The name as it is typed so far. */
    val plant get() = Plant(id, nickname = row.text("nickname"), genus = row.text("genus"), species = row.text("species"),
        cultivar = row.text("cultivar"), nameNote = row.text("nameNote"),
        nameQualifier = NameQualifier.entries.firstOrNull { it.name == row.text("nameQualifier") })

    private fun with(vararg pairs: Pair<String, JsonElement>) = copy(values = JsonObject(values + pairs))

    fun write(key: String, text: String) = with(key to if (text.isEmpty()) JsonNull else JsonPrimitive(text))
    fun pick(key: String, name: String?) = with(key to JsonPrimitive(name))
    fun set(key: String, on: Boolean) = with(key to JsonPrimitive(on))
    fun list(key: String, names: List<String>): PlantFormDraft {
        val wanted = names.map { PlantFormSave.listKey(key, JsonPrimitive(it)) }.toSet()
        val kept = row.elements(key).filter { element ->
            val primitive = element as? JsonPrimitive
            (primitive == null || !primitive.isString) && PlantFormSave.listKey(key, element) in wanted
        }
        val keptKeys = kept.map { PlantFormSave.listKey(key, it) }.toSet()
        val added = names.filter { PlantFormSave.listKey(key, JsonPrimitive(it)) !in keptKeys }.map(::JsonPrimitive)
        return with(key to PlantFormSave.listElements(key, kept + added))
    }
    fun date(key: String, day: LocalDate?) = with(key to JsonPrimitive(day?.toString()))

    /** A number as it is typed. It stays as typed, and the value follows when it can be read. */
    fun number(key: String, text: String, units: PlantFormUnits): PlantFormDraft {
        if (text.trim() == units.boxed(key, opened[key])) return copy(typed = typed - key, values = JsonObject(values + (key to (opened[key] ?: JsonNull))))
        val value = units.read(key, text)
        return copy(typed = typed + (key to text), values = if (value == null) values else JsonObject(values + (key to value)))
    }

    fun isWrong(key: String, units: PlantFormUnits) = typed[key]?.let { units.read(key, it) == null } == true

    /** False for a number box that isn't shown for the plant as it is now. */
    fun asks(key: String, selfWatering: (String) -> Boolean) = when (key) {
        "pricePaid" -> isBought
        "waterAt" -> wateringForm(selfWatering) == WateringForm.TopWatered
        "reservoirFillCm" -> wateringForm(selfWatering) == WateringForm.Reservoir
        "quarantineDays" -> inQuarantine
        else -> true
    }

    /**
     * This form for a new plant, once the plant turns out to be stored: `PlantForm.Stored`. It goes on as an edit of
     * [stored], the form for the plant as it is there now. [sent] is the form as it was last saved, so only what was
     * changed after that is still a change. Without it, everything the person filled in counts.
     */
    override fun continued(stored: PlantFormDraft, sent: PlantFormDraft?): PlantFormDraft {
        require(isNew && !stored.isNew && stored.id == id)
        val base = sent ?: copy(values = opened, seller = openedSeller, newRoom = null, newSpot = null, typed = emptyMap(), ownFields = emptyMap())
        val next = values.filter { (key, value) -> value != base.values[key] }.mapValues { (key, value) ->
            when (key) {
                in PlantFormSave.lists -> PlantFormSave.merged(key, PlantRow(base.values).elements(key), PlantRow(values).elements(key), PlantRow(stored.values).elements(key))
                "goodMonths" -> GoodMonthKind.entries.fold(stored.values[key] ?: JsonNull) { map: JsonElement, kind ->
                    if (goodMonths(kind) == base.goodMonths(kind)) map else withMonths(map, kind.name, goodMonths(kind))
                }
                else -> value
            }
        } - "placeId"
        val moved = placeId != base.placeId || newRoom != base.newRoom || newSpot != base.newSpot
        val edit = copy(
            isNew = false, opened = stored.opened, values = JsonObject(stored.values + next),
            openedSeller = stored.openedSeller, seller = if (seller == base.seller) stored.seller else seller,
            newRoom = newRoom.takeIf { moved }, newSpot = newSpot.takeIf { moved },
            typed = typed.filter { (key, text) -> base.typed[key] != text }, ownFields = emptyMap(), dayFromPhotos = null, openedRow = stored.openedRow,
        ).let { if (moved) it.pick("placeId", placeId) else it }
        val whole = (ownFields.keys + base.ownFields.keys).filter { ownField(it) != base.ownField(it) }
            .fold(edit) { form, field -> form.ownField(field, ownField(field)) }
        return if (stored.openedRow?.changedSinceMade() != true) whole
            else whole.copy(madeFrom = shape.madeFrom(whole.openedParts(), whole.typedParts(), sent?.typedParts()))
    }

    /**
     * What was changed here, put onto the plant as it is stored now, which [stored] is the form for. Throws AskFirst when
     * the person has to choose between the two. [fields] are the own fields that were changed here with the value to store,
     * and [room] is the one a room goes by now.
     */
    internal fun onto(
        stored: PlantFormDraft, answers: EditAnswers, fields: Map<String, String?>, room: (String) -> String?,
        errors: (JsonObject) -> List<PlantFormError>,
    ): PlantFormDraft {
        val newer = stored.openedParts().withRoomAsNow(room)
        val merged = shape.mergeWords((madeFrom ?: openedParts()).withRoomAsNow(room), typedParts(fields).withRoomAsNow(room), newer, answers, errors)
        val next = stored.values + merged.filterKeys { it in stored.values }
        return stored.copy(
            // A room that wasn't changed is left as it is stored
            values = JsonObject(if (merged["placeId"] == newer["placeId"]) next + ("placeId" to (stored.values["placeId"] ?: JsonNull)) else next),
            // The same for a name, so it isn't taken for a new one
            seller = merged["seller"].string.let { if (it == formText(stored.openedSeller)) stored.openedSeller else it },
            newRoom = merged["newRoom"].string, newSpot = merged["newSpot"].string,
        )
    }

    private fun openedParts() = parts(opened, openedSeller, emptyMap())
    private fun typedParts(fields: Map<String, String?> = ownFields.mapValues { formText(it.value) }) = parts(values, seller, fields, newRoom, newSpot)

    /** A seller is compared by name, since the id only follows once it is saved. The day of the weights is worked out then too. */
    private fun parts(values: JsonObject, seller: String?, fields: Map<String, String?>, newRoom: String? = null, newSpot: String? = null): JsonObject {
        val own = (values["ownFields"] as? JsonObject).orEmpty() - fields.filterValues { it == null }.keys +
            fields.filterValues { it != null }.mapValues { JsonPrimitive(it.value) }
        return JsonObject(values - setOf("sellerId", "source", "weighedOn") + ("ownFields" to JsonObject(own)) +
            mapOf("seller" to seller, "newRoom" to newRoom, "newSpot" to newSpot).mapValues { JsonPrimitive(formText(it.value)) })
    }

    /** Adds a word to a list of them, or takes it off, whatever letters it was written in. */
    fun toggle(key: String, name: String): PlantFormDraft {
        val now = row.elements(key)
        val word = PlantFormSave.listKey(key, JsonPrimitive(name))
        val rest = now.filter { PlantFormSave.listKey(key, it) != word }
        val next = if (rest.size < now.size) rest else now + JsonPrimitive(name)
        return with(key to PlantFormSave.listElements(key, next))
    }

    /** `PlantForm.OriginChanged`: a new plant from outside starts in quarantine when the setting is on, until the person has chosen. */
    fun pickOrigin(name: String, today: LocalDate, quarantineNew: Boolean, days: Int): PlantFormDraft {
        val next = pick("origin", name)
        return if (!isNew || !quarantineNew || quarantineTouched) next else next.inQuarantine(name in outside, today, days)
    }

    fun quarantine(on: Boolean, today: LocalDate, days: Int) = copy(quarantineTouched = true).inQuarantine(on, today, days)

    private fun inQuarantine(on: Boolean, today: LocalDate, days: Int) = copy(typed = typed - "quarantineDays").with(
        "quarantinedSince" to JsonPrimitive(today.toString().takeIf { on }),
        "quarantineDays" to if (on) JsonPrimitive(days) else JsonNull,
    )

    /** `PlantForm.OffersTransition`: a plant in the collection that goes from soil or water to semi-hydro. */
    val offersTransition get() = !isNew && row.inCollection &&
        !(before.day("transitionSince") != null && !before.transitionSettled) &&
        PlantActionWrites.offersTransition(before.medium.name, medium.name)

    fun pickMedium(name: String) = pick("medium", name).copy(mediumPicked = true, trackTransition = trackTransition || !offersTransition)

    fun pickInnerPot(id: String?, selfWatering: Boolean) = pick("innerPotId", id)
        .pick("medium", PotUpSheetRules.mediumAfterPicking(selfWatering, medium, !isNew || mediumPicked).name)

    fun pickOuterPot(id: String?) = pick("outerPotId", id)
        .let { if (id != null) it else it.with("waterInOuterPot" to JsonPrimitive(false), "outerPotWatering" to JsonNull) }

    /** How the plant gets the water that is kept in the outer pot. Null when none is. */
    val outerWatering get() = row.outerPotWateringShown

    fun pickFeed(id: String?) = with("wateringFeedId" to JsonPrimitive(id),
        "wateringFeedEvery" to if (id == null) JsonNull else JsonPrimitive(whole("wateringFeedEvery") ?: 1))

    fun feedEvery(times: Int) = with("wateringFeedEvery" to JsonPrimitive(times))

    fun wateringForm(selfWatering: (String) -> Boolean) = when (medium) {
        GrowingMedium.Water -> WateringForm.InWater
        GrowingMedium.Leca, GrowingMedium.Pon, GrowingMedium.CormRiser -> WateringForm.Reservoir
        else -> if (flag("waterInOuterPot") || row.id("innerPotId")?.let(selfWatering) == true || row.id("outerPotId")?.let(selfWatering) == true)
            WateringForm.Reservoir else WateringForm.TopWatered
    }

    fun goodMonths(kind: GoodMonthKind) = months(values, kind.name)

    /** `GoodMonths.Set` with one month put in or taken out. */
    fun toggleMonth(kind: GoodMonthKind, month: Int): PlantFormDraft {
        val now = goodMonths(kind)
        return with("goodMonths" to withMonths(values["goodMonths"], kind.name, if (month in now) now - month else (now + month).sorted()))
    }

    /** What the form displays, distinct from the invariant text saved with the record. */
    fun ownFieldBox(field: FormField, danish: Boolean): String =
        ownFields[field.id] ?: field.boxed(ownField(opened, field.id), danish)

    fun typeOwnField(field: FormField, text: String, danish: Boolean): PlantFormDraft {
        val stored = ownField(opened, field.id)
        return ownField(field.id, if (text == field.boxed(stored, danish)) stored else text)
    }

    fun ownField(id: String): String = ownFields[id] ?: ownField(opened, id)
    fun ownField(id: String, text: String) = copy(ownFields = if (text == ownField(opened, id)) ownFields - id else ownFields + (id to text))

    fun pickPlace(id: String?) = pick("placeId", id).copy(newRoom = null, newSpot = null)
    fun typeRoom(text: String) = pick("placeId", null).copy(newRoom = text, newSpot = null)
    /** A new spot in the room [roomId]. */
    fun typeSpot(roomId: String, text: String) = pick("placeId", roomId).copy(newRoom = null, newSpot = text)

    /**
     * Old photos would come before the day the plant was added, so that day moves back to the oldest of them. Only while
     * it is still the day the form started with.
     */
    override fun followPhotos(oldest: LocalDate?, today: LocalDate) = followPhotos("acquiredOn", oldest, today)

    /** The same for the day the record has under [key]. */
    internal fun followPhotos(key: String, oldest: LocalDate?, today: LocalDate): PlantFormDraft {
        val now = choice(key)
        if (!isNew || keepsDay || now != (opened[key] as? JsonPrimitive)?.contentOrNull && now != dayFromPhotos) return this
        val day = oldest?.takeIf { it < today }?.toString()
        return copy(dayFromPhotos = day).pick(key, day ?: today.toString())
    }

    fun keepToday(today: LocalDate, key: String = "acquiredOn") = copy(keepsDay = true, dayFromPhotos = null).pick(key, today.toString())

    companion object {
        /** The names are the web's, as far as this form has the fields. A place is chosen with what was typed for a new one. */
        private val shape = EditShape(
            groups = listOf(
                listOf("genus", "species", "cultivar", "nameQualifier", "nameNote"),
                listOf("parentPlantId", "parentIsGuess"),
                listOf("pottedWithPlantId", "pottedWithSince"),
                listOf("livesElsewhere", "livesWith"),
                listOf("verdict", "verdictReason", "verdictRating"),
                listOf("status", "statusSince", "causeOfDeath", "leftBecause", "getAgain", "getAgainWhy", "leftTo", "leftFor", "soldPrice", "potsTaken"),
                listOf("outerPotId", "waterInOuterPot", "outerPotWatering", "reservoirFillCm"),
                listOf("medium", "soilMixId", "soilBatchId"),
                listOf("growingSeason", "restHow"),
                listOf("wateringFeedId", "wateringFeedEvery"),
                listOf("dryWeightGrams", "wateredWeightGrams"),
                listOf("quarantinedSince", "quarantineDays"),
                listOf("transitionSince", "transitionTo", "transitionCheckWeeks", "rootsWashedOn", "firstWaterRootOn", "firstNewLeafOn"),
                listOf("attention", "attentionLater"),
                listOf("placeId", "newRoom", "newSpot"),
            ),
            sets = PlantFormSave.lists, keyed = setOf("ownFields", "goodMonths"),
        )

        /** True for two spellings of the same tag, mark or trait. */
        fun sameWord(a: String, b: String) = PlantRecordRules.labelKey(a) == PlantRecordRules.labelKey(b)

        private val outside = setOf(PlantOriginName.Purchased.name, PlantOriginName.Gift.name, PlantOriginName.Swap.name)

        val origins = PlantOriginName.entries.map { it.name }
        val raised = RaisedName.entries.map { it.name }
        val lights = LightName.entries.map { it.name }
        val waterNeeds = WaterNeedName.entries.map { it.name }
        val humidities = HumidityName.entries.map { it.name }
        val seasons = listOf(SeasonName.NoRest, SeasonName.Summer, SeasonName.Winter).map { it.name }
        val rests = RestName.entries.map { it.name }
        val sureness = SurenessName.entries.map { it.name }
        val waterMethods = WaterMethodName.entries.map { it.name }
        val waterTypes = WaterTypeName.entries.map { it.name }
        val spares = SpareName.entries.map { it.name }
        val arrivals = ArrivalName.entries.map { it.name }
        val arrivalProblems = ArrivalProblemName.entries.map { it.name }
        val leftBecause = LeftBecauseName.entries.map { it.name }
        val getAgain = GetAgainName.entries.map { it.name }

        /** A new plant got today. With a [parent] it starts as a young plant from it, as `PlantForms.NewAsync` fills it in. */
        internal fun new(id: String, today: LocalDate, quarantineNew: Boolean, days: Int, parent: PlantRow?, parentId: String?, placeId: String?,
                         name: NameInUse? = null): PlantFormDraft {
            val fields = JsonObject(PlantRow.defaults.filterKeys { it in PlantRecordRules.changeable })
            var draft = PlantFormDraft(id, true, fields, fields).date("acquiredOn", today)
            if (parent != null) {
                draft = draft.pick("parentPlantId", parentId).pick("placeId", placeId)
                for (key in listOf("genus", "species", "cultivar", "nameNote")) draft = draft.pick(key, parent.text(key))
                draft = draft.pick("nameQualifier", parent.tolerant("nameQualifier", SurenessName.entries)?.name)
            }
            if (parent == null && name != null)
                draft = draft.write("genus", name.genus.orEmpty()).write("species", name.species.orEmpty()).write("cultivar", name.cultivar.orEmpty())
            draft = draft.pickOrigin(if (parent != null) PlantOriginName.Propagated.name else PlantOriginName.Purchased.name, today, quarantineNew, days)
            return draft.copy(opened = draft.values)
        }

        /** The stored plant. [data] is it as it is read, and [row] as it is stored, with what this version doesn't know. */
        internal fun of(id: String, data: JsonObject, seller: String?, row: JsonObject = data): PlantFormDraft {
            val fields = JsonObject(PlantRow.defaults.filterKeys { it in PlantRecordRules.changeable } + data.filterKeys { it in PlantRecordRules.changeable })
            return PlantFormDraft(id, false, fields, fields, seller, seller, openedRow = row)
        }

        internal fun months(data: JsonObject, kind: String) = ((data["goodMonths"] as? JsonObject)?.get(kind) as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.intOrNull }.filter { it in 1..12 }.distinct().sorted()

        internal fun withMonths(map: JsonElement?, kind: String, months: List<Int>): JsonElement {
            val rest = (map as? JsonObject).orEmpty()
            val next = if (months.isEmpty()) rest - kind else rest + (kind to JsonArray(months.map(::JsonPrimitive)))
            return if (next.isEmpty()) JsonNull else JsonObject(next)
        }

        internal fun ownField(data: JsonObject, id: String) =
            ((data["ownFields"] as? JsonObject)?.get(id) as? JsonPrimitive)?.contentOrNull.orEmpty()
    }
}
