package app.stikling.scan

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test

class LabelDecoderTest {
    private val decoder = LabelDecoder()
    private val link = "HTTPS://STIKLING.APP/L/3F2504E04F8911D39A0C0305E82C3301"

    private fun picture(size: Int = 240, stride: Int = size, turned: Boolean = false, dim: Boolean = false): ByteArray {
        val code = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, size, size)
        return ByteArray(stride * (size - 1) + size) { i ->
            val x = i % stride
            val y = i / stride
            val black = x < size && if (turned) code[y, size - x - 1] else code[x, y]
            (if (black) 10 else if (dim) 72 else 245).toByte()
        }
    }

    @Test fun turned() = assertEquals(link, decoder.decode(picture(turned = true), 240, 240))
    @Test fun small() = assertEquals(link, decoder.decode(picture(92), 92, 92))
    @Test fun dim() = assertEquals(link, decoder.decode(picture(dim = true), 240, 240))
    @Test fun padded() = assertEquals(link, decoder.decode(picture(stride = 256), 240, 240, 256))

    @Test fun blurred() {
        val pixels = picture()
        val blurred = pixels.copyOf()
        for (y in 1 until 239) for (x in 1 until 239) {
            var sum = 0
            for (dy in -1..1) for (dx in -1..1) sum += pixels[(y + dy) * 240 + x + dx].toInt() and 255
            blurred[y * 240 + x] = (sum / 9).toByte()
        }
        assertEquals(link, decoder.decode(blurred, 240, 240))
    }

    @Test fun blankAndTruncated() {
        assertNull(decoder.decode(ByteArray(240 * 240) { 90 }, 240, 240))
        assertNull(decoder.decode(picture(), 240, 240, 256))
    }
}
