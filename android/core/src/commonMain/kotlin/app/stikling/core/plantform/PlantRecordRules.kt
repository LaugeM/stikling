package app.stikling.core.plantform

import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.inAnyCase
import app.stikling.core.model.objectsInAnyCase
import app.stikling.core.model.Plant
import kotlinx.serialization.serializer
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.guid
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

internal enum class PlantOriginName { Purchased, Propagated, GrownFromSeed, Gift, Swap, Unknown }
internal enum class LightName { Low, Medium, BrightIndirect, DirectSun }
internal enum class WaterNeedName { DryOut, DryPartly, EvenlyMoist }
internal enum class HumidityName { Low, Medium, High }
internal enum class SeasonName { Summer, Winter, NoRest }
internal enum class RestName { Cooler, Drier, CoolerAndDrier, DiesBack }
internal enum class PotsTakenName { None, Inner, All }
internal enum class PotWateringName { Wick, Submerged }
internal enum class WaterMethodName { Bottom, Top, Soak }
internal enum class SpareName { CuttingsToSpare, UpForSwap }
internal enum class SurenessName { Cf, Aff, Sp, Unknown }
internal enum class RaisedName { NurseryGrown, TissueCulture, Seed, Cutting, WildCollected }
internal enum class ArrivalName { Good, Ok, Poor }
internal enum class ArrivalProblemName { Pests, Damaged, RootRot, WrongPlant, SmallerThanShown }
internal enum class WaterTypeName { Tap, Demineralised, Rain }
internal enum class VerdictName { Keep, Pass, Undecided }
internal enum class LeftBecauseName { LostTrack, Culled, Pests }
internal enum class GetAgainName { Yes, Maybe, No }

private enum class FieldKind { Text, Id, Day, LooseDay, Flag, Whole, Decimal, Names, ArrivalProblems, NotLogged, OwnFields, GoodMonths, Attention, AttentionLater, Choice }
private class Field(val kind: FieldKind, val names: List<String> = emptyList(), val optional: Boolean = true)

/**
 * The stored fields of a plant as Core reads them. A field a record lacks has Core's default, and a value
 * this version doesn't know in a tolerant enum reads as none, while the stored text is left as it is.
 */
