package app.stikling.story

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RecordSpace
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException

internal suspend fun localStoryBitmap(media: MediaStore, space: RecordSpace, id: String,
                                      fetchFull: (suspend (String) -> Boolean)? = null): Bitmap? =
    printablePhoto(id, load = { photo, size ->
        try {
            media.photo(space, photo, size)
        } catch (e: CancellationException) {
            throw e
        } catch (_: java.io.IOException) {
            null
        }
    }, fetchFull = fetchFull, decode = ::decodeStoryBitmap)

private fun sampleFor(width: Int, height: Int): Int {
    var sample = 1
    while (maxOf(width, height) / sample > 1600) sample *= 2
    return sample
}

internal fun decodeStoryBitmap(bytes: ByteArray): Bitmap? {
    if (!completePhotoBytes(bytes)) return null
    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(sampleFor(info.size.width, info.size.height))
                // Reject partial content instead of drawing Android's best-effort fragment.
                decoder.setOnPartialImageListener { false }
            }
        } else {
            // API 26/27 don't have ImageDecoder. completePhotoBytes rejected an absent JPEG EOI
            // or short WebP above; the bounded BitmapFactory decode must also actually succeed.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight)
            })
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
