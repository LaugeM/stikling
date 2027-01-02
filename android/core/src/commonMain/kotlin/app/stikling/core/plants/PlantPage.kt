package app.stikling.core.plants

import app.stikling.core.care.*
import app.stikling.core.shelves.HistoryShelfPhoto
import app.stikling.core.shelves.shelfHistory
import app.stikling.core.measurements.EntryMeasure
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.measurements.OwnKindChoice
import app.stikling.core.storage.webField
import app.stikling.core.model.*
import app.stikling.core.plantform.HumidityName
import app.stikling.core.plantform.SeasonName
import app.stikling.core.plantform.WaterNeedName
import app.stikling.core.problems.ClosedPlantProblem
import app.stikling.core.problems.profileProblems
import app.stikling.core.propagations.Batch
import app.stikling.core.propagations.PropagationLoader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.forSubject
import app.stikling.core.storage.mentioning
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.datetime.*
import kotlinx.serialization.json.*

/** What water this plant gets, in the order of the web's WaterType enum. */
enum class PlantWater { Tap, Demineralised, Rain }

/** What the plant page shows, read fresh from the records on the phone. */
class PlantPage internal constructor(
    val row: PlantRow,
    val attention: Attention?,
    val form: WateringForm,
    /** Newest day first. */
    val diary: List<DiaryDay>,
    /** Entries that could not be read. The rest of the diary is still shown. */
    val unreadable: Int,
    val problems: List<Problem>,
    val pests: List<PestCase>,
    /** The day it was last looked over for pests, on its own or on a case. */
    val lastChecked: LocalDate?,
    val propagations: List<Batch>,
    val youngPlants: List<PlantRow>,
    val parent: PlantRow?,
    val cameFrom: Batch?,
    val pottedWith: PlantRow?,
    val choices: CareChoices,
    val ownMeasureKinds: List<OwnKindChoice> = emptyList(),
    private val isCrossParent: Boolean = false,
    /** Observed gaps from this plant only, not a change to its watering reminder. */
    val wateringSeasons: WateringSeasons? = null,
    val waterType: PlantWater? = null,
    val generation: ProfileGeneration? = null,
    val ownFields: List<PlantFieldValue> = emptyList(),
    /** Prices for the private profile only. Never include these in a printed or shared story. */
    val yieldMoney: PlantYield? = null,
    val notLogged: List<NotLoggedStretch> = emptyList(),
    val collectorOrigin: PlantCollectorOrigin? = null,
    /** Like PlantDetail.PotName and OuterPotWateringShown: a wick on an actual, current outer pot. */
    val wickInOuterPot: Boolean = false,
    val closedProblems: List<ClosedPlantProblem> = emptyList(),
    val potWeights: ProfilePotWeights? = null,
    val profileLight: ProfileLightFacts = ProfileLightFacts(row.light?.ordinal, row.plant.likesLight?.ordinal),
    /** What it likes besides light, for the rows under About that do not repeat the light row. */
    val profileCare: ProfileCareFacts = ProfileCareFacts(row.water?.let { name -> WaterNeedName.entries.firstOrNull { it.name == name }?.ordinal },
        row.humidity?.let { name -> HumidityName.entries.firstOrNull { it.name == name }?.ordinal },
        row.season?.let { name -> SeasonName.entries.firstOrNull { it.name == name }?.ordinal }, null),
) {
    /** The family tree includes plants living elsewhere and crosses without seedlings, as on the web. */
    val hasFamily: Boolean get() = parent != null || cameFrom != null || youngPlants.isNotEmpty() ||
        propagations.isNotEmpty() || isCrossParent

    /** Web PlantLineage.LastTaken: count the actual cuttings, not their batches. A split is already counted in its own batch. */
    fun lastTaken(today: LocalDate): LastTaken? {
        var latest: LocalDate? = null
        var inLastYear = 0
        for (batch in propagations) {
            if (batch.propagation.type == PropagationType.Seed) continue
            val day = batch.started ?: continue
            if (latest == null || day > latest) latest = day
            if (day.daysUntil(today) < 365) inLastYear += batch.propagation.startedCount
        }
        return latest?.let { LastTaken(it, inLastYear) }
    }

    data class LastTaken(val on: LocalDate, val inLastYear: Int)

    // The diary orders entries by their display time. A backdated entry still has its original creation time.
    private fun latestCare(matches: (DiaryCare) -> Boolean) = diary.firstNotNullOfOrNull { day ->
        day.entries.asSequence().filterIsInstance<DiaryCare>().filter(matches).maxWithOrNull(compareBy { it.createdAt })
    }

    // Unlike [DiaryCare.isWatering], an own kind that counts as watering is one here
    val lastWatering = latestCare { it.kind == CareKind.Watered || it.kind == CareKind.ToppedUp }
    val lastReading = latestCare { it.kind == CareKind.MoistureReading && it.moisture != null }
    val lastHarvestUnit = latestCare { it.kind == CareKind.Harvested && it.storedHarvestUnit != null }?.storedHarvestUnit
        ?: HarvestUnit.Grams
}

