package app.stikling.pots

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.storage.isDeleted
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PotPictureEditorScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    @After fun close() = runBlocking { app.records.close() }
    private fun word(key: Int) = app.getString(key)

    private fun openSize() {
        ui.onNodeWithText(word(R.string.more)).performClick()
        ui.onNodeWithText(word(R.string.pots_title)).performScrollTo().performClick()
        val size = hasText("13 cm", substring = true)
        ui.awaitNode(size)
        ui.onNode(size).performScrollTo().performClick()
    }

    private fun openPictures() {
        val link = hasText("Photos of", substring = true) and hasClickAction()
        ui.awaitNode(link)
        ui.onNode(link).performClick()
    }

    @Test fun morePotsSavesTheDescriptionAndCancelsTheFrameWithoutTouchingOtherFields() {
        val pot = "ac000000-0000-4000-8000-000000000001"
        val id = "ac000000-0000-4000-8000-000000000002"
        val photo = RawRecord.read(space, "photos", """{"id":"$id","subjectId":"$pot","subjectType":"Pot","description":"Ink",
            "future":43,"takenAt":"2026-03-01T10:00:00Z"}""")
        ui.waitUntil(20_000) { ui.onAllNodes(isRoot()).fetchSemanticsNodes(); app.sync.state.value.active?.space == space }
        val mark = RawRecord.read(space, "photoMarkups", """{"id":"ac000000-0000-4000-8000-000000000003",
            "photoId":"$id","shape":"Circle","label":"Synthetic glaze","createdAt":"2026-03-01T10:01:00Z"}""")
        runBlocking { app.records.open().saveLocal(listOf(photo, mark, RawRecord.read(space, "pots",
            """{"id":"$pot","name":"Synthetic pot","group":"Inner","topCm":13,"owned":1}"""))) }
        openSize()
        openPictures()
        ui.awaitNode(hasText(word(R.string.viewer_hide)))
        ui.onNodeWithText(word(R.string.viewer_hide)).performScrollTo().performClick()
        ui.onNodeWithText(word(R.string.viewer_show)).performScrollTo().performClick()
        ui.onNodeWithText(word(R.string.pot_photo_edit_description)).performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("Green glaze")
        ui.onNodeWithText(word(R.string.rooms_save)).performClick()
        ui.awaitNode(hasText("Green glaze"))
        val saved = runBlocking { app.records.open().find(photo.key)!!.data }
        assertEquals(JsonPrimitive("Green glaze"), saved.webField("description"))
        assertEquals(JsonPrimitive(43), saved["future"])
        ui.onNodeWithText(word(R.string.viewer_frame)).performScrollTo().performClick()
        ui.awaitNode(hasText(word(R.string.viewer_zoom)))
        ui.onNodeWithText(word(R.string.rooms_cancel)).performClick()
        assertEquals(saved, runBlocking { app.records.open().find(photo.key)!!.data })
    }

    private val pot = "ac100000-0000-4000-8000-000000000001"
    private val cover = "ac100000-0000-4000-8000-000000000002"
    private val other = "ac100000-0000-4000-8000-000000000003"
    private fun photo(id: String, day: String, description: String) = RawRecord.read(space, "photos",
        """{"id":"$id","subjectType":"Pot","subjectId":"$pot","takenAt":"${day}T10:00:00Z","description":"$description",
            "receivedHistoryId":${if (id == other) "\"ac100000-0000-4000-8000-000000000009\"" else "null"}}""")

    private fun twoPhotos() {
        ui.waitUntil(20_000) { ui.onAllNodes(isRoot()).fetchSemanticsNodes(); app.sync.state.value.active?.space == space }
        runBlocking { app.records.open().saveLocal(listOf(
            RawRecord.read(space, "pots", """{"id":"$pot","name":"Made up","group":"Inner","topCm":13,"owned":1,"coverPhotoId":"$cover"}"""),
            photo(cover, "2026-03-03", "The synthetic cover"), photo(other, "2026-03-01", "The second synthetic photo"),
        )) }
        openSize()
    }

    @Test fun secondPhotoSurvivesCancelSaveAndReorderingAndNavigationWraps() {
        twoPhotos()
        openPictures()
        fun turn(label: Int) = ui.onNodeWithContentDescription(word(label)).performScrollTo().performClick()
        val second = hasText("The second synthetic photo")
        ui.awaitNode(hasText("The synthetic cover"))
        turn(R.string.plant_page_photo_previous) // first → last
        ui.awaitNode(second)
        turn(R.string.plant_page_photo_next) // last → first
        ui.awaitNode(hasText("The synthetic cover"))
        turn(R.string.plant_page_photo_next)
        ui.awaitNode(second)
        ui.onNodeWithText(word(R.string.viewer_frame)).performScrollTo().performClick()
        ui.awaitNode(hasText(word(R.string.viewer_zoom)))
        ui.onNodeWithText(word(R.string.rooms_cancel)).performClick()
        ui.awaitNode(second)
        ui.onNodeWithText(word(R.string.pot_photo_edit_description)).performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("Still the second photo")
        // A pull changes presentation order, not the photo under the form.
        runBlocking { app.records.open().saveLocal(listOf(photo(other, "2026-03-06", "The second synthetic photo"))) }
        app.collectionView.value = CollectionView(space, revision = app.collectionView.value.revision + 1)
        ui.onNodeWithText(word(R.string.rooms_save)).performClick()
        ui.awaitNode(hasText(word(R.string.viewer_frame)) and hasClickAction())
        ui.awaitNode(hasText("Still the second photo"))
        fun caption(id: String) = runBlocking { app.records.open().list(space, "photos").single { it.key.id == id }.data.webField("description") }
        assertEquals(JsonPrimitive("Still the second photo"), caption(other))
        assertEquals(JsonPrimitive("The synthetic cover"), caption(cover))
    }

    @Test fun editOffersRemovalOnlyForThePhotoNotKeptByReceivedHistory() {
        twoPhotos()
        ui.onNodeWithText(word(R.string.rooms_edit)).performScrollTo().performClick()
        ui.awaitNode(hasText(word(R.string.pots_edit_pot)))
        val remove = hasContentDescription(word(R.string.plant_form_photo_remove)) and hasClickAction()
        ui.onAllNodes(remove).assertCountEquals(1)
        ui.onNode(remove).performScrollTo().performClick()
        ui.onNodeWithText(word(R.string.rooms_save)).performScrollTo().performClick()
        ui.waitUntil(20_000) { ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            runBlocking { app.records.open().list(space, "photos").single { it.key.id == cover }.isDeleted() } }
        val kept = runBlocking { app.records.open().list(space, "photos").single { it.key.id == other } }
        assertFalse(kept.isDeleted())
        assertEquals(JsonPrimitive("The second synthetic photo"), kept.data.webField("description"))
    }
}
