package app.stikling.scan

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** Camera frames and gallery pictures both supply one byte of brightness per pixel. */
internal class LabelDecoder {
    private val reader = QRCodeReader()
    private val hints = mapOf(DecodeHintType.TRY_HARDER to true)

    fun decode(y: ByteArray, width: Int, height: Int, rowStride: Int = width): String? {
        // Camera buffers may omit the padding after the very last row.
        if (width <= 0 || height <= 0 || rowStride < width ||
            (height - 1L) * rowStride + width > y.size) return null
        val source = PlanarYUVLuminanceSource(y, rowStride, height, 0, 0, width, height, false)
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        } catch (_: ReaderException) {
            null
        }
    }
}
