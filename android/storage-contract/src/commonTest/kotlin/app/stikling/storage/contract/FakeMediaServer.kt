package app.stikling.storage.contract

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.MediaServer
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.PhotoUsage
import app.stikling.core.sync.StoredPhoto
import app.stikling.core.sync.UploadOutcome
import kotlinx.coroutines.delay
import kotlin.time.Instant

internal const val COLLECTION = "550e8400-e29b-41d4-a716-4466554400c0"
internal const val ME = "550e8400-e29b-41d4-a716-4466554400aa"
internal const val SOMEONE = "550e8400-e29b-41d4-a716-4466554400bb"

internal val home = RecordSpace(RecordOwner.Collection, COLLECTION)
internal val start = Instant.parse("2026-12-01T10:00:00Z")

internal fun id(n: Int) = "550e8400-e29b-41d4-a716-${n.toString().padStart(12, '0')}"

internal fun record(
    kind: String,
    n: Int,
    deletedAt: String? = null,
    createdBy: String? = null,
    updatedAt: String = "2026-11-01T12:00:00Z",
): RawRecord {
    val deleted = if (deletedAt == null) "" else ""","deletedAt":"$deletedAt""""
    val creator = if (createdBy == null) "" else ""","createdBy":"$createdBy""""
    return RawRecord.read(home, kind, """{"id":"${id(n)}","updatedAt":"$updatedAt"$deleted$creator}""")
}

/** A server that keeps what it is sent, records each call and answers as a test tells it to. */
internal class FakeMediaServer : MediaServer {
    val calls = mutableListOf<String>()
    val photos = mutableMapOf<Pair<String, PhotoSize>, ByteArray>()
    val files = mutableMapOf<String, ByteArray>()
    var photoAnswer: (String, PhotoSize) -> UploadOutcome = { _, _ -> UploadOutcome.Uploaded }
    var fileAnswer: (String) -> UploadOutcome = { UploadOutcome.Uploaded }

    /** Runs while an image or file is on its way here, before it is handed over. */
    var onDownload: suspend (String) -> Unit = {}
    var mostAtOnce = 0
    private var downloading = 0

    override suspend fun storedPhotos(collectionId: String, ids: List<String>): List<StoredPhoto> {
        calls += "stored photos ${ids.size}"
        return ids.mapNotNull { id ->
            val full = (id to PhotoSize.Full) in photos
            val thumbnail = (id to PhotoSize.Thumbnail) in photos
            if (full || thumbnail) StoredPhoto(id, full, thumbnail) else null
        }
    }

    override suspend fun uploadPhoto(
        collectionId: String,
        photoId: String,
        size: PhotoSize,
        bytes: ByteArray,
    ): UploadOutcome {
        calls += "put ${size.pathName()} $photoId"
        return photoAnswer(photoId, size).also { if (it == UploadOutcome.Uploaded) photos[photoId to size] = bytes }
    }

    override suspend fun downloadPhoto(collectionId: String, photoId: String, size: PhotoSize): ByteArray? {
        calls += "get ${size.pathName()} $photoId"
        return fetched(photoId) { photos[photoId to size] }
    }

    override suspend fun storedFiles(collectionId: String, ids: List<String>): List<String> {
        calls += "stored files ${ids.size}"
        return ids.filter { it in files }
    }

    override suspend fun uploadFile(collectionId: String, fileId: String, bytes: ByteArray): UploadOutcome {
        calls += "put file $fileId"
        return fileAnswer(fileId).also { if (it == UploadOutcome.Uploaded) files[fileId] = bytes }
    }

    override suspend fun downloadFile(collectionId: String, fileId: String): ByteArray? {
        calls += "get file $fileId"
        return fetched(fileId) { files[fileId] }
    }

    override suspend fun photoUsage(collectionId: String) = PhotoUsage(0, 0)

    private suspend fun fetched(id: String, bytes: () -> ByteArray?): ByteArray? {
        mostAtOnce = maxOf(mostAtOnce, ++downloading)
        try {
            delay(10)
            onDownload(id)
            return bytes()
        } finally {
            downloading--
        }
    }
}