/** Everything the care form can offer. */
class CareChoices internal constructor(
    val feeds: List<CareChoice>,
    val products: List<CareChoice>,
    val ownKinds: List<OwnCareKind>,
    private val eatingWaits: List<ClosedRange<LocalDate>>,
) {
    /** The day a harvest on [day] has to wait until, as typed from the label of what the plant was treated with. */
    fun waitUntil(day: LocalDate): LocalDate? =
        eatingWaits.filter { it.start <= day && day < it.endInclusive }.maxOfOrNull { it.endInclusive }
}

/** A feed with its products, or one product at its usual dose. */
data class CareChoice(val id: String, val name: String, val doses: List<JsonObject>)

data class CareDose(val name: String, val amount: String?, val unit: String, val per: String, val perUnit: String) {
    companion object {
        fun of(dose: JsonObject) = CareDose(
            dose["name"].string.orEmpty().trim(), dose.decimal("amount"), dose["unit"].string ?: "Millilitres",
            dose.decimal("per") ?: "1", dose["perUnit"].string ?: "Litres",
        )
    }
}

/** One date in the diary. [lines] are what the app wrote itself. */
data class DiaryDay(val day: LocalDate, val entries: List<DiaryEntry>, val lines: List<DiaryLine>,
                    val shelfPhotos: List<HistoryShelfPhoto> = emptyList())

sealed interface DiaryEntry {
    val id: String
    val at: Instant
    /** The person may correct or delete it. */
    val canChange: Boolean
}

data class DiaryVersion(val day: LocalDate?, val text: String?)

enum class DiaryLinkKind { Plant, Propagation, PestCase }
data class DiaryLink(val kind: DiaryLinkKind, val id: String)

/** A note, a photo, or another entry with something of its own, such as a measurement. */
data class DiaryNote(
    override val id: String,
    override val at: Instant,
    val kind: TimelineKind?,
    val event: TimelineEvent?,
    val text: String?,
    val lines: List<JsonObject>,
    val photos: List<PlantPicture>,
    /** The names in the text that point at other records. */
    val names: List<String>,
    val earlier: List<DiaryVersion>,
    val comesBackOn: LocalDate?,
    override val canChange: Boolean,
    val measures: List<EntryMeasure> = emptyList(),
    /** Whether it has come back and been ticked Done. */
    val cameBack: Boolean = false,
    /** The mentions as they are stored, for a correction to keep with the text. */
    val mentions: List<JsonObject> = emptyList(),
    val link: DiaryLink? = null,
) : DiaryEntry {
    val isMeasured get() = measuredEntry(kind, event)
    val canCorrect get() = canChange && correctableEntry(kind, event)
}

internal fun measuredEntry(kind: TimelineKind?, event: TimelineEvent?) =
    kind == TimelineKind.Change && event == TimelineEvent.Measured

/** Other entries copy something stored elsewhere, so they can only be deleted. */
internal fun correctableEntry(kind: TimelineKind?, event: TimelineEvent?) =
    kind == TimelineKind.Note || kind == TimelineKind.Photo || measuredEntry(kind, event)

