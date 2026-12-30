package app.stikling

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import app.stikling.storage.FileMediaStore
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Identifies one decoded photo in memory so updated files or different target sizes never collide. */
internal data class PhotoCacheKey(
    val path: String,
    val lastModified: Long,
    val fileSize: Long,
    val maxPx: Int,
)

private data class MediaSlotKey(
    val storeIdentity: Int,
    val space: RecordSpace,
    val id: String,
    val size: PhotoSize,
    val maxPx: Int,
)

private data class KnownMediaFile(
    val revision: Long,
    val key: PhotoCacheKey?,
)

/**
 * Process-wide decoded photo cache with a bounded decode dispatcher.
 *
 * Sized to 1/8 of the JVM max heap (clamped to 4–32 MiB) so low-RAM phones stay safe while
 * scrolling and tab switches render synchronously without re-decoding from disk.
 */
internal class PhotoBitmapCache(
    maxBytes: Int = defaultMaxBytes(),
    private val decodeDispatcher: CoroutineDispatcher = sharedDecodeDispatcher,
) {
    private val cache = object : LruCache<PhotoCacheKey, ImageBitmap>(maxBytes.coerceAtLeast(1)) {
        override fun sizeOf(key: PhotoCacheKey, value: ImageBitmap): Int =
            value.asAndroidBitmap().allocationByteCount.coerceAtLeast(1)
    }

    // Maps (FileMediaStore, space, id, size, maxPx) -> last validated PhotoCacheKey at FileMediaStore.photoRevision
    // so hot scroll/tab-return lookups stay completely in memory with zero disk stat syscalls.
    private val knownMedia = ConcurrentHashMap<MediaSlotKey, KnownMediaFile>()

    val maxSizeBytes: Int get() = cache.maxSize()
    val sizeBytes: Int get() = cache.size()

    fun get(key: PhotoCacheKey): ImageBitmap? = cache.get(key)

    fun put(key: PhotoCacheKey, bitmap: ImageBitmap) {
        cache.put(key, bitmap)
    }

    fun trimToHalf() {
        cache.trimToSize(cache.maxSize() / 2)
    }

    fun evictAll() {
        cache.evictAll()
        knownMedia.clear()
    }

    fun keyFor(file: File, maxPx: Int): PhotoCacheKey? {
        if (!file.isFile) return null
        val length = file.length()
        if (length <= 0L) return null
        return PhotoCacheKey(file.path, file.lastModified(), length, maxPx)
    }

    fun peekFile(file: File, maxPx: Int): Pair<PhotoCacheKey?, ImageBitmap?> {
        val key = keyFor(file, maxPx) ?: return null to null
        return key to cache.get(key)
    }

    fun fileFor(media: MediaStore, space: RecordSpace, id: String, size: PhotoSize): File? {
        val disk = media as? FileMediaStore ?: return null
        return try {
            disk.photoPath(space, id, size).toFile()
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * Resolves the current [PhotoCacheKey] for a [FileMediaStore] photo.
     * Reuses the in-memory key with zero disk stat syscalls while [FileMediaStore.photoRevision] is unchanged.
     */
    fun fileKey(media: MediaStore, space: RecordSpace, id: String, size: PhotoSize, maxPx: Int): PhotoCacheKey? {
        val disk = media as? FileMediaStore ?: return null
        val revision = disk.photoRevision
        val slot = MediaSlotKey(System.identityHashCode(disk), space, id, size, maxPx)
        val cached = knownMedia[slot]
        if (cached != null && cached.revision == revision) return cached.key
        val file = fileFor(disk, space, id, size) ?: return null
        val key = keyFor(file, maxPx)
        rememberSlot(slot, revision, key)
        return key
    }

    private fun rememberSlot(slot: MediaSlotKey, revision: Long, key: PhotoCacheKey?) {
        if (knownMedia.size >= MAX_KNOWN_SLOTS) knownMedia.clear()
        knownMedia[slot] = KnownMediaFile(revision, key)
    }

    suspend fun decodeFile(file: File, maxPx: Int): ImageBitmap? = withContext(decodeDispatcher) {
        try {
            val key = keyFor(file, maxPx) ?: return@withContext null
            cache.get(key)?.let { return@withContext it }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return@withContext null
            options.inJustDecodeBounds = false
            options.inSampleSize = sampleSize(options.outWidth, options.outHeight, maxPx)
            currentCoroutineContext().ensureActive()
            val bitmap = BitmapFactory.decodeFile(file.path, options)?.asImageBitmap() ?: return@withContext null
            cache.put(key, bitmap)
            bitmap
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun decodeMedia(
        media: MediaStore,
        space: RecordSpace,
        id: String,
        size: PhotoSize,
        maxPx: Int,
    ): ImageBitmap? {
        if (media is FileMediaStore) {
            val revision = media.photoRevision
            val slot = MediaSlotKey(System.identityHashCode(media), space, id, size, maxPx)
            val known = knownMedia[slot]
            if (known != null && known.revision == revision) {
                known.key?.let { key -> cache.get(key)?.let { return it } }
            }
            val file = fileFor(media, space, id, size) ?: return null
            val decoded = decodeFile(file, maxPx)
            rememberSlot(slot, revision, keyFor(file, maxPx))
            return decoded
        }
        return withContext(decodeDispatcher) {
            try {
                val bytes = media.photo(space, id, size) ?: return@withContext null
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                if (options.outWidth <= 0 || options.outHeight <= 0) return@withContext null
                options.inJustDecodeBounds = false
                options.inSampleSize = sampleSize(options.outWidth, options.outHeight, maxPx)
                currentCoroutineContext().ensureActive()
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    companion object {
        private const val MIN_CACHE_BYTES = 4 * 1024 * 1024L
        private const val MAX_CACHE_BYTES = 32 * 1024 * 1024L
        private const val MAX_CONCURRENT_DECODES = 4
        private const val MAX_KNOWN_SLOTS = 4096

        internal val sharedDecodeDispatcher: CoroutineDispatcher =
            Dispatchers.IO.limitedParallelism(MAX_CONCURRENT_DECODES)

        internal val fallback = PhotoBitmapCache()

        internal fun defaultMaxBytes(runtimeMaxMemory: Long = Runtime.getRuntime().maxMemory()): Int =
            (runtimeMaxMemory / 8L).coerceIn(MIN_CACHE_BYTES, MAX_CACHE_BYTES).toInt()

        internal fun bucketPx(targetPx: Int, maxLimit: Int): Int {
            if (targetPx <= 0) return maxLimit
            val bucket = when {
                targetPx <= 192 -> 192
                targetPx <= 384 -> 384
                targetPx <= 768 -> 768
                targetPx <= 1280 -> 1280
                else -> 1600
            }
            return minOf(bucket, maxLimit)
        }

        /** Keep detail for crops, but bound the long side too, even for a panorama beside another photo. */
        internal fun sampleSize(width: Int, height: Int, maxPx: Int): Int {
            var sample = sampleSize(minOf(width, height), maxPx)
            while (maxOf(width, height) / sample > 2048) sample *= 2
            return sample
        }

        /** The largest power of two that keeps [side] at least [maxPx]. */
        internal fun sampleSize(side: Int, maxPx: Int): Int {
            if (maxPx <= 0) return 1
            var sample = 1
            while (side / (sample * 2) >= maxPx) sample *= 2
            return sample
        }
    }
}

@Composable
internal fun rememberPhotoCache(): PhotoBitmapCache =
    (LocalContext.current.applicationContext as? StiklingApplication)?.photoCache ?: PhotoBitmapCache.fallback
