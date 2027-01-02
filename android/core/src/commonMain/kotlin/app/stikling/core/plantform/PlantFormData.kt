package app.stikling.core.plantform

import app.stikling.core.storage.webField
import app.stikling.core.plants.isDeleted
import app.stikling.core.fields.FieldKind
import app.stikling.core.fields.FieldNames
import app.stikling.core.fields.FieldValues
import app.stikling.core.model.*
import app.stikling.core.names.NameInUse
import app.stikling.core.propagations.BatchFormData
import app.stikling.core.propagations.BatchFormDraft
import app.stikling.core.propagations.BatchFormLoader
import app.stikling.core.propagations.BatchFormRequest
import app.stikling.core.propagations.MixChoice
import app.stikling.core.propagations.PotChoice
import app.stikling.core.propagations.FeedChoice
import app.stikling.core.propagations.potChoice
import app.stikling.core.propagations.soilMixRecipe
import app.stikling.core.rooms.LightChecks
import app.stikling.core.rooms.LightGuess
import app.stikling.core.rooms.lightCheckFields
import app.stikling.core.rooms.PlaceDetails
import app.stikling.core.rooms.Room
import app.stikling.core.sellers.SellerWrites
import app.stikling.core.settings.SettingsReader
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.*
import app.stikling.core.today.Places
import app.stikling.core.today.WriteContext
import app.stikling.core.today.displayName
import app.stikling.core.today.sortName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.time.Instant

/** One of the person's own fields. */
class FormField internal constructor(val id: String, val name: String, val kind: FieldKind, val choices: List<String>,
                                     val isLink: Boolean, val several: Boolean) {
    /** Localize a stored number only; leave an unreadable old value and unfinished input as written. */
    fun boxed(stored: String, danish: Boolean): String =
        if (danish && kind == FieldKind.Number && '.' in stored && problem(stored, danish) == null)
            stored.replace('.', ',') else stored

    /** The value to store, or null for an empty one. Throws when it doesn't fit the field. */
    fun value(typed: String, danish: Boolean) = FieldValues.normalize(kind, choices, isLink, several, typed, danish)

    /** What is wrong with the text, or null. */
    fun problem(typed: String, danish: Boolean): PlantFormProblem? = try {
        value(typed, danish)
        null
    } catch (_: IllegalArgumentException) {
        when (kind) {
            FieldKind.Number -> PlantFormProblem.NotANumber
            FieldKind.Date -> PlantFormProblem.NotADate
            else -> PlantFormProblem.TextTooLong
        }
    }

    fun picks(value: String) = FieldValues.picks(value)
    fun isPicked(value: String, choice: String, danish: Boolean) = picks(value).any { FieldNames(danish).equal(it, choice) }

    /** The value with a choice put in or taken out, one to a line. */
    fun toggle(value: String, choice: String, danish: Boolean): String {
        val names = FieldNames(danish)
        val rest = picks(value).filterNot { names.equal(it, choice) }
        return names.join(if (rest.size == picks(value).size) rest + choice else rest, choices).orEmpty()
    }
}

/** The settings of the person that the form follows. */
data class PlantFormSettings(
    val quarantineNew: Boolean = false, val quarantineDays: Int = 14, val wateringReminder: Boolean = false,
    val units: PlantFormUnits = PlantFormUnits(),
    /** How many centimetres wider a new pot can be before the form says so, as an exact decimal. */
    val potUpWarnCm: String = "5",
)

/** The place the light questions will edit, its own answers and the guess offered to the plant (possibly its room's). */
data class PlantLightOffer(val id: String, val name: String, val opened: JsonObject, val guess: LightGuess?)

/**
 * The records the form works with, read together. The form offers what is in them, and a save reads them again under the
 * lock the pulls take. A record that can't be read is left out of what is offered.
 */
