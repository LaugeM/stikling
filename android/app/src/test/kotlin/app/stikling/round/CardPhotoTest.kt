package app.stikling.round

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.care.SubjectType
import app.stikling.core.media.MediaStore
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import app.stikling.photos.PhotoTarget
import app.stikling.photos.TestPhotos
import app.stikling.plants.PagePhotos
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Cover photos on the round's cards and on Just one plant, and a photo added there through the real app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardPhotoTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val space = MainSpaces.collection
    private val images = MemoryMediaStore { TodayRecords.now }
    private val photo = PlantPicture(id(80), null, null)

    @After
    fun closeTheStore() = runBlocking { app.records.close() }

    private val calls = mutableListOf<String>()
    private val actions = object : RoundActions {
        override fun reading(value: Int) = Unit
        override fun water() { calls += "water" }
        override fun lookedOver() = Unit
        override fun skip() = Unit
        override fun back() = Unit
        override fun leaveOutHand(on: Boolean) = Unit
        override fun goThroughSkipped() = Unit
    }

    private fun round(photoId: String?) = RoundUi.Going(
        title = "Due for water", position = "1 of 2", step = 0, total = 2, canGoBack = false, heading = null,
        card = RoundCardUi(
            key = "a", name = "Fern", italicName = false, species = null, isPropagation = false, lines = emptyList(),
            dormant = false, dormantLabel = null, showReadings = false, reading = null, waterLabel = "Watered",
            watered = false, lookedOver = false, description = "The card", photoId = photoId,
        ),
        busy = false, status = null, leaveOutHand = null,
    )

    private fun showRound(photoId: String?, media: MediaStore) = compose.activityRule.scenario.onActivity {
        val show = PagePhotos(media, space) { false }.onCards()
        it.setContent { StiklingTheme { RoundScreen(round(photoId), actions, onClose = {}, photo = show) } }
    }

    private fun waitForDescription(text: String) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waterAt() = compose.onNodeWithText("Watered").getBoundsInRoot().top

    @Test
    fun aSlowPhotoHoldsNothingUpAndMovesNothingWhenItComes() {
        runBlocking { images.putPhoto(space, photo.id, TestPhotos.jpeg(), TestPhotos.jpeg()) }
        val ready = CompletableDeferred<Unit>()
        showRound(photo.id, object : MediaStore by images {
            override suspend fun photo(space: RecordSpace, id: String, size: PhotoSize): ByteArray? {
                ready.await()
                return images.photo(space, id, size)
            }
        })
        val before = waterAt()
        compose.onNodeWithText("Watered").performClick()
        assertEquals(listOf("water"), calls)

        ready.complete(Unit)
        waitForDescription("Photo of Fern")
        assertEquals(before, waterAt())
    }

    @Test
    fun aMissingOrDamagedPhotoLeavesTheAnswersWorking() {
        showRound(photo.id, images)
        waitForDescription("Photo unavailable on this device")
        compose.onNodeWithText("Watered").performClick()

        runBlocking { images.putPhoto(space, photo.id, "damaged".toByteArray(), "damaged".toByteArray()) }
        showRound(photo.id, images)
        waitForDescription("Photo unavailable on this device")
        compose.onNodeWithText("Watered").performClick()
        assertEquals(listOf("water", "water"), calls)
    }

    @Test
    fun withoutAPhotoThereIsOnlyTheDrawing() {
        showRound(null, images)
        assertTrue(compose.onAllNodesWithContentDescription("Photo", substring = true).fetchSemanticsNodes().isEmpty())
    }

    private fun waitFor(text: String) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun aPhotoAddedOnJustOnePlantShowsThereAlsoAfterTurningThePhone() {
        runBlocking { app.records.open().put("plants", """{"id":"${id(1)}","nickname":"Fern","madeUp":7}""") }
        compose.waitUntil(10_000) { app.sync.state.value.active != null }
        val active = app.sync.state.value.active!!
        val show = { it: MainActivity -> it.setContent { StiklingTheme { OnePlantRoute("test", active) {} } } }
        compose.activityRule.scenario.onActivity(show)
        waitFor("Looked over")

        val uri = android.net.Uri.parse("content://gallery.test/a")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(TestPhotos.jpeg()) }
        app.photos.add(listOf(uri), PhotoTarget(space, SubjectType.Plant, id(1)))
        waitFor("1 photo added.")
        waitForDescription("Photo of Fern")

        // Setting the cover changed the plant, and the first tap after it still counts
        compose.onNodeWithText("Watered").performScrollTo().performClick()
        compose.waitUntil(10_000) { runBlocking { app.records.open().list(space, "careLogs").size == 1 } }

        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity(show)
        waitForDescription("Photo of Fern")
        val plant = runBlocking { app.records.open().list(space, "plants").single() }
        assertEquals("7", plant.data["madeUp"].toString())
        assertNotNull(plant.data["coverPhotoId"])
    }

    @Test
    fun aPhotoForAPlantThatWasDeletedMeanwhileSaysThatItWaits() {
        runBlocking { app.records.open().put("plants", """{"id":"${id(1)}","nickname":"Fern"}""") }
        compose.waitUntil(10_000) { app.sync.state.value.active != null }
        val active = app.sync.state.value.active!!
        compose.activityRule.scenario.onActivity { it.setContent { StiklingTheme { OnePlantRoute("test", active) {} } } }
        waitFor("Looked over")

        val uri = android.net.Uri.parse("content://gallery.test/a")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(TestPhotos.jpeg()) }
        app.photos.add(listOf(uri), PhotoTarget(space, SubjectType.Plant, id(2)))
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(app.getString(R.string.photos_subject_gone), substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, app.photos.state.value.waiting!!.size)
        assertTrue(runBlocking { app.records.open().list(space, "photos") }.isEmpty())
    }
}
