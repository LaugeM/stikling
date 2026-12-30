package app.stikling.core.photos

import app.stikling.core.care.SubjectType
import app.stikling.core.model.Photo
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.forSubject
import app.stikling.core.sync.RecordKinds
import kotlinx.datetime.TimeZone

/** GhostCamera's own photos, newest first. A chosen cover or a reference is never preferred here. */
fun ghostChoices(photos: List<Photo>, type: SubjectType, id: String): List<Photo> =
    photos.filter { it.subjectType == type && it.subjectId == id && !it.isDeleted && !it.isReference }
        .sortedByDescending { it.takenAt }

suspend fun RecordStore.ghostChoices(space: RecordSpace, type: SubjectType, id: String, zone: TimeZone): List<Photo> {
    val reader = RecordReader(zone)
    val photos = forSubject(space, RecordKinds.photos.name, id).mapNotNull { row ->
        try {
            reader.decode<Photo>(row.data)?.copy(id = row.key.id)
        } catch (_: IllegalArgumentException) {
            // A photo from a newer version must not prevent taking the next one.
            null
        }
    }
    return ghostChoices(photos, type, id)
}
