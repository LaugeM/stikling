package app.stikling.photos

import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.MainSpaces
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Today says that photos didn't come along, and leads to where they can be chosen again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MissingPhotosOnTodayTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))
    private val two = "2 photos didn’t come along. Choose them again."
    private val unknown = "Some photos may not have come along. Choose them again if they’re missing."

    @After
    fun closeTheStore() = runBlocking { app.records.close() }

    private fun waitFor(text: String) = compose.waitUntil(20_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun gone(text: String) = compose.waitUntil(20_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }

    private fun plant() {
        runBlocking { app.records.open().put("plants", """{"id":"${id(1)}","nickname":"Fern"}""") }
        app.collectionView.value = CollectionView(revision = 1)
        waitFor("Just one plant")
    }

    private fun lose(count: Int = 2) {
        PhotoInbox(app).rounds.end(PhotoRound("round", target, 1, emptyList()), missing = count)
        runBlocking { app.photos.load().join() }
    }

    private fun loseNote() {
        File(app.filesDir, "photo-inbox/rounds").apply { mkdirs() }.resolve("damaged.json").writeText("{")
        PhotoInbox(app).rounds.cutOff()
        runBlocking { app.photos.load().join() }
    }

    @Test
    fun aTapOpensThePlantAndClosingItThereClosesItOnToday() {
        plant()
        lose()
        waitFor(two)
        compose.onNodeWithText(two).performClick()
        waitFor("About this plant")
        waitFor(two)
        compose.onNodeWithText("Close").performClick()
        gone(two)

        compose.onNodeWithContentDescription("Back to Today").performClick()
        waitFor("Just one plant")
        compose.onNodeWithText(two).assertDoesNotExist()
        assertTrue(PhotoInbox(app).rounds.missing().isEmpty())
    }

    @Test
    fun photosThatCouldNotBeAddedLeadToAddPhotosWhereTheyWait() {
        plant()
        val photo = Uri.parse("content://gallery.test/a")
        shadowOf(app.contentResolver).registerInputStream(photo, ByteArrayInputStream(TestPhotos.jpeg()))
        PhotoInbox(app).add(id(5), photo)
        PhotoInbox(app).rounds.end(PhotoRound("round", target, 1, emptyList()), missing = 0, PhotoFailure.NotAllowed, listOf(id(5)))
        runBlocking { app.photos.load().join() }
        val why = "You can’t change this in this collection. The owner can give you more rights."
        waitFor("$why They are waiting on the Add photos page under More.")
        compose.onNodeWithText("$why They are waiting on the Add photos page under More.").performClick()
        waitFor("$why They are still waiting.")
    }

    @Test
    fun photosForAWishLeadToAddPhotosAndNotToAPlant() = runBlocking {
        app.records.open().put("wishes", """{"id":"${id(1)}","genus":"Hoya"}""")
        val lost = MissingPhotos("round", PhotoTarget(MainSpaces.collection, SubjectType.Wish, id(1), draft = true), 2)
        assertNull(listOf(lost).pageIn(app.records.open(), MainSpaces.collection))
    }

    @Test
    fun anEmptyTodaySaysItAndLeadsToAddPhotos() {
        waitFor("Add plant")
        lose()
        loseNote()
        waitFor("$two\n$unknown")
        compose.onNodeWithText("Add plant").assertExists()
        // The plant isn't there to open
        compose.onNodeWithText("$two\n$unknown").performClick()
        waitFor("Back")
        compose.onNodeWithText("$two\n$unknown").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        gone("$two\n$unknown")

        compose.onNodeWithText("Back").performClick()
        waitFor("Add plant")
        compose.onNodeWithText("Close").assertDoesNotExist()
    }

    @Test
    fun itCanBeClosedOnTodayAndDoesNotShowInJustOnePlant() {
        plant()
        loseNote()
        waitFor(unknown)
        compose.onNodeWithText("Just one plant").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Plants").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText(unknown).assertDoesNotExist()
        compose.onNodeWithContentDescription("Back to Today").performClick()

        waitFor(unknown)
        compose.onNodeWithText("Close").performClick()
        gone(unknown)
        assertTrue(PhotoInbox(app).rounds.missing().isEmpty())
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun itIsSaidInDanish() {
        lose(1)
        loseNote()
        waitFor("1 billede kom ikke med. Vælg det igen.\nNogle billeder er måske ikke kommet med. Vælg dem igen, hvis de mangler.")
    }
}
