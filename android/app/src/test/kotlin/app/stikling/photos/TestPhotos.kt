package app.stikling.photos

import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater

/** Made-up photos for the tests. The left half is red and the right half blue, so a turn shows. */
internal object TestPhotos {
    fun jpeg(width: Int = 400, height: Int = 200, exif: Map<String, String> = emptyMap()): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val row = IntArray(width) { if (it < width / 2) Color.RED else Color.BLUE }
        for (y in 0 until height) bitmap.setPixels(row, 0, width, 0, y, width, 1)
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        if (exif.isEmpty()) return bytes
        val file = File.createTempFile("photo", ".jpg")
        try {
            file.writeBytes(bytes)
            ExifInterface(file.path).apply { exif.forEach(::setAttribute) }.saveAttributes()
            return file.readBytes()
        } finally {
            file.delete()
        }
    }

    /** A black and white PNG written row by row, so the test itself never holds a very large image. */
    fun png(width: Int, height: Int, pixels: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply { writeInt(width); writeInt(height); write(byteArrayOf(1, 0, 0, 0, 0)) }
        out.chunk("IHDR", header.toByteArray())
        val data = ByteArrayOutputStream()
        if (pixels) {
            val deflater = Deflater()
            val row = ByteArray(1 + (width + 7) / 8)
            val buffer = ByteArray(64 * 1024)
            repeat(height) {
                deflater.setInput(row)
                while (!deflater.needsInput()) data.write(buffer, 0, deflater.deflate(buffer))
            }
            deflater.finish()
            while (!deflater.finished()) data.write(buffer, 0, deflater.deflate(buffer))
        }
        out.chunk("IDAT", data.toByteArray())
        out.chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.chunk(type: String, data: ByteArray) {
        val name = type.toByteArray()
        DataOutputStream(this).apply {
            writeInt(data.size); write(name); write(data)
            writeInt(CRC32().apply { update(name); update(data) }.value.toInt())
        }
    }
}
