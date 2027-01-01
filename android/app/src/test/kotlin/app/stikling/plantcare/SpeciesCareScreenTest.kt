package app.stikling.plantcare

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real entry points, synthetic records, packaged web asset. A source may be tapped but no test opens a website. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpeciesCareScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun close() = runBlocking { app.records.close() }

    private fun seed(kind: String, data: String) = runBlocking {
        app.sync.active()
        app.records.open().saveLocal(listOf(record(kind, data)))
    }

    private fun waitFor(label: String) = ui.waitUntil(20_000) {
        ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h800dp", fontScale = 2f)
    fun anUnknownPlantHasAnUnknownPetAnswerEvenWithoutAFamilyOrGuide() {
        seed("plants", """{"id":"${id(1)}","nickname":"Prøveplanten","genus":"Testus","species":"synthetica"}""")
        Restart(ui).show(app, listOf("plant:${id(1)}"))
        waitFor("Prøveplanten")
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("about")
        waitFor(app.getString(R.string.group_guide_species))
        ui.onNodeWithText(app.getString(R.string.group_guide_species)).performScrollTo().performClick()
        waitFor("Ved ikke om den er giftig for kæledyr")
        ui.onNodeWithText("Giftig for mennesker").assertDoesNotExist()
        ui.onNodeWithText("ASPCA").assertDoesNotExist()
    }

    @Test fun aBatchReadsItsOwnSpeciesAndShowsSeparateSourceButtons() {
        seed("propagations", """{"id":"${id(2)}","nickname":"Test cutting","startedOn":"2026-03-01","genus":"Monstera","species":"deliciosa"}""")
        Restart(ui).show(app, listOf("propagation:${id(2)}"))
        waitFor("Test cutting")
        // The dictionary link above this row and the pet advice load independently.
        // Keep the row in view until the advice itself is on screen.
        ui.waitUntil(20_000) {
            ui.onNode(hasScrollToIndexAction()).performScrollToKey("species-care")
            ui.onNodeWithText("Toxic to cats and dogs").isDisplayed()
        }
        ui.onNodeWithText("ASPCA").assertHasClickAction()
        ui.onNodeWithText("Toxic to people").assertExists()
        ui.onNodeWithText("NC State Extension").assertHasClickAction()
    }

    @Test fun closedLikesAdvertisesOnlyAnAvailableOfferWithoutReplacingTheSummaryEnglish() {
        checkClosedLikes("Plants", "Add plant", "Genus", "Species", "What it likes", "Suggestion available",
            "Use", "Light it likes", "Low light")
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h800dp")
    fun closedLikesAdvertisesOnlyAnAvailableOfferWithoutReplacingTheSummaryDanish() {
        checkClosedLikes("Planter", "Tilføj plante", "Slægt", "Art", "Hvad den kan lide", "Forslag klar",
            "Brug", "Lys den kan lide", "Lidt lys")
    }

    private fun checkClosedLikes(plants: String, add: String, genus: String, species: String, likes: String,
        offered: String, use: String, light: String, lowLight: String) {
        fun type(label: String, value: String) =
            ui.onNode(hasSetTextAction() and hasText(label)).performScrollTo().performTextReplacement(value)
        val closed = hasText(likes) and SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)
        val opened = hasText(likes) and SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse)
        ui.onNode(hasText(plants) and hasClickAction()).performClick()
        waitFor(add)
        ui.onNode(hasText(add) and hasClickAction()).performClick()
        waitFor(genus)
        type(genus, "Epipremnum")
        type(species, "aureum")
        // The offer must be discoverable without first opening the fold.
        waitFor(offered)
        ui.onNode(closed and hasText(offered)).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(use).assertDoesNotExist()
        type(genus, "Testus")
        ui.onNode(closed).assertExists()
        ui.onNodeWithText(offered).assertDoesNotExist()
        type(genus, "Epipremnum")
        type(species, "aureum")
        ui.onNode(closed and hasText(offered)).performScrollTo().performClick()
        waitFor(use)
        ui.onNode(hasContentDescription(light, substring = true) and hasClickAction()).performScrollTo().performClick()
        ui.onNode(hasText(lowLight) and hasClickAction()).performClick()
        // More fields are offered, but an existing choice remains the summary.
        ui.onNode(opened).performScrollTo().performClick()
        ui.onNode(closed and hasText(lowLight)).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(offered).assertDoesNotExist()
        ui.onNode(closed).performClick()
        ui.onNodeWithText(use).assertExists()
    }

    @Test fun useFillsTheLiveFormOnlyAndPreservesAnExistingChoiceThroughRecreationAndSave() {
        val raw = """{"id":"${id(1)}","nickname":"Trial plant","genus":"Epipremnum","species":"aureum","likesLight":"Low","future":42}"""
        seed("plants", raw)
        val restart = Restart(ui)
        restart.show(app, listOf("plant:${id(1)}"))
        ui.waitUntil(20_000) { ui.onAllNodesWithContentDescription("Edit plant").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Edit plant").performClick()
        val use = ui.onNode(hasText("Use") and hasClickAction())
        waitFor("Use")
        use.performScrollTo().performClick()
        use.assertDoesNotExist()
        fun stored() = runBlocking { app.records.open().list(MainSpaces.collection, "plants").single().data }
        assertEquals(null, stored()["likesWater"])
        restart.now()
        waitFor("Genus")
        use.assertDoesNotExist()
        ui.onNode(hasText("Save") and hasClickAction()).performClick()
        ui.waitUntil(20_000) { stored()["likesWater"] == JsonPrimitive("DryOut") }
        val after = stored()
        assertEquals(JsonPrimitive("High"), after["likesHumidity"])
        assertEquals(JsonPrimitive("Low"), after["likesLight"])
        assertEquals(JsonPrimitive(42), after["future"])
    }
}
