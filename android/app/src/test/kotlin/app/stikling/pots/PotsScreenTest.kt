package app.stikling.pots

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.pots.LibraryPot
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.PhotoSize
import app.stikling.photos.TestPhotos
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
class PotsScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection

    @After
    fun closeStore() = runBlocking { application.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun pot(n: Int, json: String) =
        RawRecord.read(space, "pots", """{"id":"${id(n)}",$json}""")

    private fun plant(n: Int, json: String) =
        RawRecord.read(space, "plants", """{"id":"${id(n)}",$json}""")

    private fun show(vararg records: RawRecord) {
        runBlocking { application.records.open().saveLocal(records.toList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme { PotsScreen(CollectionView(space), onBack = {}) }
            }
        }
    }

    private fun pots(): List<JsonObject> =
        runBlocking { application.records.open().list(space, "pots") }.map { it.data }

    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    private fun waitFor(text: String) {
        app.waitUntil(10_000) {
            app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForGone(text: String) {
        app.waitUntil(10_000) {
            app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun box(label: String) = app.onNode(hasSetTextAction() and hasText(label))

    private fun type(label: String, text: String) {
        box(label).performScrollTo().performTextReplacement(text)
    }

    private fun openNew() {
        show()
        waitFor("No nursery pots yet.")
        app.onNodeWithText("+ Add a nursery pot").performClick()
        waitFor("Add a pot")
    }

    @Test
    fun aCameraPictureWaitsForTheNewPotAndIsSavedWithIt() {
        openNew()
        type("Name (optional)", "Blue")
        val scenario = app.activityRule.scenario
        scenario.onActivity { activity ->
            shadowOf(activity.application).grantPermissions(android.Manifest.permission.CAMERA)
            activity.photoLaunchers.addressOf = { Uri.parse("content://camera.test/${it.name}") }
        }
        app.onNodeWithText("Add a photo").performScrollTo().performClick()
        app.onNodeWithText("Take a photo").performClick()
        scenario.onActivity { activity ->
            val camera = shadowOf(activity).nextStartedActivityForResult
            File(activity.filesDir, "photo-camera").listFiles()!!.single().writeBytes(TestPhotos.jpeg())
            activity.activityResultRegistry.dispatchResult(camera.requestCode, Activity.RESULT_OK, null)
        }
        app.waitUntil(10_000) { application.photos.state.value.waiting?.size == 1 }
        fun photos() = runBlocking { application.records.open().list(space, "photos") }
        assertTrue(photos().isEmpty())
        app.onNodeWithText("Cancel").performScrollTo().performClick()
        waitFor("The photos you added here are removed too.")
        app.onNodeWithText("Keep editing").performClick()
        app.onNodeWithText("Add pot").performScrollTo().performClick()
        waitForGone("Add a pot")
        val photo = photos().single()
        assertEquals("Pot", photo.data.text("subjectType"))
        assertEquals(pots().single().text("id"), photo.data.text("subjectId"))
        assertTrue(runBlocking { application.media.hasPhoto(space, photo.key.id, PhotoSize.Full) })
        assertTrue(runBlocking { application.media.hasPhoto(space, photo.key.id, PhotoSize.Thumbnail) })
    }

    @Test
    fun editingAPotLeavesThePhotoAloneUntilSave() {
        show(
            pot(1, """"name":"Blue","group":"Inner","topCm":"13","owned":1,"coverPhotoId":"${id(2)}""""),
            RawRecord.read(space, "photos", """{"id":"${id(2)}","subjectType":"Pot","subjectId":"${id(1)}"}"""),
        )
        waitFor("13 cm")
        app.onNodeWithText("13 cm", substring = true).performClick()
        app.onNodeWithText("Edit").performClick()
        waitFor("Edit pot")
        app.onNodeWithContentDescription("Remove photo").performScrollTo().performClick()
        fun deleted() = runBlocking { application.records.open().list(space, "photos").single().data.text("deletedAt") }
        assertEquals(null, deleted())
        app.onNodeWithText("Save").performScrollTo().performClick()
        waitForGone("Edit pot")
        assertNotNull(deleted())
        assertEquals(null, pots().single().text("coverPhotoId"))
    }

    @Test
    fun openingTheCoverAndRemovingItRequiresConfirmation() {
        show(
            pot(1, """"name":"Blue","group":"Inner","topCm":"13","owned":1"""),
            RawRecord.read(space, "photos", """{"id":"${id(2)}","subjectType":"Pot","subjectId":"${id(1)}",
                "description":"Blue glaze","takenAt":"2024-01-03T12:00:00Z"}"""),
        )
        waitFor("13 cm")
        app.onNodeWithText("13 cm", substring = true).performClick()
        waitFor("Photos of")
        app.onNodeWithText("Photos of", substring = true).performClick()
        waitFor("Cover photo")
        app.onNodeWithText("Blue glaze").assertExists()
        app.onNodeWithText("1 of 1", substring = true).assertTextContains("2024", substring = true)
        app.onNodeWithText("Remove photo").performScrollTo().performClick()
        waitFor("Delete this photo?")
        fun deleted() = runBlocking { application.records.open().list(space, "photos").single().data.text("deletedAt") }
        assertEquals(null, deleted())
        app.onNodeWithText("Delete").performClick()
        app.waitUntil(10_000) { deleted() != null }
        waitForGone("Cover photo")
    }

    @Test
    fun theTabsAndRowsAreShown() {
        show(
            pot(1, """"name":"Clear pot","group":"Inner","topCm":"13","owned":3"""),
            pot(2, """"name":"Blue glazed","group":"Outer","topCm":"15","owned":1"""),
        )
        waitFor("Nursery")
        app.onNodeWithText("Nursery").assertExists()
        app.onNodeWithText("Outer").assertExists()
        app.onNodeWithText("On its own").assertExists()
        app.onNodeWithText("Propagation").assertExists()
        waitFor("13 cm")
        app.onNodeWithText("13 cm", substring = true).assertExists()
    }

    @Test
    fun savingANewPotAddsItToTheList() {
        show()
        waitFor("No nursery pots yet.")
        app.onNodeWithText("+ Add a nursery pot").performClick()
        waitFor("Add a pot")
        app.onAllNodes(hasSetTextAction())[0].performTextInput("Clear pot")
        app.onNodeWithText("Add pot").performScrollTo().performClick()
        // The form closes when the save completes
        waitForGone("Add a pot")
        val saved = pots().single()
        assertEquals("Clear pot", saved.text("name"))
    }

    @Test
    fun theFormShowsErrorsAtTheBox() {
        show()
        waitFor("No nursery pots yet.")
        app.onNodeWithText("Propagation").performClick()
        waitFor("+ Add a container")
        app.onNodeWithText("+ Add a container").performClick()
        waitFor("Add a container")
        app.onNodeWithText("Add container").performScrollTo().performClick()
        val error = SemanticsMatcher.expectValue(SemanticsProperties.Error,
            "Give the container a name, like \"Clear box with lid\".")
        box("Name").assert(error)
    }

    @Test
    fun deleteAsksAndSaysHowManyPlantsUseIt() {
        show(
            pot(1, """"name":"Clear pot","group":"Inner","topCm":"13","owned":3"""),
            plant(11, """"innerPotId":"${id(1)}","status":"Active""""),
            plant(12, """"innerPotId":"${id(1)}","status":"Active""""),
        )
        waitFor("13 cm")
        app.onNodeWithText("13 cm", substring = true).performClick()
        waitFor("Delete")
        app.onNodeWithText("Delete").performClick()
        waitFor("2 plants are using this pot")
    }

    @Test
    fun editingReadsTheRecordAgain() {
        show(pot(1, """"name":"Old name","group":"Inner","topCm":"13","owned":3"""))
        waitFor("13 cm")
        runBlocking {
            application.records.open().saveLocal(listOf(
                pot(1, """"name":"Newest name","group":"Inner","topCm":"13","owned":3"""),
            ))
        }

        app.onNodeWithText("13 cm", substring = true).performClick()
        app.onNodeWithText("Edit").performClick()

        waitFor("Edit pot")
        box("Name (optional)").assertTextContains("Newest name")
    }

    @Test
    fun numberTextSurvivesTurningThePhone() {
        runBlocking { application.records.open().saveLocal(emptyList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        app.waitUntil(10_000) { application.sync.state.value.active?.space == space }
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Pots").performScrollTo().performClick()
        waitFor("No nursery pots yet.")
        app.onNodeWithText("+ Add a nursery pot").performClick()
        waitFor("Add a pot")
        type("Name (optional)", "Clear")
        type("Across the top, outside (cm)", "12.")
        RuntimeEnvironment.setQualifiers("+w907dp-h412dp-land")
        app.activityRule.scenario.recreate()

        waitFor("Add a pot")
        box("Name (optional)").assertTextContains("Clear")
        box("Across the top, outside (cm)").assertTextContains("12.")
    }

    @Test
    fun aTypedDecimalIsSavedExactly() {
        openNew()
        type("Across the top, outside (cm)", "0.")
        box("Across the top, outside (cm)").assertTextContains("0.")
        type("Across the top, outside (cm)", "0.5")
        app.onNodeWithText("Add pot").performScrollTo().performClick()

        waitForGone("Add a pot")
        assertEquals("0.5", pots().single().text("topCm"))
    }

    @Test
    fun aNumberThatCannotBeReadStopsTheSave() {
        openNew()
        type("Across the top, outside (cm)", "twelve")
        waitFor("That isn't a number.")
        app.onNodeWithText("Add pot").performScrollTo().performClick()
        app.waitForIdle()

        assertEquals(0, pots().size)
    }

    @Test
    fun aBrokenRecordShowsTheOpenErrorInsteadOfOpeningTheForm() {
        show(pot(1, """"name":"Box","group":"Inner","topCm":"13","owned":3"""))
        waitFor("13 cm")
        runBlocking {
            application.records.open().saveLocal(listOf(
                pot(1, """"name":"Box","group":"Inner","topCm":"12,5","owned":3"""),
            ))
        }

        app.onNodeWithText("13 cm", substring = true).performClick()
        app.onNodeWithText("Edit").performClick()

        waitFor("Couldn't open that pot. Try again.")
        app.onNodeWithText("Edit pot").assertDoesNotExist()
    }

    /** Opens the page on one pot. What it returns starts the page over, as after a stop by Android. */
    private fun showFound(shownId: String, vararg records: RawRecord): () -> Unit {
        runBlocking { application.records.open().saveLocal(records.toList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        var reads by mutableStateOf(0)
        var open by mutableStateOf(true)
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    val saved = rememberSaveableStateHolder()
                    if (open) saved.SaveableStateProvider("pots") {
                        // Each start has a view model of its own, so the pots are read again
                        val model: PotsViewModel = viewModel(key = "pots$reads", factory = PotsViewModel.Factory)
                        val resources = LocalResources.current
                        val text = remember(resources) { PotsText(resources, danish = false, inches = false) }
                        val generatedName: (LibraryPot) -> String = remember(text) { { pot -> text.generatedName(pot) } }
                        LaunchedEffect(model) { model.load(CollectionView(space), "en", generatedName) }
                        PotsScreen(application, model, CollectionView(space), ActiveRecords(), "en", text, generatedName, shownId) {}
                    }
                }
            }
        }
        return {
            app.runOnIdle { open = false }
            app.runOnIdle {
                reads++
                open = true
            }
        }
    }

    private fun row(size: String) = app.onNodeWithText(size, substring = true)

    /** Displayed also covers a heading with only its lower edge in view. */
    private fun assertWhole(heading: String) {
        val name = app.onNodeWithText(heading).assertIsDisplayed()
        assertTrue(name.getUnclippedBoundsInRoot().top >= 0.dp)
    }

    private fun manyPots() = Array(30) { n ->
        pot(n + 1, """"name":"Pot ${(n + 1).toString().padStart(2, '0')}","group":"Inner","topCm":"${n + 11}"""")
    }

    @Test
    fun aFoundPotIsShownWithItsNameAbove() {
        showFound(id(20), *manyPots())

        waitFor("30 cm")
        assertWhole("Pot 20")
        row("30 cm").assertIsDisplayed()
    }

    @Test
    fun aFoundPotFarDownInItsFamilyIsStillShown() {
        showFound(id(25), *Array(30) { n -> pot(n + 1, """"name":"Clear pot","group":"Inner","topCm":"${n + 11}"""") })

        waitFor("35 cm")
        row("35 cm").assertIsDisplayed()
    }

    @Test
    fun theListStaysWhereItWasWhenThePageStartsOver() {
        val restart = showFound(id(20), *manyPots())
        waitFor("30 cm")

        restart()

        waitFor("30 cm")
        assertWhole("Pot 20")
        row("30 cm").assertIsDisplayed()
    }
}
