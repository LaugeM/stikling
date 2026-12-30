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
internal fun cleanIdentificationFiles(cache: File, started: Long) {
    File(cache, "identify").listFiles()?.filter { it.lastModified() < started }?.forEach { it.delete() }
}

internal fun cameraFile(cache: File) =
    File(File(cache, "identify").apply { mkdirs() }, "${Uuid.random()}.jpg").apply { check(createNewFile()) }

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
