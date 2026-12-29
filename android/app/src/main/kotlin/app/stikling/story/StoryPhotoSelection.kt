package app.stikling.story

import app.stikling.core.plants.PreparedStory
import app.stikling.core.plants.StoryPrintRequest
import app.stikling.core.sync.ImageFormat
import app.stikling.core.sync.PhotoRules
import app.stikling.core.sync.PhotoSize

/** File headers alone do not prove a JPEG can be printed; reject an obviously truncated stream even on older Android. */
internal fun completePhotoBytes(bytes: ByteArray): Boolean {
    if (!PhotoRules.reads(bytes)) return false
    if (PhotoRules.formatOf(bytes) != ImageFormat.Jpeg) return true
    var last = bytes.lastIndex
    while (last >= 0 && bytes[last] == 0.toByte()) last--
    return last >= 3 && bytes[last - 1] == 0xff.toByte() && bytes[last] == 0xd9.toByte()
}

/** Only preparation supplies a fetch callback. PDF rendering never goes online. A locally
 * decodable full image wins; after an offline or failed fetch the thumbnail is still usable. */
internal suspend fun <T : Any> printablePhoto(
    id: String, load: suspend (String, PhotoSize) -> ByteArray?, fetchFull: (suspend (String) -> Boolean)? = null,
    decode: (ByteArray) -> T?,
): T? {
    suspend fun local(size: PhotoSize): T? {
        val bytes = load(id,size) ?: return null
        return if (completePhotoBytes(bytes)) decode(bytes) else null
    }
    local(PhotoSize.Full)?.let { return it }
    if (fetchFull != null && fetchFull(id)) local(PhotoSize.Full)?.let { return it }
    return local(PhotoSize.Thumbnail)
}

/** Test actual decodes and release one bitmap before taking the next. */
internal suspend fun <T : Any> StoryPrintRequest.printablePhotos(
    decode: suspend (String) -> T?, release: (T) -> Unit,
): PreparedStory? = prepare { id ->
    val image = decode(id) ?: return@prepare false
    release(image)
    true
}
