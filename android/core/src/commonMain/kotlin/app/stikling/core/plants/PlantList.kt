package app.stikling.core.plants

import app.stikling.core.photos.Crop
import app.stikling.core.photos.photoCrop
import app.stikling.core.plantform.PlantOriginName
import app.stikling.core.plantform.SpareName
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.webField
import app.stikling.core.model.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.select
import app.stikling.core.sync.*
import app.stikling.core.today.Places
import app.stikling.core.today.displayName
import app.stikling.core.today.sortName
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

enum class PlantGroup { Active, Gone, All }

@Serializable
data class PlantQuery(
    val status: PlantGroup = PlantGroup.Active,
    val search: String? = null,
    val room: String? = null,
    val dormant: Boolean = false,
    val quarantine: Boolean = false,
    val problem: Boolean = false,
    val goneAs: PlantStatus? = null,
)

data class PlantPicture(val id: String, val takenAt: Instant?, val description: String?, val crop: Crop? = null)

class PlantRow internal constructor(
    val plant: Plant,
    val room: Place?,
    val location: String?,
    val favourite: Boolean,
    val problem: Boolean,
    val number: String?,
    val notes: String?,
    val source: String?,
    val acquired: String?,
    val origin: String?,
    val medium: GrowingMedium?,
    val status: PlantStatus?,
    val pictures: List<PlantPicture>,
    val cover: PlantPicture?,
    /** Whose it is, when it lives elsewhere and the person has said so. */
    val livesWith: String?,
    /** What a plant like it looks like, newest first. They are never photos of this one. */
    val references: List<PlantPicture>,
    /** What the plant is offered for, as stored: "CuttingsToSpare" or "UpForSwap". Null when not offered. */
    val spare: String? = null,
) {
    // Don't infer that a plant with an unfamiliar status has left the collection.
    val active = status != null && plant.inCollection
    private val code = number?.normalizedCode()
    private val words = with(plant) {
        // A display fallback such as "Unnamed plant" isn't part of a botanical name.
        val botanical = if (genus != null || cultivar != null || nameNote != null ||
            (species != null && nameQualifier != NameQualifier.Unknown && nameQualifier != NameQualifier.Sp)
        ) copy(nickname = null).displayName("en") else null
        listOfNotNull(nickname, genus, species, cultivar, nameNote, botanical)
            .plus(tags).joinToString(" ").searchText()
    }

    internal fun matches(word: String): Boolean {
        if (word in words) return true
        val prefix = word.normalizedCode()
        return prefix.isNotEmpty() && prefix.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } &&
            code?.startsWith(prefix) == true
    }
}

private fun String.normalizedCode() = trim().removePrefix("#").trim().lowercase()

class PlantList internal constructor(val rows: List<PlantRow>, language: String) {
    val rooms = rows.mapNotNull { it.room }.distinctBy { it.id }.sortedBy { it.name.sortName(language) }

    fun filter(query: PlantQuery): List<PlantRow> {
        val words = query.search.orEmpty().searchText().split(' ').filter { it.isNotBlank() }
        return rows.filter { row ->
            val statusMatches = when (query.status) {
                PlantGroup.Active -> row.active
                PlantGroup.Gone -> row.status != null && !row.active &&
                    (query.goneAs == null || query.goneAs == row.status)
                PlantGroup.All -> true
            }
            statusMatches && (query.room == null || query.room == row.room?.id) &&
                (!query.dormant || row.plant.dormantSince != null) &&
                (!query.quarantine || row.plant.quarantinedSince != null) &&
                (!query.problem || row.problem) && words.all(row::matches)
        }
    }
}

/** Read the four lists once. The longer timeline and care logs wait until a plant page opens. */
class PlantReader(internal val store: RecordStore, internal val space: RecordSpace, internal val zone: TimeZone) {
    init { require(space.owner == RecordOwner.Collection) }

    internal suspend fun <T : Any> live(kind: RecordKind, read: (String, JsonObject) -> T?): List<T> =
        store.select(space, kind.name) { record ->
            val data = record.data
            if (data.isDeleted()) null else read(record.key.id, data)
        }

    private suspend fun places(): Places {
        val reader = RecordReader(zone)
        return Places(store.list(space, RecordKinds.places.name).mapNotNull {
            try {
                reader.decode<Place>(it.data, keepMerges = true)
            } catch (_: IllegalArgumentException) {
                null
            }
        })
    }

    suspend fun load(language: String): PlantList = PlantList(
        rows(language) { !it.isDeleted() && !it.flag("livesElsewhere") }, language,
    )

    /** The plants the search counts under [tag], for the tag's page, in the list's order. */
    suspend fun loadTagged(tag: String, language: String): List<PlantRow> =
        rows(language) { data -> countedTags(data).any { it.equals(tag, ignoreCase = true) } }

    /** The plants Your collection counts under [genus], or the ones without a genus when it is null. */
    suspend fun loadGenus(genus: String?, language: String): List<PlantRow> =
        counted(language) { row -> row.plant.genus?.let(DotNetText::ignoreCaseKey) == genus?.let(DotNetText::ignoreCaseKey) }

