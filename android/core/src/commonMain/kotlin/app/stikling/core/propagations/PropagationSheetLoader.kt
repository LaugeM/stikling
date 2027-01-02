package app.stikling.core.propagations

import app.stikling.core.PropagationAge
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.measurements.OwnKindChoice
import app.stikling.core.model.*
import app.stikling.core.plantform.formText
import app.stikling.core.rooms.Room
import app.stikling.core.plantform.isMuchWider
import app.stikling.core.settings.SettingsReader
import app.stikling.core.care.SubjectType
import app.stikling.core.plants.PlantPicture
import app.stikling.core.pots.LibraryGroup
import app.stikling.core.sync.timestamp
import app.stikling.core.stock.storedDecimal
import app.stikling.core.sync.latestSettings
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.text.shownNumber
import app.stikling.core.today.Places
import app.stikling.core.today.displayName
import app.stikling.core.today.sortName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

data class PlantChoice(val id: String, val name: String, val sameGenus: Boolean)

/** A pot the pot up sheet offers. The words of a pot with no name are made on the screen, in the app's language. */
data class PotChoice(
    val id: String, val name: String?, val group: String?, val material: String?, val colour: String?,
    val topCm: Double?, val selfWatering: Boolean, val exactTopCm: String? = null, val picture: PlantPicture? = null,
)

fun potChoice(id: String, data: JsonObject) = PotChoice(
    id, formText(data.webField("name").string), data.webField("group").string, data.webField("material").string,
    data.webField("colour").string, (data.webField("topCm") as? JsonPrimitive)?.doubleOrNull,
    data.webField("selfWatering").let { it != null && it != JsonNull }, runCatching { storedDecimal(data.webField("topCm")) }.getOrNull(),
)

data class MixChoice(val id: String, val name: String, val recipe: String, val retired: Boolean)

data class FeedChoice(val id: String, val name: String)

/** One line of the care history. [products] are the names of what went in the water. */
data class CareRow(
    val id: String, val day: LocalDate, val kind: PropagationCareKind?, val moisture: Int?,
    val feed: String?, val products: List<String>, val mayRemove: Boolean,
)

/** Everything the sheets of one batch offer, read in one go so no choice is made on half the records. */
data class PropagationSheetData(
    val batch: Propagation,
    val firstRootOn: LocalDate?,
    val firstLeafOn: LocalDate?,
    val firstGerminatedOn: LocalDate?,
    val rootedOn: LocalDate?,
    val start: PotUpStart,
    val rooms: List<Room>,
    val plants: List<PlantChoice>,
    val pots: List<PotChoice>,
    val inches: Boolean,
    val mixes: List<MixChoice>,
    val soilBatches: List<RawRecord>,
    val mixings: List<RawRecord>,
    val feeds: List<FeedChoice>,
    val care: List<CareRow>,
    val ownMeasureKinds: List<OwnKindChoice> = emptyList(),
    val previousPotWidth: String? = null, val warningCm: String = "5",
) {
    fun potNames(language: String) = pots.filter { it.group.isNullOrBlank() || it.group.equals("Inner", true) || it.group == "0" }
        .mapNotNull { it.name?.let(DotNetText::trim)?.ifEmpty { null } }.distinctBy(DotNetText::ignoreCaseKey)
        .sortedWith(displayNameOrder(language))

    fun widthChange(id: String?): CuttingPotWidth? {
        val from = previousPotWidth ?: return null
        val to = pots.firstOrNull { it.id == id }?.exactTopCm ?: return null
        return CuttingPotWidth(from, to, isMuchWider(from, to, warningCm))
    }
}
data class CuttingPotWidth(val from: String, val to: String, val warn: Boolean)

/**
 * Reads what the sheets of a batch need. A record that can't be read fails the load, so nothing is
 * chosen or made from half the records.
 */
