package app.stikling.core.propagations

import app.stikling.core.photos.Crop
import app.stikling.core.plantform.FormBatch
import app.stikling.core.plantform.PlantFormChecks
import app.stikling.core.storage.RawRecord
import app.stikling.core.care.SubjectType
import app.stikling.core.PropagationAge
import app.stikling.core.crosses.BreedingPages
import app.stikling.core.model.*
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.PlantNames
import app.stikling.core.stock.storedDecimal
import app.stikling.core.stats.YearPhoto
import app.stikling.core.stats.yearPhotoFrame
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isWebField
import app.stikling.core.storage.select
import app.stikling.core.storage.webField
import app.stikling.core.sync.*
import app.stikling.core.today.Places
import app.stikling.core.today.displayName
import app.stikling.core.today.sortName
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

enum class Progress { Active, Finished, All }

/** The list and picture may both be superseded while a read is finishing. A failure is an ordinary
 * view result too: return it from the worker, so withContext drops *both* stale errors and stale data. */
suspend fun <T : Any> preparePropagationView(
    worker: CoroutineDispatcher = Dispatchers.Default, read: suspend () -> T,
): Result<T> = withContext(worker) {
    try { Result.success(read()) }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) { Result.failure(error) }
}

data class BatchPhoto(val id: String, val takenAt: Instant?, val description: String?, val frame: YearPhoto? = null) {
    val crop = frame?.let { Crop.from(it.x, it.y, it.zoom) }
}

/** Only the record store holds a complete record. These values are for display. */
class Batch internal constructor(
    val propagation: Propagation,
    fields: JsonObject,
    val photos: List<BatchPhoto>,
    /** What one like it looks like, newest first. They are never photos of this one. */
    val references: List<BatchPhoto>,
    /** The cross the batch was sown from, or else the parent plant. Shown in the list. */
    val parent: String?,
    /** The parent plant alone. The profile shows the cross in its own link instead. */
    val parentPlant: String?,
    val parentIsCross: Boolean,
    val place: String?,
    val today: LocalDate,
    language: String,
    everydayNames: EverydayNameBook? = null,
    internal val experimentPlaceId: String? = null,
    internal val failedGroup: FailedBatchGroup? = null,
    internal val places: Places? = null,
    internal val placeRows: List<RawRecord>? = null,
    internal val sameNumber: List<FormBatch> = emptyList(),
) {
    val id = propagation.id
    // Unknown wire values are displayed as Other in the list, but must not be used as evidence for a known group.
    internal val knownRootGroup = (propagation.type != PropagationType.Other || fields.value("type", PropagationType.Cutting) != null) &&
        (propagation.medium != GrowingMedium.Other || fields.value("medium", GrowingMedium.Water) != null)
    val displayName = propagation.displayName(language)
    val botanical = propagation.copy(nickname = null).displayName(language)
        .takeIf { listOf(propagation.genus, propagation.species, propagation.cultivar, propagation.nameNote).any { !it.isNullOrBlank() } }
    val everyday = with(propagation) {
        everydayNames?.of(genus, PlantNames.speciesToLookUp(species, nameQualifier?.name), cultivar)
    }
    val parentId = fields.id("parentPlantId")
    internal val sellerId = fields.id("sellerId")
    val standingId get() = places?.find(propagation.placeId)?.id
    val number = PlantFormChecks.number(fields.text("collectionNumber"))
    val stage = fields.value("stage", PropagationStage.Started)
    val started = propagation.startedOn.takeUnless { it == MIN_DAY }
    val rooted = fields.day("rootedOn")
    val firstRoot = fields.day("firstRootOn")
    val firstLeaf = fields.day("firstLeafOn")
    val firstRootDay = started?.let { start -> firstRoot?.let { PropagationAge(start).daysSinceStart(it) } }
    val firstLeafDay = started?.let { start -> firstLeaf?.let { PropagationAge(start).daysSinceStart(it) } }
    val cormSizeMm = if (propagation.type == PropagationType.Corm) {
        try { storedDecimal(fields.webField("cormSizeMm")) } catch (_: IllegalArgumentException) { null }
    } else null
    val firstSeedling = fields.day("firstGerminatedOn")
    val germinated = fields.int("seedsGerminated")
    val days = started?.let { PropagationAge(it).daysSinceStart(today) }
    val daysToRoot = started?.let { start -> rooted?.let { PropagationAge(start).daysSinceStart(it) } }
    val spareAvailable = if (!propagation.isActive) 0 else
        (fields.int("spareCount") ?: 0).coerceIn(0, propagation.remainingCount.coerceAtLeast(0))
    val source = fields.text("source")
    val probably = fields.flag("parentIsGuess")
    val experiment = fields.webField("experiment").string?.let(DotNetText::trim)?.ifEmpty { null }
    // A malformed optional experiment setting must not make all other batches disappear.
    val experimentAids: List<String>? = if (experiment == null) null else {
        try { fields.batchList("rootingAids").distinct().sortedBy(PropagationFormRow.aids::indexOf) }
        catch (_: IllegalArgumentException) { null }
    }
    val dryingHours = fields.int("driedForHours")
    val container = fields.text("container")
    val notes = fields.text("notes")
    internal val chosenCover = fields.id("coverPhotoId")?.let { id -> photos.find { it.id == id } }
    val cover = chosenCover ?: photos.firstOrNull()

    private val searchable = with(propagation) {
        listOfNotNull(nickname, genus, species, cultivar, nameNote, botanical, source, everyday).joinToString(" ").searchText()
    }

    internal fun matches(word: String): Boolean {
        if (word in searchable) return true
        val prefix = normalize(word) ?: return false
        return prefix.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } && number?.startsWith(prefix) == true
    }
}

