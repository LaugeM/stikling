package app.stikling.sitter

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.model.SITTER_SHEET_ID
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The choices on the sitter sheet show on the paper at once, also when the device refuses to keep them, and the
 * person can try again. The sheet is never blocked by a choice that waits to be saved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SitterChoicesTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val key = RecordKey(space, RecordKinds.sitterSheets.name, SITTER_SHEET_ID)
    private val memory = MemoryRecordStore()
    private var fails = false

    /** The device refuses the write, as a phone with no room left does. */
    private val store = object : RecordStore by memory {
        override suspend fun saveLocal(records: List<RawRecord>) =
            if (fails) error("The database failed") else memory.saveLocal(records)
    }

    @After fun close() = runBlocking { application.records.close() }

    private fun word(id: Int) = app.activity.getString(id)

    private fun waitFor(s: String) {
        app.waitUntil(15_000) { app.onAllNodesWithText(s, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun sheet() = runBlocking { memory.find(key) }

    private fun show() {
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { SitterSheet({}, {}, openStore = { store }) } }
        }
        waitFor(word(R.string.sitter_sheet_has_meter))
    }

    @Test fun aChoiceTheDeviceCouldNotKeepIsOnThePaperAndSaveTriesAgain() {
        show()
        assertNull(sheet())
        fails = true

        app.onNode(hasText(word(R.string.sitter_sheet_has_meter)) and hasClickAction())
            .performScrollTo().performClick()

        // The paper uses the meter choice at once, though the device kept nothing
        waitFor(word(R.string.sitter_sheet_choices_not_saved))
        waitFor(word(R.string.sitter_sheet_meter))
        assertNull(sheet())
        // The sheet is not blocked: print and share are still there to use
        app.onNode(hasText(word(R.string.sitter_sheet_print)) and hasClickAction())
            .performScrollTo().assertIsEnabled()
        app.onNode(hasText(word(R.string.wishes_wishlist_share_as_text)) and hasClickAction())
            .performScrollTo().assertIsEnabled()

        // Trying again keeps it, and the warning goes
        fails = false
        app.onNode(hasText(word(R.string.plant_form_save)) and hasClickAction())
            .performScrollTo().performClick()
        app.waitUntil(15_000) { sheet()?.data?.webField("hasMeter") == JsonPrimitive(true) }
        assertEquals(JsonPrimitive("Labels"), sheet()?.data?.webField("layout"))
        app.waitUntil(15_000) {
            app.onAllNodesWithText(word(R.string.sitter_sheet_choices_not_saved)).fetchSemanticsNodes().isEmpty()
        }
        // Nothing else about the stored sheet was made up
        assertNull(sheet()?.data?.webField("deletedAt")?.takeUnless { it == JsonNull })
    }

    @Test fun aChoiceIsKeptOnTheDeviceAndTheSheetStays() {
        show()
        app.onNode(hasText(word(R.string.sitter_sheet_has_meter)) and hasClickAction())
            .performScrollTo().performClick()
        app.waitUntil(15_000) { sheet()?.data?.webField("hasMeter") == JsonPrimitive(true) }
        waitFor(word(R.string.sitter_sheet_meter))
        app.onAllNodesWithText(word(R.string.sitter_sheet_choices_not_saved)).assertCountEquals(0)
        app.onNode(hasText(word(R.string.sitter_sheet_print)) and hasClickAction())
            .performScrollTo().assertIsEnabled()
    }
}
