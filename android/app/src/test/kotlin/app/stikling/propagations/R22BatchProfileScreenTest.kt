package app.stikling.propagations

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.PlantStatus
import app.stikling.core.propagations.BatchChild
import app.stikling.core.propagations.BatchWaterFacts
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w320dp-h740dp", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class R22BatchProfileScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun closeStore() = runBlocking { app.records.close() }

    @Test fun readerSeesTheIntervalWithoutAnEditActionAndChildLinkUsesItsOwnId() {
        var opened = ""
        val child = BatchChild("sprout-id", "Twig", PlantStatus.Sold, "Sold", false, true, "Host", null)
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            MaterialTheme { Column {
                BatchChildLink(child, true) { opened = it }
                BatchWaterDetails(BatchWaterFacts(LocalDate(2026,12,4),null,7,false), { it.toString() }, null)
            } }
        } }
        ui.onNodeWithText("Sold", substring = true).assertExists()
        ui.onNodeWithText("Host", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Twig", substring = true).performClick()
        ui.runOnIdle { assertEquals("sprout-id", opened) }
        ui.onNodeWithText("2026-12-04", substring = true).assertExists()
        ui.onNodeWithText("Every 7 days", substring = true).assert(hasNoClickAction())
    }

    @Test fun profileReminderOpensTheRealBatchEditorAtItsWaterField() {
        val batch = "dc220000-0000-4000-8000-000000000022"
        val draft = RawRecord.read(MainSpaces.collection, "propagations",
            """{"id":"$batch","nickname":"R22 window cutting","genus":"Testus","medium":"Water","startedOn":"2026-04-04","notes":"R22 water details"}""")
        runBlocking { app.records.open().saveLocal(listOf(draft)) }
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Search propagations")
        ui.onNode(hasScrollToIndexAction()).performScrollToKey(batch)
        ui.onNodeWithText("R22 window cutting").performClick()
        waitFor("R22 water details")
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("water-details")
        ui.onNodeWithText(app.getString(R.string.r22_batch_set_reminder), substring = true).performScrollTo().performClick()
        waitFor(app.getString(R.string.batch_form_water_change), substring = true)
        ui.onAllNodesWithText(app.getString(R.string.batch_form_water_change), substring = true)[0].assertExists()
    }

    private fun waitFor(label: String, substring: Boolean = false) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }
}