private fun normalize(text: String) = text.trim().removePrefix("#").trim().lowercase().ifEmpty { null }

data class CuttingPace(val usualDays: Int, val compared: Int, val slow: Boolean)

class PropagationList internal constructor(batches: List<Batch>, language: String) {
    internal val all = batches.sortedWith(compareBy<Batch> { !it.propagation.isActive }
        .thenBy { if (it.propagation.isActive) it.started else null }
        .thenByDescending { if (it.propagation.isActive) null else it.propagation.updatedAt.epochSeconds }
        .thenBy { it.displayName.sortName(language) })
    // Built with the list off the UI thread; opening one row or pruning a pick doesn't rescan the collection.
    private val byId = all.associateBy { it.id }
    fun batch(id: String?): Batch? = id?.let(byId::get)

    private val active = all.filter { it.propagation.isActive }.sortedBy { it.stage?.ordinal ?: Int.MAX_VALUE }
    private val finished = all.filterNot { it.propagation.isActive }
    val isEmpty get() = all.isEmpty()
    val size get() = all.size

    // RootingPace.For compares the whole collection, not the current group, search, or tab.
    private val usualRootingDays = all.filter { it.knownRootGroup && it.daysToRoot != null }
        .groupBy { it.propagation.type to it.propagation.medium }.filterValues { it.size >= 3 }
        .mapValues { (_, rows) ->
            kotlin.math.floor(rows.sumOf { it.daysToRoot!!.toLong() }.toDouble() / rows.size + 0.5).toInt() to rows.size
        }

    fun pace(row: Batch): CuttingPace? {
        if (!row.knownRootGroup || row.rooted != null || row.propagation.dormantSince != null ||
            row.stage !in setOf(PropagationStage.Started, PropagationStage.Rooting)) return null
        val (usual, count) = usualRootingDays[row.propagation.type to row.propagation.medium] ?: return null
        return CuttingPace(usual, count, (row.days ?: 0) > usual)
    }
    fun slowerThanUsual(row: Batch): Boolean = pace(row)?.slow == true

    fun filter(progress: Progress, search: String = ""): List<Batch> {
        val rows = when (progress) {
            Progress.Active -> active
            Progress.Finished -> finished
            Progress.All -> all
        }
        if (search.isBlank()) return rows
        val words = search.searchText().split(' ').filter(String::isNotEmpty)
        return rows.filter { row -> words.all(row::matches) }
    }
}

class PropagationLoader(internal val store: RecordStore, internal val space: RecordSpace, internal val zone: TimeZone) {
    init {
        require(space.owner == RecordOwner.Collection)
    }

    suspend fun load(today: LocalDate, language: String, everyday: EverydayNameBook? = null): PropagationList =
        read(today, language, everyday, null)

    suspend fun dictionaryCards(ids: Set<String>, today: LocalDate, language: String, everyday: EverydayNameBook?) =
        read(today, language, everyday, ids)

