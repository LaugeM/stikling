package app.stikling.core.tidy

import app.stikling.core.tour.ColeusFamily
import app.stikling.core.storage.webField
import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.EMPTY_ID
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.model.Subject
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.displayName
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

enum class RemovedKind { Plant, Propagation, Photo, Note }

/** What a removed photo or note belonged to. [removedAt] identifies the actual removal
 * that the screen offers to undo, not just whether the owner is gone. */
data class RemovedOwner(val id: String, val type: SubjectType, val name: String?, val isRemoved: Boolean,
    val removedAt: Instant? = null)

/**
 * One thing removed in the last 30 days that still has its content. name is a plant's or a
 * propagation's name and text the first line of a note. Both are null where Core would read them
 * from a resource text, so the app can show its own. owner says what a photo or a note belonged to,
 * and photoId is the picture to show beside the item.
 */
data class RemovedItem(
    val kind: RemovedKind,
    val id: String,
    val removedAt: Instant,
    val name: String?,
    val text: String?,
    val photoId: String?,
    val owner: RemovedOwner?,
)

/**
 * stripped counts what was removed in the same time but can't be put back here: the device only has
 * the copy the server keeps of a removal, which has no content, or a photo's images are no longer on
 * the device. A stripped note can't be told from any other stripped entry, so notes aren't in the count.
 */
data class RemovedReport(val items: List<RemovedItem>, val stripped: Int)

/** The writes putting one thing back makes, in the service's order, and the photo ids to queue for upload again. */
data class PutBackResult(val putBack: Boolean, val writes: List<RecordWrite>, val queueUpload: List<String>)

/**
 * What Recently removed lists and what putting a thing back writes, as Stikling.Core.Tidy does.
 * Pure functions over the raw records; the caller reads the store and asks which photo images are
 * on the phone. An edit changes only deletedAt and updatedAt, so fields this version doesn't know
 * stay in the record.
 */
object RecentlyRemoved {
    /** How long a removed thing is listed and its photo images are kept on the device. */
    val window = 30.days

    // The example family's fixed ids, left out of the list as ExampleFamily in Core leaves them out.
    private val examplePlants = ColeusFamily.plants
    private val examplePropagations = ColeusFamily.propagations
    private val examplePhotos = ColeusFamily.photos.map { it.id }.toSet()
    private val exampleEntries = setOf(
        "82d45105-f10e-437d-9bc0-000d99eed95f", "bfb9db5a-3627-44a8-8ce0-3acb63934d9d",
        "2d464788-f76c-4a80-b73b-3947d0d3339d", "917b69e2-0a6e-4063-922c-1e673bf4468c",
        "fe68092a-dd99-4fd6-81d0-835675e545d5", "ea1ee814-27f7-4513-bce6-72679dfddec2",
        "59f52745-2fc5-4429-aa06-281688921a15", "0d73aad4-c1f9-407e-b98f-44192fcbe52a",
        "17635168-99dd-414d-bb7b-cc56edf75e45", "6efde6e3-e041-4272-8ba5-ae5fe59a9935",
        "d109a720-6efc-4c07-b380-64b7d30a7fe1", "5e8ca736-bfb6-4b53-aa77-7c110684baea",
        "a124e968-365e-4e27-9e62-ada00a36cec3",
    )

    /** Whether a removal at this moment is still within the window, inclusive. */
    fun isRecent(removedAt: Instant, now: Instant): Boolean = removedAt >= now - window

