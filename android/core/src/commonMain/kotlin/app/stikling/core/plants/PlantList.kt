package app.stikling.core.plants

import app.stikling.core.plantform.*
import app.stikling.core.flowering.floweringMark
import app.stikling.core.today.FloweringNow
import app.stikling.core.today.Flowerings
import app.stikling.core.fields.FieldValues
import app.stikling.core.fields.OwnFieldsPageLoader
import app.stikling.core.fields.OwnFieldsPageRow
import app.stikling.core.names.ViewFilters
import app.stikling.core.names.ViewLikes
import app.stikling.core.names.ViewStatus
import app.stikling.core.names.cleanTag
import app.stikling.core.tags.TagPageRules
import app.stikling.core.tags.TagPlant
import app.stikling.core.today.GoodMonthKind
import app.stikling.core.photos.Crop
import app.stikling.core.photos.photoCrop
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
import kotlin.time.Clock
import kotlinx.datetime.todayIn
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

typealias PlantGroup = ViewStatus
typealias PlantQuery = ViewFilters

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
    internal val data: JsonObject,
    val light: LightLevel?,
    val raised: String?,
    val water: String?,
    val humidity: String?,
    val season: String?,
    val fields: Map<String, String>,
    /** What the plant is offered for, as stored: "CuttingsToSpare" or "UpForSwap". Null when not offered. */
    val spare: String? = null,
) {
    val leftTo: String? get() = data.text("leftTo")
    val leftFor: String? get() = data.text("leftFor")
    val howMany get() = (data.webField("count") as? JsonPrimitive)?.intOrNull ?: 1

    // Don't infer that a plant with an unfamiliar status has left the collection.
    val active = status != null && plant.inCollection
    // The web's nullable converter accepts enum names and their numbers as strings, not JSON numbers.
    val leftBecause = data.webField("leftBecause").string?.takeIf { status == PlantStatus.Died }
        ?.let { DotNetEnum.parse(it, LeftBecauseName.entries)?.name }
    val causeOfDeath = data.text("causeOfDeath").takeIf { status == PlantStatus.Died }
    private val code = number?.normalizedCode()
    private val words = with(plant) {
        // A display fallback such as "Unnamed plant" isn't part of a botanical name.
        val botanical = if (genus != null || cultivar != null || nameNote != null ||
            (species != null && nameQualifier != NameQualifier.Unknown && nameQualifier != NameQualifier.Sp)
        ) copy(nickname = null).displayName("en") else null
        listOfNotNull(nickname, genus, species, cultivar, nameNote, botanical)
            .plus(tags).joinToString(" ").searchText()
    }

    fun suits(kind: GoodMonthKind, month: Int) = month in plant.goodMonths?.get(kind.name).orEmpty()

    fun likes(need: ViewLikes?) = when (need) {
        null -> true
        ViewLikes.HighHumidity -> humidity == "High"
        ViewLikes.StaysMoist -> water == "EvenlyMoist"
        ViewLikes.DriesOut -> water == "DryOut"
        ViewLikes.RestsInWinter -> season == "Summer"
        ViewLikes.RestsInSummer -> season == "Winter"
        ViewLikes.DarkerThanItLikes -> light != null && plant.likesLight?.let { light < it } == true
    }

    internal fun matches(word: String): Boolean {
        if (word in words) return true
        val prefix = word.normalizedCode()
        return prefix.isNotEmpty() && prefix.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } &&
            code?.startsWith(prefix) == true
    }
}

private fun String.normalizedCode() = trim().removePrefix("#").trim().lowercase()

internal fun String?.sameValue(other: String?) =
    this?.let(DotNetText::ignoreCaseKey) == other?.let(DotNetText::ignoreCaseKey)

private fun Plant.hasEveryTag(picked: List<String?>) = picked.all { tag -> tags.any { TagPageRules.same(it, tag) } }

