package app.stikling.core.photos

import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.edit
import app.stikling.core.storage.webField
import app.stikling.core.plantform.formStamp
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.hasValue
import app.stikling.core.today.PlantLogPhoto
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** An image already stored under [id], with what the file said about when it was taken. */
data class StoredPhoto(
    val id: String, val width: Int, val height: Int,
    val cameraDate: String?, val fileName: String?, val fileDate: Instant,
) {
    fun taken(now: Instant, zone: TimeZone) = PhotoDates.pick(cameraDate, fileName, fileDate, now, zone)
}

/**
 * The records the web saves for photos added to a plant, a propagation or a wish: `PhotoService.RecordAsync`,
 * `TimelineService.AddPhotosAsync` and the cover. The first photo of a plant or propagation becomes its cover, which
 * only an editor can change. A helper's photos go on notes, since that is the only history entry a helper can send.
 * Pots and wishes get only the photo records, as `PhotoService.RecordSavedAsync` writes them: no history entry and no cover.
 * One that comes after its wish was marked as got goes to what the wish became, as `WishService.MarkGotAsync` moves them.
 */
class PhotoWrites(private val context: WriteContext, private val role: CollectionRole) {
    init { require(context.space.owner == RecordOwner.Collection) }

    /** A queued picture must not bring its old owner back after sync deletes it while the picker or camera is open. */
    fun fromInbox(
        subject: RawRecord, photos: List<StoredPhoto>, note: String? = null, day: LocalDate? = null, became: RawRecord? = null,
    ): List<RecordWrite>? {
        if (!subject.isLiveForLinks() || became?.isLiveForLinks() == false) return null
        return add(subject, photos, note, day, became)
    }

    /**
     * [subject] is the plant, propagation or wish as it is stored now. A [day] picked by hand dates all the photos. With
     * [became], the plant or propagation a got wish turned into, the wish's photos are its reference photos.
     */
    fun add(
        subject: RawRecord, photos: List<StoredPhoto>, note: String? = null, day: LocalDate? = null, became: RawRecord? = null,
    ): List<RecordWrite> {
        require(subject.key.space == context.space)
        val type = when (subject.key.kind) {
            RecordKinds.plants.name -> SubjectType.Plant
            RecordKinds.propagations.name -> SubjectType.Propagation
            RecordKinds.wishes.name -> SubjectType.Wish
            RecordKinds.pots.name -> SubjectType.Pot.also { require(role == CollectionRole.Editor) }
            else -> throw IllegalArgumentException("Photos are added to a plant, propagation, pot or wish.")
        }
        val data = subject.data
        require(data.webField("deletedAt").let { it == null || it == JsonNull }) { "The subject is deleted." }
        require(day == null || day <= context.now.toLocalDateTime(context.zone).date) { "A photo can't be from a day to come." }
        val owner = became ?: subject
        val ownerType = if (became == null) type else {
            require(type == SubjectType.Wish && became.key.space == context.space &&
                became.data.webField("deletedAt").let { it == null || it == JsonNull })
            when (became.key.kind) {
                RecordKinds.plants.name -> SubjectType.Plant
                RecordKinds.propagations.name -> SubjectType.Propagation
                else -> throw IllegalArgumentException("A wish becomes a plant or a propagation.")
            }
        }
        val person = context.createdBy?.let { requireNotNull(guid(it)) }
        val mine = buildJsonObject { put("createdBy", person) }
        require(HelperSync.maySend(RecordKinds.photos.name, mine.toString(), person.orEmpty(), role)) { "This role can't add photos." }
        if (photos.isEmpty()) return emptyList()

        val dated = dated(photos, day)
        val records = records(owner.key.id, ownerType, photos, dated, isReference = became != null)
        // A wish gets only the photo records, as Photos.RecordSavedAsync does on the web
        if (type == SubjectType.Wish || type == SubjectType.Pot) return records
        val entries = PlantLogWrites(context, role).addPhotos(subject.key.id, dated, note, subjectType = type)
        return records + entries + listOfNotNull(cover(subject, dated))
    }

    /**
     * Photos on a plant that belong to a history line something else writes, like an update on a problem. They get no
     * history entry of their own. The newest becomes the plant's cover when it has none. Only an editor writes them.
     */
    fun onLine(plant: RawRecord, photos: List<StoredPhoto>): List<RecordWrite> {
        require(plant.key.space == context.space && plant.key.kind == RecordKinds.plants.name)
        require(plant.data.webField("deletedAt").let { it == null || it == JsonNull }) { "The plant is deleted." }
        require(role == CollectionRole.Editor) { "This role can't add photos here." }
        if (photos.isEmpty()) return emptyList()
        val dated = dated(photos, null)
        return records(plant.key.id, SubjectType.Plant, photos, dated, isReference = false) + listOfNotNull(cover(plant, dated))
    }

    private fun dated(photos: List<StoredPhoto>, day: LocalDate?) = photos.map { photo ->
        PlantLogPhoto(photo.id, if (day == null) photo.taken(context.now, context.zone).first
                                else PhotoDates.momentOn(day, context.now, context.zone))
    }

    private fun records(
        ownerId: String, ownerType: SubjectType, photos: List<StoredPhoto>, dated: List<PlantLogPhoto>, isReference: Boolean,
    ): List<RecordWrite> {
        val person = context.createdBy?.let { requireNotNull(guid(it)) }
        val stamp = formStamp(context.now)
        return photos.zip(dated) { photo, entry ->
            val body = buildJsonObject {
                put("createdBy", person)
                put("subjectType", ownerType.name)
                put("subjectId", ownerId)
                put("takenAt", formStamp(entry.takenAt.instant, entry.takenAt.offset))
                put("width", photo.width)
                put("height", photo.height)
                put("frame", JsonNull)
                put("description", JsonNull)
                put("receivedHistoryId", JsonNull)
                put("isReference", isReference)
                put("hiddenFromPublicPage", false)
                put("id", requireNotNull(guid(photo.id)))
                put("createdAt", stamp)
                put("updatedAt", stamp)
                put("deletedAt", JsonNull)
            }
            RecordWrite.New(RawRecord.read(context.space, RecordKinds.photos.name, body.toString()))
        }
    }

    private fun cover(subject: RawRecord, dated: List<PlantLogPhoto>): RecordWrite? {
        val chosen = subject.data.webField("coverPhotoId")
        if (role != CollectionRole.Editor || (chosen != null && chosen != JsonNull)) return null
        // The newest photo shows the plant as it is now.
        return edit(subject, buildJsonObject { put("coverPhotoId", guid(dated.maxBy { it.takenAt.instant }.id)) }, context)
    }
}