/** A line the app wrote about a change. It is history, and nothing opens from it. */
internal fun writtenByApp(data: JsonObject, kind: TimelineKind?, event: TimelineEvent?) =
    (kind == TimelineKind.Change || kind == TimelineKind.Created || kind == TimelineKind.Propagated) &&
        event != TimelineEvent.Measured && (data["photoIds"] as? JsonArray).orEmpty().none { guid(it.string) != null } &&
        (data["mentions"] as? JsonArray).orEmpty().none { (it as? JsonObject)?.text("name") != null } &&
        !data.hasValue("relatedId") && !data.hasValue("pestCaseId")

data class DiaryCare(
    override val id: String,
    override val at: Instant,
    val day: LocalDate,
    /** Null for a kind from a newer version. */
    val kind: CareKind?,
    val ownKindId: String?,
    /** The name copied onto the entry. The kind can have been renamed since, see [currentName]. */
    val ownName: String?,
    val moisture: Int?,
    val reservoirLevel: Int?,
    val feed: String?,
    val doses: List<CareDose>,
    val waterLitres: String?,
    val ec: String?,
    val ph: String?,
    val harvestAmount: String?,
    /** Null for a unit from a newer version. An amount stored without one is shown in grams. */
    val harvestUnit: HarvestUnit?,
    val notes: String?,
    override val canChange: Boolean,
    val createdAt: Instant? = null,
    /** The unit in the record itself. Only this one decides what the next harvest starts with. */
    val storedHarvestUnit: HarvestUnit? = null,
    /** What the own kind is called, the last name of a removed one, or null when no name is stored. A correction leaves [ownName] as it is. */
    val currentName: String? = null,
    /** A feed id or a stored product, even one whose display name is missing. */
    val withFeed: Boolean = false,
) : DiaryEntry {
    val isReservoirReading get() = ownKindId == PlantCareEntry.RESERVOIR_ID
    val isWatering get() = ownKindId == null && (kind == CareKind.Watered || kind == CareKind.ToppedUp)
}

/** [saved] is the English text. [lines] are the same as templates for other languages. */
data class DiaryLine(val id: String, val at: Instant, val event: TimelineEvent?, val saved: String?, val lines: List<JsonObject>,
    val kind: TimelineKind? = null)

/** Null when the plant is no longer in the collection. [person] and [role] decide which entries can be changed. */
suspend fun PlantReader.page(id: String, language: String, person: String?, role: CollectionRole, today: LocalDate): PlantPage? {
    val target = guid(id) ?: return null
    return PlantReader(ListedOnce(store), space, zone).read(store, target, language, person, role, today)
}

/** The page asks for the plants, places and photos in several places. This reads each kind once and lives for one page. */
private class ListedOnce(private val all: RecordStore) : RecordStore by all {
    private val lists = mutableMapOf<Pair<RecordSpace, String>, List<RawRecord>>()

    override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
        lists[space to kind] ?: all.list(space, kind).also { lists[space to kind] = it }
}

