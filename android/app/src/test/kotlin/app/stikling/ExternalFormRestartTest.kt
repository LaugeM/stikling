package app.stikling

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import app.stikling.core.storage.MainSpaces
import app.stikling.photos.ShareActivity
import app.stikling.photos.TestPhotos
import app.stikling.problems.ProblemRecords.collection
import app.stikling.receiving.ReceiveActivity
import app.stikling.reminders.ReminderNotification
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A new activity and new view models, not ActivityScenario.recreate() which keeps the old submission models. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "da-rDK-w412dp-h907dp", fontScale = 2f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExternalFormRestartTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication

    @After fun closeStore() = runBlocking { app.records.close() }

    private fun await(what: SemanticsMatcher) = ui.waitUntil(20_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }

    @Test fun decliningARestoredLinkKeepsTheActualPhotoSelectionAndTheOnePlantNote() {
        val store = runBlocking { app.records.open().also { it.collection() } }
        val photo = Uri.parse("content://gallery.test/ink")
        shadowOf(app.contentResolver).registerInputStreamSupplier(photo) { ByteArrayInputStream(TestPhotos.jpeg()) }
        runBlocking { app.photos.add(listOf(photo), null)!!.join() }
        var activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        fun send(intent: Intent) = ui.runOnIdle { activity.newIntent(intent) }
        fun tap(text: String) {
            val button = hasText(text) and hasClickAction()
            await(button)
            ui.onNode(button).performScrollTo().performClick()
        }
        try {
            tap(app.getString(R.string.round_one))
            tap(app.getString(R.string.plant_page_note))
            val field = hasSetTextAction() and hasText(app.getString(R.string.plant_page_note_text))
            await(field)
            ui.onNode(field).performTextInput("Tre rødder")
            send(Intent().putExtra(ShareActivity.EXTRA_OPEN_PHOTOS, true))
            val tile = hasContentDescription("Billede 1,", substring = true)
            await(tile)
            ui.onNode(tile).assertIsOn().performClick().assertIsOff()
            val link = "https://stikling.app/received/short"
            send(Intent().putExtra(ReceiveActivity.EXTRA_LINK, link))
            val two = hasText(app.resources.getQuantityString(R.plurals.plant_form_leave_elsewhere, 2, 2))
            await(two)

            val models = activity.get().viewModelStore
            val saved = Bundle()
            ui.runOnIdle { activity.pause().saveInstanceState(saved).stop().destroy() }
            val parcel = Parcel.obtain()
            val restored = try {
                parcel.writeBundle(saved)
                parcel.setDataPosition(0)
                checkNotNull(parcel.readBundle(MainActivity::class.java.classLoader))
            } finally { parcel.recycle() }
            ui.runOnIdle { activity = Robolectric.buildActivity(MainActivity::class.java).setup(restored) }
            assertNotSame(models, activity.get().viewModelStore)
            await(two)
            // Back or "stay" means the link is consumed, not postponed until after we close Add photos.
            ui.onNodeWithText("Bliv her").performClick()
            ui.onNode(tile).assertIsOff()
            ui.onNodeWithText(link).assertDoesNotExist()
            ui.runOnIdle { activity.get().onBackPressedDispatcher.onBackPressed() }
            // Only the restored inbox selection is being left now. The covered note stays open.
            await(hasText(app.getString(R.string.plant_form_leave_text)) and hasAnyAncestor(isDialog()))
            ui.onAllNodes(isDialog()).assertCountEquals(1)
            ui.onNodeWithText(app.getString(R.string.plant_form_leave_yes)).performClick()
            await(hasText("Tre rødder"))
            ui.onNodeWithText(link).assertDoesNotExist()
            send(Intent().putExtra(ReminderNotification.EXTRA_OPEN_TODAY, true))
            await(hasText("Forlad uden at gemme?"))
            ui.onNodeWithText("Forlad").performClick()
            await(hasText(app.getString(R.string.plants)))
            ui.onNodeWithText(link).assertDoesNotExist()
            ui.onNodeWithText("Forlad uden at gemme?").assertDoesNotExist()
            assertEquals(1, app.photos.state.value.waiting.orEmpty().size)
            assertEquals(0, runBlocking { store.list(MainSpaces.collection, "timeline").size })
        } finally {
            activity.pause().stop().destroy()
        }
    }
}
