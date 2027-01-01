package app.stikling.core.shelves

import app.stikling.core.PropagationAge
import app.stikling.core.care.SubjectType
import app.stikling.core.lights.RoomScreenEdits
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.rooms.Room
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.today.Places
import app.stikling.core.today.WriteContext
import app.stikling.core.today.day
import app.stikling.core.today.TodayStrings
import app.stikling.core.propagations.sourceNameForSplit
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** Only metadata is read. A missing image is not a missing shelf photo. */
data class ShelfPicture(val id: String, val placeId: String, val takenAt: Instant, val day: LocalDate,
    val width: Int, val height: Int, val description: String?, internal val acceptsNewMarks: Boolean = true) {
    val aspect get() = if (width > 0 && height > 0) width.toDouble() / height else 4.0 / 3.0
}

data class ShelfSubject(val kind: SubjectType, val id: String, val name: String, val placeId: String?,
    val active: Boolean, val coverId: String?, val plantStatus: String?, val batchStage: String?,
    val batchType: String?, val startedOn: LocalDate?, val livesElsewhere: Boolean, val livesWith: String?,
    val pottedWithPlantId: String?, internal val searchFields: List<String>, internal val acceptsNewMarks: Boolean = true) {
    fun ageOn(today: LocalDate): Int? =
        startedOn?.takeIf { active && kind == SubjectType.Propagation }?.let { PropagationAge(it).daysSinceStart(today) }
}
data class ShelfDot(val id: String, val subject: ShelfSubject, val point: ShelfPoint) {
    val faded get() = !subject.active
}
data class ShelfPhotoTile(val photo: ShelfPicture, val marks: Int)
data class ShelfPhotoGroup(val placeId: String?, val name: String?, val tiles: List<ShelfPhotoTile>)
data class ShelfPhotoList(val groups: List<ShelfPhotoGroup>, val rooms: List<Room>, val preset: String?,
    val filtered: Boolean, val mayEdit: Boolean)
data class ShelfPicks(val items: List<ShelfSubject>, val total: Int) {
    val hasMore get() = total > items.size
}
sealed interface ShelfBack {
    data object List : ShelfBack
    data class Room(val id: String, val name: String?) : ShelfBack
    data class Subject(val item: ShelfSubject) : ShelfBack
}
data class ShelfDetail(val photo: ShelfPicture, val placeId: String?, val placeName: String?,
    val dots: List<ShelfDot>, val listed: List<ShelfDot>, val openMarkId: String?, val back: ShelfBack,
    val mayEdit: Boolean, val startMarking: Boolean) {
    val mayMark get() = mayEdit && photo.acceptsNewMarks
}

internal data class ShelfMarkRow(val id: String, val photoId: String, val subjectId: String,
    val type: SubjectType?, val point: ShelfPoint, val createdAt: Instant)

