package app.stikling.core.photos

import app.stikling.core.care.SubjectType
import app.stikling.core.plantform.formEpoch
import app.stikling.core.plantform.formStamp
import app.stikling.core.plantform.formUpdated
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.hasValue
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.PlantLogPhoto
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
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
 * The records the web saves for photos added to a plant or a propagation: `PhotoService.RecordAsync`,
 * `TimelineService.AddPhotosAsync` and the cover. The first photo of something becomes its cover, which only an editor
 * can change. A helper's photos go on notes, since that is the only history entry a helper can send.
 */
class PhotoWrites(private val context: WriteContext, private val role: CollectionRole) {
    init { require(context.space.owner == RecordOwner.Collection) }

    /** [subject] is the plant or propagation as it is stored now. A [day] picked by hand dates all the photos. */
    fun add(subject: RawRecord, photos: List<StoredPhoto>, note: String? = null, day: LocalDate? = null): List<RecordWrite> {
        require(subject.key.space == context.space)
        val type = when (subject.key.kind) {
            RecordKinds.plants.name -> SubjectType.Plant
            RecordKinds.propagations.name -> SubjectType.Propagation
            else -> throw IllegalArgumentException("Photos are added to a plant or a propagation.")
        }
        val data = subject.data
        require(!data.hasValue("deletedAt")) { "The plant or propagation is deleted." }
        require(day == null || day <= context.now.toLocalDateTime(context.zone).date) { "A photo can't be from a day to come." }
        val person = context.createdBy?.let { requireNotNull(guid(it)) }
        val mine = buildJsonObject { put("createdBy", person) }
        require(HelperSync.maySend(RecordKinds.photos.name, mine.toString(), person.orEmpty(), role)) { "This role can't add photos." }
        if (photos.isEmpty()) return emptyList()

        val dated = photos.map { photo ->
            PlantLogPhoto(photo.id, if (day == null) photo.taken(context.now, context.zone).first
                                    else PhotoDates.momentOn(day, context.now, context.zone))
        }
        val stamp = formStamp(context.now)
        val records = photos.zip(dated) { photo, entry ->
            val body = buildJsonObject {
                put("createdBy", person)
                put("subjectType", type.name)
                put("subjectId", subject.key.id)
                put("takenAt", formStamp(entry.takenAt.instant, entry.takenAt.offset))
                put("width", photo.width)
                put("height", photo.height)
                put("frame", JsonNull)
                put("description", JsonNull)
                put("receivedHistoryId", JsonNull)
                put("isReference", false)
                put("hiddenFromPublicPage", false)
                put("id", requireNotNull(guid(photo.id)))
                put("createdAt", stamp)
                put("updatedAt", stamp)
                put("deletedAt", JsonNull)
            }
            RecordWrite.New(RawRecord.read(context.space, RecordKinds.photos.name, body.toString()))
        }
        val entries = PlantLogWrites(context, role).addPhotos(subject.key.id, dated, note, subjectType = type)
        val cover = if (role != CollectionRole.Editor || data.hasValue("coverPhotoId")) null else {
            // The newest, since it shows the plant as it is now
            val edits = mutableListOf(
                set("coverPhotoId", JsonPrimitive(guid(dated.maxBy { it.takenAt.instant }.id))),
                set("updatedAt", JsonPrimitive(formUpdated(data["updatedAt"].string, context))),
            )
            val created = timestamp(data["createdAt"].string, context.zone)
            if (created == null || created == formEpoch) edits += set("createdAt", JsonPrimitive(stamp))
            RecordWrite.Edit(subject.key, edits)
        }
        return records + entries + listOfNotNull(cover)
    }

    private fun set(name: String, value: JsonElement) = JsonEdit.Set(listOf(JsonStep.Field(name)), value)
}
