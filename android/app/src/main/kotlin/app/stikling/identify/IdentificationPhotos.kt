package app.stikling.identify

import android.net.Uri
import app.stikling.StiklingApplication
import app.stikling.core.model.Photo
import app.stikling.core.model.RecordReader
import app.stikling.core.plants.PlantPicture
import app.stikling.core.sync.PhotoSize
import app.stikling.photos.PhotoConverter
import app.stikling.photos.OriginalPhoto
import app.stikling.photos.PhotoTarget
import java.io.File
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

// Separate from photo-camera, whose surviving files the app automatically adds to the inbox.
private fun folder(cache: File) = File(cache, "identify")

/** Everything, when the person it belongs to is gone or nothing can still be waiting for it. */
internal fun cleanIdentificationFiles(cache: File, before: Long) {
    folder(cache).walkBottomUp().filter { it.isFile && it.lastModified() < before }.forEach { it.delete() }
}

/** The copies the last process left. A photo from the camera stays, since the screen Android saved can still ask for it. */
internal fun cleanIdentificationCopies(cache: File, before: Long) {
    folder(cache).listFiles()?.filter { it.isFile && it.lastModified() < before }?.forEach { it.delete() }
}

private fun newFile(folder: File) = File(folder.apply { mkdirs() }, "${Uuid.random()}.jpg").apply { check(createNewFile()) }

/** For a copy this process makes and is done with itself. */
internal fun cameraFile(cache: File) = newFile(folder(cache))

/** For the camera to write in. Its answer can come to a later process. */
internal fun cameraShot(cache: File) = newFile(File(folder(cache), "camera"))

internal suspend fun StiklingApplication.savedPictures(target: PhotoTarget): List<PlantPicture> = withContext(Dispatchers.IO) {
    val reader = RecordReader(TimeZone.currentSystemDefault())
    records.open().listReadable(target.space, "photos").mapNotNull {
        try { reader.decode<Photo>(it.data) } catch (_: IllegalArgumentException) { null }
    }
        .filter { it.subjectId == target.id && it.subjectType == target.type && !it.isReference && !it.isDeleted }
        .sortedByDescending { it.takenAt }.map { PlantPicture(it.id, it.takenAt, null) }
}

/** What is sent, and the photo it was made from when that can be kept on the plant. */
internal class ReadPhoto(val jpeg: ByteArray, val original: OriginalPhoto? = null)

internal fun takenPhoto(file: File) =
    ReadPhoto(PhotoConverter.identification(file), OriginalPhoto(file, null, Instant.fromEpochMilliseconds(file.lastModified()), taken = true))

/** Copies the photo to [file] first. The original keeps its own date, and only the JPEG made from it is sent. */
internal suspend fun StiklingApplication.galleryPhoto(uri: Uri, file: File): ReadPhoto = withContext(Dispatchers.IO) {
    val original = photos.fetchOriginal(uri, file)
    ReadPhoto(PhotoConverter.identification(file), original)
}

internal suspend fun StiklingApplication.savedJpeg(target: PhotoTarget, id: String): ByteArray? = withContext(Dispatchers.IO) {
    if (savedPictures(target).none { it.id == id }) return@withContext null
    // Only the thumbnail of a synced photo is here until it is opened, and that is too small to go by
    val bytes = fullPhoto({ media.photo(target.space, id, PhotoSize.Full) }) { sync.fetchFullPhoto(target.space, id) }
        ?: return@withContext null
    val source = cameraFile(cacheDir)
    try {
        source.writeBytes(bytes)
        PhotoConverter.identification(source)
    } finally {
        source.delete()
    }
}

/** The photo in full size as it is [here], fetched first when it isn't. */
internal suspend fun fullPhoto(here: suspend () -> ByteArray?, fetch: suspend () -> Boolean): ByteArray? =
    here() ?: if (fetch()) here() else null
