package app.stikling.batchform

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.awaitNode
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.storage.MainSpaces
import app.stikling.plants.DiaryText
import app.stikling.plants.OpenPages
import app.stikling.photos.TestPhotos
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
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

/** The form in the real app, with its own database, on a phone without an account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BatchFormScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private val hoya = """{"id":"${id(1)}","genus":"Hoya","species":"carnosa","placeId":"${id(5)}"}"""
    private val cuttings = """{"id":"${id(2)}","nickname":"Cuttings","type":"Cutting","medium":"Water","startedOn":"2026-03-01",
        "initialCount":3,"stage":"Rooting","notes":"Old note","container":"Jam jar","madeUp":7}"""

    private fun seed(plant: String? = null, batch: String? = null) = runBlocking {
        app.records.open().saveLocal(listOfNotNull(plant?.let { record("plants", it) }, batch?.let { record("propagations", it) },
            record("places", """{"id":"${id(5)}","name":"Kitchen"}""")))
    }

    private fun rows(kind: String) = runBlocking { app.records.open().list(MainSpaces.collection, kind).map { it.data } }
    private fun batches() = rows("propagations")
    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    private fun await(what: SemanticsMatcher) = ui.waitUntil("Shows ${what.description}", 10_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }
    private fun await(text: String) = await(hasText(text))
    private fun box(label: String) = ui.onNode(hasSetTextAction() and hasText(label))
    private fun type(label: String, text: String) = box(label).performScrollTo().performTextReplacement(text)
    private fun tap(text: String) = ui.onNode(hasText(text) and hasClickAction()).performClick()
    private fun find(text: String) = ui.onNode(hasText(text) and hasClickAction()).performScrollTo()
    private fun pick(field: String, now: String, choice: String) {
        ui.onNodeWithContentDescription("$field: $now").performScrollTo().performClick()
        tap(choice)
    }

    private fun choosePhoto() {
        ui.onNode(hasText("Add a photo") and hasClickAction()).performScrollTo().performClick()
        tap("Choose from gallery")
        lateinit var request: org.robolectric.shadows.ShadowActivity.IntentForResult
        ui.activityRule.scenario.onActivity { request = shadowOf(it).nextStartedActivityForResult }
        val address = Uri.parse("content://gallery.test/covered")
        shadowOf(app.contentResolver).registerInputStreamSupplier(address) { ByteArrayInputStream(TestPhotos.jpeg()) }
        val result = Intent().apply {
            data = address
            clipData = ClipData.newRawUri(null, address)
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(address))
        }
        ui.activityRule.scenario.onActivity {
            it.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, result)
        }
        ui.waitUntil(10_000) { app.photos.state.value.waiting.orEmpty().isNotEmpty() }
    }

    private fun show(page: String) = ui.activityRule.scenario.onActivity {
        it.setContent { StiklingTheme { OpenPages(app, CollectionView(), listOf(page), R.string.back) {} } }
    }

    @Test
    fun oneIsStartedFromTheEmptyListAndItsPageOpens() {
        tap("Propagate")
        await("Start a propagation")
        tap("Start a propagation")
        await(hasSetTextAction() and hasText("Genus"))
        type("Genus", "Alocasia")
        pick("Type", "Cutting", "Corm")
        type("How many", "3")
        find("Setup").performClick()
        type("Container", "Clear box")
        ui.onNodeWithText("\"Clear box\" will be added to your containers when you save.").assertExists()
        type("Corm size (mm)", "12")
        ui.onNode(hasText("Start propagation") and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()

        ui.waitUntil(10_000) { batches().size == 1 }
        await(hasContentDescription("Edit propagation"))
        val batch = batches().single()
        assertEquals("Alocasia", batch.text("genus"))
        assertEquals("Corm", batch.text("type"))
        assertEquals("3", batch.text("initialCount"))
        assertEquals("12", batch.text("cormSizeMm"))
        assertEquals(rows("pots").single().text("id"), batch.text("containerPotId"))
        val receipt = app.getString(R.string.cutting_made_label)
        await(receipt); find(receipt).performClick()
        val card = app.getString(R.string.labels_leave_out, "Alocasia")
        await(card)
        ui.onAllNodes(hasText(app.getString(R.string.labels_leave_out, ""), substring = true) and hasClickAction()).assertCountEquals(1)
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        await(receipt); find(app.getString(R.string.cutting_made_close)).performClick()
        await(hasContentDescription("Edit propagation"))
        ui.onNodeWithText(receipt).assertDoesNotExist()
        ui.activityRule.scenario.recreate()
        await(hasContentDescription("Edit propagation"))
        ui.onNodeWithText(receipt).assertDoesNotExist()
    }

    @Test
    fun aPlantsPageStartsOneFromIt() {
        seed(hoya)
        tap("Plants")
        await("Hoya carnosa")
        ui.onNodeWithText("Hoya carnosa").performClick()
        await(hasContentDescription("More about this plant"))
        ui.onNodeWithContentDescription("More about this plant").performClick()
        tap("Start a propagation")
        await("Named Hoya carnosa")
        ui.onNodeWithContentDescription("Taken from: Hoya carnosa").performScrollTo().assertExists()
        tap("Start propagation")

        ui.waitUntil(10_000) { batches().size == 1 }
        assertEquals(id(1), batches().single().text("parentPlantId"))
        assertEquals(id(5), batches().single().text("placeId"))
    }

    @Test
    fun anEditIsSavedAndBackIsThePropagationsPage() {
        seed(batch = cuttings)
        tap("Propagate")
        await("Cuttings")
        ui.onNodeWithText("Cuttings").performClick()
        await(hasContentDescription("Edit propagation"))
        ui.onNodeWithContentDescription("Edit propagation").performClick()
        await(hasSetTextAction() and hasText("Genus"))
        type("Nickname", "Fred")
        // What there is something in is open already
        pick("How far along", "Rooting", "Rooted")
        tap("Save")

        await(hasContentDescription("Edit propagation"))
        await("Fred")
        val batch = batches().single()
        assertEquals("Fred", batch.text("nickname"))
        assertEquals("Rooted", batch.text("stage"))
        assertEquals("Old note", batch.text("notes"))
        assertEquals("7", batch.text("madeUp"))
    }

    @Test
    fun aNicknameChangedElsewhereIsAskedAboutBeforeItIsSaved() {
        seed(batch = cuttings)
        tap("Propagate")
        await("Cuttings")
        ui.onNodeWithText("Cuttings").performClick()
        await(hasContentDescription("Edit propagation"))
        ui.onNodeWithContentDescription("Edit propagation").performClick()
        await(hasSetTextAction() and hasText("Genus"))
        type("Nickname", "Fred")
        seed(batch = cuttings.replace("Cuttings", "Wilma").replace("Old note", "New note"))
        tap("Save")

        await("There is a newer version")
        ui.awaitNode(hasText("There is a newer version") and isFocused())
        assertEquals("Wilma", batches().single().text("nickname"))
        ui.onNode(hasText("Wilma") and isSelectable()).performScrollTo().assertIsNotSelected()
        ui.onNode(hasText("Fred") and isSelectable()).performScrollTo().performClick()
        tap("Save")

        ui.waitUntil(10_000) { batches().single().text("nickname") == "Fred" }
        assertEquals("New note", batches().single().text("notes"))
    }

    @Test
    fun aParentThatIsSomeoneElsesIsSavedWithIt() {
        seed()
        show("newbatch:|${id(2)}")
        await(hasSetTextAction() and hasText("Genus"))
        find("The parent isn't mine").performClick()
        await("A parent that isn't yours")
        tap("Add")
        ui.onNodeWithText("Give the plant a nickname or a genus.").assertExists()
        ui.onNode(hasSetTextAction() and hasText("Nickname") and hasAnyAncestor(isDialog())).performScrollTo().performTextReplacement("Old vine")
        ui.onNode(hasSetTextAction() and hasText("Whose is it?")).performScrollTo().performTextReplacement("A friend")
        tap("Add")
        await("Named Old vine")
        assertTrue(rows("plants").isEmpty())
        tap("Start propagation")

        ui.waitUntil(10_000) { batches().size == 1 }
        val parent = rows("plants").single()
        assertEquals("true", parent.text("livesElsewhere"))
        assertEquals("A friend", parent.text("livesWith"))
        assertEquals(parent.text("id"), batches().single().text("parentPlantId"))
    }

    @Test
    fun aWrongBoxInAFoldedPartIsOpened() {
        seed()
        show("newbatch:|${id(2)}")
        await(hasSetTextAction() and hasText("Genus"))
        type("Nickname", "Cuttings")
        find("Setup").performClick()
        type("Change the water every … days", "90")
        find("Setup").performClick()
        tap("Start propagation")

        await("Look at these before you save")
        ui.onAllNodesWithText("Change the water every 1 to 60 days, or leave it empty for no reminder.").onFirst().assertExists()
        box("Change the water every … days").assertExists()
        assertTrue(batches().isEmpty())
    }

    @Test
    fun whatIsTypedIsStillThereWhenThePhoneIsTurned() {
        tap("Propagate")
        await("Start a propagation")
        tap("Start a propagation")
        await(hasSetTextAction() and hasText("Genus"))
        type("Nickname", "Cuttings")
        find("Setup").performClick()
        find("Let the cut end dry first").performClick()
        type("How long it dried", "2")

        RuntimeEnvironment.setQualifiers("+w907dp-h412dp-land")
        ui.activityRule.scenario.recreate()
        await(hasSetTextAction() and hasText("Genus"))
        box("Nickname").assertTextContains("Cuttings")
        box("How long it dried").assertTextContains("2")
    }

    @Test
    fun aCoveredPropagationFormAsksBeforeATabDropsIt() {
        tap("Propagate")
        await("Start a propagation")
        tap("Start a propagation")
        await(hasSetTextAction() and hasText("Genus"))
        type("Nickname", "Cuttings")
        choosePhoto()
        pick("Type", "Cutting", "Offset / pup")
        find("Add it as a plant").performClick()
        await(hasSetTextAction() and hasText("Genus"))
        type("Nickname", "Young")

        tap("Plants")
        await("Leave without saving?")
        tap("Leave")
        await("Add plant")
        assertEquals(1, app.photos.state.value.waiting.orEmpty().size)

        tap("Propagate")
        await("Leave without saving?")
        tap("Leave")
        await("Start a propagation")
        ui.waitUntil(10_000) { app.photos.state.value.waiting.orEmpty().isEmpty() }
    }

    @Test
    fun aNegativeCountIsShownAtItsOwnBoxAndClearsWhenCorrected() {
        seed(batch = cuttings.replace("\"initialCount\":3", "\"initialCount\":5,\"pottedUpCount\":1,\"failedCount\":1,\"givenAwayCount\":1"))
        tap("Propagate")
        await("Cuttings")
        ui.onNodeWithText("Cuttings").performClick()
        await(hasContentDescription("Edit propagation"))
        ui.onNodeWithContentDescription("Edit propagation").performClick()
        await(hasSetTextAction() and hasText("Genus"))
        type("Failed", "-1")
        tap("Save")

        await("Look at these before you save")
        val wrong = SemanticsMatcher.expectValue(SemanticsProperties.Error,
            "The number potted up, given away or failed can't be negative.")
        ui.onNode(hasText("Failed") and wrong).assertExists()
        ui.onNode(hasText("Potted up") and wrong).assertDoesNotExist()
        type("Failed", "1")
        ui.onAllNodes(wrong).assertCountEquals(0)
    }

    @Test
    fun aFirstLeafBeforeTheStartIsShownAtItsOwnBoxUntilItIsCorrected() {
        seed(batch = cuttings.replace("\"stage\":\"Rooting\"", "\"stage\":\"Rooting\",\"firstRootOn\":\"2026-03-05\",\"firstLeafOn\":\"2026-02-01\""))
        tap("Propagate")
        await("Cuttings")
        ui.onNodeWithText("Cuttings").performClick()
        await(hasContentDescription("Edit propagation"))
        ui.onNodeWithContentDescription("Edit propagation").performClick()
        await(hasSetTextAction() and hasText("Genus"))
        type("Nickname", "Cuttings two")
        tap("Save")
        await("Look at these before you save")

        val message = ui.activity.getString(R.string.batch_form_err_sign_before)
        fun shown() = ui.onAllNodesWithText(message, useUnmergedTree = true).fetchSemanticsNodes().size
        fun clear(name: Int) = ui.onNodeWithContentDescription(ui.activity.getString(R.string.batch_form_clear_what, ui.activity.getString(name)))
            .performScrollTo().performClick()
        assertEquals(2, shown())
        // The first root isn't what is wrong
        clear(R.string.prop_first_root)
        assertEquals(2, shown())
        clear(R.string.prop_first_leaf)
        assertEquals(1, shown())
    }

    private fun lastTimeText(danish: Boolean): String {
        val resources = ui.activity.resources
        val language = if (danish) "da" else "en"
        val text = BatchFormText(resources, danish, PlantFormUnits(), DiaryText(resources, language))
        val row = Json.parseToJsonElement("""{"type":3,"medium":6,"rootingAids":[4,2]}""").jsonObject
        return text.lastTime(row, null)
    }

    @Test
    fun lastTimeReadsEnumNumbersAndListsAidsInEnumOrderInEnglish() {
        assertEquals("seed in water, cinnamon, humidity dome or bag", lastTimeText(false))
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun lastTimeReadsEnumNumbersAndListsAidsInEnumOrderInDanish() {
        assertEquals("frø i vand, kanel, fugtighedskuppel eller pose", lastTimeText(true))
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp", fontScale = 2f)
    fun largeTextInDanishKeepsEverythingReachable() {
        seed(hoya, cuttings)
        show("editbatch:${id(2)}|${id(70)}")
        await(hasSetTextAction() and hasText("Slægt"))
        for (part in listOf("Hvor den står", "Egenskaber", "Til bytte")) find(part).assertHeightIsAtLeast(48.dp).performClick()
        box("Stiklinger til bytte").performScrollTo().assertIsDisplayed()
        ui.onNode(hasText("Gem") and hasClickAction()).assertIsDisplayed()
    }

    @Test
    fun aRestoredFormOfOneDeletedElsewhereAsksAboutTheDeletion() {
        seed(batch = cuttings)
        val restart = Restart(ui)
        restart.show(app, listOf("editbatch:${id(2)}|${id(70)}"))
        await(hasSetTextAction() and hasText("Genus"))
        type("Nickname", "Fred")

        restart.stop()
        seed(batch = """{"id":"${id(2)}","updatedAt":"2026-12-20T10:00:00Z","deletedAt":"2026-12-20T10:00:00Z"}""")
        restart.start()
        await(hasSetTextAction() and hasText("Genus"))
        box("Nickname").assertTextContains("Fred")
        tap("Save")

        await("This was deleted somewhere else")
        find("Undo the deletion and save").performClick()
        ui.waitUntil(10_000) { batches().single().text("nickname") == "Fred" }
        assertEquals(null, batches().single().text("deletedAt"))
        assertEquals("7", batches().single().text("madeUp"))
    }

    @Test
    fun aRestoredNewFormOfOneDeletedElsewhereSaysSo() {
        val restart = Restart(ui)
        restart.show(app, listOf("newbatch:|${id(2)}"))
        await(hasSetTextAction() and hasText("Genus"))
        type("Genus", "Alocasia")

        // Saved just before the app was ended, and deleted somewhere else before it came back
        restart.stop()
        seed(batch = """{"id":"${id(2)}","updatedAt":"2026-12-20T10:00:00Z","deletedAt":"2026-12-20T10:00:00Z"}""")
        restart.start()

        await("That propagation doesn't exist or was deleted.")
    }

    @Test
    fun aRestoredNewFormThatWasNeverSavedStillOpens() {
        val restart = Restart(ui)
        restart.show(app, listOf("newbatch:|${id(2)}"))
        await(hasSetTextAction() and hasText("Genus"))
        type("Genus", "Alocasia")

        restart.now()

        await(hasSetTextAction() and hasText("Genus"))
        box("Genus").assertTextContains("Alocasia")
        ui.onNode(hasText("Start propagation") and hasClickAction()).performClick()
        ui.waitUntil(10_000) { batches().singleOrNull()?.text("genus") == "Alocasia" }
    }
}