/** [all] is the store itself, which can find this plant's entries in the long lists. */
private suspend fun PlantReader.read(
    all: RecordStore, id: String, language: String, person: String?, role: CollectionRole, today: LocalDate,
): PlantPage? {
    val rows = profileRows(language)
    val row = rows.firstOrNull { it.plant.id == id } ?: return null
    val stored = store.list(space, RecordKinds.plants.name).filterNot { it.data.isDeleted() }
    val fields = stored.first { it.key.id == id }.data
    fun link(name: String) = guid(fields.text(name))
    fun plant(name: String) = link(name)?.let { key -> rows.firstOrNull { it.plant.id == key } }
    val reader = RecordReader(zone)
    val places = Places(typed(RecordKinds.places) { reader.decode<Place>(it, keepMerges = true) })
    val pots = typed(RecordKinds.pots) { reader.decode<Pot>(it) }.associateBy { it.id }
    val plant = row.plant.copy(
        medium = row.medium ?: GrowingMedium.Other,
        waterInOuterPot = (fields.webField("waterInOuterPot") as? JsonPrimitive)?.booleanOrNull == true,
        innerPotId = link("innerPotId"), outerPotId = link("outerPotId"),
    )
    val liveCases = typed(RecordKinds.pestCases) { reader.decode<PestCase>(it) }
    val cases = liveCases.filter { PestService.covers(it, plant, places) }
    val treatments = typed(RecordKinds.pestTreatments) { reader.decode<PestTreatment>(it) }
    val batches = PropagationLoader(store, space, zone).load(today, language).all
    val children = stored.filter { guid(it.data.text("parentPlantId")) == id }
    val childIds = children.mapTo(mutableSetOf()) { it.key.id }
    val ownBatches = batches.filter { it.parentId == id }
    val history = all.yieldHistory(space, id, ownBatches.mapTo(mutableSetOf()) { it.id }, zone)
    val ownNames = careNames(reader)
    val careRows = all.mentioning(space, RecordKinds.careLogs.name, id)
    val (diary, unreadable) = diary(all, row, person, role, ownNames, isDanish(language), liveCases.map { it.id }.toSet(), careRows, history.changes, places)
    val problems = profileProblems(store.forSubject(space, RecordKinds.problems.name, id)) { fields ->
        readable { reader.decode<Problem>(fields) }
    }
    return PlantPage(
        row = row,
        notLogged = reader.profilePeriods(fields),
        collectorOrigin = PlantCollectorOrigin.read(this, row, rows, language),
        attention = (fields.webField("attention") as? JsonObject)?.let { Attention(it.text("reason"), it.day("since") ?: MIN_DAY) },
        form = WateringForms.of(plant, pots),
        wickInOuterPot = plant.outerPotId in pots && plant.waterInOuterPot &&
            fields.webChoice("outerPotWatering", PotWatering.entries) == PotWatering.Wick,
        potWeights = profilePotWeights(fields, diary),
        profileLight = profileLightFacts(fields),
        profileCare = profileCareFacts(fields),
        wateringSeasons = previousWatering(row, places, person, today, careRows, history.changes),
        // Plant.WaterType has a tolerant, case-sensitive converter; a JSON number is not a string.
        waterType = (fields.webField("waterType") as? JsonPrimitive)?.takeIf { it.isString }
            ?.let { DotNetEnum.parse(it.content, PlantWater.entries) },
        diary = diary,
        unreadable = unreadable,
        problems = problems.open,
        closedProblems = problems.closed,
        pests = cases.filter { it.isOpen }.sortedBy { it.startedOn },
        lastChecked = PestService.lastChecked(plant, cases, treatments, places),
        propagations = ownBatches,
        yieldMoney = plantYield(id, fields, children, history.handovers),
        youngPlants = rows.filter { it.plant.id in childIds },
        parent = plant("parentPlantId"),
        generation = plantProfileGeneration(id, link("parentPlantId"), stored, language),
        cameFrom = link("fromPropagationId")?.let { key -> batches.firstOrNull { it.id == key } },
        pottedWith = plant("pottedWithPlantId"),
        isCrossParent = all.mentioning(space, RecordKinds.crosses.name, id).any { cross ->
            !cross.data.isDeleted() && (guid(cross.data.text("podParentPlantId")) == id ||
                guid(cross.data.text("pollenParentPlantId")) == id)
        },
        choices = careChoices(reader, language, cases.map { it.id }.toSet(), treatments),
        ownFields = profileFieldValues(row.fields, language),
        ownMeasureKinds = MeasurementForm.ownKinds(store.list(space, RecordKinds.ownMeasureKinds.name), isDanish(language)),
    )
}

/** A record this version can't read is left out, so it doesn't take the rest of the page with it. */
private suspend fun <T : Any> PlantReader.typed(kind: RecordKind, read: (JsonObject) -> T?): List<T> =
    store.list(space, kind.name).mapNotNull {
        readable { read(it.data) }
    }