class PlantList internal constructor(
    val rows: List<PlantRow>, private val language: String, val places: Places,
    private val lit: Set<String>, val fields: List<OwnFieldsPageRow>, internal val parents: Map<String, String?>,
    away: List<PlantRow>, private val flowering: Map<String, FloweringStage> = emptyMap(),
) {
    fun floweringBadge(row: PlantRow): FloweringStage? = if (row.active) flowering[row.plant.id] else null

    val tags = rows.flatMap { it.plant.tags }.mapNotNull(::cleanTag)
        .distinctBy(DotNetText::ignoreCaseKey).sortedBy { it.sortName(language) }
    // A view can name a tag known only from an away plant. It validates the filter, not an ordinary row or bulk choice.
    private val availableTagKeys = away.asSequence().flatMap { it.plant.tags.asSequence() }.mapNotNull(::cleanTag)
        .map(DotNetText::ignoreCaseKey).toSet() + tags.map(DotNetText::ignoreCaseKey)
    private val livingElsewhere = away.filter { it.status == PlantStatus.Active }.map { it.plant }

    /** Read-only profile links like PlantTags.LivingElsewhere on the web. Other filters affect only the main list. */
    fun taggedElsewhere(picked: List<String?>): List<TagPlant> =
        if (picked.isEmpty()) emptyList() else livingElsewhere.asSequence().filter { it.hasEveryTag(picked) }
            .map { TagPlant(it.id, it.displayName(language)) }
            .sortedWith(compareBy(displayNameOrder(language)) { it.name }).toList()

    /** Keep ordinary choices in order, and include every picked tag in the exact spelling used by the filter. */
    fun tagChoices(picked: List<String?>): List<String> {
        if (picked.isEmpty()) return tags
        val selected = picked.filterNotNull().associateBy(DotNetText::ignoreCaseKey)
        return (tags.map { selected[DotNetText.ignoreCaseKey(it)] ?: it } + selected.values).distinct()
    }

    val genera = rows.mapNotNull { it.plant.genus }.distinctBy(DotNetText::ignoreCaseKey).sortedBy { it.sortName(language) }
    val underLight = rows.filter { row ->
        places.find(row.plant.placeId)?.id in lit || row.room?.id in lit
    }.mapTo(mutableSetOf()) { it.plant.id }
    private val searchable = fields.filter { it.kind.name in setOf("Text", "Choice") }.map { it.id }

    // Keep a saved view's alias as written (the selected chip compares the saved filters).
    // Only the place still explicitly requested by a room link survives a missing target.
    fun available(query: PlantQuery, linkedPlace: String? = null): PlantQuery {
        val place = places.find(linkedPlace)
        val room = if (linkedPlace == null) query.room?.takeIf { places.find(it) != null }
            else places.roomOf(linkedPlace)?.id ?: linkedPlace
        // Like PickPlace on the web, keep the exact place when the room picker alone cannot select it.
        val spot = if (linkedPlace == null) query.spot?.takeIf { places.find(it) != null }
            else place?.id?.takeIf { place.roomId != null || rooms.none { it.id == room } }
        return query.copy(
            room = room, spot = spot,
            tags = query.tags.mapNotNull(::cleanTag).filter { DotNetText.ignoreCaseKey(it) in availableTagKeys }
                .distinctBy(DotNetText::ignoreCaseKey),
            genus = genera.find { it.sameValue(query.genus) } ?: query.genus,
            picks = query.picks.filter { pick -> pick.fieldId == null || fields.any { it.id == pick.fieldId } },
        )
    }
    val rooms = rows.mapNotNull { it.room }.distinctBy { it.id }.sortedBy { it.name.sortName(language) }

    fun filter(query: PlantQuery, month: Int = 0, order: PlantOrder? = null): List<PlantRow> {
        val words = if (query.hasSearchText) query.search.orEmpty().searchText().split(' ').filter(String::isNotEmpty) else emptyList()
        return rows.filter { row ->
            val statusMatches = when (query.status) {
                PlantGroup.Active -> row.active
                PlantGroup.Gone -> row.status != null && !row.active &&
                    (query.goneAs == null || query.goneAs == row.status)
                PlantGroup.All -> true
            }
            statusMatches && (query.spot ?: query.room)?.let { places.isIn(row.plant.placeId, it) } != false &&
                (!query.underGrowLight || row.plant.id in underLight) &&
                (query.lightAt == null || row.light == query.lightAt) &&
                (query.goodFor == null || row.suits(query.goodFor, month)) &&
                (if (query.noGenus) row.plant.genus == null else query.genus == null || row.plant.genus.sameValue(query.genus)) &&
                row.likes(query.likes) &&
                row.plant.hasEveryTag(query.tags) &&
                query.picks.all { pick ->
                    val value = if (pick.fieldId == null) row.raised else row.fields[pick.fieldId]
                    if (pick.value == null) value == null
                    else value != null && FieldValues.picks(value).any { it.sameValue(DotNetText.trim(pick.value)) }
                } &&
                (!query.dormant || row.plant.dormantSince != null) &&
                (!query.quarantine || row.plant.quarantinedSince != null) &&
                (!query.problem || row.problem) && words.all { word ->
                    row.matches(word) || order?.everyday(row)?.searchText()?.contains(word) == true || searchable.any { row.fields[it]?.searchText()?.contains(word) == true }
                }
        }
    }
}