    /**
     * RemovedRules.Build: what was removed in the last 30 days, newest first, and the count of
     * stripped ones. photosWithImages holds the ids of the removed photos whose images are on the phone.
     */
    fun list(
        plants: List<RawRecord>,
        propagations: List<RawRecord>,
        photos: List<RawRecord>,
        entries: List<RawRecord>,
        photosWithImages: Set<String>,
        now: Instant,
        zone: TimeZone,
    ): RemovedReport {
        // A plant and a propagation live in different stores and may share an id. Show the
        // same typed owner that putBackOwner would restore, never an unrelated subject's removal.
        val owners = mutableMapOf<Pair<SubjectType, String>, RemovedOwner>()
        for (record in plants) {
            val plant = plantOf(record)
            if (isFull(plant) && !(plant.id in examplePlants && isDeleted(record, zone))) {
                val at = deletedAt(record, zone)
                owners[SubjectType.Plant to plant.id] = RemovedOwner(plant.id, SubjectType.Plant, shownName(plant), at != null, at)
            }
        }
        for (record in propagations) {
            val propagation = propagationOf(record)
            if (isFull(propagation) && !(propagation.id in examplePropagations && isDeleted(record, zone))) {
                val at = deletedAt(record, zone)
                owners[SubjectType.Propagation to propagation.id] =
                    RemovedOwner(propagation.id, SubjectType.Propagation, shownName(propagation), at != null, at)
            }
        }

        val items = mutableListOf<RemovedItem>()
        var stripped = 0

        for (record in plants) {
            val at = recentRemoval(record, now, zone) ?: continue
            if (record.key.id in examplePlants) continue
            val plant = plantOf(record)
            if (isFull(plant)) items += RemovedItem(RemovedKind.Plant, plant.id, at, shownName(plant), null, coverPhotoId(record), null)
            else stripped++
        }
        for (record in propagations) {
            val at = recentRemoval(record, now, zone) ?: continue
            if (record.key.id in examplePropagations) continue
            val propagation = propagationOf(record)
            if (isFull(propagation)) items += RemovedItem(RemovedKind.Propagation, propagation.id, at, shownName(propagation), null, coverPhotoId(record), null)
            else stripped++
        }
        for (record in photos) {
            val at = recentRemoval(record, now, zone) ?: continue
            if (record.key.id in examplePhotos) continue
            val id = subjectId(record)
            if (id == EMPTY_ID) {
                stripped++
                continue
            }
            val owner = owners[subjectTypeOf(record) to id]
            if (record.key.id !in photosWithImages) {
                // Older photos sometimes omit subjectType even when their id names a cutting.
                // Keep the unavailable-image count, but never offer a link or restore by id alone.
                if (owner != null || (record.data.webField("subjectType") == null && (SubjectType.Propagation to id) in owners)) stripped++
            } else if (owner != null) {
                items += RemovedItem(RemovedKind.Photo, record.key.id, at, null, null, record.key.id, owner)
            }
        }
        for (record in entries) {
            val at = recentRemoval(record, now, zone) ?: continue
            if (!isNote(record)) continue
            if (subjectId(record) == EMPTY_ID) continue
            if (record.key.id in exampleEntries) continue
            val owner = owners[subjectTypeOf(record) to subjectId(record)] ?: continue
            items += RemovedItem(RemovedKind.Note, record.key.id, at, null,
                firstLine(textOf(record.data, "text")), photoIdsOf(record).firstOrNull(), owner)
        }

        return RemovedReport(items.sortedByDescending { it.removedAt }, stripped)
    }

