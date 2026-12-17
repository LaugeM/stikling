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

object PhotoRules {
    const val MAX_IMAGE_BYTES = 5 * 1024 * 1024
    const val BATCH_SIZE = 200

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

    fun formatOf(bytes: ByteArray): ImageFormat? =
        if (bytes.size >= 5 && bytes.matchesAscii(0, "%PDF-")) {
            ImageFormat.Pdf
        } else {
            PhotoRules.formatOf(bytes)
        }
}

private fun ByteArray.matchesAscii(offset: Int, expected: String): Boolean {
    for (index in expected.indices) {
        if (this[offset + index] != expected[index].code.toByte()) return false
    }
    return true
}
