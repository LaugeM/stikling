package app.stikling.photos

import android.net.Uri
import android.os.Looper
import android.os.Parcel
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.edits.SheetCopy
import app.stikling.reachItem
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.webField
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
class InboxPhotoDraftScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private fun word(res: Int) = app.getString(res)
    @After fun close() = runBlocking { app.records.close() }

    private fun waitFor(text: String) = ui.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun open(count: Int) {
        runBlocking {
            app.records.open().put("plants", """{"id":"${id(1)}","nickname":"Pip"}""")
            val uris = (1..count).map { n ->
                Uri.parse("content://gallery.test/synthetic-inbox-$n").also {
                    shadowOf(app.contentResolver).registerInputStreamSupplier(it) { ByteArrayInputStream(TestPhotos.jpeg()) }
                }
            }
            checkNotNull(app.photos.add(uris, null)).join()
        }
        waitFor(word(R.string.more))
        ui.onNodeWithText(word(R.string.more)).performClick()
        waitFor(word(R.string.photos_title))
        ui.onNodeWithText(word(R.string.photos_title)).performScrollTo().performClick()
    }
    private fun scroll(text: String) = ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))

    @Test fun twoDifferentLongNotesFitInSmallParcelAndRestoreBeforeTheReceiptIsAccepted() {
        val folder = SheetCopy.folder(app.noBackupFilesDir, MainSpaces.person)
        val owner = "synthetic-person/greenhouse"
        val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))
        val sent = "@Syntetisk blad 1\n".repeat(75_000) // each text alone exceeds the normal Binder budget
        val live = sent.replace('1', '2')
        val before = PhotoChoices(note = sent)
        before.submitPhotos(listOf(id(11)), target, id(12))
        before.editNote(live)
        val encoded = with(PhotoChoices.inboxSaver(folder, owner)) { requireNotNull(SaverScope { true }.save(before)) }
        val parcel = Parcel.obtain()
        val decoded = try {
            parcel.writeList(encoded as List<*>)
            assertTrue("Android state must only hold the two-note handle", parcel.dataSize() < 8_192)
            parcel.setDataPosition(0)
            @Suppress("DEPRECATION")
            requireNotNull(parcel.readArrayList(javaClass.classLoader))
        } finally { parcel.recycle() }
        val restored = requireNotNull(PhotoChoices.inboxSaver(folder, owner).restore(decoded))
        assertEquals(live, restored.note)
        assertEquals(id(12), restored.submittedReceipt)
        assertFalse("a receipt for the old note must not clear the new note", restored.sameEntry)
        restored.editNote(sent)
        assertTrue("the full note actually submitted was restored as well", restored.sameEntry)
        assertNull(PhotoChoices.inboxSaver(folder, "another collection").restore(decoded))
        runBlocking { restored.takeInboxCopy(folder)?.clear() }
    }

    @Test @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun headerAndSystemBackKeepTheDraftUntilTheUserLeavesAlsoAfterRotation() {
        open(1)
        val note = word(R.string.photos_note)
        scroll(note)
        ui.onNodeWithText(note).performTextInput("Syntetisk note")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor(word(R.string.plant_form_leave_no))
        ui.activityRule.scenario.recreate()
        waitFor(word(R.string.plant_form_leave_no))
        ui.onNodeWithText(word(R.string.plant_form_leave_no)).performClick()
        scroll(note)
        ui.onNodeWithText(note).assertTextContains("Syntetisk note")
        scroll(word(R.string.back))
        ui.onNodeWithText(word(R.string.back)).performClick()
        waitFor(word(R.string.plant_form_leave_yes))
        ui.onNodeWithText(word(R.string.plant_form_leave_yes)).performClick()
        waitFor(word(R.string.more))
        assertEquals(1, app.photos.state.value.waiting?.size)
        assertEquals(0, runBlocking { app.records.open().list(MainSpaces.collection, "timeline").size })
    }

    @Test fun anEditAndSystemBackInTheSameFrameCannotDiscardTheNewNote() {
        open(1)
        val note = word(R.string.photos_note)
        scroll(note)
        // Deliver the edit and system Back on the same UI turn, before a redraw can update the back guard.
        val dispatcher = ui.activity.onBackPressedDispatcher
        ui.onNode(hasText(note) and hasSetTextAction()).performSemanticsAction(SemanticsActions.SetText) { set ->
            assertTrue(set(AnnotatedString("A note before redraw")))
            dispatcher.onBackPressed()
        }
        waitFor(word(R.string.plant_form_leave_no))
        ui.onNodeWithText(word(R.string.plant_form_leave_no)).performClick()
        scroll(note)
        ui.onNodeWithText(note).assertTextContains("A note before redraw")
        assertEquals(1, app.photos.state.value.waiting.orEmpty().size)
        assertTrue(runBlocking { app.records.open().list(MainSpaces.collection, "timeline").isEmpty() })
    }

    @Test fun anotherOpenInboxesSuccessDoesNotEraseMyUnsentNoteOrResetMyTicks() {
        open(2)
        val note = word(R.string.photos_note)
        scroll(note)
        ui.onNodeWithText(note).performTextInput("Not sent from this editor")
        val ids = app.photos.state.value.waiting.orEmpty().map { it.id }
        val second = hasContentDescription("Photo 2,", substring = true)
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(second)
        ui.onNode(second).performClick().assertIsOff()
        val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))
        runBlocking { checkNotNull(app.photos.place(listOf(ids.first()), target, "Different note", null)).join() }
        waitFor("1 photo added to Pip.")
        scroll(note)
        ui.onNodeWithText(note).assertTextContains("Not sent from this editor")
        val remaining = hasContentDescription("Photo 1,", substring = true)
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(remaining)
        ui.onNode(remaining).assertIsOff()
    }

    @Test fun aMissingFileCannotAttachTheUnmeasuredNoteToOnlyPartOfItsSelection() {
        open(1)
        val shot = app.photos.state.value.waiting.orEmpty().single().id
        val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))
        runBlocking {
            checkNotNull(app.photos.placeEntry(listOf(shot, id(600)), target, "Synthetic note", null, MeasureDraft(), inboxEntryId = id(601))).join()
            assertEquals(PhotoFailure.NotSaved, app.photos.state.value.page?.failure)
            assertEquals(shot, app.photos.state.value.waiting.orEmpty().single().id)
            assertEquals(0, app.records.open().list(MainSpaces.collection, "photos").size)
            assertEquals(0, app.records.open().list(MainSpaces.collection, "timeline").size)
        }
    }

    @Test fun theFinishedReceiptCanGoStraightToTodayFromMore() {
        open(1)
        // The waiting photo is ready before the asynchronous list of destinations.
        ui.reachItem("${SubjectType.Plant.name}:${id(1)}", 10_000)
        ui.onNodeWithText("Pip").performClick().assertIsSelected()
        ui.onNodeWithText(app.resources.getQuantityString(R.plurals.photos_add, 1, 1)).performClick()
        waitFor(word(R.string.inbox_go_today))
        val placed = runBlocking { app.records.open().list(MainSpaces.collection, "photos").single() }
        assertEquals(id(1), placed.data.webField("subjectId")?.jsonPrimitive?.content)
        ui.onNodeWithText(word(R.string.inbox_go_today)).performScrollTo().performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText(word(R.string.photos_all_sorted)).fetchSemanticsNodes().isEmpty() &&
                ui.onAllNodes(isSelected() and hasText(word(R.string.today))).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