class PlantFormRecords internal constructor(
    internal val space: RecordSpace,
    internal val zone: TimeZone,
    internal val all: Map<String, List<RawRecord>>,
    private val settingsRecord: RawRecord?,
) {
    private val reader = RecordReader(zone)
    private val readPlants by lazy { all[RecordKinds.plants.name]?.map(::plantAsRead) }
    /** The records as the forms and the actions read them. A plant has its last spellings, see [plantAsRead]. */
    internal fun raw(kind: RecordKind) = requireNotNull(read(kind.name)) { kind.name }
    /** The same by name, and nothing for a kind that wasn't read. */
    internal fun rows(kind: String) = read(kind).orEmpty()
    private fun read(kind: String) = if (kind == RecordKinds.plants.name) readPlants else all[kind]
    /** A plant's record as it is stored, which is what a change is saved on. */
    internal fun storedPlant(id: String) = all.getValue(RecordKinds.plants.name).firstOrNull { it.key.id == id }
    /** The same records, with [row] in place of the one that is stored. */
    fun replacing(row: RawRecord) = PlantFormRecords(space, zone,
        all + (row.key.kind to rows(row.key.kind).filterNot { it.key == row.key } + row), settingsRecord)
    private fun live(kind: RecordKind) = raw(kind).mapNotNull { row -> row.data.takeUnless { it.isDeleted() }?.let { row.key.id to it } }
    private inline fun <reified T : Any> read(rows: List<RawRecord>, keepMerges: Boolean = false): List<T> = rows.mapNotNull {
        try { reader.decode<T>(it.data, keepMerges) } catch (_: IllegalArgumentException) { null }
    }
    private inline fun <reified T : Any> read(kind: RecordKind): List<T> = read(raw(kind))
    private fun readPlaces(rows: List<RawRecord>) = read<Place>(rows, keepMerges = true)

    val places by lazy { Places(readPlaces(raw(RecordKinds.places))) }

    /** Like the web's LightCheckOffer and Places.Named: a typed name can already be in use. A lookup never creates a place. */
    fun lightOffer(draft: PlantFormDraft): PlantLightOffer? {
        fun namedSpot(room: Place, name: String?) = if (name == null) room else
            places.spotsIn(room.id).firstOrNull { PlaceFormWrites.sameName(it.name, name) }
        val place = if (draft.newRoom != null) {
            val text = formPlace(draft.newRoom) ?: return null
            val room = places.currentRooms.firstOrNull { PlaceFormWrites.sameName(it.name, text.substringBefore(" / ")) } ?: return null
            namedSpot(room, text.substringAfter(" / ", "").ifEmpty { null })
        } else {
            val picked = places.find(draft.placeId) ?: return null
            if (draft.newSpot == null) picked else namedSpot(picked, formPlace(draft.newSpot))
        } ?: return null
        val room = places.find(place.roomId)
        if ((room ?: place).leftOn != null) return null
        fun answers(id: String) = raw(RecordKinds.places).firstOrNull { it.key.id == id }?.data
        val opened = answers(place.id)?.let(::lightCheckFields) ?: return null
        return PlantLightOffer(place.id, places.nameOf(place.id) ?: place.name, opened,
            LightChecks.of(PlaceDetails.of(opened), room?.let { answers(it.id) }?.let(PlaceDetails::of))?.first)
    }

    internal val pots by lazy {
        live(RecordKinds.pots).map { (id, data) ->
            fun flag(name: String) = (data.webField(name) as? JsonPrimitive)?.booleanOrNull == true
            flag("forPropagation") to potChoice(id, data)
        }
    }
    val plants by lazy {
        raw(RecordKinds.plants).mapNotNull { row ->
            val data = row.data
            try { reader.decode<Plant>(data)?.let { FormPlant(it, data) } } catch (_: IllegalArgumentException) { null }
        }
    }
    val fields by lazy {
        live(RecordKinds.ownFields).map { (id, data) ->
            fun flag(name: String) = (data.webField(name) as? JsonPrimitive)?.booleanOrNull == true
            FormField(id, data.webField("name").string.orEmpty(), data.webField("kind").string?.let { DotNetEnum.parse(it, FieldKind.entries) } ?: FieldKind.Text,
                (data.webField("choices") as? JsonArray).orEmpty().mapNotNull { it.string }, flag("isLink"), flag("severalPicks"))
        }
    }
    val settings by lazy {
        val stored = SettingsReader(settingsRecord?.data)
        PlantFormSettings(stored.flag("quarantineNewPlants") ?: false, stored.number("quarantineDays")?.takeIf { it > 0 } ?: 14,
            stored.flag("wateringReminder") ?: false, stored.units, stored.potWarningCm)
    }

    internal fun sellers(ctx: WriteContext) = SellerWrites(raw(RecordKinds.sellers), ctx, CollectionRole.Editor)

    /**
     * The names the history is written with. [potName] writes a pot's, since a pot without one is named in the app's
     * language. [made] are places that are saved along with the plant.
     */
    internal fun lookups(made: List<RawRecord>, potName: (PotChoice) -> String) = PlantLookups(
        Places(readPlaces(raw(RecordKinds.places) + made)), read<GrowLight>(RecordKinds.growLights),
        potName = { id -> pots.firstOrNull { it.second.id == id }?.second?.let(potName) },
        mixName = { id -> live(RecordKinds.soilMixes).firstOrNull { it.first == id }?.second?.webField("name").string },
        feedName = { id -> live(RecordKinds.feeds).firstOrNull { it.first == id }?.second?.webField("name").string },
        selfWatering = ::selfWatering)

    /** Whether one pot is wider across the top than another by more than the person's limit: `PotSizeChange.Warn`. */
    fun muchWider(potId: String, thanId: String): Boolean {
        fun top(id: String) = raw(RecordKinds.pots).firstOrNull { it.key.id == id }?.data
            ?.let { data -> runCatching { storedDecimal(data.webField("topCm")) }.getOrNull() }
        return isMuchWider(top(thanId) ?: return false, top(potId) ?: return false, settings.potUpWarnCm)
    }

    fun selfWatering(potId: String) = pots.any { it.second.id == potId && it.second.selfWatering }

    fun choices(language: String): PlantFormChoices {
        val batches = live(RecordKinds.propagations)
        val decoded = read<Propagation>(RecordKinds.propagations)
        val standing = batches.map { (id, data) -> Propagation(id, placeId = guid(data.webField("placeId").string)) }
        fun words(key: String) = (plants.mapNotNull { plant -> raw(RecordKinds.plants).firstOrNull { it.key.id == plant.plant.id }?.data } +
            if (key == "traits") batches.map { it.second.inAnyCase(setOf("traits")) } else emptyList()).flatMap { PlantRecordRules.labels(PlantRow(it).texts(key)) }
            .distinctBy(DotNetText::ignoreCaseKey).sortedWith(compareBy { it.sortName(language) })
        val rows = live(RecordKinds.sellers).mapNotNull { (id, data) -> formText(data.webField("name").string)?.let { id to it } }
        val uses = (raw(RecordKinds.plants).map { it.data } + raw(RecordKinds.propagations).map { it.data })
            .filterNot { it.isDeleted() }.mapNotNull { sellerOf(it) }.groupingBy { it }.eachCount()
        return PlantFormChoices(
            rooms = Room.list(places, plants.map { it.plant }, standing, language),
            pots = pots.filterNot { it.first }.map { it.second },
            containers = pots.filter { it.first }.map { it.second },
            mixes = live(RecordKinds.soilMixes).map { (id, data) -> MixChoice(id, data.webField("name").string.orEmpty(), soilMixRecipe(data, language), data.webField("retiredOn").let { it != null && it != JsonNull }) }
                .sortedWith(compareBy { it.name.sortName(language) }),
            soilBatches = raw(RecordKinds.soilBatches), mixings = raw(RecordKinds.batchMixings),
            feeds = live(RecordKinds.feeds).map { (id, data) -> FeedChoice(id, data.webField("name").string.orEmpty()) }
                .sortedWith(compareBy { it.name.sortName(language) }),
            sellers = rows.sortedWith(compareBy({ -(uses[it.first] ?: 0) }, { it.second.sortName(language) })).map { it.second },
            fields = fields.sortedWith(compareBy { it.name.sortName(language) }),
            plants = plants,
            batches = decoded.map { batch ->
                FormBatch(batch.id, batch.displayName(language, list = true), batches.firstOrNull { it.first == batch.id }?.second?.webField("collectionNumber").string)
            },
            tags = words("tags"), hands = words("needsAHand"), traits = words("traits"),
            names = plants.map { NameInUse(it.plant.genus, it.plant.species, it.plant.cultivar) } +
                decoded.map { NameInUse(it.genus, it.species, it.cultivar) },
            settings = settings,
        )
    }

    private val sellerNames by lazy {
        SellerWrites(raw(RecordKinds.sellers), WriteContext(space, Instant.DISTANT_PAST, zone, null) { error("Nothing is written.") }, CollectionRole.Editor)
    }
    private fun sellerOf(data: JsonObject): String? = try {
        sellerNames.sellerId(guid(data.webField("sellerId").string), data.webField("source").string)
    } catch (_: IllegalArgumentException) { null }

    /**
     * The form for a new plant, or for a young plant of [parentId]. A parent that is gone gives an empty form. [name] is
     * filled in when the plant is added from the dictionary.
     */
    fun new(id: String, parentId: String?, now: Instant, name: NameInUse? = null, copyOf: String? = null): PlantFormDraft {
        if (copyOf != null) edit(copyOf)?.let { source -> return source.anotherPlant(id, today(now)) }
        val parent = raw(RecordKinds.plants).firstOrNull { it.key.id == parentId }?.data?.takeUnless { it.isDeleted() }?.let(::PlantRow)
        return PlantFormDraft.new(id, today(now), settings.quarantineNew, settings.quarantineDays, parent, parentId,
            parent?.id("placeId")?.let { places.find(it)?.id }, name)
    }

    /** True when the plant has a record, also one that says it was deleted. */
    fun isStored(id: String) = raw(RecordKinds.plants).any { it.key.id == id }

    /** The form for a stored plant. Null when it is gone. Throws when it holds something this version can't read. */
    fun edit(id: String): PlantFormDraft? {
        val data = raw(RecordKinds.plants).firstOrNull { it.key.id == id }?.data?.takeUnless { it.isDeleted() } ?: return null
        require(PlantRecordRules.readable(data)) { "record" }
        val row = PlantRow(data)
        val seller = try { sellerNames.nameFor(row.id("sellerId"), row.text("source")) } catch (_: IllegalArgumentException) { null }
        return PlantFormDraft.of(id, data, seller ?: row.text("source"), requireNotNull(storedPlant(id)).data)
    }

    /** What the form for a propagation offers. Null when it is one that is gone. */
    fun batch(request: BatchFormRequest, now: Instant, language: String): BatchFormData? =
        BatchFormLoader(::rows, zone).load(request, CollectionRole.Editor, today(now), language)

    /** True when the propagation has a record, also one that says it was deleted. */
    fun isBatchStored(id: String) = raw(RecordKinds.propagations).any { it.key.id == id }

    fun newBatch(id: String, data: BatchFormData, request: BatchFormRequest, now: Instant) = BatchFormDraft.new(id, data, request, places, today(now))
    fun editBatch(data: BatchFormData) = BatchFormDraft.of(data)

    private fun today(now: Instant): LocalDate = now.toLocalDateTime(zone).date

    companion object {
        private val kinds = with(RecordKinds) {
            listOf(plants, propagations, places, pots, soilMixes, soilBatches, batchMixings, feeds, sellers, ownFields, growLights)
        }

        /** [more] are kinds only another form than the plant's works with. */
        suspend fun read(store: RecordStore, space: RecordSpace, person: RecordSpace, zone: TimeZone, more: List<RecordKind> = emptyList()) =
            PlantFormRecords(space, zone, (kinds + more).associate { it.name to store.list(space, it.name) }, store.latestSettings(person, zone))
    }
}

/** What the form offers, in the order it is shown. */
class PlantFormChoices internal constructor(
    val rooms: List<Room>,
    val pots: List<PotChoice>,
    private val containers: List<PotChoice>,
    val mixes: List<MixChoice>,
    val soilBatches: List<RawRecord>,
    val mixings: List<RawRecord>,
    val feeds: List<FeedChoice>,
    /** The names of the sellers, the most used first. */
    val sellers: List<String>,
    val fields: List<FormField>,
    val plants: List<FormPlant>,
    val batches: List<FormBatch>,
    val tags: List<String>,
    val hands: List<String>,
    val traits: List<String>,
    val names: List<NameInUse>,
    val settings: PlantFormSettings,
) {
    val numbersInUse = plants.any { it.number != null }

    /** The pots for the inside or the outside. The one the plant already has is always among them. */
    fun potsFor(outer: Boolean, current: String?): List<PotChoice> {
        val fitting = pots.filter { (it.group == "Outer") == outer }
        return fitting + (pots + containers).filter { pot -> pot.id == current && fitting.none { it.id == current } }
    }
}
