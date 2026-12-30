package app.stikling.core.propagations

import app.stikling.core.care.SubjectType
import app.stikling.core.PropagationAge
import app.stikling.core.model.*
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.PlantNames
import app.stikling.core.stock.storedDecimal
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
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

enum class Progress { Active, Finished, All }

data class BatchPhoto(val id: String, val takenAt: Instant?, val description: String?)

/** Only the record store holds a complete record. These values are for display. */
class Batch internal constructor(
    val propagation: Propagation,
    fields: JsonObject,
    val photos: List<BatchPhoto>,
    /** What one like it looks like, newest first. They are never photos of this one. */
    val references: List<BatchPhoto>,
    val parent: String?,
    val place: String?,
    val today: LocalDate,
    language: String,
    everydayNames: EverydayNameBook? = null,
    internal val experimentPlaceId: String? = null,
) {
    val id = propagation.id
    val displayName = propagation.displayName(language)
    val botanical = propagation.copy(nickname = null).displayName(language)
        .takeIf { listOf(propagation.genus, propagation.species, propagation.cultivar, propagation.nameNote).any { !it.isNullOrBlank() } }
    val everyday = with(propagation) {
        everydayNames?.of(genus, PlantNames.speciesToLookUp(species, nameQualifier?.name), cultivar)
    }
    val parentId = fields.id("parentPlantId")
    val number = fields.text("collectionNumber")?.let(::normalize)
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
    val cover = photos.find { it.id == fields.id("coverPhotoId") } ?: photos.firstOrNull()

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

class PropagationList internal constructor(batches: List<Batch>, language: String) {
    internal val all = batches.sortedWith(compareBy<Batch> { !it.propagation.isActive }
        .thenBy { if (it.propagation.isActive) it.started else null }
        .thenByDescending { if (it.propagation.isActive) null else it.propagation.updatedAt.epochSeconds }
        .thenBy { it.displayName.sortName(language) })
    private val active = all.filter { it.propagation.isActive }.sortedBy { it.stage?.ordinal ?: Int.MAX_VALUE }
    private val finished = all.filterNot { it.propagation.isActive }
    val isEmpty get() = all.isEmpty()

    // RootingPace.For compares the whole collection, not the current group, search, or tab.
    private val usualRootingDays = all.filter { it.daysToRoot != null }
        .groupBy { it.propagation.type to it.propagation.medium }.filterValues { it.size >= 3 }
        .mapValues { (_, rows) -> kotlin.math.floor(rows.sumOf { it.daysToRoot!!.toLong() }.toDouble() / rows.size + 0.5).toInt() }

    fun slowerThanUsual(row: Batch): Boolean = row.rooted == null && row.propagation.dormantSince == null &&
        (row.stage == PropagationStage.Started || row.stage == PropagationStage.Rooting) &&
        usualRootingDays[row.propagation.type to row.propagation.medium]?.let { usual -> (row.days ?: 0) > usual } == true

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

    suspend fun load(today: LocalDate, language: String, everyday: EverydayNameBook? = null): PropagationList {
        val reader = RecordReader(zone)
        val batches = store.select(space, RecordKinds.propagations.name) { raw ->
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
        val parents = batches.mapNotNull { it.second.id("parentPlantId") }.distinct()
        val names = if (parents.isEmpty()) emptyMap() else store.findMany(space, RecordKinds.plants.name, parents)
            .mapNotNull { reader.read<Plant>(it.data) }.associate { it.id to it.displayName(language) }
        val places = Places(store.list(space, RecordKinds.places.name).mapNotNull { reader.read<Place>(it.data, true) })
        val photos = store.select(space, RecordKinds.photos.name) { raw ->
            val data = raw.data
            val subject = data.id("subjectId") ?: return@select null
            if (subject !in ids || !data.ownEntry()) return@select null
            (subject to data.flag("isReference")) to BatchPhoto(raw.key.id, timestamp(data.text("takenAt"), zone), data.text("description"))
        }.groupBy({ it.first }, { it.second })
        return PropagationList(batches.map { (p, fields) ->
            Batch(p, fields, photos[p.id to false].orEmpty().sortedByDescending { it.takenAt },
                photos[p.id to true].orEmpty().sortedByDescending { it.takenAt },
                names[fields.id("parentPlantId")], places.nameOf(p.placeId), today, language, everyday, places.find(p.placeId)?.id)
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