private suspend fun PlantReader.careChoices(reader: RecordReader, language: String, cases: Set<String>, treatments: List<PestTreatment>): CareChoices {
    val products = store.list(space, RecordKinds.products.name)
    return CareChoices(
        feeds = typed(RecordKinds.feeds) { reader.decode<Feed>(it) }.mapNotNull { feed ->
            CareChoice(feed.id, feed.name?.trim()?.ifEmpty { null } ?: return@mapNotNull null, FeedWithWatering.doses(feed, products))
        }.sortedBy { it.name.sortName(language) },
        products = products.filterNot { it.data.isDeleted() }.mapNotNull { row ->
            val name = row.data.text("name") ?: return@mapNotNull null
            CareChoice(row.key.id, name, listOf(careDose(JsonObject(mapOf(
                "productId" to JsonPrimitive(row.key.id), "name" to JsonPrimitive(name),
                "amount" to (row.data.webField("defaultDose") ?: JsonNull), "unit" to (row.data.webField("unit") ?: JsonPrimitive("Millilitres")),
                "per" to (row.data.webField("per") ?: JsonPrimitive(1)), "perUnit" to (row.data.webField("perUnit") ?: JsonPrimitive("Litres")),
            )))))
        }.sortedBy { it.name.sortName(language) },
        ownKinds = typed(RecordKinds.ownCareKinds) { reader.decode<OwnCareKind>(it) }
            .filter { it.id != PlantCareEntry.RESERVOIR_ID && it.name.isNotBlank() }.sortedBy { it.name.sortName(language) },
        eatingWaits = treatments.mapNotNull {
            val days = it.daysBeforeEating ?: 0
            if (it.caseId !in cases || days <= 0 || it.skipped || it.kind != PestTreatmentKind.Treated) null
            else it.occurredOn..it.occurredOn.plusDays(days)
        },
    )
}

// Removed kinds too, so their entries show the last name they had.
private suspend fun PlantReader.careNames(reader: RecordReader) =
    typed(RecordKinds.ownCareKinds) { reader.decode<OwnCareKind>(it, keepDeleted = true) }
        .mapNotNull { kind -> kind.name.trim().ifEmpty { null }?.let { kind.id to it } }.toMap()

/** Read just the entry of a restored correction. Deleted photos can be named in the warning but never written back. */
suspend fun PlantReader.correction(
    plantId: String, opened: OpenedEntry, person: String?, role: CollectionRole, danish: Boolean,
): DiaryEntry? {
    val record = opened.row
    val id = record.key.id
    if (record.key.space != space || !HelperSync.maySend(record.key.kind, record.json, person.orEmpty(), role)) return null
    if (record.key.kind == RecordKinds.careLogs.name) {
        val data = careLogFields(record.data)
        if (guid(data.text("plantId")) != plantId) return null
        return readCare(id, data, true, zone, careNames(RecordReader(zone)))
    }
    if (record.key.kind != RecordKinds.timeline.name) return null
    val data = timelineFields(record.data)
    if (data.plantId() != plantId) return null
    val at = timestamp(data.text("occurredAt"), zone) ?: return null
    val pictures = (data["photoIds"] as? JsonArray).orEmpty().mapNotNull { guid(it.string) }
        .associateWith { PlantPicture(it, null, null) }
    val measures = MeasurementForm.byEntry(opened.measurements, zone, danish,
        MeasurementForm.kindNames(store.list(space, RecordKinds.ownMeasureKinds.name)))
    return (readEntry(id, data, at, pictures, true, zone, measures[id].orEmpty()) as? DiaryNote)?.takeIf { it.canCorrect }
}

