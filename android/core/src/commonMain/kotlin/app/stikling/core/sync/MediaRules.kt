package app.stikling.core.sync

enum class PhotoSize {
    Full,
    Thumbnail,
    ;

    fun pathName(): String = when (this) {
        Full -> "full"
        Thumbnail -> "thumb"
    }
}

data class ImageFormat(val contentType: String, val extension: String) {
    companion object {
        val Jpeg = ImageFormat("image/jpeg", "jpg")
        val WebP = ImageFormat("image/webp", "webp")
        val Pdf = ImageFormat("application/pdf", "pdf")
    }
}

/** Enough of the start of an image or a file for [PhotoRules.reads] and [FileRules.reads]. */
const val MEDIA_START_BYTES = 12

object PhotoRules {
    const val MAX_IMAGE_BYTES = 5 * 1024 * 1024
    const val BATCH_SIZE = 200

    /**
     * Whether [size] bytes that begin with [start] are an image the app knows. WebP says how long
     * it is, so one that was cut off is found too. A cut JPEG or PDF looks like a whole one here.
     */
    fun reads(start: ByteArray, size: Long = start.size.toLong()): Boolean =
        formatOf(start).let { it != null && it.isWhole(start, size) }

    fun formatOf(bytes: ByteArray): ImageFormat? = when {
        bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte() -> ImageFormat.Jpeg
        bytes.size >= 12 && bytes.matchesAscii(0, "RIFF") && bytes.matchesAscii(8, "WEBP") -> ImageFormat.WebP
        else -> null
    }
}

object FileRules {
    const val MAX_FILE_BYTES = 10 * 1024 * 1024
    const val MAX_FILES_PER_RECORD = 20
    const val BATCH_SIZE = 200

    /** As [PhotoRules.reads], for the formats of attached files. */
    fun reads(start: ByteArray, size: Long = start.size.toLong()): Boolean =
        formatOf(start).let { it != null && it.isWhole(start, size) }

    fun formatOf(bytes: ByteArray): ImageFormat? =
        if (bytes.size >= 5 && bytes.matchesAscii(0, "%PDF-")) {
            ImageFormat.Pdf
        } else {
            PhotoRules.formatOf(bytes)
        }
}

// The length after RIFF leaves out the first 8 bytes. Some writers leave out the byte that pads it
// to an even length, and such an image is still whole.
private fun ImageFormat.isWhole(start: ByteArray, size: Long): Boolean {
    if (this != ImageFormat.WebP) return true
    val length = (4..7).sumOf { (start[it].toLong() and 0xFF) shl (8 * (it - 4)) }
    return size >= 7 + length + length % 2
}

private fun ByteArray.matchesAscii(offset: Int, expected: String): Boolean {
    for (index in expected.indices) {
        if (this[offset + index] != expected[index].code.toByte()) return false
    }
    return true
}
