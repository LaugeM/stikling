package app.stikling.guides

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.BundledNames
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.model.Plant
import app.stikling.plants.PlantSpeciesSection
import app.stikling.core.storage.MainSpaces
import app.stikling.pressBackInSheet
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Exercise the real plant and genus pages, not an external browser or a shared URL. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantGroupLinksTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun close() = runBlocking { app.records.close() }

    private fun visible(text: String) = ui.waitUntil(30_000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun closed(back: String) = ui.waitUntil(10_000) {
        ui.onAllNodesWithText(back).fetchSemanticsNodes().isEmpty()
    }

    @Test fun anEnglishPlantOpensReadMoreUnderAboutTheSpeciesAndReturnsToThatFold() {
        val name = "Window plant"
        runBlocking {
            app.records.open().saveLocal(listOf(record("plants",
                """{"id":"${id(17)}","nickname":"$name","genus":"Monstera","species":"deliciosa","status":"Active"}""")))
        }
        app.collectionView.value = CollectionView(MainSpaces.collection, System.nanoTime())
        ui.onNodeWithText("Plants").performClick()
        visible(name)
        ui.onNodeWithText(name).performClick()
        // Scroll the lazy profile to the card, but do NOT open "About this plant".
        ui.waitUntil(30_000) {
            runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToKey("about") }.isSuccess
        }
        visible("About the species")
        ui.onNodeWithText("Guide to aroids").assertDoesNotExist()
        ui.onNodeWithText("About the species").performScrollTo().performClick()
        ui.onAllNodesWithText("About the species").assertCountEquals(1)
        visible("Araceae")
        visible("Grows wild in")
        visible("Read more")
        visible("Guide to aroids")
        ui.onNodeWithText("Guide to aroids").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        visible("Back to $name")
        visible("Aroids")
        ui.onNodeWithText("Back to $name").performClick()
        closed("Back to $name")
        ui.onNodeWithText("Read more").assertExists()
        ui.onNodeWithText("Guide to aroids").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aDanishGenusOpensItsGuideAtDoubleTextSizeAndHardwareBackReturnsToThatEntry() {
        RuntimeEnvironment.setFontScale(2f)
        ui.onNodeWithText("Mere").performClick()
        visible("Planteordbog")
        ui.onNodeWithText("Planteordbog").performScrollTo().performClick()
        ui.waitUntil(30_000) {
            runCatching { ui.onNodeWithTag("dictionary").performScrollToNode(hasSetTextAction()) }.isSuccess
        }
        ui.onNode(hasSetTextAction()).performTextReplacement("hoya")
        val genus = hasText("Hoya") and hasClickAction() and !hasSetTextAction()
        ui.waitUntil(30_000) { runCatching { ui.onNodeWithTag("dictionary").performScrollToNode(genus) }.isSuccess }
        ui.onNode(genus).performClick()
        ui.waitUntil(30_000) {
            runCatching { ui.onNodeWithTag("dictionary-name").performScrollToNode(hasText("Guide til hoyaer")) }.isSuccess
        }
        val label = "Guide til hoyaer"
        val layout = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
        val text = layout.single()
        assertTrue(text.lineCount > 0)
        assertFalse(text.didOverflowHeight)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
        ui.onNode(hasText(label) and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()
        visible("Tilbage til Hoya")
        visible("Hoyaer")
        ui.pressBackInSheet()
        closed("Tilbage til Hoya")
        ui.onNodeWithText("Guide til hoyaer").assertIsDisplayed()
    }

    @Test fun originAndGuideShareOneFoldAndAMatchedRawGenusNeedsNoOrigin() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val reads = AtomicInteger()
        val books = BundledNames(scope) { file ->
            if (file != "plant-regions.json") throw FileNotFoundException(file)
            reads.incrementAndGet()
            """{"genera":[{"name":"Sample","family":"Araceae"},{"name":"Other","family":"Otheraceae"}]}""".byteInputStream()
        }
        val plant = mutableStateOf(Plant(id = id(2), genus = "Sample"))
        val show = mutableStateOf(true)
        try {
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    StiklingTheme {
                        Column {
                            if (show.value) PlantSpeciesSection(plant.value, null, books)
                        }
                    }
                }
            }
            visible("About the species")
            ui.onAllNodesWithText("About the species").assertCountEquals(1)
            ui.onNodeWithText("About the species").performClick()
            visible("Araceae")
            ui.onNodeWithText("Read more").assertExists()
            ui.onNodeWithText("Guide to aroids").assertExists()

            // A genus not even in the region file can match the web's list of genera.
            ui.runOnIdle { plant.value = plant.value.copy(genus = "Hoya") }
            visible("Guide to hoyas")
            ui.onNodeWithText("Araceae").assertDoesNotExist()
            ui.onAllNodesWithText("About the species").assertCountEquals(1)

            // Conversely, on a facts-only plant there is no empty Read more heading.
            ui.runOnIdle { plant.value = plant.value.copy(genus = "Other") }
            visible("Otheraceae")
            ui.onNodeWithText("Read more").assertDoesNotExist()
            ui.onNodeWithText("Guide to hoyas").assertDoesNotExist()
            assertEquals(1, reads.get())
            ui.runOnIdle { show.value = false }
            closed("About the species")
            ui.runOnIdle { show.value = true }
            visible("About the species")
            assertEquals(2, reads.get()) // Leaving the profile let go of the region index.
        } finally {
            scope.cancel()
        }
    }

    @Test fun anUncoveredGenusDoesNotEvenLeaveAnEmptyGuideFact() {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    Text("No guide for this genus")
                    GenusGuideFact("Unknown", "Apocynaceae")
                }
            }
        }
        visible("No guide for this genus")
        ui.onNodeWithText(ui.activity.getString(R.string.group_guide_fact)).assertDoesNotExist()
        ui.onNodeWithText(ui.activity.getString(R.string.group_guide_hoyas)).assertDoesNotExist()
    }
}