/** All filters, detail links and searches use the same five-store snapshot. Reload it after sync. */
class ShelfPhotoPages internal constructor(private val places: Places, private val rooms: List<Room>,
    private val photos: List<ShelfPicture>, private val subjects: List<ShelfSubject>, marks: List<ShelfMarkRow>,
    private val role: CollectionRole, language: String) {
    private val danish = language.substringBefore('-').equals("da", true)
    private val order = displayNameOrder(danish)
    private val photosById = photos.associateBy { it.id }
    private val bySubject = subjects.associateBy { it.kind to it.id }
    private val visible = marks.sortedWith(compareBy(ShelfMarkRow::createdAt, ShelfMarkRow::id))
        .mapNotNull { m -> bySubject[m.type to m.subjectId]?.let { m.photoId to ShelfDot(m.id, it, m.point) } }
        .groupBy({ it.first }, { it.second })
    private val mayEdit = role == CollectionRole.Editor

    private val groups = photos.groupBy { places.find(it.placeId)?.id }.map { (id, items) ->
        ShelfPhotoGroup(id, places.nameOf(id), items.sortedWith(compareByDescending<ShelfPicture> { it.takenAt }
            .thenByDescending { it.id }).map { ShelfPhotoTile(it, visible[it.id].orEmpty().size) })
    }.sortedWith(compareBy<ShelfPhotoGroup> { it.placeId == null }
        .thenBy(nullsFirst(order)) { it.name }.thenBy { it.placeId })

    /** The current label of a place picked by id, following a merge. */
    fun placeName(id: String?) = places.nameOf(guid(id))

    /** A room includes its spots. The unfiltered list alone includes photos whose place has gone. */
    fun list(placeFilter: String? = null): ShelfPhotoList {
        val scope = placeFilter?.let { requireNotNull(guid(it)) }
        return ShelfPhotoList(if (scope == null) groups else groups.filter { places.isIn(it.placeId, scope) },
            rooms, places.nameOf(scope), scope != null, mayEdit)
    }

    /** The marked subject wins over a room backlink. A direct marking link never grants a write. */
    fun detail(photoId: String, markSubject: String? = null, fromRoom: Boolean = false, marking: Boolean = false,
               markType: SubjectType? = null): ShelfDetail? {
        val photo = photosById[guid(photoId)] ?: return null
        val place = places.find(photo.placeId)
        val name = places.nameOf(photo.placeId)
        val dots = visible[photo.id].orEmpty()
        val wanted = guid(markSubject)
        val opened = dots.firstOrNull { it.subject.id == wanted && (markType == null || it.subject.kind == markType) }
        val listed = dots.distinctBy { it.subject.id }.sortedWith(compareBy(order) { it.subject.name })
        val back = opened?.let { ShelfBack.Subject(it.subject) }
            ?: if (fromRoom && place != null) ShelfBack.Room(place.id, name) else ShelfBack.List
        return ShelfDetail(photo, place?.id, name, dots, listed, opened?.id, back, mayEdit, mayEdit && marking && photo.acceptsNewMarks)
    }

    /** Every word must occur. The total is measured before the page takes the first sixty. */
    fun picks(photoId: String, search: String? = null): ShelfPicks {
        if (!mayEdit) return ShelfPicks(emptyList(), 0)
        val photo = photosById[guid(photoId)]?.takeIf { it.acceptsNewMarks } ?: return ShelfPicks(emptyList(), 0)
        val placeId = places.find(photo.placeId)?.id
        val previous = if (placeId == null) null else photos.asSequence()
            .filter { it.takenAt < photo.takenAt && places.find(it.placeId)?.id == placeId }.maxByOrNull { it.takenAt }
        val last = visible[previous?.id].orEmpty().mapTo(mutableSetOf()) { it.subject.id }
        val already = visible[photo.id].orEmpty().mapTo(mutableSetOf()) { it.subject.id }
        val words = search.orEmpty().split(' ').map(DotNetText::trim).filter(String::isNotEmpty)
        val choices = subjects.filter { s -> s.active && s.acceptsNewMarks && s.id !in already &&
            words.all { word -> s.searchFields.any { shelfContains(it, word, order, danish) } }
        }.sortedWith(compareBy<ShelfSubject> { when {
            places.isIn(it.placeId, placeId) -> 0
            it.id in last -> 1
            else -> 2
        } }.thenBy(order) { it.name }.thenBy { it.id })
        return ShelfPicks(choices.take(60), choices.size)
    }
}

class ShelfPhotoPageLoader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone) {
    suspend fun load(role: CollectionRole, language: String): ShelfPhotoPages {
        require(space.owner == RecordOwner.Collection)
        return build(space, zone, role, language, store.list(space,"photos"), store.list(space,"photoMarks"),
            store.list(space,"plants"), store.list(space,"propagations"), store.list(space,"places"))
    }

