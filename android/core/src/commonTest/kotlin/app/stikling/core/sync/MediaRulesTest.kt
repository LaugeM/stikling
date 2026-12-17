package app.stikling.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MediaRulesTest {
    @Test
    fun limitsAndBatchSizesMatchTheCoreRules() {
        assertEquals(5 * 1024 * 1024, PhotoRules.MAX_IMAGE_BYTES)
        assertEquals(200, PhotoRules.BATCH_SIZE)
        assertEquals(10 * 1024 * 1024, FileRules.MAX_FILE_BYTES)
        assertEquals(20, FileRules.MAX_FILES_PER_RECORD)
        assertEquals(200, FileRules.BATCH_SIZE)
    }

    @Test
    fun photoSizePathNamesAndImageFormatsMatchTheWireValues() {
        assertEquals("full", PhotoSize.Full.pathName())
        assertEquals("thumb", PhotoSize.Thumbnail.pathName())
        assertEquals(ImageFormat("image/jpeg", "jpg"), ImageFormat.Jpeg)
        assertEquals(ImageFormat("image/webp", "webp"), ImageFormat.WebP)
        assertEquals(ImageFormat("application/pdf", "pdf"), ImageFormat.Pdf)
    }

    @Test
    fun photoRulesRecogniseJpegSignatures() {
        assertEquals(ImageFormat.Jpeg, PhotoRules.formatOf(jpeg()))
        assertEquals(ImageFormat.Jpeg, PhotoRules.formatOf(jpeg(byteArrayOf(0, 1, 2))))
        assertNull(PhotoRules.formatOf(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
    }

    @Test
    fun photoRulesRecogniseOnlyRiffWebpSignatures() {
        assertEquals(ImageFormat.WebP, PhotoRules.formatOf(webP()))
        assertEquals(ImageFormat.WebP, PhotoRules.formatOf(webP(payload = byteArrayOf(1, 2, 3))))
        assertNull(PhotoRules.formatOf(webP(fourCC = "WAVE")))
        assertNull(PhotoRules.formatOf(ascii("RIFF") + byteArrayOf(0, 0, 0, 0) + ascii("WEB")))
        assertNull(PhotoRules.formatOf(png()))
        assertNull(PhotoRules.formatOf(ascii("%PDF-1.7")))
        assertNull(PhotoRules.formatOf(byteArrayOf()))
    }

    @Test
    fun fileRulesRecognisePdfAndDelegateImages() {
        assertEquals(ImageFormat.Pdf, FileRules.formatOf(ascii("%PDF-1.7")))
        assertEquals(ImageFormat.Pdf, FileRules.formatOf(ascii("%PDF-")))
        assertNull(FileRules.formatOf(ascii("%PDF")))
        assertEquals(ImageFormat.Jpeg, FileRules.formatOf(jpeg()))
        assertEquals(ImageFormat.WebP, FileRules.formatOf(webP()))
        assertNull(FileRules.formatOf(png()))
        assertNull(FileRules.formatOf(ascii("unknown")))
        assertNull(FileRules.formatOf(byteArrayOf()))
    }

    private fun jpeg(payload: ByteArray = byteArrayOf()): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + payload

    private fun webP(fourCC: String = "WEBP", payload: ByteArray = byteArrayOf()): ByteArray =
        ascii("RIFF") + byteArrayOf(0, 0, 0, 0) + ascii(fourCC) + payload

    private fun png(): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    private fun ascii(text: String): ByteArray = ByteArray(text.length) { text[it].code.toByte() }
}