private suspend fun PlantReader.diary(
    all: RecordStore, row: PlantRow, person: String?, role: CollectionRole, ownNames: Map<String, String>, danish: Boolean,
    liveCases: Set<String>, careRows: List<RawRecord>, changes: List<RawRecord>, places: Places,
): Pair<List<DiaryDay>, Int> {
    val id = row.plant.id
    val pictures = row.pictures.associateBy { it.id }
    val days = mutableMapOf<LocalDate, MutableList<Any>>()
    var unreadable = 0
    fun add(day: LocalDate, entry: Any) { days.getOrPut(day) { mutableListOf() } += entry }
    fun allowed(record: RawRecord) = HelperSync.maySend(record.key.kind, record.json, person.orEmpty(), role)

    val careWritten = mutableListOf<Pair<Instant, String?>>()
    for (record in careRows) {
        val data = careLogFields(record.data)
        if (data.hasValue("deletedAt") || guid(data.text("plantId")) != id) continue
        val care = readable { readCare(record.key.id, data, allowed(record), zone, ownNames) }
        if (care == null) {
            unreadable++
            continue
        }
        care.createdAt?.let { careWritten += it to (care.ownName ?: care.kind?.name) }
        add(care.day, care)
    }
    val measures = MeasurementForm.byEntry(all.mentioning(space, RecordKinds.measurements.name, id), zone, danish,
        MeasurementForm.kindNames(all.list(space, RecordKinds.ownMeasureKinds.name)))
    for (record in changes) {
        val data = timelineFields(record.data)
        if (data.hasValue("deletedAt") || data.plantId() != id) continue
        val at = timestamp(data.text("occurredAt"), zone)
        if (at == null) {
            unreadable++
            continue
        }
        val entry = readEntry(record.key.id, data, at, pictures, allowed(record), zone, measures[record.key.id].orEmpty(), liveCases) ?: continue
        if (entry is DiaryLine && entry.repeats(careWritten, timestamp(data.text("createdAt"), zone))) continue
        add(at.toLocalDateTime(zone).date, entry)
    }
    for (shot in shelfHistory(all, space, zone, SubjectType.Plant, id, places)) add(shot.day, shot)
    return days.entries.sortedByDescending { it.key }.map { (day, all) ->
        DiaryDay(day, all.filterIsInstance<DiaryEntry>().sortedByDescending { it.at },
            all.filterIsInstance<DiaryLine>().sortedByDescending { it.at }, all.filterIsInstance<HistoryShelfPhoto>())
    } to unreadable
}

private inline fun <T> readable(read: () -> T?): T? = try { read() } catch (_: IllegalArgumentException) { null }