class PropagationSheetLoader(
    private val store: RecordStore,
    private val space: RecordSpace,
    private val person: RecordSpace,
    private val zone: TimeZone,
) {
    private val reader = RecordReader(zone)

    /** Null when the batch is gone. */
    suspend fun load(batchId: String, role: CollectionRole, personId: String?, language: String): PropagationSheetData? {
        val record = store.find(RecordKey(space, RecordKinds.propagations.name, batchId)) ?: return null
        val fields = record.data
        if (fields.batchPresent("deletedAt")) return null
        val batch = reader.decode<Propagation>(fields) ?: return null
        val places = places()
        val plants = list(RecordKinds.plants.name).mapNotNull { reader.decode<Plant>(it.data) }
        val standing = list(RecordKinds.propagations.name).mapNotNull { raw ->
            // A batch from a newer version still counts towards its room, so only where it stands is read
            val data = raw.data
            if (data.batchPresent("deletedAt")) null else Propagation(raw.key.id, placeId = guid(data.webField("placeId").string))
        }
        val genus = batch.genus?.trim()?.ifEmpty { null }
            ?: guid(fields.webField("parentPlantId").string)?.let { id -> plants.firstOrNull { it.id == id }?.genus?.trim() }
        val choices = plants.filter { it.inCollection }
            .map { PlantChoice(it.id, it.displayName(language), !genus.isNullOrEmpty() && it.genus?.trim().equals(genus, true)) }
            .sortedWith(compareBy { it.name.sortName(language) })
        val feeds = live(RecordKinds.feeds.name)
            .map { (id, data) -> FeedChoice(id, data.words("name").orEmpty()) }
            .sortedWith(compareBy { it.name.sortName(language) })
        val pots = list(RecordKinds.pots.name).filter { it.isLiveForLinks() && it.data.batchId("id") == it.key.id }
        val prior = batchContainer(batchContainers(pots, zone), fields)
        val settings = SettingsReader(store.latestSettings(person, zone)?.data)
        return PropagationSheetData(
            batch, fields.words("firstRootOn")?.let(::day), fields.words("firstLeafOn")?.let(::day),
            fields.words("firstGerminatedOn")?.let(::day), fields.words("rootedOn")?.let(::day),
            PotUpSheetRules.start(batch, fields, places),
            Room.list(places, plants, standing, language), choices, offeredPots(pots),
            settings.units.inches,
            live(RecordKinds.soilMixes.name)
                .map { (id, data) -> MixChoice(id, data.words("name").orEmpty(), soilMixRecipe(data, language), data.batchPresent("retiredOn")) },
            list(RecordKinds.soilBatches.name), list(RecordKinds.batchMixings.name), feeds,
            care(batchId, role, personId),
            MeasurementForm.ownKinds(list(RecordKinds.ownMeasureKinds.name), isDanish(language)),
            runCatching { storedDecimal(prior?.data?.webField("topCm")) }.getOrNull(),
            runCatching { storedDecimal(JsonPrimitive(settings.potWarningCm)) }.getOrNull() ?: "5",
        )
    }

    suspend fun places(): Places =
        Places(list(RecordKinds.places.name).mapNotNull { reader.decode<Place>(it.data, keepMerges = true) })

    fun batch(record: RawRecord): Propagation =
        requireNotNull(reader.decode<Propagation>(record.data)) { "The propagation is deleted." }

    /** Days from the start of the batch to the date in [field], or null when there is none. */
    fun daysTo(record: RawRecord, field: String): Int? {
        val date = record.data.words(field)?.let(::day) ?: return null
        return daysSinceStart(batch(record), date)
    }

    companion object {
        fun daysSinceStart(batch: Propagation, date: LocalDate): Int =
            if (batch.startedOn == MIN_DAY) 0 else PropagationAge(batch.startedOn).daysSinceStart(date)
    }

    fun plantName(record: RawRecord, language: String): String =
        requireNotNull(reader.decode<Plant>(record.data)) { "The plant is deleted." }.displayName(language)

    private suspend fun offeredPots(rows: List<RawRecord>): List<PotChoice> {
        val offered = rows.filter { row ->
            (row.data.webField("forPropagation") as? JsonPrimitive)?.booleanOrNull != true &&
                row.data.value("group", LibraryGroup.Inner) in listOf(LibraryGroup.Inner, LibraryGroup.Standalone)
        }
        if (offered.isEmpty()) return emptyList()
        val byPot = list(RecordKinds.photos.name).filter {
            it.isLiveForLinks() && it.data.batchId("id") == it.key.id && it.data.value("subjectType", SubjectType.Plant) == SubjectType.Pot
        }.groupBy { it.data.batchId("subjectId") }
        return offered.map { row ->
            val photos = byPot[row.key.id].orEmpty()
            val wanted = row.data.batchId("coverPhotoId")
            val picture = (photos.firstOrNull { it.key.id == wanted } ?: photos.maxByOrNull {
                timestamp(it.data.words("takenAt"), zone) ?: MIN_INSTANT
            })?.let { PlantPicture(it.key.id, timestamp(it.data.words("takenAt"), zone), it.data.words("description")) }
            potChoice(row.key.id, row.data).copy(picture = picture)
        }
    }

    private suspend fun care(batchId: String, role: CollectionRole, personId: String?): List<CareRow> =
        live(RecordKinds.propagationCareLogs.name)
            .filter { (_, data) -> guid(data.webField("propagationId").string) == batchId }
            .mapNotNull { (id, data) ->
                val day = data.words("occurredOn")?.let(::day) ?: return@mapNotNull null
                val kind = data.value("kind", PropagationCareKind.Watered)
                data.webField("createdAt").string.orEmpty() to CareRow(
                    id, day, kind, (data.webField("moisture") as? JsonPrimitive)?.intOrNull, data.words("feedName"),
                    (data.webField("products") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.words("name") },
                    PropagationCareWrites.mayRemove(data.webField("createdBy").string, role, personId),
                )
            }
            .sortedWith(compareByDescending<Pair<String, CareRow>> { it.second.day }.thenByDescending { it.first })
            .map { it.second }

    private suspend fun list(kind: String) = store.list(space, kind)

    private suspend fun live(kind: String) =
        list(kind).map { it.key.id to it.data }.filterNot { (_, data) -> data.batchPresent("deletedAt") }

    private fun day(text: String) = try { LocalDate.parse(text) } catch (_: IllegalArgumentException) { null }

    private fun JsonObject.words(key: String) = webField(key).string?.trim()?.ifEmpty { null }
}

