package app.stikling.core.photos

import app.stikling.core.plants.PlantPicture
import app.stikling.core.model.Plant
import app.stikling.core.model.Subject
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.forSubject
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * The id of the photo each of [subjects] is shown by, as on the lists: the chosen cover, or the newest photo. One
 * without a photo is left out. Photos never stop a card from showing, so when they can't be read there are none.
 */
suspend fun RecordStore.covers(
    space: RecordSpace, subjects: List<Subject>, zone: TimeZone, failed: (Exception) -> Unit,
): Map<String, String> = coverPictures(space, subjects, zone, failed).mapValues { it.value.id }

suspend fun RecordStore.coverPictures(
    space: RecordSpace, subjects: List<Subject>, zone: TimeZone, failed: (Exception) -> Unit,
): Map<String, PlantPicture> = try {
    val wanted = subjects.map { it.id }.toSet()
    // One answer in a round only needs that plant's photos, not every photo there is
    val stored = wanted.singleOrNull()?.let { forSubject(space, RecordKinds.photos.name, it) } ?: list(space, RecordKinds.photos.name)
    val photos = stored.mapNotNull { record ->
        val data = record.data
        val owner = guid(data.text("subjectId"))
        val shown = owner in wanted && (data.webField("deletedAt") ?: JsonNull) == JsonNull &&
            (data.webField("isReference") as? JsonPrimitive)?.booleanOrNull != true
        if (owner == null || !shown) null
        else Cover(owner, PlantPicture(record.key.id, timestamp(data.text("takenAt"), zone),
            data.text("description"), data.photoCrop()))
    }.groupBy { it.owner }
    buildMap {
        for (subject in subjects) {
            val mine = photos[subject.id] ?: continue
            val kind = if (subject is Plant) RecordKinds.plants else RecordKinds.propagations
            val chosen = guid(find(RecordKey(space, kind.name, subject.id))?.data?.text("coverPhotoId"))
            put(subject.id, (mine.firstOrNull { it.picture.id == chosen } ?: mine.maxBy { it.picture.takenAt ?: Instant.DISTANT_PAST }).picture)
        }
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    failed(e)
    emptyMap()
}

private class Cover(val owner: String, val picture: PlantPicture)

private fun JsonObject.text(name: String) = (webField(name) as? JsonPrimitive)?.contentOrNull
