package app.stikling

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import app.stikling.core.storage.MainSpaces
import app.stikling.core.sync.PhotoSize
import app.stikling.storage.FileMediaStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoBitmapCacheTest {
    private val space = MainSpaces.collection
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun png(width: Int, height: Int, color: Int): ByteArray = ByteArrayOutputStream().apply {
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            .compress(Bitmap.CompressFormat.PNG, 100, this)
    }.toByteArray()

    @Test
    fun defaultMaxBytesStaysSafeAcrossLowRamAndLargeHeapDevices() {
        assertEquals(4 * 1024 * 1024, PhotoBitmapCache.defaultMaxBytes(16L * 1024 * 1024))
        assertEquals(4 * 1024 * 1024, PhotoBitmapCache.defaultMaxBytes(32L * 1024 * 1024))
        assertEquals(8 * 1024 * 1024, PhotoBitmapCache.defaultMaxBytes(64L * 1024 * 1024))
        assertEquals(32 * 1024 * 1024, PhotoBitmapCache.defaultMaxBytes(256L * 1024 * 1024))
        assertEquals(32 * 1024 * 1024, PhotoBitmapCache.defaultMaxBytes(1024L * 1024 * 1024))
    }

    @Test
    fun sampleSizeDownscalesThumbnailsToMatchSmallSlots() {
        assertEquals(1, PhotoBitmapCache.sampleSize(360, 192))
        assertEquals(1, PhotoBitmapCache.sampleSize(360, 384))
        assertEquals(8, PhotoBitmapCache.sampleSize(1600, 192))
        assertEquals(4, PhotoBitmapCache.sampleSize(1600, 384))
        assertEquals(2, PhotoBitmapCache.sampleSize(1600, 768))
        assertEquals(1, PhotoBitmapCache.sampleSize(1600, 1280))
        assertEquals(1, PhotoBitmapCache.sampleSize(32, 256))
    }

    @Test
    fun comparingPanoramasLimitsBothDecodedDimensions() {
        assertEquals(16, PhotoBitmapCache.sampleSize(30000, 800, 1280))
        assertEquals(8, PhotoBitmapCache.sampleSize(9000, 12000, 1280))
    }

    @Test
    fun sampleSizeKeepsTheShortSideOfPortraitAndLandscapePhotosAtTheTarget() {
        for ((width, height) in listOf(1200 to 1600, 1600 to 1200)) {
            assertEquals(1, PhotoBitmapCache.sampleSize(width, height, 768))
            assertEquals(2, PhotoBitmapCache.sampleSize(width, height, 384))
            assertEquals(4, PhotoBitmapCache.sampleSize(width, height, 192))
        }
        assertEquals(2, PhotoBitmapCache.sampleSize(1600, 1600, 768))
    }

    @Test
    fun cacheHitEvictionAndFileModificationInvalidation() = runBlocking {
        val dir = Files.createTempDirectory("photo-cache-test").toFile()
        try {
            val fileA = File(dir, "a.png").apply { writeBytes(png(100, 100, Color.RED)) }
            val fileB = File(dir, "b.png").apply { writeBytes(png(100, 100, Color.BLUE)) }
            // Each 100x100 ARGB_8888 bitmap is 40,000 bytes; 60,000 byte cap holds one and evicts the older entry.
            val cache = PhotoBitmapCache(maxBytes = 60_000, decodeDispatcher = Dispatchers.Unconfined)

            val first = cache.decodeFile(fileA, 192)
            assertNotNull(first)
            val (keyA, hitA) = cache.peekFile(fileA, 192)
            assertNotNull(keyA)
            assertSame(first, hitA)
            assertSame(first, cache.decodeFile(fileA, 192))

            // Modifying fileA on disk (new bytes/mtime) invalidates the previous cache entry.
            fileA.writeBytes(png(100, 100, Color.GREEN))
            fileA.setLastModified(fileA.lastModified() + 5_000L)
            val (updatedKey, staleHit) = cache.peekFile(fileA, 192)
            assertNotNull(updatedKey)
            assertNull(staleHit)
            val reloaded = cache.decodeFile(fileA, 192)
            assertNotNull(reloaded)
            assertNotSame(first, reloaded)
            assertEquals(Color.GREEN, reloaded!!.asAndroidBitmap().getPixel(10, 10))

            // Decoding fileB evicts fileA under the tight low-RAM cap.
            val second = cache.decodeFile(fileB, 192)
            assertNotNull(second)
            assertTrue(cache.sizeBytes <= cache.maxSizeBytes)
            assertNull(cache.get(updatedKey!!))

            cache.evictAll()
            assertEquals(0, cache.sizeBytes)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fileMediaStoreRevisionInvalidatesReplacedAndRemovedPhotos() = runBlocking {
        val dir = Files.createTempDirectory("photo-cache-media")
        try {
            val media = FileMediaStore(dir, Dispatchers.IO)
            val cache = PhotoBitmapCache(maxBytes = 4 * 1024 * 1024, decodeDispatcher = Dispatchers.Unconfined)
            val photoId = id(1)

            media.putFetchedPhoto(space, photoId, PhotoSize.Thumbnail, png(400, 400, Color.RED))
            val decoded = cache.decodeMedia(media, space, photoId, PhotoSize.Thumbnail, 192)
            assertNotNull(decoded)
            assertEquals(200, decoded!!.width)
            val key1 = cache.fileKey(media, space, photoId, PhotoSize.Thumbnail, 192)
            assertNotNull(key1)
            assertSame(decoded, cache.get(key1!!))

            // Replacing the photo bumps FileMediaStore.photoRevision and invalidates the old key.
            media.putFetchedPhoto(space, photoId, PhotoSize.Thumbnail, png(320, 320, Color.BLUE))
            val key2 = cache.fileKey(media, space, photoId, PhotoSize.Thumbnail, 192)
            assertNotNull(key2)
            assertNull(cache.get(key2!!))
            val replaced = cache.decodeMedia(media, space, photoId, PhotoSize.Thumbnail, 192)
            assertNotNull(replaced)
            assertEquals(Color.BLUE, replaced!!.asAndroidBitmap().getPixel(10, 10))

            // Removing the photo clears the resolved key.
            media.removePhoto(space, photoId)
            assertNull(cache.fileKey(media, space, photoId, PhotoSize.Thumbnail, 192))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun trimMemoryKeepsNamesWhileHiddenAndFreesThemInTheBackground() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as StiklingApplication
        val dir = Files.createTempDirectory("photo-cache-trim").toFile()
        try {
            val f1 = File(dir, "1.png").apply { writeBytes(png(100, 100, Color.RED)) }
            val f2 = File(dir, "2.png").apply { writeBytes(png(100, 100, Color.BLUE)) }
            assertNotNull(app.photoCache.decodeFile(f1, 192))
            assertNotNull(app.photoCache.decodeFile(f2, 192))
            assertTrue(app.photoCache.sizeBytes > 0)

            val beforeNames = app.names.everyday("en")
            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertSame(beforeNames, app.names.everyday("en"))

            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            val afterBackground = app.names.everyday("en")
            assertNotSame(beforeNames, afterBackground)

            // Under actual memory pressure, clear bitmap cache and bundled names.
            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            assertEquals(0, app.photoCache.sizeBytes)
            assertNotSame(afterBackground, app.names.everyday("en"))

            assertNotNull(app.photoCache.decodeFile(f1, 192))
            assertTrue(app.photoCache.sizeBytes > 0)
            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
            assertEquals(0, app.photoCache.sizeBytes)
        } finally {
            dir.deleteRecursively()
            app.records.close()
        }
    }
}
