package app.stikling.plants

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.stikling.BundledNames
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.Plant
import app.stikling.today.TodayRecords
import java.io.FileNotFoundException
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Invented collection records; the profile flow reads the packaged books, and edge cases use in-memory books. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantSpeciesOriginTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val books = BundledNames(scope) { file ->
        when (file) {
            "plant-regions.json" -> """{"genera":[
                {"name":"Birula","family":"Birulaceae","species":{"alba":"ZZZ SWE NOR GER FRA FIN DEN AUT"}},
                {"name":"Unlisted","family":"Incertaceae","species":{}},
                {"name":"NoFamily","species":{"alba":"DEN"}}
            ]}"""
            "plant-names.json" -> """{"genera":[{"name":"Birula","family":"Birulaceae","species":["alba"]}]}"""
            "everyday-names.en.json" -> """{"language":"en"}"""
            "everyday-names.da.json" -> """{"language":"da"}"""
            else -> throw FileNotFoundException(file)
        }.byteInputStream()
    }
    private var plant by mutableStateOf(Plant(id = "sample", genus = "Birula", species = "alba"))
    private val opened = mutableListOf<String>()

    @After fun close() {
        scope.cancel()
        val app = ui.activity.application as StiklingApplication
        runBlocking { app.records.close() }
    }

    private fun show(fontScale: Float = 1f) = ui.activityRule.scenario.onActivity { activity ->
        activity.setContent {
            val density = Density(LocalDensity.current.density, fontScale)
            StiklingTheme {
                CompositionLocalProvider(LocalDensity provides density) {
                    Column(Modifier.width(270.dp).verticalScroll(rememberScrollState())) {
                        PlantSpeciesSection(plant, { opened += it }, books)
                    }
                }
            }
        }
    }

    private fun await(text: String) = ui.waitUntil(30_000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun openOrigin(title: String) {
        await(title)
        ui.onNodeWithText(title).assertHasClickAction().performScrollTo().performClick()
    }

    @Test fun plantsTabShowsTheFactsAndBackFromTheFamilyReturnsToThePlant() {
        val app = ui.activity.application as StiklingApplication
        val plant = TodayRecords.record("plants",
            """{"id":"${TodayRecords.id(4)}","nickname":"Kitchen test plant","genus":"Monstera","species":"deliciosa"}""")
        runBlocking { app.records.open().saveLocal(listOf(plant)) }
        ui.onNodeWithText("Plants").performClick()
        await("Kitchen test plant")
        ui.onNodeWithText("Kitchen test plant").performClick()
        fun scrollProfileTo(text: String) = ui.waitUntil(30_000) {
            runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text)) }.isSuccess
        }
        scrollProfileTo("About this plant")
        openOrigin("About the species")
        val family = hasText("Plant family") and hasText("Araceae") and hasClickAction()
        ui.waitUntil(30_000) { ui.onAllNodes(family).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("Grows wild in") and hasText("Guatemala", substring = true)).assertExists()
        ui.onNode(family).performScrollTo().performClick()
        ui.waitUntil(30_000) { ui.onAllNodes(hasTestTag("dictionary-genera")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Araceae").assertExists()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        scrollProfileTo("Kitchen test plant")
        ui.onNodeWithText("Kitchen test plant").assertExists()
        ui.onNodeWithContentDescription("Back to plants").assertExists()
    }

    @Test fun englishAreasOpenInPlaceAndFamilyOpensTheLocalDictionaryPage() {
        show()
        await("About the species")
        ui.onNodeWithText("Plant family").assertDoesNotExist()
        openOrigin("About the species")
        await("Austria, Denmark, Finland, France, Germany, Norway")
        ui.onNodeWithText("About the species").assertExists()
        ui.onNodeWithText("Grows wild in").assertExists()
        ui.onNodeWithText("and 2 more").performScrollTo().performClick()
        val full = "Austria, Denmark, Finland, France, Germany, Norway, Sweden, ZZZ"
        ui.onNodeWithText(full).assertExists()
        ui.onNodeWithText("About the species").performScrollTo().performClick()
        ui.onNodeWithText(full).assertDoesNotExist()
        openOrigin("About the species")
        ui.onNodeWithText(full).assertExists()
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("Birulaceae") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("Plant family") and hasText("Birulaceae") and hasClickAction()).performScrollTo().performClick()
        ui.runOnIdle { assertEquals(listOf("dictionary:family/Birulaceae"), opened.toList()) }
    }

    @Test @Config(sdk = [34], qualifiers = "da-rDK-w360dp-h800dp")
    fun danishAreasAreSortedAfterTranslationAndWrapAtTwiceTheTextSize() {
        books.preferredLanguage = { "en" } // Everyday names do not choose the language of places.
        show(fontScale = 2f)
        openOrigin("Om arten")
        await("Danmark, Finland, Frankrig, Norge, Sverige, Tyskland")
        ui.onNodeWithText("Om arten").assertExists()
        ui.onNodeWithText("Plantefamilie").assertExists()
        ui.onNodeWithText("Vokser vildt i").assertExists()
        ui.onNodeWithText("og 2 mere").performScrollTo().performClick()
        val full = "Danmark, Finland, Frankrig, Norge, Sverige, Tyskland, ZZZ, Østrig"
        val layout = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(full, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
        val block = layout.single()
        assertFalse(block.didOverflowHeight)
        assertTrue(block.lineCount > 1)
        for (line in 0 until block.lineCount) {
            assertFalse(block.isLineEllipsized(line))
            assertTrue(block.getLineRight(line) - block.getLineLeft(line) <= block.size.width + 1)
        }
    }

    @Test fun ambiguousOrMissingNameNeverRetainsAreasFromThePreviousName() {
        show()
        openOrigin("About the species")
        await("Grows wild in")
        ui.runOnIdle { plant = plant.copy(nameQualifier = NameQualifier.Sp) }
        await("Birulaceae")
        ui.onNodeWithText("Grows wild in").assertDoesNotExist()
        ui.runOnIdle { plant = plant.copy(genus = "Unlisted", nameQualifier = null) }
        await("Incertaceae")
        ui.onNodeWithText("Incertaceae").assertHasNoClickAction()
        ui.onNodeWithText("Grows wild in").assertDoesNotExist()
        ui.runOnIdle { plant = plant.copy(genus = "NoFamily") }
        await("Denmark")
        ui.onNodeWithText("Plant family").assertDoesNotExist()
        ui.runOnIdle { plant = plant.copy(genus = null) }
        ui.onNodeWithText("Grows wild in").assertDoesNotExist()
        ui.onNodeWithText("About the species").assertDoesNotExist()
    }
}