    private suspend fun read(today: LocalDate, language: String, everyday: EverydayNameBook?, idsToRead: Set<String>?): PropagationList {
        val reader = RecordReader(zone)
        val batches = store.select(space, RecordKinds.propagations.name) { raw ->
            if (idsToRead != null && raw.key.id !in idsToRead) return@select null
            val fields = raw.data
            if (fields.batchPresent("deletedAt")) return@select null
            // A future stage stays visible with an unknown label. Never turn it into a finished batch.
            val safe = JsonObject(fields.filterKeys { name -> readHere.none { name.isWebField(it) } } + mapOf(
                "stage" to JsonPrimitive((fields.value("stage", PropagationStage.Started) ?: PropagationStage.Started).name),
                "type" to JsonPrimitive((fields.value("type", PropagationType.Cutting) ?: PropagationType.Other).name),
                "medium" to JsonPrimitive((fields.value("medium", GrowingMedium.Water) ?: GrowingMedium.Other).name),
            ))
            reader.read<Propagation>(safe)?.let { it to fields }
        }
        if (batches.isEmpty()) return PropagationList(emptyList(), language)
        val ids = batches.mapTo(mutableSetOf()) { it.first.id }
        // A sowing from a known cross shows the cross as its parent, ahead of the parent plant.
        // The lots and crosses are read once for the whole list, and not at all when no batch has a lot.
        val lotIds = batches.mapNotNull { it.second.id("seedLotId") }.distinct()
        val lots = if (lotIds.isEmpty()) emptyList() else store.findMany(space, RecordKinds.seedLots.name, lotIds)
            .filterNot { it.data.batchPresent("deletedAt") }
        val crossIds = lots.mapNotNull { it.data.id("crossId") }.distinct()
        val crosses = if (crossIds.isEmpty()) emptyList() else store.findMany(space, RecordKinds.crosses.name, crossIds)
            .filterNot { it.data.batchPresent("deletedAt") }
        val parents = (batches.mapNotNull { it.second.id("parentPlantId") } +
            crosses.flatMap { listOfNotNull(it.data.id("podParentPlantId"), it.data.id("pollenParentPlantId")) }).distinct()
        val nameRows = if (parents.isEmpty()) emptyList() else store.findMany(space, RecordKinds.plants.name, parents)
        val names = nameRows.mapNotNull { reader.read<Plant>(it.data) }.associate { it.id to it.displayName(language) }
        // The full name is computed as on the breeding pages, one cross at a time, so an unreadable one only loses its own.
        val parentsById = nameRows.associateBy { it.key.id }
        val crossNames = crosses.mapNotNull { cross ->
            val its = listOfNotNull(cross.data.id("podParentPlantId"), cross.data.id("pollenParentPlantId"))
            try {
                BreedingPages(space, its.distinct().mapNotNull(parentsById::get) + cross, zone, language, CollectionRole.Viewer)
                    .crosses.singleOrNull()?.let { cross.key.id to it.fullName }
            } catch (_: IllegalArgumentException) {
                null
            }
        }.toMap()
        val crossOfLot = lots.mapNotNull { lot -> lot.data.id("crossId")?.let { lot.key.id to it } }.toMap()
        val placeRows = store.list(space, RecordKinds.places.name)
        val places = Places(placeRows.mapNotNull { reader.read<Place>(it.data, true) })
        val photos = store.select(space, RecordKinds.photos.name) { raw ->
            val data = raw.data
            val subject = data.id("subjectId") ?: return@select null
            if (subject !in ids || !data.ownEntry()) return@select null
            (subject to data.flag("isReference")) to BatchPhoto(raw.key.id, timestamp(data.text("takenAt"), zone), data.text("description"),
                (data.webField("frame") as? JsonObject)?.let { yearPhotoFrame(raw.key.id, it) })
        }.groupBy({ it.first }, { it.second })
        val numbered = batches.mapNotNull { (p, fields) ->
            val number = PlantFormChecks.number(fields.text("collectionNumber")) ?: return@mapNotNull null
            FormBatch(p.id, p.displayName(language), number)
        }.groupBy { it.number }
        val failedGroups = FailedBatchGroup.from(batches)
        return PropagationList(batches.map { (p, fields) ->
            val plant = names[fields.id("parentPlantId")]
            val cross = fields.id("seedLotId")?.let(crossOfLot::get)?.let(crossNames::get)
            Batch(p, fields, photos[p.id to false].orEmpty().sortedByDescending { it.takenAt },
                photos[p.id to true].orEmpty().sortedByDescending { it.takenAt },
                cross ?: plant, plant, cross != null, places.nameOf(p.placeId), today, language, everyday, places.find(p.placeId)?.id, failedGroups[p.id], places,
                placeRows, numbered[PlantFormChecks.number(fields.text("collectionNumber"))].orEmpty())
        }, language)
    }
}

private val readHere = listOf("stage", "type", "medium")

// One unreadable record should not stop the rest of the collection opening.
private inline fun <reified T> RecordReader.read(fields: JsonObject, merges: Boolean = false): T? =
    try { decode<T>(fields, merges) } catch (_: IllegalArgumentException) { null }

internal fun JsonObject.ownEntry() =
    !batchPresent("deletedAt") && value("subjectType", SubjectType.Plant) == SubjectType.Propagation

internal fun JsonObject.text(key: String) = webField(key).string?.trim()?.ifEmpty { null }
internal fun JsonObject.id(key: String) = guid(text(key))
internal fun JsonObject.int(key: String) = (webField(key) as? JsonPrimitive)?.intOrNull
private fun JsonObject.flag(key: String) = (webField(key) as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.day(key: String) = text(key)?.let {
    try { LocalDate.parse(it) } catch (_: IllegalArgumentException) { null }
}
internal inline fun <reified T : Enum<T>> JsonObject.value(key: String, default: T): T? =
    webField(key).let { value ->
        if (value == null || value is JsonNull) default
        else (value as? JsonPrimitive)?.let { DotNetEnum.parse(it.content, enumValues<T>().asList(), ignoreCase = true) }
    }
