package app.stikling.plantform

import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.MainSpaces
import app.stikling.photos.PhotoInbox
import app.stikling.photos.PhotoRound
import app.stikling.photos.PhotoTarget
import app.stikling.photos.RoundPhoto
import app.stikling.plants.OpenPages
import app.stikling.today.TodayRecords.id
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The form of a new plant whose only photo couldn't come yet, and is tried again when the app starts the next time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantFormLatePhotoTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(2), draft = true)
    private val address = Uri.parse("content://gallery.test/late")
    private val round = PhotoRound("round", target, System.currentTimeMillis(), listOf(RoundPhoto(id(5), address)))

    /** A round from before the app started. It can't be ended, since a file is where its result should go. */
    @get:Rule(order = 0) val before = object : ExternalResource() {
        override fun before() {
            shadowOf(app.contentResolver).registerInputStreamSupplier(address) { throw FileNotFoundException() }
            PhotoInbox(app).rounds.start(round)
            File(app.filesDir, "photo-inbox/missing").writeText("")
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    @After
    fun closeStore() = runBlocking { app.records.close() }

    @Test
    fun bothWaysOutAskAndThenDropThePhoto() {
        var pages by mutableStateOf(listOf("new:|${id(2)}"))
        ui.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { OpenPages(app, CollectionView(), pages, R.string.plants_back) { next -> pages = next } } }
        }
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction() and hasText("Genus")).fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(10_000) { target in app.photos.state.value.later }
        ui.waitForIdle()

        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("The photos you added here are removed too.", substring = true).assertExists()
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNodeWithContentDescription(app.getString(R.string.plants_back)).performClick()
        ui.onNodeWithText("The photos you added here are removed too.", substring = true).assertExists()
        ui.onNodeWithText("Leave").performClick()

        ui.waitUntil(10_000) { app.photos.state.value.later.isEmpty() }
        assertEquals(emptyList<String>(), pages)
        assertTrue(PhotoInbox(app).rounds.isLeft(round))
    }
}
