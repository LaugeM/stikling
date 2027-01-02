package app.stikling.sitter

import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.core.care.*
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment
import app.stikling.labels.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SitterAndLabelsEntryTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun waitFor(s: String) {
        app.waitUntil(15_000) {
            app.onAllNodesWithText(s, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun printedInstructionsAreTextAndCannotLoadExternalContent() {
        val words = SitterAndroidWords(app.activity, java.util.Locale.UK, PlantFormUnits())
        val page =
            SitterPage(
                SitterChoices(),
                null,
                "Title",
                "Header",
                "<img src='https://invalid.example/'>",
                SitterBox(emptyList(), emptyList(), null),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                false,
            )
        val ink = sitterPdfRows(page, words).flatten()
        // Markup is only a text run on the PDF canvas. The image pipeline takes a supplied bitmap, never a URL.
        org.junit.Assert.assertTrue(ink.any { it.text == "<img src='https://invalid.example/'>" })
        org.junit.Assert.assertTrue(ink.all { it.photo == null })
    }

    @Test
    fun printedCardsStandInAGridWithThePhotoOnlyWhenPhotosAreShown() {
        val words = SitterAndroidWords(app.activity, java.util.Locale.UK, PlantFormUnits())
        val card =
            SitterCard(
                SitterCandidate("p1", true, "Hoya", null, true, false, null),
                "Hoya <1>", null, null, null, null, "photo1", null, null, null, null, null, null,
                "A".repeat(200), null, emptyList(), false,
            )
        fun page(choices: SitterChoices) =
            SitterPage(
                choices, null, "Title", "Header", null, SitterBox(emptyList(), emptyList(), null), emptyList(),
                emptyList(), listOf(SitterGroup("Hall", listOf(card, card))), emptyList(), emptyList(), false,
            )
        val photo = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
        val photos = mapOf("photo1" to photo)
        val cards = sitterPdfRows(page(SitterChoices()), words, photos).single { it.size == 2 }
        assertEquals(2, cards.size)
        org.junit.Assert.assertTrue(cards.all { it.photo === photo && it.text.startsWith("Hoya <1>") })
        org.junit.Assert.assertTrue(cards.all { it.text.contains("A".repeat(200)) })
        org.junit.Assert.assertTrue(sitterPdfRows(page(SitterChoices(hidePhotos = true)), words, photos).flatten().all { it.photo == null })
    }

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h480dp")
    fun turningThePhoneKeepsTheFocusOnTheQuestionAboutANewerNote() {
        var shown by mutableStateOf(true)
        app.activityRule.scenario.onActivity {
            it.setContent {
                val kept = rememberSaveableStateHolder()
                StiklingTheme { if (shown) kept.SaveableStateProvider("sheet") { SitterSheet({}, {}) } }
            }
        }
        val label = app.activity.getString(R.string.sitter_sheet_general_note)
        waitFor(label)
        app.onNodeWithText(label).performScrollTo().performClick()
        app.waitForIdle()
        app.onNode(hasSetTextAction()).assertIsFocused().performTextInput("Mine")
        val application = app.activity.application as StiklingApplication
        SitterNotes(application.noBackupFilesDir, MainSpaces.collection).save("generalNote", "Written elsewhere")
        app.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("There is a newer version")
        app.runOnIdle { shown = false }
        app.waitForIdle()
        app.runOnIdle { shown = true }
        waitFor("There is a newer version")
        app.waitForIdle()
        app.onNode(hasSetTextAction()).assertIsNotFocused().assertTextContains("Mine")
    }

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h480dp")
    fun restoresPrivateInstructionsBeforeSaving() {
        val restart = Restart(app)
        restart.show { SitterSheet({}, {}) }
        val label = app.activity.getString(R.string.sitter_sheet_general_note)
        waitFor(label)
        app.onNodeWithText(label).performScrollTo().performClick()
        // The form comes where the choices were, far above the button that opened it
        app.waitForIdle()
        app.onNode(hasSetTextAction()).assertIsDisplayed().assertIsFocused()
        app.onNodeWithText("Cancel").performScrollTo().performClick()
        app.waitForIdle()
        app.onNodeWithText(label).assertIsDisplayed().performClick()
        app.onNode(hasSetTextAction()).performScrollTo().performTextInput("A private instruction")
        restart.now()
        waitFor("A private instruction")
        app.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("$label: A private instruction")
        app.waitForIdle()
        app.onNodeWithText("$label: A private instruction", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp-night")
    fun danishSheetAndStickerControlsAtDoubleTextSize() {
        RuntimeEnvironment.setFontScale(2f)
        app.activityRule.scenario.recreate()
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { SitterSheet({}, {}) } }
        }
        waitFor("Print eller gem som PDF")
        app.onNodeWithText("Ingen planter eller stiklinger endnu.").assertDoesNotExist()
        app.onNodeWithText("Planter på arket").performScrollTo().performClick()
        app.onNodeWithText("Ingen planter eller stiklinger endnu.").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("Print eller gem som PDF").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("Del som tekst").performScrollTo().assertIsDisplayed()
        val id = "abcdef00-1234-4567-89ab-000000000001"
        val plant = RawRecord.read(MainSpaces.collection, "plants", """{"id":"$id","nickname":"Hoya"}""")
        val application = app.activity.application as StiklingApplication
        runBlocking { application.records.open().saveLocal(listOf(plant)) }
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { LabelsPage(id, null) {} } }
        }
        waitFor("Sådan udskriver du")
        app.onNodeWithText("Ark").performScrollTo().performClick()
        app.onNodeWithText("Klistermærker").performScrollTo().performClick()
        app.onNodeWithText("Start ved klistermærke").performScrollTo().assertIsDisplayed()
        app.onNodeWithContentDescription("Etiket til Hoya").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("Udelad Hoya").performScrollTo().performClick()
        app.onNodeWithText("Klistermærker").assertDoesNotExist()
    }

    @Test
    fun leavingOutALabelDoesNotReAddAnotherAfterItReturnsToTheCollection() {
        val application = app.activity.application as StiklingApplication
        val ids = (1..3).map { "abcdef00-1234-4567-89ab-" + it.toString().padStart(12, '0') }
        fun plant(index: Int, name: String) = RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"${ids[index]}","nickname":"$name"}""")
        runBlocking { application.records.open().saveLocal(listOf(plant(0, "Aster"), plant(2, "Fern"))) }
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { LabelsPage(ids.joinToString(","), null) {} } }
        }
        waitFor("Leave out Aster")
        app.onNodeWithText("Leave out Aster").performScrollTo().performClick()
        app.onNodeWithText("Leave out Aster").assertDoesNotExist()
        runBlocking { application.records.open().saveLocal(listOf(plant(1, "Hoya"), plant(2, "New Fern"))) }
        val view = application.collectionView.value
        application.collectionView.value = view.copy(revision = view.revision + 1)
        // The renamed label proves this really is the refreshed selection.
        waitFor("Leave out New Fern")
        app.onNodeWithText("Leave out Hoya").assertDoesNotExist()
        app.onNodeWithText("Leave out Aster").assertDoesNotExist()
        app.onNodeWithText("Leave out New Fern").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun emptyLabelSelectionDoesNotOfferPrinting() {
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { LabelsPage(null, null) {} } }
        }
        waitFor("Pick plants or cuttings")
        app.onNodeWithText("Print").assertDoesNotExist()
    }

    @Test
    fun awayOpensSheetAndReturnsToItAfterAddingDates() {
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Away and quiet time").performScrollTo().performClick()
        waitFor("Sheet for a plant-sitter")
        app.onNodeWithText("Sheet for a plant-sitter").performClick()
        waitFor("Add when you're away")
        app.onNodeWithText("Add").performScrollTo().performClick()
        waitFor("Leaving")
        app.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("Change")
        app.onNodeWithText("Change").performScrollTo().performClick()
        waitFor("Leaving")
    }

    @Test
    fun sitterWithoutAwayCanOpenNewAway() {
        var route = ""
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { SitterSheet({ route = it }, {}) } }
        }
        waitFor("Add when you're away")
        app.onNodeWithText("Add").performScrollTo().performClick()
        assertEquals("away/new", route)
    }
}