    companion object {
        fun build(space: RecordSpace, zone: TimeZone, role: CollectionRole, language: String, photos: List<RawRecord>,
            marks: List<RawRecord>, plants: List<RawRecord>, cuttings: List<RawRecord>, rooms: List<RawRecord>): ShelfPhotoPages {
            require(space.owner == RecordOwner.Collection)
            val read = WriteContext(space, MIN_INSTANT, zone, null) { error("Reading does not make ids.") }
            val reader = RecordReader(zone)
            fun scope(rows: List<RawRecord>, kind: String) = rows.scoped(read, kind).also {
                require(it.all { r -> r.data.idAt("id") == r.key.id }) { "The stored id does not match the row." }
            }
            val places = RoomScreenEdits.places(scope(rooms,"places"),read)
            val hidden = mutableSetOf<String>()
            val pictures = scope(photos,"photos").mapNotNull { row ->
                val f = row.data
                if (!row.live(read)) { hidden += row.key.id; return@mapNotNull null }
                val type = f.subjectType()
                f.checkShelfPhoto(read)
                if (f.bool("isReference") == true && type in listOf(SubjectType.Plant, SubjectType.Propagation)) hidden += row.key.id
                if (type != SubjectType.Place) return@mapNotNull null
                row.shelfPicture(read)
            }
            val plantModels = mutableListOf<Plant>()
            val batchModels = mutableListOf<Propagation>()
            fun subjects(rows: List<RawRecord>, kind: SubjectType) = rows.mapNotNull { row ->
                val f = row.data
                if (!row.live(read)) return@mapNotNull null
                f.withShelfMediumCode().checkShelfSubject(kind, read)
                val names = listOf("nickname","genus","species","cultivar","nameNote").associateWith { f.text(it) }
                val qualifier = f.optionalChoice("nameQualifier", NameQualifier.entries)
                val place = f.idAt("placeId")
                val cover = f.idAt("coverPhotoId")?.takeUnless(hidden::contains)
                val status = if (kind == SubjectType.Plant) f.strict("status", PlantStatus.entries, PlantStatus.Active) else null
                val stage = if (kind == SubjectType.Propagation) f.strict("stage", PropagationStage.entries, PropagationStage.Started) else null
                val type = if (kind == SubjectType.Propagation) f.strict("type", PropagationType.entries, PropagationType.Cutting) else null
                val data = buildJsonObject {
                    put("id",row.key.id)
                    for ((key, text) in names) text?.let { put(key, DotNetText.trim(it)) }
                    qualifier?.let { put("nameQualifier", it.name) }
                    place?.let { put("placeId",it) }
                    if (kind == SubjectType.Plant) {
                        put("status", (status ?: PlantStatus.Died).name)
                        f.bool("livesElsewhere")?.let { put("livesElsewhere",it) }
                        f.idAt("pottedWithPlantId")?.let { put("pottedWithPlantId",it) }
                    } else {
                        put("stage",(stage ?: PropagationStage.Started).name)
                        put("type",(type ?: PropagationType.Other).name)
                        f.webField("startedOn")?.let { put("startedOn",it) }
                    }
                }
                val s: Subject = if (kind == SubjectType.Plant) requireNotNull(reader.decode<Plant>(data)).also(plantModels::add)
                    else requireNotNull(reader.decode<Propagation>(data)).also(batchModels::add)
                val active = if (s is Plant) s.inCollection else (s as Propagation).isActive
                // The shared history formatter also preserves the web's invariant spelling of dotted I.
                val botanical = if (hasBotanical(s))
                    sourceNameForSplit(JsonObject(data - "nickname"),language) else null
                val nickname = s.nickname?.ifEmpty { null }
                val display = nickname ?: botanical ?: TodayStrings.format(language, when {
                    s is Plant && qualifier == NameQualifier.Unknown -> "Plants.NameUnknown"
                    s is Plant -> "NameNone"
                    qualifier == NameQualifier.Unknown -> "Propagations.NameUnknown"
                    else -> "UnnamedPropagation"
                })
                val name = if (s !is Propagation || nickname != null) display else if (botanical == null)
                    TodayStrings.format(language,"ListUnnamed${s.type}")
                else TodayStrings.format(language,"ListOf${s.type}",botanical)
                val fields = names.values.filterNotNull() + listOfNotNull(botanical, display, name,
                    if (s is Plant) f.text("collectionNumber") else null)
                ShelfSubject(kind, row.key.id, name, place, active, cover,
                    if (s is Plant) status?.name ?: f.webField("status")?.jsonPrimitive?.content else null,
                    if (s is Propagation) stage?.name ?: f.webField("stage")?.jsonPrimitive?.content else null,
                    if (s is Propagation) type?.name ?: f.webField("type")?.jsonPrimitive?.content else null,
                    (s as? Propagation)?.startedOn, (s as? Plant)?.livesElsewhere == true,
                    if (s is Plant) f.text("livesWith")?.let(DotNetText::trim)?.ifEmpty { null } else null,
                    (s as? Plant)?.pottedWithPlantId, fields,row.isLiveForLinks())
            }
            val subjects = subjects(scope(plants,"plants"),SubjectType.Plant) + subjects(scope(cuttings,"propagations"),SubjectType.Propagation)
            val dots = scope(marks,"photoMarks").mapNotNull { row ->
                if (!row.live(read)) return@mapNotNull null
                row.shelfMark(read)
            }
            val ordered = displayNameOrder(language.substringBefore('-').equals("da",true))
            val choices = Room.list(places, plantModels, batchModels, language).map { r ->
                r.copy(spots = r.spots.sortedWith(compareBy<app.stikling.core.rooms.RoomSpot,String>(ordered) { it.name }
                    .thenBy { places.find(it.id)?.createdAt }.thenBy { it.id }))
            }.sortedWith(compareBy<Room,String>(ordered) { it.name }.thenBy { places.find(it.id)?.createdAt }.thenBy { it.id })
            return ShelfPhotoPages(places, choices, pictures, subjects, dots, role, language)
        }

        /** Evaluate the same activity rules as the picker on the one subject read again at commit.
         * A future numeric status is gone; a future stage is not Done or Failed, as in the list. */
        internal fun mayPick(row: RawRecord, kind: SubjectType): Boolean = with(row.data) {
            when (kind) {
                SubjectType.Plant -> Plant(id=row.key.id, status=strict("status",PlantStatus.entries,PlantStatus.Active) ?: PlantStatus.Died,
                    pottedWithPlantId=idAt("pottedWithPlantId"), livesElsewhere=bool("livesElsewhere") == true).inCollection
                SubjectType.Propagation -> Propagation(id=row.key.id,
                    stage=strict("stage",PropagationStage.entries,PropagationStage.Started) ?: PropagationStage.Started).isActive
                else -> false
            }
        }

        private fun hasBotanical(s: Subject) = !s.genus.isNullOrEmpty() ||
            (!s.species.isNullOrEmpty() && s.nameQualifier !in listOf(NameQualifier.Sp, NameQualifier.Unknown)) ||
            !s.cultivar?.trim(' ', '\'', '"').isNullOrEmpty() || !s.nameNote.isNullOrEmpty()

        private fun <T : Enum<T>> JsonObject.strict(name: String, entries: List<T>, default: T): T? {
            val value = webField(name) ?: return default
            require(value is JsonPrimitive && value != JsonNull)
            val parsed = DotNetEnum.parse(value.content, entries, true)
            require(parsed != null || Regex("[+-]?[0-9]+").matches(DotNetText.trim(value.content)) &&
                DotNetText.trim(value.content).toIntOrNull() != null) { "Unreadable $name." }
            return parsed
        }
    }
}

internal fun RawRecord.shelfPicture(ctx: WriteContext): ShelfPicture {
    val at = data.instant("takenAt", ctx)
    return ShelfPicture(key.id, data.requiredGuid("subjectId") ?: EMPTY_ID, at, at.day(ctx.zone),
        data.numberInt("width"), data.numberInt("height"), data.text("description"), isLiveForLinks())
}

internal fun RawRecord.shelfMark(ctx: WriteContext): ShelfMarkRow {
    data.checkPosition()
    return ShelfMarkRow(key.id, data.requiredGuid("photoId") ?: EMPTY_ID, data.requiredGuid("subjectId") ?: EMPTY_ID,
        data.subjectType(), ShelfPoint(data.position("x"), data.position("y")), data.instant("createdAt", ctx))
}

private fun JsonObject.numberInt(name: String) = webField(name)?.jsonPrimitive?.content?.toInt() ?: 0
private fun JsonObject.position(name: String): Double {
    val value = webField(name)?.jsonPrimitive?.content?.toDouble() ?: return 0.0
    // Old or hand-imported coordinates must not produce an invalid native layout. Do not edit the row.
    return if (value.isFinite()) value.coerceIn(0.0,1.0) else .5
}
