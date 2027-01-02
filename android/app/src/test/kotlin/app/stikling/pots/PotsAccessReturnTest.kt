package app.stikling.pots

import android.Manifest
import android.app.Activity
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.awaitUiSignal
import app.stikling.core.care.SubjectType
import app.stikling.core.photos.Crop
import app.stikling.core.photos.photoCrop
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.PhotoSize
import app.stikling.photos.TestPhotos
import app.stikling.testStatus
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real MainActivity and its Supplies stack; only the membership update and camera result are simulated. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", application = PotViewerApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PotsAccessReturnTest : PotRoleTest() {
    private val app get() = ui.activity.application as StiklingApplication
    private fun word(id: Int) = app.getString(id)
    private fun tap(id: Int) = ui.onNode(hasText(word(id)) and hasClickAction()).performScrollTo().performClick()

    private fun role(member: ActiveRecords, next: CollectionRole) = ui.runOnIdle {
        val state = app.testStatus()
        state.value = state.value.copy(active = member.copy(role = next))
    }

    private fun editor(): ActiveRecords {
        ui.awaitUiSignal("Local synthetic membership", 15_000) {
            val state = app.sync.state.value
            state.localLoaded && state.active?.role == CollectionRole.Viewer
        }
        return checkNotNull(app.sync.state.value.active).also { role(it, CollectionRole.Editor) }
    }

    private fun gridLink(label: Int) {
        val link = hasText(word(label)) and hasClickAction()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(link)
        ui.onNode(link).performClick()
    }

    private fun suppliesPots(throughStock: Boolean) {
        ui.onNodeWithText(word(R.string.more)).performClick()
        ui.awaitNode(hasText(word(R.string.more_all_supplies)))
        tap(R.string.more_all_supplies)
        ui.awaitNode(hasText(word(R.string.supplies_supplies_supplies_intro)))
        if (throughStock) {
            gridLink(R.string.supplies_stock_shopping_stock_link)
            ui.awaitNode(hasText(word(R.string.supplies_stock_stock_intro)))
        }
        gridLink(R.string.pots_title)
    }

    @Test fun suppliesKeepsTheTypedPotAndTheSameCameraPhotoUntilEditingReturns() {
        val member = editor()
        suppliesPots(throughStock = false)
        ui.awaitNode(hasText(word(R.string.pots_empty_nursery)))
        tap(R.string.pots_add_nursery)
        val width = hasSetTextAction() and hasText(app.getString(R.string.pots_across_top, "cm"))
        ui.onNode(width).performScrollTo().performTextReplacement("13.5")
        ui.activityRule.scenario.onActivity { activity ->
            shadowOf(activity.application).grantPermissions(Manifest.permission.CAMERA)
            activity.photoLaunchers.addressOf = { file -> Uri.parse("content://camera.test/${file.name}") }
        }
        tap(R.string.photos_add_one)
        ui.onNodeWithText(word(R.string.photos_take)).performClick()
        ui.activityRule.scenario.onActivity { activity ->
            val camera = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
            assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, camera.intent.action)
            File(activity.filesDir, "photo-camera").listFiles()!!.single().writeBytes(TestPhotos.jpeg())
            activity.activityResultRegistry.dispatchResult(camera.requestCode, Activity.RESULT_OK, null)
        }
        ui.awaitUiSignal("Camera picture waiting for the form", 15_000) {
            app.photos.state.value.let { it.busy.isEmpty() && it.waiting?.size == 1 }
        }
        val waiting = app.photos.state.value.waiting!!.single()
        assertEquals(SubjectType.Pot, waiting.draftType)
        assertNotNull(waiting.draft)
        fun rows(kind: String) = runBlocking { app.records.open().list(member.space, kind) }

        for (restricted in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            role(member, restricted)
            ui.awaitNode(hasText(word(R.string.pots_draft_held)))
            ui.onNode(width).assertDoesNotExist()
            ui.onNodeWithText(word(R.string.pots_submit_add_pot)).assertDoesNotExist()
            ui.onNodeWithText(word(R.string.photos_add_one)).assertDoesNotExist()
            assertTrue(rows("pots").isEmpty() && rows("photos").isEmpty())
            val held = app.photos.state.value.waiting!!.single()
            assertEquals(waiting.draft, held.draft)
            assertEquals(waiting.id, held.id)
            assertTrue(held.full.isFile)
            role(member, CollectionRole.Editor)
            ui.awaitNode(width)
            ui.onNode(width).assertTextContains("13.5")
        }
        tap(R.string.pots_submit_add_pot)
        ui.awaitUiSignal("A pot and its own waiting photo have been written", 15_000) {
            rows("pots").size == 1 && rows("photos").size == 1
        }
        val pot = rows("pots").single()
        val photo = rows("photos").single()
        assertEquals("13.5", pot.data.webField("topCm")?.jsonPrimitive?.content)
        assertEquals(waiting.id, photo.key.id)
        assertEquals(JsonPrimitive(pot.key.id), photo.data.webField("subjectId"))
        assertTrue(runBlocking { app.media.hasPhoto(member.space, photo.key.id, PhotoSize.Full) })
    }

    @Test fun stockPotsHidesThePhotoButRestoresItsUnsavedZoomAndBothPositions() {
        val member = editor()
        val pot = "ac100000-0000-4000-8000-000000000011"
        val photo = "ac100000-0000-4000-8000-000000000012"
        val picture = RawRecord.read(member.space, "photos", """{"id":"$photo","subjectType":"Pot","subjectId":"$pot",
            "description":"Synthetic painted band","takenAt":"2026-03-01T10:00:00Z"}""")
        runBlocking {
            app.records.open().saveLocal(listOf(picture, RawRecord.read(member.space, "pots",
                """{"id":"$pot","name":"Synthetic bowl","group":"Inner","topCm":13,"owned":1,"coverPhotoId":"$photo"}""")))
            val jpeg = TestPhotos.jpeg()
            app.media.putPhoto(member.space, photo, jpeg, jpeg, queue = false)
        }
        suppliesPots(throughStock = true)
        val size = hasText("13 cm", substring = true) and hasClickAction()
        ui.awaitNode(size)
        ui.onNode(size).performScrollTo().performClick()
        val album = hasText("Photos of", substring = true) and hasClickAction()
        ui.awaitNode(album)
        ui.onNode(album).performClick()
        ui.awaitNode(hasText(word(R.string.viewer_frame)))
        tap(R.string.viewer_frame)
        val sliders = listOf(R.string.viewer_zoom to 2f, R.string.viewer_horizontal to .4f, R.string.viewer_vertical to .6f)
        fun value(label: Int) = ui.onNodeWithContentDescription(word(label)).fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current
        ui.awaitNode(hasContentDescription(word(R.string.viewer_zoom)))
        for ((label, n) in sliders) {
            ui.onNodeWithContentDescription(word(label)).performSemanticsAction(SemanticsActions.SetProgress) { it(n) }
            assertEquals(n, value(label), .002f)
        }

        fun stored() = runBlocking { app.records.open().find(picture.key)!!.data }
        role(member, CollectionRole.Viewer)
        ui.awaitNode(hasText(word(R.string.pots_draft_held)) and hasAnyAncestor(isDialog()))
        for ((label, _) in sliders) ui.onNodeWithContentDescription(word(label)).assertDoesNotExist()
        ui.onNodeWithContentDescription("Synthetic painted band").assertDoesNotExist()
        ui.onNodeWithText(word(R.string.rooms_save)).assertDoesNotExist()
        ui.onNodeWithText(word(R.string.pots_gone)).assertDoesNotExist()
        assertNull(stored().photoCrop())

        // No reopening, cancelling or saving while read-only. Restore exactly the edited frame.
        role(member, CollectionRole.Editor)
        ui.awaitNode(hasContentDescription(word(R.string.viewer_zoom)))
        for ((label, n) in sliders) assertEquals(n, value(label), .002f)
        tap(R.string.rooms_save)
        ui.awaitUiSignal("Frame committed to the same picture", 15_000) { stored().photoCrop() != null }
        assertEquals(Crop(.4, .6, 2.0), stored().photoCrop())
    }
}