/** [data] is the log as [careLogFields] reads it. */
private fun readCare(
    id: String, data: JsonObject, canChange: Boolean, zone: TimeZone, ownNames: Map<String, String>,
): DiaryCare? {
    val day = data.day("occurredOn") ?: return null
    val created = timestamp(data.webField("createdAt").string, zone)
    // Care only has a day. What was logged on the day itself is placed at that time.
    val at = created?.takeIf { it.toLocalDateTime(zone).date == day } ?: day.atTime(12, 0).toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)
    fun whole(name: String, range: IntRange) = (data.webField(name) as? JsonPrimitive)?.intOrNull?.takeIf { it in range }
    fun number(name: String) = (data[name] as? JsonPrimitive)?.contentOrNull
    val kind = when (val value = data.webField("kind")) {
        null -> CareKind.Watered
        is JsonPrimitive -> value.contentOrNull?.let { DotNetEnum.parse(it, CareKind.entries, ignoreCase = true) }
        else -> null
    }
    val stored = data.webField("harvestUnit")?.takeUnless { it == JsonNull }
    val unit = stored?.string?.let { DotNetEnum.parse(it, HarvestUnit.entries) }
    val ownKindId = guid(data.text("ownKindId"))
    return DiaryCare(
        id = id, at = at, day = day,
        kind = kind,
        ownKindId = ownKindId, ownName = data.text("ownKindName"),
        moisture = whole("moisture", 0..10), reservoirLevel = whole("reservoirLevel", 0..100), feed = data.text("feedName"),
        doses = (data["products"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map(CareDose::of).filter { it.name.isNotEmpty() },
        waterLitres = number("waterLitres"), ec = number("ec"), ph = number("ph"), harvestAmount = number("harvestAmount"),
        harvestUnit = if (stored != null) unit else HarvestUnit.Grams.takeIf { data.hasValue("harvestAmount") },
        notes = data.text("notes"), canChange = canChange, createdAt = created, storedHarvestUnit = unit,
        currentName = ownKindId?.let(ownNames::get),
        withFeed = guid(data.text("feedId")) != null || (data.webField("products") as? JsonArray).orEmpty().any { it is JsonObject },
    )
}

internal fun storedMentions(data: JsonObject) = (data["mentions"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

/** A [DiaryNote] or a [DiaryLine], or null when nothing is left to show. */
private fun readEntry(
    id: String, data: JsonObject, at: Instant, pictures: Map<String, PlantPicture>, canChange: Boolean, zone: TimeZone,
    measures: List<EntryMeasure>, liveCases: Set<String> = emptySet(),
): Any? {
    val kindName = data.text("kind") ?: "Created"
    val kind = TimelineKind.entries.firstOrNull { it.name.equals(kindName, true) }
    val event = TimelineEvent.entries.firstOrNull { it.name.equals(data.text("event"), true) }
    val text = data.text("text")
    val lines = historyLines(data)
    val ids = (data["photoIds"] as? JsonArray).orEmpty().mapNotNull { guid(it.string) }
    val names = (data["mentions"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.text("name") }
    if (writtenByApp(data, kind, event)) return DiaryLine(id, at, event, text, lines, kind)

    val photos = ids.distinct().mapNotNull(pictures::get)
    // Its photos are gone or are references, which have their own place
    if (ids.isNotEmpty() && photos.isEmpty() && text == null && lines.isEmpty() && measures.isEmpty()) return null
    return DiaryNote(
        id, at, kind, event, text, lines, photos, names,
        earlier = (data["edits"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map {
            DiaryVersion(timestamp(it.text("occurredAt"), zone)?.toLocalDateTime(zone)?.date, it.text("text"))
        },
        // As Timeline.razor: also after it is ticked Done
        comesBackOn = data.day("comesBackOn").takeIf { kind == TimelineKind.Note },
        canChange = canChange,
        measures = measures,
        cameBack = kind == TimelineKind.Note &&
            data.day("comesBackOn") != null && data.day("cameBackDoneOn") != null,
        mentions = storedMentions(data),
        link = data.diaryLink(liveCases),
    )
}

/** Timeline.razor gives an existing pest case precedence; it follows a related id even if the source is gone. */
private fun JsonObject.diaryLink(liveCases: Set<String>): DiaryLink? {
    guid(text("pestCaseId"))?.takeIf(liveCases::contains)?.let { return DiaryLink(DiaryLinkKind.PestCase, it) }
    val id = guid(text("relatedId")) ?: return null
    val kind = when (webChoice("relatedType", SubjectType.entries)) {
        SubjectType.Plant -> DiaryLinkKind.Plant
        SubjectType.Propagation -> DiaryLinkKind.Propagation
        // Older entries can have a related id with no type; the web opens a propagation for these.
        null -> if (webField("relatedType").let { it == null || it == JsonNull }) DiaryLinkKind.Propagation else return null
        else -> return null
    }
    return DiaryLink(kind, id)
}

/** Repotting and pruning also write a line in the history. The care entry already says it, with more. */
private fun DiaryLine.repeats(care: List<Pair<Instant, String?>>, created: Instant?): Boolean {
    val line = lines.singleOrNull()?.takeIf { it.text("key") == "Care" } ?: return false
    val first = (line["args"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return false
    val name = first.text("text") ?: first.text("enum")?.substringAfter('.')
    return created != null && care.any { (at, what) -> what == name && (at - created).absoluteValue <= 5.seconds }
}

/** Mixed selections start with ordinary watering. Show the longest food wait across all selected plants. */
suspend fun PlantReader.batchCare(rows: List<PlantRow>, places: Places, language: String): Pair<WateringForm, CareChoices> {
    val reader = RecordReader(zone)
    val pots = typed(RecordKinds.pots) { reader.decode<Pot>(it) }.associateBy { it.id }
    val forms = rows.map { WateringForms.of(it.plant, pots) }.distinct()
    val cases = typed(RecordKinds.pestCases) { reader.decode<PestCase>(it) }
        .filter { case -> rows.any { PestService.covers(case, it.plant, places) } }
    val treatments = typed(RecordKinds.pestTreatments) { reader.decode<PestTreatment>(it) }
    return (forms.singleOrNull() ?: WateringForm.TopWatered) to
        careChoices(reader, language, cases.map { it.id }.toSet(), treatments)
}