internal class PlantRow(val data: Map<String, JsonElement>) {
    private fun value(key: String) = data[key] ?: defaults[key] ?: JsonNull
    fun text(key: String) = (value(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    fun id(key: String) = text(key)?.let { guid(it) ?: it }
    fun whole(key: String) = (value(key) as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
    fun number(key: String) = (value(key) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
    fun flag(key: String) = (value(key) as? JsonPrimitive)?.booleanOrNull == true
    fun day(key: String) = text(key)?.let(::isoDay)
    fun looseStart(key: String) = text(key)?.let(::looseStart)
    fun texts(key: String) = (value(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()
    /** Every entry in a form list, including values a newer version wrote. */
    fun elements(key: String) = (value(key) as? JsonArray).orEmpty()
    /** The scalar entries as text for the form, without dropping numbers written for an enum. */
    fun formTexts(key: String) = elements(key).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    /** A tolerant enum, read as `Enum.TryParse` reads it. */
    fun <T : Enum<T>> tolerant(key: String, entries: List<T>) = text(key)?.let { DotNetEnum.parse(it, entries) }

    val status get() = text("status")?.let { name -> PlantStatus.entries.firstOrNull { it.name == name } } ?: PlantStatus.Active
    val gone get() = statusNumber != PlantStatus.Active.ordinal
    /** The status to compare by. A number this version has no name for is not Active, though [status] reads it so. */
    val statusNumber get() = (value("status") as? JsonPrimitive)?.intOrNull ?: status.ordinal
    val hasLeft get() = status == PlantStatus.GivenAway || status == PlantStatus.Sold
    val inCollection get() = !gone && text("pottedWithPlantId") == null && !flag("livesElsewhere")
    val medium get() = text("medium")?.let { name -> GrowingMedium.entries.firstOrNull { it.name == name } } ?: GrowingMedium.Soil
    val howMany get() = whole("count") ?: 1
    val potsTaken get() = text("potsTaken") ?: "None"
    val outerPotWateringShown get() = if (flag("waterInOuterPot")) text("outerPotWatering") ?: "Submerged" else null
    val transitionSettled get() = day("transitionSince") != null && day("firstWaterRootOn") != null && day("firstNewLeafOn") != null

    companion object {
        val defaults = newPlantFormDefaults()
    }
}

/**
 * A plant's record with its fields under the names the app writes them by, as the web reads it: the last spelling
 * decides. It is for reading the plant and working out a change, never for saving: a change goes on the stored record.
 * updatedAt stays as it is stored, since each of its spellings is a clock that a new time has to pass.
 */
fun plantAsRead(record: RawRecord): RawRecord {
    val data = record.data
    val read = PlantRecordRules.choicesAsRead(plantObjectsAsRead(data.inAnyCase(plantNames)))
    return if (read == data) record else RawRecord.read(record.key.space, record.key.kind, read.toString())
}

/** The flags and the stretches inside a plant, under the names their models have. */
private fun plantObjectsAsRead(fields: JsonObject) = objectsInAnyCase(fields, serializer<Plant>().descriptor)

private val plantNames by lazy {
    PlantRecordRules.changeable + PlantRow.defaults.keys + "createdAt" + "deletedAt" - "id" - "updatedAt"
}

internal object PlantRecordRules {
    private val text = Field(FieldKind.Text)
    private val id = Field(FieldKind.Id)
    private val day = Field(FieldKind.Day)
    private val flag = Field(FieldKind.Flag, optional = false)
    private val whole = Field(FieldKind.Whole)
    private val decimal = Field(FieldKind.Decimal)
    private val names = Field(FieldKind.Names, optional = false)
    private inline fun <reified T : Enum<T>> choice(optional: Boolean = true) =
        Field(FieldKind.Choice, enumValues<T>().map { it.name }, optional)

    private val fields: Map<String, Field> = buildMap {
        listOf("nickname", "collectionNumber", "genus", "species", "cultivar", "nameNote", "livesWith", "causeOfDeath",
            "getAgainWhy", "leftTo", "leftFor", "notes", "sitterNote", "source", "verdictReason", "arrivalNote")
            .forEach { put(it, text) }
        listOf("placeId", "sellerId", "pottedWithPlantId", "innerPotId", "outerPotId", "soilMixId", "soilBatchId",
            "wateringFeedId", "coverPhotoId", "parentPlantId", "fromPropagationId").forEach { put(it, id) }
        listOf("pottedWithSince", "statusSince", "wateringSince", "weighedOn", "quarantinedSince", "dormantSince",
            "transitionSince", "rootsWashedOn", "firstWaterRootOn", "firstNewLeafOn").forEach { put(it, day) }
        put("acquiredOn", Field(FieldKind.LooseDay))
        listOf("eatsIt", "livesElsewhere", "waterInOuterPot", "wateringReminder", "favourite", "hiddenFromPublicPage",
            "parentIsGuess").forEach { put(it, flag) }
        listOf("verdictRating", "count", "waterAt", "quarantineDays", "wateringFeedEvery", "dryWeightGrams",
            "wateredWeightGrams", "transitionCheckWeeks").forEach { put(it, whole) }
        listOf("lowestTemperature", "pricePaid", "soldPrice", "reservoirFillCm").forEach { put(it, decimal) }
        listOf("tags", "needsAHand", "traits").forEach { put(it, names) }
        put("arrivalProblems", Field(FieldKind.ArrivalProblems, enumValues<ArrivalProblemName>().map { it.name }, false))
        put("notLogged", Field(FieldKind.NotLogged, optional = false))
        put("ownFields", Field(FieldKind.OwnFields, optional = false))
        put("goodMonths", Field(FieldKind.GoodMonths))
        put("attention", Field(FieldKind.Attention))
        put("attentionLater", Field(FieldKind.AttentionLater))
        put("status", choice<PlantStatus>(false))
        put("medium", choice<GrowingMedium>(false))
        put("origin", choice<PlantOriginName>(false))
        put("potsTaken", choice<PotsTakenName>(false))
        put("light", choice<LightName>())
        put("likesLight", choice<LightName>())
        put("likesWater", choice<WaterNeedName>())
        put("likesHumidity", choice<HumidityName>())
        put("growingSeason", choice<SeasonName>())
        put("restHow", choice<RestName>())
        put("outerPotWatering", choice<PotWateringName>())
        put("waterBy", choice<WaterMethodName>())
        put("transitionTo", choice<GrowingMedium>())
        put("spare", choice<SpareName>())
        put("nameQualifier", choice<SurenessName>())
        put("raisedAs", choice<RaisedName>())
        put("arrivedIn", choice<ArrivalName>())
        put("waterType", choice<WaterTypeName>())
        put("verdict", choice<VerdictName>())
        put("leftBecause", choice<LeftBecauseName>())
        put("getAgain", choice<GetAgainName>())
    }

    /** The form also reads choices absent from the smaller Plant model. Only the read copy changes. */
    fun choicesAsRead(data: JsonObject) = JsonObject(data.mapValues { (key, value) ->
        val field = fields[key]
        if (field?.kind != FieldKind.Choice || key in tolerant || value !is JsonPrimitive) value
        else DotNetEnum.index(value.content, field.names.size, true, field.names::get)
            ?.let { JsonPrimitive(field.names[it]) } ?: value
    })

    /** Every field a change may name. The id and the timestamps are set by the write itself. */
    val changeable: Set<String> get() = fields.keys

    /**
     * True when the value is one a plant can store in the field, as Core would write it. A part of a list or a map that
     * is in [stored] already may stay, also when this version doesn't know it.
     */
    fun fits(key: String, value: JsonElement, stored: JsonElement? = null): Boolean {
        val field = fields[key] ?: return false
        if (value == JsonNull) return field.optional
        fun string(of: JsonElement) = (of as? JsonPrimitive)?.takeIf { it != JsonNull && it.isString }?.content
        fun whole(of: JsonElement) = (of as? JsonPrimitive)?.takeIf { it != JsonNull && !it.isString }?.intOrNull
        fun dayText(of: JsonElement?) = of?.let(::string)?.let(::isoDay) != null
        val entries = (stored as? JsonArray).orEmpty().map { PlantFormSave.listKey(key, it) }.toSet()
        fun kept(entry: JsonElement) = PlantFormSave.listKey(key, entry) in entries
        fun kept(name: String, part: JsonElement) = (stored as? JsonObject)?.get(name) == part
        return when (field.kind) {
            FieldKind.Text -> string(value) != null
            FieldKind.Id -> string(value)?.let { guid(it) == it } == true
            FieldKind.Day -> dayText(value)
            FieldKind.LooseDay -> string(value)?.let(::looseStart) != null
            FieldKind.Flag -> (value as? JsonPrimitive)?.let { !it.isString && it.booleanOrNull != null } == true
            FieldKind.Whole -> whole(value) != null
            FieldKind.Decimal -> (value as? JsonPrimitive)?.let { !it.isString && it.doubleOrNull?.isFinite() == true } == true
            FieldKind.Names -> value is JsonArray && value.all { string(it) != null || kept(it) }
            FieldKind.ArrivalProblems -> value is JsonArray && value.all { string(it) in field.names || kept(it) }
            FieldKind.NotLogged -> value is JsonArray && value.all { it is JsonObject && dayText(it["from"]) && dayText(it["to"]) }
            // An empty value of an own field is never stored, the field is left out instead
            FieldKind.OwnFields -> value is JsonObject && value.all { (key, text) -> guid(key) == key && !string(text).isNullOrEmpty() || kept(key, text) }
            FieldKind.GoodMonths -> value is JsonObject && value.all { (kind, months) ->
                months is JsonArray && months.all { whole(it) != null } || kept(kind, months)
            }
            FieldKind.Attention -> value is JsonObject && value["reason"]?.let(::string) != null && dayText(value["since"])
            FieldKind.AttentionLater -> value is JsonObject && dayText(value["flagSince"]) && value["from"]?.let(::string)?.let(::looseStart) != null
            FieldKind.Choice -> string(value) in field.names
        }
    }

    /** True when the stored record holds only values Core can read. Core could not load the plant otherwise. */
    fun readable(data: JsonObject) = data.all { (key, value) ->
        val field = fields[key]
        // Tolerant enums read any value
        field == null || key in tolerant || field.kind != FieldKind.Choice || fits(key, value) ||
            // The web's strict enum converter still reads unnamed integer enum values.
            (key == "status" || key == "spare") && value is JsonPrimitive && value.intOrNull != null
    }

    private val tolerant = setOf("nameQualifier", "raisedAs", "arrivedIn", "waterType", "verdict", "leftBecause", "getAgain")

    /** `Plant.Validate`: true when the plant can be saved on [today]. */
    fun valid(plant: PlantRow, id: String?, today: LocalDate): Boolean = problems(plant, id, today).isEmpty()

    /** `Plant.Validate`: why the plant can't be saved on [today], in the order the web lists it. */
    fun problems(plant: PlantRow, id: String?, today: LocalDate): List<PlantFormProblem> = with(plant) {
        val sureness = tolerant("nameQualifier", SurenessName.entries)
        val number = collectionNumber(text("collectionNumber"))
        val since = day("transitionSince")
        val steps = listOf("rootsWashedOn", "firstWaterRootOn", "firstNewLeafOn").mapNotNull(::day)
        val dry = whole("dryWeightGrams")
        val wet = whole("wateredWeightGrams")
        fun outside(key: String, range: IntRange) = whole(key).let { it != null && it !in range }
        fun below(key: String, limit: Double, orEqual: Boolean = false) =
            number(key).let { it != null && (it < limit || orEqual && it == limit) }
        fun future(key: String) = day(key).let { it != null && it > today }
        buildList {
            fun refuse(wrong: Boolean, problem: PlantFormProblem) { if (wrong) add(problem) }
            refuse(blank(text("nickname")) && blank(text("genus")) && sureness != SurenessName.Unknown, PlantFormProblem.NameNeeded)
            refuse((sureness == SurenessName.Cf || sureness == SurenessName.Aff) && blank(text("species")),
                PlantFormProblem.QualifierNeedsSpecies)
            refuse(sureness == SurenessName.Sp && blank(text("genus")), PlantFormProblem.QualifierNeedsGenus)
            refuse(id != null && id("parentPlantId") == id, PlantFormProblem.OwnParent)
            refuse(number != null && !validNumber(number), PlantFormProblem.NumberNotValid)
            refuse(below("reservoirFillCm", 0.0, orEqual = true), PlantFormProblem.ReservoirFill)
            refuse(below("pricePaid", 0.0), PlantFormProblem.PriceNegative)
            refuse(below("soldPrice", 0.0), PlantFormProblem.SoldPriceNegative)
            refuse(looseStart("acquiredOn").let { it != null && it > today }, PlantFormProblem.AcquiredFuture)
            refuse(id("innerPotId") != null && id("innerPotId") == id("outerPotId"), PlantFormProblem.SamePot)
            refuse(future("quarantinedSince"), PlantFormProblem.QuarantineFuture)
            refuse(whole("quarantineDays").let { it != null && it < 1 }, PlantFormProblem.QuarantineDays)
            refuse(future("dormantSince"), PlantFormProblem.DormantFuture)
            refuse(future("transitionSince"), PlantFormProblem.TransitionFuture)
            refuse(steps.any { it > today }, PlantFormProblem.StepFuture)
            refuse(since != null && steps.any { it < since }, PlantFormProblem.StepBeforeStart)
            refuse(outside("transitionCheckWeeks", 1..52), PlantFormProblem.CheckWeeks)
            refuse(outside("waterAt", 1..10), PlantFormProblem.WaterAt)
            refuse(whole("count").let { it != null && it < 1 }, PlantFormProblem.Count)
            refuse(id != null && id("pottedWithPlantId") == id, PlantFormProblem.PottedSelf)
            refuse(outside("dryWeightGrams", 1..100000) || outside("wateredWeightGrams", 1..100000), PlantFormProblem.WeightRange)
            refuse(dry != null && wet != null && dry >= wet, PlantFormProblem.DryBelowWatered)
            refuse(potsTaken != "None" && !hasLeft, PlantFormProblem.PotsTaken)
            refuse(below("lowestTemperature", -60.0) || number("lowestTemperature").let { it != null && it > 40.0 },
                PlantFormProblem.LowestTemperature)
        }
    }

    /** `CollectionNumbers.IsValid`, for a number that has been through [collectionNumber]. */
    fun validNumber(number: String) = number.length <= 24 && numberShape.matches(number)

    private val numberShape = Regex("[0-9]{1,6}(?:[a-z]+[0-9]*)?(?:-[a-z]+[0-9]*)*")

    /** `CollectionNumbers.Normalize`. */
    fun collectionNumber(code: String?): String? {
        var value = DotNetText.lower(DotNetText.trim(code.orEmpty()))
        if (value.startsWith('#')) value = DotNetText.trim(value.drop(1))
        return value.ifEmpty { null }
    }

    fun blank(value: String?) = value == null || value.all(DotNetText::isWhiteSpace)

    /** `PlantTags.Normalize`, which marks that a plant needs a hand follow too. The first spelling of a repeat is kept. */
    fun labels(values: List<String>): List<String> = values.filterNot(::blank)
        .map { tag -> tag.split(' ').map(DotNetText::trim).filter { it.isNotEmpty() }.joinToString(" ") }
        .distinctBy(DotNetText::ignoreCaseKey)

    /** The same for two spellings of one word: `PlantTags.Same`. */
    fun labelKey(value: String): String = DotNetText.ignoreCaseKey(labels(listOf(value)).firstOrNull().orEmpty())

    /** `PlantService.Normalize` with `CareLikes.Normalize`, which every saved plant follows. */
    fun normalize(plant: MutableMap<String, JsonElement>, numberChanged: Boolean) {
        val row = PlantRow(plant)
        for (key in listOf("tags", "needsAHand"))
            plant[key] = PlantFormSave.listElements(key, row.elements(key).filter { it != JsonNull })
        if (numberChanged) plant["collectionNumber"] = JsonPrimitive(collectionNumber(row.text("collectionNumber")))
        if (row.text("growingSeason") !in setOf("Summer", "Winter")) plant["restHow"] = JsonNull
        if (row.text("parentPlantId") == null) plant["parentIsGuess"] = JsonPrimitive(false)
        plant["livesWith"] = JsonPrimitive(if (row.flag("livesElsewhere")) formText(row.text("livesWith")) else null)
        if (row.whole("count") == 1) plant["count"] = JsonNull
    }
}

/** Why a plant can't be saved. The first ones are `Plant.Validate`, and the last ones are what was typed in a field. */
/** What is wrong with a form. Each form has its own, and they share the ones that are about any box. */
interface FormProblem

enum class PlantFormProblem : FormProblem {
    NameNeeded, QualifierNeedsSpecies, QualifierNeedsGenus, OwnParent, NumberNotValid, ReservoirFill, PriceNegative,
    SoldPriceNegative, AcquiredFuture, SamePot, QuarantineFuture, QuarantineDays, DormantFuture, TransitionFuture, StepFuture,
    StepBeforeStart, CheckWeeks, WaterAt, Count, PottedSelf, WeightRange, DryBelowWatered, PotsTaken, LowestTemperature,
    NotANumber, NotADate, TextTooLong, PlaceGone, WishNoLongerOpen, WishNotUpdated,
}

private val dayShape = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

private fun isoDay(text: String): LocalDate? {
    if (!dayShape.matches(text) || text.startsWith("0000")) return null
    return try { LocalDate.parse(text) } catch (_: IllegalArgumentException) { null }
}

/** Whether a month or a day hasn't come yet. */
internal fun stillAhead(from: String, today: LocalDate) = looseStart(from)?.let { it > today } == true

/** The first day of a `LooseDate` written as a year, a month or a day. */
internal fun looseStart(text: String): LocalDate? = when (text.length) {
    4 -> isoDay("$text-01-01")
    7 -> isoDay("$text-01")
    10 -> isoDay(text)
    else -> null
}
