package app.stikling.identify

import android.net.Uri
import app.stikling.StiklingApplication
import app.stikling.core.model.Photo
import app.stikling.core.model.RecordReader
import app.stikling.core.plants.PlantPicture
import app.stikling.core.sync.PhotoSize
import app.stikling.photos.PhotoConverter
import app.stikling.photos.PhotoInbox
import app.stikling.photos.PhotoTarget
import java.io.File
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

internal suspend fun StiklingApplication.galleryJpeg(uri: Uri): ByteArray = withContext(Dispatchers.IO) {
    val source = PhotoInbox(this@galleryJpeg).fetch(Uuid.random().toString(), uri).copy
    try {
        PhotoConverter.identification(source)
    } finally {
        source.delete()
    }
}

internal suspend fun StiklingApplication.savedJpeg(target: PhotoTarget, id: String): ByteArray? = withContext(Dispatchers.IO) {
    if (savedPictures(target).none { it.id == id }) return@withContext null
    val bytes = media.photo(target.space, id, PhotoSize.Full) ?: return@withContext null
    val source = cameraFile(cacheDir)
    try {
        source.writeBytes(bytes)
        PhotoConverter.identification(source)
    } finally {
        source.delete()
    }
}