    /** The plants Your collection counts in one room, also the ones on a shelf in it. */
    suspend fun loadRoom(id: String, language: String): List<PlantRow> = counted(language) { it.room?.id == id }

    private suspend fun counted(language: String, keep: (PlantRow) -> Boolean) =
        rows(language) { !it.isDeleted() && !it.flag("livesElsewhere") }.filter { it.active && keep(it) }

    private suspend fun rows(language: String, keep: (JsonObject) -> Boolean): List<PlantRow> {
        val places = places()
        val problems = live(RecordKinds.problems) { _, data -> data.openProblemPlant() }.toSet()
        val photos = live(RecordKinds.photos) { id, data ->
            val owner = data.plantId() ?: return@live null
            (owner to data.flag("isReference")) to PlantPicture(id, timestamp(data.text("takenAt"), zone), data.text("description"), data.photoCrop())
        }.groupBy({ it.first }, { it.second })
        val rows = store.select(space, RecordKinds.plants.name) { record ->
            val id = record.key.id
            if (keep(record.data)) {
                row(id, record.data, places, id in problems, photos[id to false].orEmpty(), photos[id to true].orEmpty())
            } else {
                null
            }
        }
        return rows.sortedWith(compareBy({ !it.favourite }, { it.plant.sortName(language) }))
    }

    /** Load one plant by id, including one that lives elsewhere, which the list leaves out. */
    suspend fun loadOne(id: String): PlantRow? {
        val target = guid(id) ?: return null
        val record = store.list(space, RecordKinds.plants.name).firstOrNull { it.key.id == target } ?: return null
        val data = record.data
        if (data.isDeleted()) return null
        val places = places()
        val hasProblem = live(RecordKinds.problems) { _, item ->
            item.openProblemPlant()?.takeIf { it == target }
        }.isNotEmpty()
        val pictures = live(RecordKinds.photos) { photoId, item ->
            if (item.plantId() != target) return@live null
            item.flag("isReference") to PlantPicture(photoId, timestamp(item.text("takenAt"), zone), item.text("description"), item.photoCrop())
        }.groupBy({ it.first }, { it.second })
        return row(target, data, places, hasProblem, pictures[false].orEmpty(), pictures[true].orEmpty())
    }

    private fun row(
        id: String, data: JsonObject, places: Places, problem: Boolean, photos: List<PlantPicture>,
        references: List<PlantPicture>,
    ): PlantRow {
        val status = data.enumOrDefault("status", PlantStatus.Active)
        val plant = Plant(
            id, nickname = data.text("nickname"), genus = data.text("genus"), species = data.text("species"),
            cultivar = data.text("cultivar"), nameNote = data.text("nameNote"),
            nameQualifier = NameQualifier.entries.firstOrNull { it.name.equals(data.text("nameQualifier"), true) },
            placeId = guid(data.text("placeId")), status = status ?: PlantStatus.Active,
            pottedWithPlantId = guid(data.text("pottedWithPlantId")),
            livesElsewhere = data.flag("livesElsewhere"),
            tags = (data.webField("tags") as? JsonArray)?.mapNotNull { it.string }.orEmpty(),
            dormantSince = data.day("dormantSince"), quarantinedSince = data.day("quarantinedSince"),
        )
        val pictures = photos.sortedByDescending { it.takenAt }
        val chosen = guid(data.text("coverPhotoId"))
        return PlantRow(
            plant, places.roomOf(plant.placeId), places.nameOf(plant.placeId), data.flag("favourite"),
            problem, data.text("collectionNumber"), data.text("notes"), data.text("source"),
            data.text("acquiredOn"), data.enumOrDefault("origin", PlantOriginName.Purchased)?.name, data.enumOrDefault("medium", GrowingMedium.Soil),
            status, pictures, pictures.firstOrNull { it.id == chosen } ?: pictures.firstOrNull(),
            data.text("livesWith"), references.sortedByDescending { it.takenAt },
            data.webChoice("spare", SpareName.entries)?.name,
        )
    }
}

// Read as the problem pages read it, so a problem closed or removed there is gone here too
private fun JsonObject.openProblemPlant() = asRead<Problem>(this).let { fields ->
    fields.plantId()?.takeUnless { fields.hasValue("deletedAt") || fields.hasValue("closedOn") }
}

internal fun JsonObject.isDeleted() = webField("deletedAt")?.let { it !== JsonNull } == true
internal fun JsonObject.text(name: String) = webField(name).string?.trim()?.ifEmpty { null }
internal fun JsonObject.plantId() = guid(text("subjectId"))?.takeIf {
    enumOrDefault("subjectType", SubjectType.Plant) == SubjectType.Plant
}
internal fun JsonObject.day(name: String) = text(name)?.let {
    try { LocalDate.parse(it) } catch (_: IllegalArgumentException) { null }
}
private fun JsonObject.flag(name: String) = (webField(name) as? JsonPrimitive)?.booleanOrNull == true
private inline fun <reified T : Enum<T>> JsonObject.enumOrDefault(name: String, default: T): T? {
    val value = webField(name) ?: return default
    return (value as? JsonPrimitive)?.contentOrNull?.let { DotNetEnum.parse(it, enumValues<T>().asList(), ignoreCase = true) }
}
