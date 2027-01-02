package app.stikling.photos

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.awaitNode
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.plants.OpenPages
import app.stikling.pressBackInSheet
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.MainSpaces
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoEntryMeasurementsScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val restart = Restart(ui)
    private val space = MainSpaces.collection
    @After fun close() = runBlocking { app.records.close() }
    private fun all(kind: String) = runBlocking { app.records.open().list(space, kind) }
    private fun waitFor(condition: () -> Boolean) = ui.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun pick(type: SubjectType) {
        val subject = PhotoTarget(space, type, id(41))
        val kind = if (type == SubjectType.Plant) "plants" else "propagations"
        runBlocking { app.records.open().put(kind, """{"id":"${subject.id}","nickname":"Pip"}""") }
        waitFor { app.sync.state.value.active?.space == space }
        restart.show { AddPhoto(subject) }
        chooseAndMeasure()
        // The app knows about the photo before the sheet has drawn it, and until then the sheet has nothing to ask about
        val save = hasText(app.getString(R.string.photo_entry_keep)) and hasClickAction() and isEnabled()
        waitFor { ui.onAllNodes(save).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun choosePhoto() {
        ui.onNodeWithText("Add a photo").performClick()
        ui.onNodeWithText("Choose from gallery").performClick()
        val uri = Uri.parse("content://gallery.test/photo-entry")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(TestPhotos.jpeg()) }
        ui.activityRule.scenario.onActivity {
            val request = shadowOf(it).nextStartedActivityForResult
            it.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, Intent().setData(uri))
        }
        // The sheet locks Cancel and hides its question while the photo is still being received.
        waitFor { app.photos.state.value.run { busy.isEmpty() && waiting?.any { it.draft != null } == true } }
    }

    private fun chooseAndMeasure(drawn: Boolean = true) {
        choosePhoto()
        // The app knows about the photo before the sheet has drawn it, and the tap has to wait for what moves the page
        val save = hasText(app.getString(R.string.photo_entry_keep)) and hasClickAction() and isEnabled()
        if (drawn) waitFor { ui.onAllNodes(save).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Measure").performScrollTo().performClick()
    }

    @Test
    @Config(sdk = [34], qualifiers = "en-rGB-w960dp-h907dp")
    fun plantPhotoAndReadingFollowTheProfileAcrossBothLayoutsAndRecreation() {
        val plant = id(41)
        runBlocking { app.records.open().put("plants", """{"id":"$plant","nickname":"Pip"}""") }
        waitFor { app.sync.state.value.active?.space == space }
        val width = mutableStateOf(412.dp)
        restart.show {
            Box(Modifier.width(width.value)) {
                OpenPages(app, CollectionView(), listOf("plant:$plant"), R.string.back) {}
            }
        }
        val lists = ui.onAllNodes(hasScrollToIndexAction())
        waitFor { lists.fetchSemanticsNodes().isNotEmpty() }
        lists[0].performScrollToNode(hasText("Add a photo"))
        chooseAndMeasure()
        val height = hasSetTextAction() and hasText("Height (cm)")
        ui.onNode(height).performScrollTo().performTextInput("7,5")
        val pending = app.photos.state.value.waiting!!.single()
        ui.runOnIdle { width.value = 900.dp }
        waitFor { lists.fetchSemanticsNodes().size >= 2 }
        ui.onNode(height).assertTextContains("7,5")
        restart.stop()
        width.value = 412.dp
        restart.start()
        waitFor { ui.onAllNodes(height).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(height).assertTextContains("7,5")
        assertEquals(pending.draft, app.photos.state.value.waiting!!.single().draft)
        ui.onNodeWithText("Add to history").assertIsEnabled().performClick()
        waitFor { app.photos.state.value.button?.added == 1 }
        val photo = all("photos").single()
        assertEquals(pending.id, photo.key.id)
        assertEquals(plant, photo.data.getValue("subjectId").jsonPrimitive.content)
        assertEquals(7.5, all("measurements").single().data.getValue("value").jsonPrimitive.content.toDouble(), 0.0)
    }

    @Test fun galleryAndDecimalSurviveAProcessRestartThenSaveToTheSamePropagationEntry() {
        pick(SubjectType.Propagation)
        ui.onNode(hasSetTextAction() and hasText("Height (cm)")).performScrollTo().performTextInput("7,5")
        val photoId = app.photos.state.value.waiting!!.single().id
        restart.now()
        ui.onNode(hasSetTextAction() and hasText("Height (cm)")).assertTextContains("7,5")
        ui.onNodeWithText("Add to history").assertIsEnabled().performClick()
        waitFor { app.photos.state.value.button?.added == 1 }
        val photo = all("photos").single()
        val entry = all("timeline").single()
        val measure = all("measurements").single()
        assertEquals(photoId, photo.key.id)
        assertEquals("Propagation", photo.data.getValue("subjectType").jsonPrimitive.content)
        assertEquals(entry.key.id, measure.data.getValue("entryId").jsonPrimitive.content)
        assertEquals(7.5, measure.data.getValue("value").jsonPrimitive.content.toDouble(), 0.0)
    }

    @Test fun deferredPropagationPhotoAndLostAccessEachBlockSavingWithoutClearingTheReading() {
        val subject = PhotoTarget(space, SubjectType.Propagation, id(41))
        val launchers = ui.activity.photoLaunchers
        val shown = mutableStateOf(PhotosState())
        val editor = mutableStateOf(true)
        restart.show { subjectPhotoEntry(subject, app, launchers, shown.value, editor.value, editor.value)(Modifier) }
        chooseAndMeasure(drawn = false)
        val height = hasSetTextAction() and hasText("Height (cm)")
        ui.onNode(height).performScrollTo().performTextInput("7,5")
        waitFor { app.photos.state.value.busy.isEmpty() }
        val imported = app.photos.state.value
        val form = subject.copy(id = checkNotNull(imported.waiting!!.single().draft), draft = true)
        ui.runOnIdle { shown.value = imported.copy(later = setOf(form)) }
        ui.onNodeWithText("Add to history").assertIsNotEnabled()
        ui.onNodeWithText("Try again").assertIsEnabled()
        ui.runOnIdle {
            editor.value = false
            shown.value = imported
        }
        ui.onNodeWithText("Add to history").assertIsNotEnabled()
        ui.runOnIdle { editor.value = true }
        ui.onNode(height).assertTextContains("7,5")
        ui.onNodeWithText("Add to history").assertIsEnabled()
    }

    @Test fun invalidLeafCountKeepsBothInputsUntilLeavingIsExplicitlyConfirmed() {
        pick(SubjectType.Plant)
        ui.onNode(hasSetTextAction() and hasText("Leaves")).performScrollTo().performTextInput("1,5")
        ui.onNodeWithText("Add to history").assertIsEnabled().performClick()
        ui.onNodeWithText("A count has to be a whole number.").assertExists()
        ui.onNode(hasSetTextAction() and hasText("Leaves")).assertTextContains("1,5")
        assertEquals(1, app.photos.state.value.waiting!!.size)
        assertTrue(all("photos").isEmpty() && all("measurements").isEmpty())
        ui.onNodeWithText("Cancel").performScrollTo().assertIsDisplayed()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor { ui.onAllNodesWithText("Leave").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Leave").assertIsDisplayed()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor { app.photos.state.value.waiting?.isEmpty() == true }
        assertTrue(all("photos").isEmpty() && all("timeline").isEmpty() && all("measurements").isEmpty())
    }

    @Test fun backAndCancelShareOneQuestion() {
        pick(SubjectType.Plant)
        ui.pressBackInSheet()
        ui.awaitNode(hasText("Leave"))
        // The dialog covers Cancel for a finger, but not for a tap that was already on its way.
        ui.onNodeWithText("Cancel").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.onAllNodesWithText("Leave").assertCountEquals(1)
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNodeWithText("Leave").assertDoesNotExist()
        assertEquals(1, app.photos.state.value.waiting!!.size)
    }

    /** Low enough that the sheet scrolls. On a higher screen it grows upwards, and nothing below the photo moves anyway. */
    @Config(sdk = [34], qualifiers = "en-rGB-w412dp-h420dp")
    @Test fun nothingBelowThePhotoMovesWhenItsPictureArrives() {
        val subject = PhotoTarget(space, SubjectType.Plant, id(41))
        val shown = mutableStateOf(PhotosState(waiting = emptyList()))
        val launchers = ui.activity.photoLaunchers
        restart.show { subjectPhotoEntry(subject, app, launchers, shown.value, true, true)(Modifier) }
        choosePhoto()
        val ready = app.photos.state.value
        // A picture that can't be read stands for one that hasn't been read yet
        val unread = ready.waiting!!.map { it.copy(folder = java.io.File(it.folder, "not-there")) }
        ui.runOnIdle { shown.value = ready.copy(waiting = unread) }
        ui.awaitNode(hasText("Measure"))
        val picture = hasContentDescription("Photo 1", substring = true)
        ui.onNode(picture).assertDoesNotExist()
        ui.onNodeWithText("Measure").performScrollTo()
        val before = ui.onNodeWithText("Measure").fetchSemanticsNode().positionInRoot.y

        ui.runOnIdle { shown.value = ready }
        ui.awaitNode(picture)
        assertEquals(before, ui.onNodeWithText("Measure").fetchSemanticsNode().positionInRoot.y, 0.5f)
    }

    @Test fun oneBackDuringReceiptAsksOnceWhenThePhotoIsReady() = backBeforePhotoIsDrawn(receiving = true)

    @Test fun oneBackOnTheOldEmptyFrameDoesNotDropTheIncomingPhoto() = backBeforePhotoIsDrawn(receiving = false)

    private fun backBeforePhotoIsDrawn(receiving: Boolean) {
        val subject = PhotoTarget(space, SubjectType.Plant, id(41))
        val shown = mutableStateOf(PhotosState(waiting = emptyList()))
        val launchers = ui.activity.photoLaunchers
        restart.show { subjectPhotoEntry(subject, app, launchers, shown.value, true, true)(Modifier) }
        choosePhoto()
        val ready = app.photos.state.value
        val photo = ready.waiting!!.single { it.draft != null }
        val form = subject.copy(id = checkNotNull(photo.draft), draft = true)
        if (receiving) ui.runOnIdle { shown.value = shown.value.copy(busy = mapOf(form to 1)) }
        ui.onNodeWithText("Add to history").assertIsNotEnabled()
        ui.pressBackInSheet()
        ui.onNodeWithText("Leave").assertDoesNotExist()
        ui.onNodeWithText("Add to history").assertExists()

        ui.runOnIdle { shown.value = ready }
        waitFor { ui.onAllNodesWithText("Leave").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Cancel").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.onAllNodesWithText("Leave").assertCountEquals(1)
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNodeWithText("Add to history").assertIsEnabled()
        assertEquals(listOf(photo.id), app.photos.state.value.waiting!!.map { it.id })
        assertTrue(all("photos").isEmpty() && all("timeline").isEmpty() && all("measurements").isEmpty())
    }

    @Test fun oneBackOnTheOldUnreadFrameLeavesAfterTheKnownEmptyInboxIsDrawn() {
        val subject = PhotoTarget(space, SubjectType.Plant, id(41))
        val shown = mutableStateOf(PhotosState()) // The displayed frame has not read its inbox yet.
        val launchers = ui.activity.photoLaunchers
        restart.show { subjectPhotoEntry(subject, app, launchers, shown.value, true, true)(Modifier) }
        ui.onNodeWithText("Add a photo").performClick()
        ui.onNodeWithText("Choose from gallery").performClick()
        val uri = Uri.parse("content://gallery.test/not-a-picture")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(byteArrayOf(1, 2)) }
        ui.activityRule.scenario.onActivity {
            val request = shadowOf(it).nextStartedActivityForResult
            it.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, Intent().setData(uri))
        }
        waitFor { app.photos.state.value.run { busy.isEmpty() && waiting?.isEmpty() == true && button?.target?.draft == true } }
        ui.onNodeWithText("Add to history").assertIsNotEnabled()
        ui.pressBackInSheet()
        ui.runOnIdle { shown.value = app.photos.state.value }
        waitFor { ui.onAllNodesWithText("Add to history").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Leave").assertDoesNotExist()
        ui.onNodeWithText("Add a photo").assertIsEnabled()
        assertTrue(app.photos.state.value.waiting!!.isEmpty())
        assertTrue(all("photos").isEmpty() && all("timeline").isEmpty() && all("measurements").isEmpty())
    }

    @Test fun cancellingAfterRestartWithUnreadOrFailedInboxStillAsksBeforeDroppingOnlyItsPhotos() {
        val subject = PhotoTarget(space, SubjectType.Plant, id(41))
        runBlocking {
            app.records.open().put("plants", """{"id":"${subject.id}","nickname":"Pip"}""")
            app.photos.add(listOf(Uri.parse("content://gallery.test/unrelated").also {
                shadowOf(app.contentResolver).registerInputStreamSupplier(it) { ByteArrayInputStream(TestPhotos.jpeg()) }
            }), null)!!.join()
        }
        val loose = app.photos.state.value.waiting!!.single().id
        waitFor { app.sync.state.value.active?.space == space }
        // Keep the screen's initial inbox read pending while the real queue finishes receiving a photo.
        val shown = mutableStateOf(PhotosState())
        val launchers = ui.activity.photoLaunchers
        restart.show { subjectPhotoEntry(subject, app, launchers, shown.value, true, true)(Modifier) }
        ui.onNodeWithText("Add a photo").performClick()
        ui.onNodeWithText("Choose from gallery").performClick()
        val uri = Uri.parse("content://gallery.test/private")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(TestPhotos.jpeg()) }
        ui.activityRule.scenario.onActivity {
            val request = shadowOf(it).nextStartedActivityForResult
            it.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, Intent().setData(uri))
        }
        waitFor { app.photos.state.value.waiting?.any { it.draft != null } == true }
        val kept = app.photos.state.value.waiting!!.single { it.draft != null }.id
        restart.now()
        ui.onNodeWithText("Cancel").performScrollTo().performClick()
        ui.onNodeWithText("Leave").assertExists()
        assertTrue(app.photos.state.value.waiting!!.any { it.id == kept })
        ui.onNodeWithText("Keep editing").performClick()

        ui.runOnIdle { shown.value = PhotosState(readFailed = true) }
        ui.onNodeWithText("Cancel").performScrollTo().performClick()
        ui.onNodeWithText("Leave").assertExists()
        assertTrue(app.photos.state.value.waiting!!.any { it.id == kept })
        ui.onNodeWithText("Leave").performClick()
        waitFor { app.photos.state.value.waiting?.map { it.id } == listOf(loose) }
        assertTrue(all("photos").isEmpty() && all("measurements").isEmpty())
    }

    @Test fun cancellingTheInitialPickerWithAKnownEmptyInboxNeedsNoDiscardDialog() {
        val subject = PhotoTarget(space, SubjectType.Plant, id(41))
        runBlocking { app.records.open().put("plants", """{"id":"${subject.id}","nickname":"Pip"}""") }
        waitFor { app.sync.state.value.active?.space == space }
        restart.show { AddPhoto(subject) }
        ui.onNodeWithText("Add a photo").performClick()
        ui.onNodeWithText("Choose from gallery").performClick()
        ui.activityRule.scenario.onActivity {
            val request = shadowOf(it).nextStartedActivityForResult
            it.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_CANCELED, null)
        }
        waitFor { ui.onAllNodesWithText("Add to history").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Leave").assertDoesNotExist()
        ui.onNodeWithText("Add a photo").assertIsEnabled()
        assertTrue(all("photos").isEmpty() && all("measurements").isEmpty())
    }

}
