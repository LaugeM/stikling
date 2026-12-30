package app.stikling.photos

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.floor

/** Why a photo couldn't be taken in. The others are still saved. */
internal enum class PhotoProblem { Full, Unreadable, Unsupported, Gone }

internal open class PhotoException(val problem: PhotoProblem, cause: Throwable? = null) : Exception(problem.name, cause)

/** The other app went quiet while it handed the photo over, so it may well be there the next time. */
internal class PhotoHangs : PhotoException(PhotoProblem.Gone)

/** A photo as Stikling keeps it, and the date the camera saved in the original. */
internal class ConvertedPhoto(
    val full: ByteArray, val thumbnail: ByteArray, val width: Int, val height: Int, val cameraDate: String?,
)

/**
 * Makes the two images the web's `photos.js` makes of a photo: the longest side at most 1600 and 360 pixels, never
 * enlarged, as WebP in quality 80, turned the right way up. They are drawn anew, so nothing of what the camera wrote
 * in the file, like the place, comes along.
 */
internal object PhotoConverter {
    private const val FULL = 1600
    private const val THUMBNAIL = 360

    // Above the largest phone cameras. More than this is refused before any of it is unpacked.
    private const val MAX_PIXELS = 250_000_000L

    fun convert(source: File): ConvertedPhoto = convert(source, FULL, 80)

    /** Receipts use the larger size and higher quality of attachments.js so small print stays legible. */
    fun attachment(source: File): ByteArray = convert(source, 2400, 85).full

    /** Re-encode pixels only. Even a saved photo may have come from another device. */
    fun identification(source: File): ByteArray = decoded(source, FULL) { bitmap, _, _ ->
        val bytes = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, bytes)) throw IOException("Could not encode photo.")
        bytes.toByteArray()
    }

    private fun convert(source: File, side: Int, quality: Int): ConvertedPhoto =
        decoded(source, side) { full, original, exif ->
            val (width, height) = original
            val (thumbWidth, thumbHeight) = fit(width, height, THUMBNAIL)
            val thumbnail = shrink(full, thumbWidth, thumbHeight)
            ConvertedPhoto(
                encode(full, quality), encode(thumbnail, 80), full.width, full.height,
                exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif?.getAttribute(ExifInterface.TAG_DATETIME),
            )
        }

    private inline fun <T> decoded(
        source: File, side: Int, use: (Bitmap, Pair<Int, Int>, ExifInterface?) -> T,
    ): T {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        if (bounds.outMimeType == null && !looksLikeAnImage(source)) throw PhotoException(PhotoProblem.Unsupported)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > MAX_PIXELS) {
            throw PhotoException(PhotoProblem.Unreadable)
        }
        try {
            val exif = exif(source)
            val (full, original) = if (Build.VERSION.SDK_INT >= 28) decode(source, side) else decodeOld(source, bounds, exif, side)
            return use(full, original, exif)
        } catch (e: IOException) {
            throw PhotoException(PhotoProblem.Unreadable, e)
        } catch (e: RuntimeException) {
            throw PhotoException(PhotoProblem.Unreadable, e)
        } catch (e: OutOfMemoryError) {
            throw PhotoException(PhotoProblem.Unreadable, e)
        }
    }

    /** The size an image gets when its longest side is at most [side], rounded as JavaScript rounds. */
    fun fit(width: Int, height: Int, side: Int): Pair<Int, Int> {
        val scale = minOf(1.0, side.toDouble() / maxOf(width, height))
        fun scaled(length: Int) = maxOf(1, floor(length * scale + 0.5).toInt())
        return scaled(width) to scaled(height)
    }

    // The decoder shrinks while it reads, so a very large photo is never in memory whole.
    @RequiresApi(28)
    private fun decode(source: File, side: Int): Pair<Bitmap, Pair<Int, Int>> {
        var original = 0 to 0
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
            original = info.size.width to info.size.height
            val (width, height) = fit(info.size.width, info.size.height, side)
            decoder.setTargetSize(width, height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
        return bitmap to original
    }

    private fun decodeOld(source: File, bounds: BitmapFactory.Options, exif: ExifInterface?, side: Int): Pair<Bitmap, Pair<Int, Int>> {
        val orientation = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) ?: 1
        val turned = orientation >= ExifInterface.ORIENTATION_TRANSPOSE
        val original = if (turned) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (inSampleSize * 2) >= side) inSampleSize *= 2
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val read = BitmapFactory.decodeFile(source.path, options) ?: throw IOException("The image could not be decoded.")
        val upright = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
            }
        }
        val (width, height) = fit(original.first, original.second, side)
        val small = if (turned) shrink(read, height, width) else shrink(read, width, height)
        return Bitmap.createBitmap(small, 0, 0, small.width, small.height, upright, true) to original
    }

    // Halving first, since one large step skips pixels and makes thin leaves and text ragged.
    private fun shrink(image: Bitmap, width: Int, height: Int): Bitmap {
        var current = image
        while (current.width >= width * 2 && current.height >= height * 2) current = current.scale(current.width / 2, current.height / 2)
        return if (current.width == width && current.height == height) current else current.scale(width, height)
    }

    private fun encode(image: Bitmap, quality: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        @Suppress("DEPRECATION")
        val webp = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        if (image.compress(webp, quality, bytes) && bytes.size() > 0) return bytes.toByteArray()
        bytes.reset()
        if (!image.compress(Bitmap.CompressFormat.JPEG, maxOf(82, quality), bytes)) throw IOException("The image could not be written.")
        return bytes.toByteArray()
    }

    // The platform's own reader. Its known faults are in versions of Android older than the app runs on.
    @SuppressLint("ExifInterface")
    private fun exif(source: File): ExifInterface? = try {
        ExifInterface(source.path)
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    // A damaged JPEG, PNG, GIF or WebP is a format the app knows, so it is called unreadable rather than unsupported.
    private fun looksLikeAnImage(source: File): Boolean {
        val start = source.inputStream().use { stream -> ByteArray(12).let { it.copyOf(maxOf(0, stream.read(it))) } }
        val text = start.toString(Charsets.ISO_8859_1)
        return start.isEmpty() || text.startsWith("\u00FF\u00D8") || text.startsWith("\u0089PNG") || text.startsWith("GIF8") ||
            text.startsWith("RIFF") && text.endsWith("WEBP")
    }
}
