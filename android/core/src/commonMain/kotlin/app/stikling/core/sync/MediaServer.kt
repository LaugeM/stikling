package app.stikling.core.sync

/** What happened to one image or file sent to the server. The same cases as UploadOutcome in Core/Sync. */
enum class UploadOutcome {
    Uploaded,

    /** The image or file isn't on this device, e.g. it was deleted here. */
    NotHere,

    /** The server doesn't have the record yet, so it can't take the bytes. It's tried again next time. */
    NotYet,

    /** The record was deleted, so the server doesn't want the bytes. */
    Gone,

    /** The collection's photos and files have used all the space it has on the server. */
    Full,

    /** The server will never take these bytes, e.g. they aren't a WebP, a JPEG or a PDF, or are too large. */
    Refused,

    /** The server turned them away for good, e.g. the person's role no longer lets them send. */
    Forbidden,
}

/** One photo the server has at least one image of. */
data class StoredPhoto(val id: String, val full: Boolean, val thumbnail: Boolean)

/** How much space the collection's photos and files take on the server, and how much they may. */
data class PhotoUsage(val usedBytes: Long, val limitBytes: Long)

/**
 * The photo images and attached files on the server, as the signed-in person. A send that the
 * server answers with 429 is tried again after a pause, as StiklingApi does. Any answer not named
 * here throws [SyncHttpException].
 */
interface MediaServer {
    /** Which of these photos have images on the server (POST .../photos/stored). */
    suspend fun storedPhotos(collectionId: String, ids: List<String>): List<StoredPhoto>

    /** PUT .../photos/{id}/full or /thumb. */
    suspend fun uploadPhoto(collectionId: String, photoId: String, size: PhotoSize, bytes: ByteArray): UploadOutcome

    /** The image, or null when the server doesn't have it (404). */
    suspend fun downloadPhoto(collectionId: String, photoId: String, size: PhotoSize): ByteArray?

    /** Which of these files have their bytes on the server (POST .../files/stored). */
    suspend fun storedFiles(collectionId: String, ids: List<String>): List<String>

    /** PUT .../files/{id}. */
    suspend fun uploadFile(collectionId: String, fileId: String, bytes: ByteArray): UploadOutcome

    /** The bytes, or null when the server doesn't have them (404). */
    suspend fun downloadFile(collectionId: String, fileId: String): ByteArray?

    /** GET .../photos/usage. */
    suspend fun photoUsage(collectionId: String): PhotoUsage
}
