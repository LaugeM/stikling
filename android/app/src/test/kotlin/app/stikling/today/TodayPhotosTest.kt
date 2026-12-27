package app.stikling.today

import android.graphics.Color
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.PhotoBitmapCache
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.sync.PhotoSize
import app.stikling.photos.TestPhotos
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The cover photos on Today's rows, through the real app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayPhotosTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val space = MainSpaces.collection

    @After
    fun closeTheStore() = runBlocking { app.records.close() }

    /** A cutting nobody has looked at for years, so its row is under Worth a look on any day. */
    private fun cutting(number: Int, name: String) =
        """{"id":"${id(number)}","genus":"$name","startedOn":"2024-01-01"}"""

    private fun row(name: String): SemanticsNodeInteraction {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithContentDescription(name, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        return compose.onNodeWithContentDescription(name, substring = true)
    }

    /** [TestPhotos.jpeg] is red on the left and blue on the right, which no drawing is. */
    private fun SemanticsNodeInteraction.showsThePhoto(): Boolean {
        val image = captureToImage().asAndroidBitmap()
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        return pixels.any { Color.red(it) > 200 && Color.green(it) < 60 && Color.blue(it) < 60 } &&
            pixels.any { Color.blue(it) > 200 && Color.green(it) < 60 && Color.red(it) < 60 }
    }

    @Test
    fun aRowShowsItsCoverPhotoAndOneWithoutKeepsTheDrawing() {
        runBlocking {
            val store = app.records.open()
            store.put("propagations", cutting(1, "Hoya"), cutting(2, "Pilea"), cutting(3, "Peperomia"))
            store.put(
                "photos",
                """{"id":"${id(80)}","subjectId":"${id(1)}","subjectType":"Propagation"}""",
                // Its file never reached this phone
                """{"id":"${id(81)}","subjectId":"${id(3)}","subjectType":"Propagation"}""",
            )
            app.media.putFetchedPhoto(space, id(80), PhotoSize.Thumbnail, TestPhotos.jpeg())
        }

        val photographed = row("Hoya")
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            photographed.showsThePhoto()
        }
        // The flexible tile should use the same cache entry as a fixed 56 dp thumbnail.
        val tilePx = with(compose.density) { 56.dp.roundToPx() }
        val maxPx = PhotoBitmapCache.bucketPx(tilePx, 384)
        val key = app.photoCache.fileKey(app.media, space, id(80), PhotoSize.Thumbnail, maxPx)
        assertNotNull(key?.let(app.photoCache::get))
        assertFalse(row("Pilea").showsThePhoto())
        assertFalse(row("Peperomia").showsThePhoto())
    }

    @Test
    fun aPlantInACareCardShowsItsCoverPhoto() {
        runBlocking {
            val store = app.records.open()
            store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""", """{"id":"${id(2)}","nickname":"Ivy"}""")
            store.put(
                "careIntervals",
                """{"id":"${id(3)}","kind":"Fertilised","every":2,"unit":"Weeks","startsOn":"2024-01-01"}""",
            )
            store.put("photos", """{"id":"${id(80)}","subjectId":"${id(1)}","subjectType":"Plant"}""")
            app.media.putFetchedPhoto(space, id(80), PhotoSize.Thumbnail, TestPhotos.jpeg())
        }

        val photographed = row("Fern, ")
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            photographed.showsThePhoto()
        }
        assertFalse(row("Ivy, ").showsThePhoto())
    }

    @Test
    fun aPhotoThatArrivesWhileTodayIsOpenTakesTheDrawingsPlace() {
        runBlocking {
            val store = app.records.open()
            store.put("propagations", cutting(1, "Hoya"))
            store.put("photos", """{"id":"${id(80)}","subjectId":"${id(1)}","subjectType":"Propagation"}""")
        }
        val photographed = row("Hoya")
        compose.waitForIdle()
        assertFalse(photographed.showsThePhoto())

        // As after a sync that fetched the thumbnail
        runBlocking { app.media.putFetchedPhoto(space, id(80), PhotoSize.Thumbnail, TestPhotos.jpeg()) }
        app.collectionView.value = CollectionView(revision = app.collectionView.value.revision + 1)

        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            photographed.showsThePhoto()
        }
    }
}