/** Whether [person] has chosen inches for lengths. */
suspend fun RecordStore.usesInches(person: RecordSpace): Boolean = list(person, RecordKinds.settings.name).map { it.data }
    .filterNot { it.batchPresent("deletedAt") }.maxByOrNull { it.webField("updatedAt").string.orEmpty() }
    ?.webField("lengths").string == "Inches"

/** `SoilMix.Recipe`: what is in it, in the order of the mix, with the amounts as [language] writes them. */
internal fun soilMixRecipe(mix: JsonObject, language: String): String {
    val unit = mix.webField("unit").string
    return (mix.webField("ingredients") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { ingredient ->
        val name = ingredient.webField("name").string?.trim()?.ifEmpty { null } ?: return@mapNotNull null
        val amount = (ingredient.webField("amount") as? JsonPrimitive)?.doubleOrNull
        when {
            unit == "Parts" && amount != null -> "${shownNumber(twoDecimals(amount), language)} × $name"
            unit == "Percent" && amount != null -> "$name ${shownNumber(twoDecimals(amount), language)}%"
            else -> name
        }
    }.joinToString(", ")
}

/** At most two decimals and no trailing zeros, so 13 stays "13" and 5.8 stays "5.8". */
fun twoDecimals(value: Double): String {
    val cents = kotlin.math.round(value * 100).toLong()
    val whole = cents / 100
    val part = kotlin.math.abs(cents % 100)
    return when {
        part == 0L -> "$whole"
        part % 10 == 0L -> "$whole.${part / 10}"
        else -> "$whole.${part.toString().padStart(2, '0')}"
    }
}