    /**
     * RecentlyRemovedService.PutBackAsync: the writes putting one removed thing back makes, in the
     * service's order. The owner comes first when it is removed too, then the photo or note, then
     * the entries a photo emptied in the same step. There are no writes when it was put back
     * already, when only its stripped copy is here, or when a photo's images are missing. A role
     * that may not send one of the written kinds is refused before anything is written.
     */
    fun putBack(
        kind: RemovedKind,
        id: String,
        plants: List<RawRecord>,
        propagations: List<RawRecord>,
        photos: List<RawRecord>,
        entries: List<RawRecord>,
        photosWithImages: Set<String>,
        now: Instant,
        zone: TimeZone,
        personId: String?,
        role: CollectionRole,
    ): PutBackResult {
        val writes = mutableListOf<Pair<RecordWrite.Edit, String>>()
        val queue = mutableListOf<String>()

        fun stored(list: List<RawRecord>) = list.firstOrNull { it.key.id == id }

        // The service does nothing when the record is missing, not deleted, or only a stripped copy.
        fun removable(record: RawRecord?, full: (RawRecord) -> Boolean): RawRecord? =
            record?.takeIf { isDeleted(it, zone) && full(it) }

        fun restore(record: RawRecord) {
            val edit = RecordWrite.Edit(record.key, listOf(
                JsonEdit.Set(field("deletedAt"), JsonNull),
                JsonEdit.Set(field("updatedAt"), JsonPrimitive(nextUpdatedAt(record, now, zone))),
            ))
            writes += edit to record.edit(edit.edits).json
        }

        fun putBackOwner(type: SubjectType, ownerId: String) {
            when (type) {
                SubjectType.Plant -> removable(plants.firstOrNull { it.key.id == ownerId }, ::isFullPlant)?.let(::restore)
                SubjectType.Propagation -> removable(propagations.firstOrNull { it.key.id == ownerId }, ::isFullPropagation)?.let(::restore)
                else -> Unit
            }
        }

        val done = when (kind) {
            RemovedKind.Plant -> removable(stored(plants), ::isFullPlant)?.let {
                restore(it)
                true
            } == true
            RemovedKind.Propagation -> removable(stored(propagations), ::isFullPropagation)?.let {
                restore(it)
                true
            } == true
            RemovedKind.Photo -> {
                val photo = removable(stored(photos), ::isFullPhoto)
                if (photo == null || photo.key.id !in photosWithImages) false
                else {
                    // A photo of something that is removed too would be put back where nobody can see it
                    putBackOwner(subjectTypeOf(photo), subjectId(photo))
                    restore(photo)
                    queue += photo.key.id
                    // Deleting the last photo of an entry with no text deletes the entry in the same step,
                    // so it comes back too. An entry deleted on its own at another time stays deleted.
                    val removedAt = requireNotNull(deletedAt(photo, zone))
                    for (entry in entries) {
                        val at = deletedAt(entry, zone) ?: continue
                        if (subjectId(entry) != subjectId(photo)) continue
                        if (!blank(textOf(entry.data, "text"))) continue
                        if (photo.key.id !in photoIdsOf(entry)) continue
                        if ((at - removedAt).absoluteValue > sameStep) continue
                        // A shared id and a photo reference do not change who the entry belongs to.
                        if (subjectTypeOf(entry) != subjectTypeOf(photo)) continue
                        restore(entry)
                    }
                    true
                }
            }
            RemovedKind.Note -> removable(stored(entries), ::isFullEntry)?.let {
                putBackOwner(subjectTypeOf(it), subjectId(it))
                restore(it)
                true
            } == true
        }

        // A stale Undo for a note or photo must not put just one example profile back.
        if (!done || writes.any { (edit, _) ->
                when (edit.key.kind) {
                    "plants" -> edit.key.id in examplePlants
                    "propagations" -> edit.key.id in examplePropagations
                    "photos" -> edit.key.id in examplePhotos
                    "timeline" -> edit.key.id in exampleEntries
                    else -> false
                }
            }) return PutBackResult(false, emptyList(), emptyList())

        for ((edit, raw) in writes)
            require(HelperSync.maySend(edit.key.kind, raw, personId.orEmpty(), role)) { "This role cannot put it back." }
        return PutBackResult(true, writes.map { it.first }, queue)
    }

    private fun field(name: String) = listOf<JsonStep>(JsonStep.Field(name))

    private fun isFullPlant(record: RawRecord) = isFull(plantOf(record))
    private fun isFullPropagation(record: RawRecord) = isFull(propagationOf(record))
    private fun isFullPhoto(record: RawRecord) = subjectId(record) != EMPTY_ID
    private fun isFullEntry(record: RawRecord) = subjectId(record) != EMPTY_ID

    // A record counts as full when it still has what it can't do without. The server keeps a removed
    // record as only its id and dates, which reads back as an empty record, so a copy like that has
    // none of these: a plant or a propagation has a name, and a photo or a note belongs to something.
    private fun isFull(subject: Subject): Boolean =
        !blank(subject.nickname) || !blank(subject.genus) || subject.nameQualifier == NameQualifier.Unknown

    private fun isDeleted(record: RawRecord, zone: TimeZone) = deletedAt(record, zone) != null

    private fun recentRemoval(record: RawRecord, now: Instant, zone: TimeZone): Instant? =
        deletedAt(record, zone)?.takeIf { isRecent(it, now) }

    private fun deletedAt(record: RawRecord, zone: TimeZone): Instant? {
        val value = record.data.webField("deletedAt") ?: return null
        if (value is JsonNull) return null
        val text = value.string
        require(text != null) { "A deletedAt must be a timestamp or null." }
        return requireNotNull(timestamp(text, zone)) { "A deletedAt must be a timestamp." }
    }

    private fun plantOf(record: RawRecord): Plant {
        val data = record.data
        return Plant(record.key.id,
            nickname = textOf(data, "nickname"), genus = textOf(data, "genus"), species = textOf(data, "species"),
            cultivar = textOf(data, "cultivar"), nameQualifier = qualifierOf(data), nameNote = textOf(data, "nameNote"))
    }