/** Read each list once. The longer timeline and care logs wait until a plant page opens. */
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

    suspend fun load(language: String, today: LocalDate = Clock.System.todayIn(zone)): PlantList {
        val places = places()
        val lit = live(RecordKinds.growLights) { _, data -> places.find(guid(data.text("placeId")))?.id }.toSet()
        val fields = store.list(space, RecordKinds.ownFields.name).filterNot { it.data.isDeleted() }
            .mapNotNull { try { OwnFieldsPageLoader.definition(it) } catch (_: IllegalArgumentException) { null } }
            .sortedBy { it.name.sortName(language) }
        val parents = mutableMapOf<String, String?>()
        val (away, visible) = rows(language, places) { data ->
            if (data.isDeleted()) return@rows false
            guid(data.text("id"))?.let { id -> parents[id] = guid(data.text("parentPlantId")) }
            true
        }.partition { it.plant.livesElsewhere }
        val reader = RecordReader(zone)
        val byPlant = store.list(space, RecordKinds.floweringMarks.name).mapNotNull(reader::floweringMark).groupBy { it.plantId }
        val badges = visible.asSequence().filter { it.active }.mapNotNull { row ->
            val id = row.plant.id
            val marks = byPlant[id] ?: return@mapNotNull null
            val now = FloweringNow.of(Flowerings.of(marks, id, today), today)
            now?.takeUnless { it.stale }?.let { id to it.stage }
        }.toMap()
        return PlantList(visible, language, places, lit, fields, parents, away, badges)
    }

    /** Only the card rows the current dictionary entry links to, including its past plants. */
    suspend fun dictionaryCards(ids: Set<String>, language: String): List<PlantRow> =
        rows(language) { !it.isDeleted() && guid(it.text("id")) in ids }

    /** Unlike the list, a plant's family can include plants that live with other people. */
    internal suspend fun profileRows(language: String): List<PlantRow> = rows(language) { !it.isDeleted() }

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

    private suspend fun rows(language: String, directory: Places? = null, keep: (JsonObject) -> Boolean): List<PlantRow> {
        val places = directory ?: places()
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
        val origin = data.enumOrDefault("origin", PlantOriginName.Purchased)?.name
        val raised = when (origin) {
            "GrownFromSeed" -> "Seed"
            "Propagated" -> "Cutting"
            else -> data.choice<RaisedName>("raisedAs")?.name
        }
        val months = data.webField("goodMonths") as? JsonObject
        val plant = Plant(
            id, likesLight = data.choice<LightLevel>("likesLight"),
            goodMonths = months?.let { map -> GoodMonthKind.entries.associate { kind ->
                kind.name to (map[kind.name] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.intOrNull }
            } },
            nickname = data.text("nickname"), genus = data.text("genus"), species = data.text("species"),
            cultivar = data.text("cultivar"), nameNote = data.text("nameNote"),
            nameQualifier = NameQualifier.entries.firstOrNull { it.name.equals(data.text("nameQualifier"), true) },
            placeId = guid(data.text("placeId")), status = status ?: PlantStatus.Active,
            medium = data.enumOrDefault("medium", GrowingMedium.Soil) ?: GrowingMedium.Soil,
            innerPotId = guid(data.text("innerPotId")), outerPotId = guid(data.text("outerPotId")),
            waterInOuterPot = data.flag("waterInOuterPot"),
            lowestTemperature = (data.webField("lowestTemperature") as? JsonPrimitive)?.doubleOrNull,
            pottedWithPlantId = guid(data.text("pottedWithPlantId")),
            livesElsewhere = data.flag("livesElsewhere"),
            tags = data.tagTexts(),
            dormantSince = data.day("dormantSince"), quarantinedSince = data.day("quarantinedSince"),
        )
        val pictures = photos.sortedByDescending { it.takenAt }
        val chosen = guid(data.text("coverPhotoId"))
        return PlantRow(
            plant, places.roomOf(plant.placeId), places.nameOf(plant.placeId), data.flag("favourite"),
            problem, data.text("collectionNumber"), data.text("notes"), data.text("source"),
            data.text("acquiredOn"), origin, data.enumOrDefault("medium", GrowingMedium.Soil),
            status, pictures, pictures.firstOrNull { it.id == chosen } ?: pictures.firstOrNull(),
            data.text("livesWith"), references.sortedByDescending { it.takenAt },
            data, data.choice<LightLevel>("light"), raised, data.choice<WaterNeedName>("likesWater")?.name,
            data.choice<HumidityName>("likesHumidity")?.name, data.choice<SeasonName>("growingSeason")?.name,
            (data.webField("ownFields") as? JsonObject).orEmpty().mapNotNull { (key, value) ->
                val field = guid(key) ?: return@mapNotNull null
                value.string?.trim()?.takeIf { it.isNotEmpty() }?.let { field to it }
            }.toMap(),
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
private fun JsonObject.tagTexts() = (webField("tags") as? JsonArray)?.mapNotNull { it.string }.orEmpty()
private fun JsonObject.flag(name: String) = (webField(name) as? JsonPrimitive)?.booleanOrNull == true
private inline fun <reified T : Enum<T>> JsonObject.enumOrDefault(name: String, default: T): T? {
    val value = webField(name) ?: return default
    return (value as? JsonPrimitive)?.contentOrNull?.let { DotNetEnum.parse(it, enumValues<T>().asList(), ignoreCase = true) }
}


private inline fun <reified T : Enum<T>> JsonObject.choice(key: String) =
    (webField(key) as? JsonPrimitive)?.contentOrNull?.let { DotNetEnum.parse(it, enumValues<T>().asList(), ignoreCase = true) }
