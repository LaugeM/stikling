package app.stikling.swap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.StiklingApplication
import app.stikling.core.sync.PhotoSize
import app.stikling.numbers.yearShareIntent
import app.stikling.photos.forgetFileProviderFolders
import java.io.ByteArrayOutputStream
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SwapArtworkTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>() as StiklingApplication
    private val photoId = "00000000-0000-4000-8000-000000000057"

    private fun fixture(): ByteArray {
        val picture = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        return try {
            picture.eraseColor(Color.RED)
            ByteArrayOutputStream().use { out -> picture.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() }
        } finally { picture.recycle() }
    }

    private fun tile(name: String, photoId: String? = null, propagation: Boolean = false) =
        SwapTile(name, "detail", propagation, photoId)

    @Test fun splitSharesTilesEvenlyAndKeepsOrder() {
        val tiles = (1..13).map { tile("Plant $it") }
        val square = splitSwapTiles(tiles, SwapPictureFormat.Square)
        assertEquals(2, square.size)
        assertEquals(7, square[0].size)
        assertEquals(6, square[1].size)
        assertEquals(tiles, square.flatten())
        val portrait = splitSwapTiles(tiles, SwapPictureFormat.Portrait)
        assertEquals(2, portrait.size)
        assertEquals(7, portrait[0].size)
        assertEquals(6, portrait[1].size)
        assertEquals(emptyList<List<SwapTile>>(), splitSwapTiles(emptyList(), SwapPictureFormat.Square))
        val exact = splitSwapTiles((1..12).map { tile("P$it") }, SwapPictureFormat.Story)
        assertEquals(1, exact.size)
        assertEquals(12, exact[0].size)
    }

    @Test fun rowSizesShareTilesEvenly() {
        assertEquals(listOf(1), swapRowSizes(1))
        assertEquals(listOf(2), swapRowSizes(2))
        assertEquals(listOf(2, 1), swapRowSizes(3))
        assertEquals(listOf(2, 2), swapRowSizes(4))
        assertEquals(listOf(3, 2), swapRowSizes(5))
        assertEquals(listOf(3, 3), swapRowSizes(6))
        assertEquals(listOf(3, 3, 3), swapRowSizes(9))
        assertEquals(listOf(3, 3, 3, 3), swapRowSizes(12))
        assertEquals(listOf(3, 3, 3, 2), swapRowSizes(11))
    }

    @Test fun fileNamesAreNumberedWhenThereAreSeveral() {
        assertEquals("stikling-swap-list.jpg", swapFileName(0, 1))
        assertEquals("stikling-swap-list-1.jpg", swapFileName(0, 3))
        assertEquals("stikling-swap-list-3.jpg", swapFileName(2, 3))
    }

    @Test fun ownPhotoIsDrawnAndMissingPhotoIsReportedWithoutNetwork(): Unit = runBlocking {
        val owner = ActiveRecords()
        app.media.putFetchedPhoto(owner.space, photoId, PhotoSize.Thumbnail, fixture())
        val view = CollectionView(owner.space, 1L)
        val access = SwapMediaAccess(app, owner.space, 1L) { view }
        val spec = SwapArtwork(SwapPictureFormat.Square, "Available for swap", null,
            listOf(tile("Monstera", photoId), tile("Pothos", propagation = true)))
        val image = drawSwapArtwork(spec, 432, access::photo)
        try {
            assertEquals(432, image.bitmap.width)
            assertEquals(432, image.bitmap.height)
            assertEquals(0, image.missing)
        } finally { image.bitmap.recycle() }
        val absent = drawSwapArtwork(SwapArtwork(SwapPictureFormat.Story, "Title", null,
            listOf(tile("Gone", "00000000-0000-4000-8000-000000000058"))), 432, access::photo)
        try { assertEquals(1, absent.missing) } finally { absent.bitmap.recycle() }
    }

    @Test fun resultDistinguishesZeroDaysFromNoRootedBatchAndOnlyRequestsSelectedPhotos(): Unit = runBlocking {
        val spec = SwapArtwork(SwapPictureFormat.Story, "Tray", "How many rooted", listOf(
            SwapTile("Water", "1 of 1, 0 days", true, null, days = 0),
            SwapTile("Soil", "0 of 1", true, "missing"),
            SwapTile("Perlite", "1 of 1, 21 days", true, null, days = 21),
        ), experiment = true)
        val requested = mutableListOf<String>()
        val picture = drawSwapArtwork(spec, 1080, { requested.add(it); null })
        try {
            assertEquals(listOf("missing"), requested)
            assertEquals(1, picture.missing)
            // Exclude the photo column. There must be a short pill, no bar for Soil, and a full bar.
            val ink = Color.rgb(47, 125, 79)
            val runs = mutableListOf<Int>()
            var current = 0
            val pixels = IntArray(760)
            for (y in 200 until 1536) {
                picture.bitmap.getPixels(pixels, 0, pixels.size, 250, y, pixels.size, 1)
                val green = pixels.count { it == ink }
                if (green > 0) current = maxOf(current, green) else if (current > 0) {
                    runs.add(current); current = 0
                }
            }
            assertEquals(2, runs.size)
            assertTrue(runs[0] in 10..12)
            assertTrue(runs[1] > 600)
        } finally { picture.bitmap.recycle() }
    }

    @Test fun onlyExportedPicturesAreFilesAndShareGrantsOnlyThoseUris(): Unit = runBlocking {
        forgetFileProviderFolders()
        val owner = ActiveRecords()
        val view = CollectionView(owner.space, 1L)
        val access = SwapMediaAccess(app, owner.space, 1L) { view }
        val files = SwapFiles(access)
        val specs = listOf(
            SwapArtwork(SwapPictureFormat.Square, "Title", null, listOf(tile("A"))),
            SwapArtwork(SwapPictureFormat.Square, "Title", "1 of 2", listOf(tile("B"))),
        )
        val rendered = files.images(specs)
        assertEquals(listOf("stikling-swap-list-1.jpg", "stikling-swap-list-2.jpg"), rendered.map { it.name })
        ZipFile(files.archive(rendered)).use { zip ->
            assertEquals(rendered.map { it.name }, zip.entries().toList().map { it.name })
        }
        val intent = yearShareIntent(app, rendered, "image/jpeg")
        assertEquals(android.content.Intent.ACTION_SEND_MULTIPLE, intent.action)
        assertEquals(2, intent.clipData!!.itemCount)
        assertTrue(intent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        rendered.first().parentFile!!.deleteRecursively()
    }

    @Test fun changedCollectionCannotStartAnExportEvenWithAlreadySelectedPhotos(): Unit = runBlocking {
        val owner = ActiveRecords()
        val gone = CollectionView(owner.space, 2L)
        val access = SwapMediaAccess(app, owner.space, 1L) { gone }
        assertTrue(runCatching {
            SwapFiles(access).images(listOf(SwapArtwork(SwapPictureFormat.Square, "Title", null, listOf(tile("A")))))
        }.isFailure)
    }

    @Test fun changedRevisionCannotStartAnExport() {
        val owner = ActiveRecords()
        val view = CollectionView(owner.space, 2L)
        val access = SwapMediaAccess(app, owner.space, 1L) { view }
        assertTrue(runCatching { access.checkOwner() }.isFailure)
    }
}
