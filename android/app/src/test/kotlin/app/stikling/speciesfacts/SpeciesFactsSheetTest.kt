package app.stikling.speciesfacts

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.dictionary.DictionaryPage
import app.stikling.dictionary.dictionaryPath
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlinx.coroutines.runBlocking
import org.junit.After
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.core.names.PlantDictionary
import app.stikling.core.speciesfacts.*
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpeciesFactsSheetTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val app get() = ui.activity.application as StiklingApplication
    @After fun close() = runBlocking { app.records.close() }

    @Test fun anUnsurePlantOffersFactsAboutItsGenusOnly() {
        runBlocking {
            app.sync.active()
            app.records.open().put("plants", """{"id":"${id(1)}","nickname":"Synthetic desk plant","genus":"Monstera","species":"deliciosa","nameQualifier":"Sp"}""")
        }
        Restart(ui).show(app, listOf("plant:${id(1)}"))
        ui.waitUntil(20_000) { ui.onAllNodesWithText("Synthetic desk plant").fetchSemanticsNodes().isNotEmpty() }
        // Parts above the card are read later and can move it, so open it by its own action until the link is there.
        val about = hasText(ui.activity.getString(R.string.plant_page_about)) and SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)
        ui.waitUntil(20_000) {
            runCatching {
                ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToKey("about")
                ui.onNode(about).performSemanticsAction(SemanticsActions.Expand)
            }
            ui.onAllNodesWithText("About this genus").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("About this genus").assertHasClickAction()
        ui.onNodeWithText("About this species").assertDoesNotExist()
    }

    @Test fun theDictionaryOffersFactsAboutTheSpeciesItself() {
        runBlocking { app.sync.active() }
        Restart(ui).show(app, listOf(dictionaryPath(DictionaryPage.Species("Monstera", "deliciosa"))))
        ui.waitUntil(20_000) {
            ui.onAllNodesWithTag("dictionary-name").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithTag("dictionary-name").performScrollToKey("facts")
        ui.waitUntil(20_000) { ui.onAllNodesWithText("About this species").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("About this species").assertHasClickAction()
    }

    @Test fun theSheetFetchesOnlyAfterATapAndOfflineDoesNotBlockReturningToThePage() {
        val requests = AtomicInteger()
        val name = requireNotNull(FactName.of(PlantDictionary.Empty, "Synthetica", null))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme { FactsControl(name, null, "en") { _, _ ->
                requests.incrementAndGet()
                FactsAnswer.Offline
            } }
        } }
        ui.onNodeWithText("About this genus").assertExists()
        assertEquals(0, requests.get())
        ui.onNodeWithText("About this genus").performClick()
        ui.onNodeWithText("This needs a connection.").assertExists()
        ui.onNodeWithText("Close").performScrollTo().performClick()
        ui.onNodeWithText("About this genus").assertExists()
        assertEquals(1, requests.get())
    }

    @Test
    @Config(qualifiers = "en-rGB-w360dp-h640dp", fontScale = 2f)
    fun largeTypeStillReachesBothLicencesAndANonlinkedNamedSource() {
        val name = requireNotNull(FactName.of(PlantDictionary.Empty, "Synthetica", "alba"))
        val data = SpeciesFacts(FactSummary("Article as text.", "en", "https://en.wikipedia.org/wiki/Trial"),
            TrefleDetails(32, listOf(6), "Vine", listOf(FactSource("Unlinked book"))))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme { FactsControl(name, "Dawn", "da") { _, _ -> FactsAnswer.Found(data) } }
        } }
        ui.onNodeWithText("About this species").performClick()
        ui.onNodeWithText("In English").assertExists()
        ui.onNodeWithText("About the species. Dawn can look different.").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("From Wikipedia, CC BY-SA 4.0").performScrollTo().assertHasClickAction()
        ui.onNodeWithText("Data: Trefle.io (CC BY 4.0)").performScrollTo().assertHasClickAction()
        ui.onNodeWithText("Unlinked book").performScrollTo().assertHasNoClickAction()
    }
}
