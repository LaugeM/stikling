package app.stikling.pots

import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import androidx.compose.runtime.CompositionLocalProvider
import app.stikling.plantform.FormPlace
import app.stikling.plantform.LocalFormPlace
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.UnsavedForms
import app.stikling.photos.PhotoTarget
import app.stikling.photos.TestPhotos
import app.stikling.core.care.SubjectType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.pots.LibraryPot
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PotsFormInteractionTest {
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
            activity.setContent { StiklingTheme { PotsScreen(CollectionView(space), onBack = {}) } }
        }
    }

    private fun openNew() {
        show()
        waitFor("No nursery pots yet.")
        app.onNodeWithText("+ Add a nursery pot").performClick()
        waitFor("Add a pot")
    }

    private fun openNewInApp() {
        runBlocking { application.records.open().saveLocal(emptyList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        app.waitUntil(10_000) { application.sync.state.value.active?.space == space }
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Pots").performScrollTo().performClick()
        waitFor("No nursery pots yet.")
        app.onNodeWithText("+ Add a nursery pot").performClick()
        waitFor("Add a pot")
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

    private fun inputText(label: String) = box(label).fetchSemanticsNode()
        .config[SemanticsProperties.EditableText].text

    private fun goBack() = app.runOnIdle { app.activity.onBackPressedDispatcher.onBackPressed() }

    /** Counts the saves, each of which takes the pull lock once, and can hold or fail them. */
    private class TestStore(private val inner: RecordStore) : RecordStore by inner {
        val saves = AtomicInteger()
        var gate: CompletableDeferred<Unit>? = null
        /** Holds a save after it is stored, before the app is told so. */
        var stored: CompletableDeferred<Unit>? = null
        var fails = false
        /** The save is stored, and then the screen is told that it failed. */
        var failsAfter = false

        override suspend fun <T> withPullLock(block: suspend () -> T): T {
            saves.incrementAndGet()
            gate?.await()
            return inner.withPullLock(block).also { stored?.await() }
        }

        override suspend fun saveLocal(records: List<RawRecord>) {
            if (fails) error("The database failed")
            inner.saveLocal(records)
            if (failsAfter) error("The database failed after storing")
        }
    }

    /** Has the screen's model work through a [TestStore]. Before the screen is shown. */
    private fun testStore(): TestStore {
        val store = runBlocking { TestStore(application.records.open()) }
        app.activityRule.scenario.onActivity { activity ->
            ViewModelProvider(activity, PotsViewModel.Factory)[potsViewModelKey(space), PotsViewModel::class.java].openStore = { store }
        }
        return store
    }

    private fun openRow() {
        waitFor("13 cm")
        app.onNodeWithText("13 cm", substring = true).performClick()
        waitFor("Delete")
    }

    private fun clear13() = pot(1, """"name":"Clear pot","group":"Inner","topCm":"13"""")

    @Test
    fun aRoleDowngradeHidesTheDraftWithoutDroppingItsMeasurementOrPendingCameraPhoto() {
        app.waitUntil(10_000) { application.sync.state.value.active?.space == space }
        val editor = requireNotNull(application.sync.state.value.active)
        val displayed = mutableStateOf(editor)
        val guards = UnsavedForms({ target -> application.photos.drop(target) })
        val model = PotsViewModel(application)
        val words = PotsText(application.resources, false, false)
        val view = CollectionView(space)
        var exits = 0
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalUnsavedForms provides guards, LocalFormPlace provides FormPlace.More) {
                        LaunchedEffect(Unit) { model.load(view, "en", words::generatedName) }
                        PotsScreen(application, model, view, displayed.value, "en", words, words::generatedName, onBack = { exits++ })
                    }
                }
            }
        }
        waitFor("No nursery pots yet.")
        app.onNodeWithText("+ Add a nursery pot").performClick()
        val width = "Across the top, outside (cm)"
        type(width, "13.5")
        val draft = app.runOnIdle {
            Json.parseToJsonElement(guards.save()).jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content
        }
        val target = PhotoTarget(space, SubjectType.Pot, draft, draft = true)
        runBlocking { application.photos.taken(application.photos.newCameraFile().apply { writeBytes(TestPhotos.jpeg()) }, target).join() }
        fun pending() = application.photos.state.value.waiting.orEmpty().single { it.draft == draft }
        val picture = pending().id
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            app.runOnIdle { displayed.value = editor.copy(login = Login("synthetic"), role = role) }
            waitFor("Not available here")
            box(width).assertDoesNotExist()
            app.onNodeWithText("Add a pot").assertDoesNotExist()
            assertTrue(pots().isEmpty())
            assertEquals(0, exits)
            assertEquals(picture, pending().id)
            assertTrue(pending().full.isFile)
            app.runOnIdle { displayed.value = editor }
            waitFor(width)
            assertEquals("13.5", inputText(width))
        }
    }

    @Test
    fun backAndCancelAskAndBackWithoutChangesReturnsToTheList() {
        openNewInApp()
        goBack()
        waitFor("No nursery pots yet.")
        app.onNodeWithText("+ Add a nursery pot").performClick()
        waitFor("Add a pot")
        type("Name (optional)", "Clear")

        goBack()
        waitFor("Leave without saving?")
        app.onNodeWithText("Keep editing").performClick()
        box("Name (optional)").assertTextContains("Clear")
        app.onNodeWithText("Cancel").performScrollTo().performClick()
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        waitFor("No nursery pots yet.")

        goBack()
        waitFor("Move from the web app")
    }

    @Test
    fun aTapOutsideAsksAndGoesWhereItWasHeaded() {
        openNewInApp()
        type("Name (optional)", "Clear")
        app.onNodeWithText("Plants").performClick()
        waitFor("Leave without saving?")
        app.onNodeWithText("Keep editing").performClick()
        box("Name (optional)").assertTextContains("Clear")

        app.onNodeWithText("Plants").performClick()
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        waitFor("Add plant")
    }

    @Test
    fun aDoubleTapSavesOnce() {
        val store = testStore()
        openNew()
        app.onAllNodes(hasSetTextAction())[0].performTextInput("Clear pot")
        val gate = CompletableDeferred<Unit>()
        store.gate = gate
        app.onNodeWithText("Add pot").performScrollTo().performTouchInput { down(center); up(); down(center); up() }
        app.waitForIdle()
        gate.complete(Unit)

        waitForGone("Add a pot")
        app.waitForIdle()
        assertEquals(1, store.saves.get())
    }

    @Test
    fun theFormCannotBeChangedWhileItSaves() {
        val store = testStore()
        openNew()
        type("Name (optional)", "Clear pot")
        val gate = CompletableDeferred<Unit>()
        store.gate = gate
        app.onNodeWithText("Add pot").performScrollTo().performClick()

        app.onNodeWithText("Name (optional)").assertIsNotEnabled()
        app.onNodeWithText("Ceramic").assertIsNotEnabled()
        gate.complete(Unit)
        waitForGone("Add a pot")
    }

    @Test
    fun aFailedSaveIsToldInTheFormAndNotOnTheNextSheet() {
        val store = testStore()
        show(clear13())
        waitFor("13 cm")
        app.onNodeWithText("+ Add a nursery pot").performClick()
        waitFor("Add a pot")
        type("Name (optional)", "Green pot")
        store.fails = true
        app.onNodeWithText("Add pot").performScrollTo().performClick()

        waitFor("Couldn't save that. Try again.")
        box("Name (optional)").assertTextContains("Green pot")
        app.onNodeWithText("Cancel").performScrollTo().performClick()
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        openRow()
        app.onNodeWithText("Couldn't save that. Try again.").assertDoesNotExist()
    }

    private fun saveNewPotThatFailsAfterStoring() {
        val store = testStore()
        openNew()
        type("Name (optional)", "Green pot")
        type("How many", "2")
        store.failsAfter = true
        app.onNodeWithText("Add pot").performScrollTo().performClick()
        waitFor("Couldn't save that. Try again.")
        store.failsAfter = false
        assertEquals(1, pots().size)
    }

    @Test
    fun aContainerChangedElsewhereSinceItWasStoredKeepsTheNewerCount() {
        val store = testStore()
        show()
        waitFor("No nursery pots yet.")
        app.onNodeWithText("Propagation").performClick()
        waitFor("+ Add a container")
        app.onNodeWithText("+ Add a container").performClick()
        waitFor("Add a container")
        type("Name", "Clear box")
        store.failsAfter = true
        app.onNodeWithText("Add container").performScrollTo().performClick()
        waitFor("Couldn't save that. Try again.")
        store.failsAfter = false
        runBlocking {
            val records = application.records.open()
            records.saveLocal(listOf(records.list(space, "pots").single().edit(listOf(
                JsonEdit.Set(listOf(JsonStep.Field("owned")), JsonPrimitive(6)),
                JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), JsonPrimitive("2030-01-01T00:00:00Z")),
            ))))
        }

        app.onNodeWithText("Add container").performScrollTo().performClick()

        // Nothing was typed since, so the newer count stays
        app.waitUntil(5_000) { app.onAllNodesWithText("Save and add another size").fetchSemanticsNodes().isEmpty() }
        assertEquals("6", pots().single().text("owned"))
    }

    @Test
    fun aNewPotThatWasStoredAlreadyIsSavedWhenItIsSentAgain() {
        saveNewPotThatFailsAfterStoring()
        val stored = pots().single()

        app.onNodeWithText("Add pot").performScrollTo().performClick()

        waitForGone("Add a pot")
        assertEquals(stored, pots().single())
    }

    @Test
    fun aNewPotChangedElsewhereSinceItWasStoredAsksAboutWhatWasTypedSince() {
        saveNewPotThatFailsAfterStoring()
        runBlocking {
            val records = application.records.open()
            records.saveLocal(listOf(records.list(space, "pots").single().edit(listOf(
                JsonEdit.Set(listOf(JsonStep.Field("owned")), JsonPrimitive(6)),
                JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), JsonPrimitive("2030-01-01T00:00:00Z")),
            ))))
        }

        type("How many", "3")
        app.onNodeWithText("Add pot").performScrollTo().performClick()

        waitFor("There is a newer version")
        box("Name (optional)").assertTextContains("Green pot")
        assertEquals("6", pots().single().text("owned"))
        app.onNode(isSelectable() and hasText("3")).performScrollTo().performClick()
        app.onNodeWithText("Add pot").performScrollTo().performClick()
        waitForGone("Add a pot")
        assertEquals("3", pots().single().text("owned"))
    }

    @Test
    fun aSaveThatAnotherDevicesChangeRulesOutSaysWhatIsWrong() {
        show(clear13())
        openRow()
        app.onNodeWithText("Edit").performClick()
        waitFor("Edit pot")
        app.onNodeWithText("More measurements").performScrollTo().performClick()
        type("Across the bottom, outside (cm)", "12")
        runBlocking {
            application.records.open().saveLocal(listOf(pot(1, """"name":"Clear pot","group":"Inner","topCm":"10"""")))
        }
        app.onNodeWithText("Save").performScrollTo().performClick()

        waitFor("There is a newer version")
        waitFor("The bottom can't be wider than the top.")
        box("Across the bottom, outside (cm)").assertTextContains("12")
    }

    @Test
    fun aValueFromAnotherDeviceIsAskedAboutAndTheRestIsKept() {
        show(clear13())
        openRow()
        app.onNodeWithText("Edit").performClick()
        waitFor("Edit pot")
        type("Across the top, outside (cm)", "12")
        runBlocking {
            application.records.open().saveLocal(listOf(
                pot(1, """"name":"Clear pot","group":"Inner","colour":"Green","topCm":"21","bottomCm":"20""""),
            ))
        }
        app.onNodeWithText("Save").performScrollTo().performClick()

        waitFor("There is a newer version")
        assertEquals("21", pots().single().text("topCm"))
        app.onNode(isSelectable() and hasText("12 cm")).performScrollTo().performClick()
        app.onNodeWithText("Save").performScrollTo().performClick()
        // The newer bottom is wider than the top that was kept, and the form's empty one puts it right
        waitFor("The bottom can't be wider than the top.")
        app.onNode(isSelectable() and hasText("Empty")).performScrollTo().performClick()
        app.onNodeWithText("Save").performScrollTo().performClick()
        waitForGone("Edit pot")
        val stored = pots().single()
        assertEquals(listOf("12", null, "Green"), listOf("topCm", "bottomCm", "colour").map { stored.text(it) })
    }

    @Test
    fun afterAnotherSizeNothingIsUnsavedAndTheMaterialStays() {
        openNew()
        type("How many", "5")
        app.onNodeWithText("Save and add another size").performScrollTo().performClick()
        app.waitUntil(10_000) { pots().size == 1 }
        app.waitForIdle()

        app.onNodeWithText("Outer pot").performScrollTo().performClick()
        app.onNode(hasText("Plastic") and isSelected()).assertExists()
        app.onNodeWithText("Nursery pot").performScrollTo().performClick()
        app.onNodeWithText("Cancel").performScrollTo().performClick()

        waitForGone("Add a pot")
        app.onNodeWithText("Leave without saving?").assertDoesNotExist()
    }

    @Test
    fun addingToTheShoppingListKeepsTheSheetOpen() {
        show(clear13())
        openRow()
        app.onNodeWithText("Add to shopping list").performClick()

        waitFor("On the shopping list")
        app.onNodeWithText("Delete").assertExists()
    }

    @Test
    fun aPotGoneBeforeItGoesOnTheListIsSaidToBeGone() {
        show(clear13())
        openRow()
        runBlocking {
            application.records.open().saveLocal(listOf(
                pot(1, """"name":"Clear pot","group":"Inner","topCm":"13","deletedAt":"2024-01-20T00:00:00Z""""),
            ))
        }
        app.onNodeWithText("Add to shopping list").performClick()

        waitFor("That pot isn't there any more.")
        assertEquals(0, runBlocking { application.records.open().list(space, "shoppingItems") }.size)
    }

    private fun deletedElsewhere() = runBlocking {
        application.records.open().saveLocal(listOf(
            pot(1, """"name":"Clear pot","group":"Inner","topCm":"13","deletedAt":"2024-01-20T00:00:00Z""""),
        ))
    }

    @Test
    fun aPotDeletedElsewhereWhileItsSheetIsOpenIsSaidToBeGone() {
        runBlocking { application.records.open().saveLocal(listOf(clear13())) }
        var view by mutableStateOf(CollectionView(space, revision = System.nanoTime()))
        application.collectionView.value = view
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { PotsScreen(view, onBack = {}) } }
        }
        openRow()
        deletedElsewhere()
        app.runOnIdle { view = CollectionView(space, revision = System.nanoTime()) }

        waitFor("That pot isn't there any more.")
        app.onNodeWithText("Add to shopping list").assertDoesNotExist()
    }

    @Test
    fun aPotDeletedElsewhereIsNotOpenedForEditing() {
        show(clear13())
        openRow()
        deletedElsewhere()
        app.onNodeWithText("Edit").performClick()

        waitFor("That pot isn't there any more.")
        app.onNodeWithText("Edit pot").assertDoesNotExist()
    }

    @Test
    fun aPotDeletedHereIsNotSaidToBeGone() {
        val store = testStore()
        runBlocking { store.saveLocal(listOf(clear13())) }
        var view by mutableStateOf(CollectionView(space, revision = System.nanoTime()))
        application.collectionView.value = view
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { PotsScreen(view, onBack = {}) } }
        }
        openRow()
        app.onNodeWithText("Delete").performClick()
        val hold = CompletableDeferred<Unit>()
        store.stored = hold
        app.onNodeWithText("Delete").performClick()
        // A sync reads the collection again after the pot is stored as deleted, before the delete has ended
        app.waitUntil(10_000) { pots().single().text("deletedAt") != null }
        app.runOnIdle { view = CollectionView(space, revision = System.nanoTime()) }

        waitFor("No nursery pots yet.")
        app.onNodeWithText("That pot isn't there any more.").assertDoesNotExist()
        hold.complete(Unit)
        app.waitForIdle()
        app.onNodeWithText("That pot isn't there any more.").assertDoesNotExist()
    }

    @Test
    fun theDeleteQuestionNamesTheSizeOfAPotWithOnlyOne() {
        show(clear13())
        openRow()
        app.onNodeWithText("Delete").performClick()

        waitFor("Delete Clear pot, 13 cm?")
    }

    @Test
    fun saveAndAddAnotherSizeKeepsTheFamilyAndClearsTheMeasurements() {
        openNew()
        type("Name (optional)", "Clear pot")
        type("Across the top, outside (cm)", "13")
        app.onNodeWithText("Save and add another size").performScrollTo().performClick()
        app.waitUntil(10_000) { pots().size == 1 && inputText("Across the top, outside (cm)").isEmpty() }
        assertEquals("Clear pot", inputText("Name (optional)"))

        type("Across the top, outside (cm)", "15")
        app.onNodeWithText("Add pot").performScrollTo().performClick()
        waitForGone("Add a pot")
        val saved = pots()
        assertEquals(2, saved.size)
        assertEquals(setOf("13", "15"), saved.map { it.text("topCm") }.toSet())
        assertEquals(2, saved.map { it.text("id") }.distinct().size)
        assertEquals(setOf("Clear pot"), saved.map { it.text("name") }.toSet())
    }



    @Test
    fun inchesAreSavedExactly() {
        val settings = RawRecord.read(MainSpaces.person, "settings",
            """{"id":"$SETTINGS_ID","LengthS":"Inches"}""")
        show(settings)
        waitFor("No nursery pots yet.")
        app.onNodeWithText("+ Add a nursery pot").performClick()
        waitFor("Add a pot")
        val unit = application.getString(R.string.plant_form_unit_inch)
        type("Across the top, outside ($unit)", "1.25")
        app.onNodeWithText("Add pot").performScrollTo().performClick()

        waitForGone("Add a pot")
        assertEquals("3.175", pots().single().text("topCm"))
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp")
    fun danishInputIsSavedWithAPoint() {
        show()
        waitFor(application.getString(R.string.pots_empty_nursery))
        app.onNodeWithText(application.getString(R.string.pots_add_nursery)).performClick()
        waitFor(application.getString(R.string.pots_add_pot))
        type(application.getString(R.string.pots_across_top, "cm"), "12,5")
        app.onNodeWithText(application.getString(R.string.pots_submit_add_pot)).performScrollTo().performClick()

        waitForGone(application.getString(R.string.pots_add_pot))
        assertEquals("12.5", pots().single().text("topCm"))
    }

    @Test
    fun namesAndTheSavedTabFollowTheKindInTheForm() {
        show(
            pot(1, """"name":"Inner name","group":"Inner","topCm":"13""""),
            pot(2, """"name":"Own name","group":"Standalone","topCm":"15""""),
        )
        waitFor("13 cm")
        app.onNodeWithText("+ Add a nursery pot").performClick()
        waitFor("Add a pot")
        app.onNodeWithText("Inner name").assertExists()
        app.onNodeWithText("Own name").assertDoesNotExist()
        app.onNodeWithContentDescription("What kind of pot").assertExists()
        app.onNodeWithContentDescription("What the pot is made of").assertExists()
        app.onNodeWithContentDescription("The colour of the pot").assertExists()

        app.onNodeWithText("Stands on its own").performScrollTo().performClick()
        app.onNodeWithText("Own name").assertExists()
        app.onNodeWithText("Inner name").assertDoesNotExist()
        type("Name (optional)", "Blue")
        app.onNodeWithText("Add pot").performScrollTo().performClick()

        app.waitUntil(10_000) { pots().size == 3 }
        app.waitUntil(10_000) {
            app.onAllNodes(hasText("On its own") and isSelected()).fetchSemanticsNodes().isNotEmpty()
        }
        waitFor("Blue")
    }

    @Test
    fun aMeasurementErrorOpensTheFoldAndStandsAtItsBox() {
        openNew()
        app.onNodeWithText("More measurements").performScrollTo().performClick()
        type("Across the bottom, outside (cm)", "0")
        app.onNodeWithText("More measurements").performScrollTo().performClick()
        app.onNodeWithText("Add pot").performScrollTo().performClick()

        val error = SemanticsMatcher.expectValue(SemanticsProperties.Error, "A measurement has to be more than 0.")
        box("Across the bottom, outside (cm)").assert(error)
    }

    @Test
    fun deleteNamesTheSizeWhenTheFamilyHasAnotherSize() {
        show(
            pot(1, """"name":"Clear pot","group":"Inner","topCm":"13""""),
            pot(2, """"name":"Clear pot","group":"Inner","topCm":"15""""),
        )
        waitFor("13 cm")
        app.onNodeWithText("13 cm", substring = true).performClick()
        waitFor("Delete")
        app.onNodeWithText("Delete").performClick()

        waitFor("Delete Clear pot, 13 cm?")
    }

    @Test
    fun onlyChoosingLeaveDiscardsAChangedPotWhileReadOnly() {
        runBlocking { application.records.open().saveLocal(emptyList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        var active by mutableStateOf<ActiveRecords?>(ActiveRecords())
        val left = AtomicInteger()
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    val model: PotsViewModel = viewModel(key = potsViewModelKey(space), factory = PotsViewModel.Factory)
                    val resources = LocalResources.current
                    val data = model.data(space)
                    val text = remember(resources, data?.inches == true) {
                        PotsText(resources, danish = false, inches = data?.inches == true)
                    }
                    val generatedName: (LibraryPot) -> String = remember(text) { { pot -> text.generatedName(pot) } }
                    LaunchedEffect(Unit) { model.load(CollectionView(space), "en", generatedName) }
                    PotsScreen(application, model, CollectionView(space), active, "en", text, generatedName) {
                        left.incrementAndGet()
                    }
                }
            }
        }
        waitFor("No nursery pots yet.")
        app.onNodeWithText("+ Add a nursery pot").performClick()
        waitFor("Add a pot")
        type("Name (optional)", "Clear")

        app.runOnIdle { active = ActiveRecords(login = Login("synthetic"), role = CollectionRole.Viewer) }

        waitFor("Not available here")
        box("Name (optional)").assertDoesNotExist()
        assertEquals(0, left.get())
        goBack()
        waitFor("Leave without saving?")
        app.onNodeWithText("Keep editing").performClick()
        waitFor("Not available here")
        assertEquals(0, left.get())
        goBack()
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        app.waitUntil(10_000) { left.get() == 1 }
        assertTrue(pots().isEmpty())
    }

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h407dp", fontScale = 2f)
    fun theDeleteSheetScrollsAtLargeText() {
        show(
            pot(1, """"name":"Clear pot","group":"Inner","topCm":"13""""),
            plant(11, """"innerPotId":"${id(1)}","status":"Active""""),
            plant(12, """"innerPotId":"${id(1)}","status":"Active""""),
        )
        // The list is there before the pots are read, and has nothing to scroll to until then
        app.waitUntil(10_000) {
            runCatching {
                app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("13 cm", substring = true))
            }.isSuccess
        }
        app.onNodeWithText("13 cm", substring = true).performClick()
        waitFor("Delete")
        app.onNodeWithText("Delete").performScrollTo().performClick()

        app.onNode(hasText("Delete") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rGB-w360dp-h720dp", fontScale = 2f)
    fun narrowLargeTextWrapsAndTheFormHasNoListChrome() {
        show()
        waitFor("No nursery pots yet.")
        val back = app.onNodeWithText("Back").getUnclippedBoundsInRoot()
        val add = app.onNodeWithText("+ Add a nursery pot").getUnclippedBoundsInRoot()
        assertTrue(add.top >= back.bottom)
        app.onNodeWithText("+ Add a nursery pot").performClick()
        waitFor("Add a pot")

        app.onNodeWithText(application.getString(R.string.pots_intro)).assertDoesNotExist()
        app.onNodeWithContentDescription(application.getString(R.string.pots_which_to_show)).assertDoesNotExist()
        val save = app.onNodeWithText("Add pot").getUnclippedBoundsInRoot()
        val another = app.onNodeWithText("Save and add another size").getUnclippedBoundsInRoot()
        assertTrue(another.top >= save.bottom)
    }
}