    private fun propagationOf(record: RawRecord): Propagation {
        val data = record.data
        return Propagation(record.key.id,
            nickname = textOf(data, "nickname"), genus = textOf(data, "genus"), species = textOf(data, "species"),
            cultivar = textOf(data, "cultivar"), nameQualifier = qualifierOf(data), nameNote = textOf(data, "nameNote"))
    }

    /**
     * The name to show, with null where Core reads it from a resource text, so the app can show its
     * own. Otherwise the same display name the app's own lists use; the language only picks the
     * resource text, which is never reached here.
     */
    private fun shownName(subject: Subject): String? {
        if (!blank(subject.nickname)) return subject.displayName("en")
        return if (hasBotanicalName(subject)) subject.displayName("en") else null
    }

    // Core has no botanical name, and so reads a resource text, exactly when none of these gives a part.
    private fun hasBotanicalName(subject: Subject): Boolean =
        !blank(subject.genus) ||
        (subject.nameQualifier != NameQualifier.Sp && subject.nameQualifier != NameQualifier.Unknown && !blank(subject.species)) ||
        subject.cultivar?.let { DotNetText.trim(it).trim('\'', '"').isNotEmpty() } == true ||
        !blank(subject.nameNote)

    private fun blank(text: String?) = text == null || DotNetText.trim(text).isEmpty()

    /** RemovedRules.FirstLine: the first line of a note, or null when it has no text. */
    private fun firstLine(text: String?): String? =
        text?.split('\n')?.map(DotNetText::trim)?.firstOrNull { it.isNotEmpty() }

    private fun coverPhotoId(record: RawRecord): String? {
        val value = record.data.webField("coverPhotoId") ?: return null
        if (value is JsonNull) return null
        val text = value.string
        require(text != null) { "A coverPhotoId must be a GUID or null." }
        return requireNotNull(guid(text)) { "A coverPhotoId must be a GUID." }
    }

    private fun subjectId(record: RawRecord): String {
        val value = record.data.webField("subjectId") ?: return EMPTY_ID
        val text = value.string
        require(text != null) { "A subjectId must be a GUID." }
        return requireNotNull(guid(text)) { "A subjectId must be a GUID." }
    }

    private fun subjectTypeOf(record: RawRecord): SubjectType {
        val value = record.data.webField("subjectType") ?: return SubjectType.Plant
        return (value as? JsonPrimitive)?.let { DotNetEnum.parse(it.content, SubjectType.entries, ignoreCase = true) }
            ?: throw IllegalArgumentException("A subjectType this version doesn't know cannot be read.")
    }

    // Only notes are listed, so an entry of a kind this version doesn't know is left out like any other.
    private fun isNote(record: RawRecord) = (record.data.webField("kind") as? JsonPrimitive)?.let {
        DotNetEnum.parse(it.content, TimelineKind.entries, ignoreCase = true)
    } == TimelineKind.Note

    private fun photoIdsOf(record: RawRecord): List<String> {
        val value = record.data.webField("photoIds")
        // StoredJson keeps the empty list default and omits null list elements.
        if (value == null || value == JsonNull) return emptyList()
        require(value is JsonArray) { "A photoIds must be an array." }
        return value.mapNotNull {
            if (it == JsonNull) return@mapNotNull null
            val text = it.string
            require(text != null) { "A photo id must be a GUID." }
            requireNotNull(guid(text)) { "A photo id must be a GUID." }
        }
    }

    // Core reads a name qualifier it doesn't know as null, so an unknown value is not an error.
    private fun qualifierOf(data: JsonObject): NameQualifier? =
        data.webField("nameQualifier").string?.let { DotNetEnum.parse(it, NameQualifier.entries) }

    // A field Core reads as text must be text or null here too. A record that can't be read is
    // refused, not skipped, when it would change the answer.
    private fun textOf(data: JsonObject, name: String): String? {
        val value = data.webField(name) ?: return null
        if (value is JsonNull) return null
        require(value is JsonPrimitive && value.isString) { "The field $name must be text or null." }
        return value.content
    }

    // Entity.TouchUpdatedAt: one tick past the stored text when the clock is behind it, so a put-back
    // record is newer than its removal, and the clock when the stored text is more than a day ahead.
    private fun nextUpdatedAt(stored: RawRecord, now: Instant, zone: TimeZone): String {
        stored.data["updatedAt"]?.let { value ->
            requireNotNull(timestamp(value.string, zone)) { "An updatedAt must be a timestamp." }
        }
        return RecordStamp.text(nextUpdatedPast(stored.data, now, zone))
    }
}
