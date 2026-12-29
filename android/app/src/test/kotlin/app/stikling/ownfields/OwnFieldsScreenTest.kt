package app.stikling.ownfields

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import app.stikling.*
import app.stikling.R
import app.stikling.account.Login
import app.stikling.core.fields.FieldKind
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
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
class OwnFieldsScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val memory = MemoryRecordStore()
    private val space = MainSpaces.collection
    private val view = CollectionView(space)
    private val editor = ActiveRecords()
    private var active = editor
    private lateinit var model: OwnFieldsViewModel
    private val saved = AtomicInteger()
    private val opened = AtomicInteger()
    private var fail = false
    private var blocked: CompletableDeferred<Unit>? = null
    private val store = object : RecordStore by memory {
        override suspend fun saveLocal(records: List<RawRecord>) {
            if (fail) error("synthetic write failure")
            memory.saveLocal(records)
        }
    }
    private fun setup() {
        ui.activityRule.scenario.onActivity { activity ->
            model = ViewModelProvider(activity, OwnFieldsViewModel.Factory)[OwnFieldsViewModel::class.java]
            model.current = { active }
            model.openStore = { opened.incrementAndGet(); blocked?.await(); store }
            model.notifyWrite = { saved.incrementAndGet() }
        }
    }
    private fun show() {
        setup()
        ui.activityRule.scenario.onActivity { a ->
            a.setContent { StiklingTheme { OwnFieldsPage(model, view, active, false) {} } }
        }
    }
    private fun pump() { ui.onAllNodes(isRoot()).fetchSemanticsNodes() }
    private fun waitFor(s: String) {
        ui.waitUntil(15000) { ui.onAllNodesWithText(s).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun click(s: String) { ui.onNodeWithText(s).performScrollTo().performClick() }
    private fun openAdd() { waitFor("No fields of your own yet."); click("Add a field") }

    @Test fun removingAChoiceFromALegacyFieldLeavesThePlantsValueUntouched() {
        val fid = "ab000000-0000-0000-0000-000000000001"
        val pid = "ab000000-0000-0000-0000-000000000002"
        val old = RawRecord.read(space, "ownFields", """{"id":"$fid","name":"Sun spot","kind":"Choice","choices":[null,"East"]}""")
        val kept = RawRecord.read(space, "plants", """{"id":"$pid","nickname":"One","ownFields":{"$fid":"East"}}""")
        val none = RawRecord.read(space, "plants", """{"id":"ab000000-0000-0000-0000-000000000003","ownFields":null}""")
        runBlocking { memory.saveLocal(listOf(old, kept, none)) }
        show()
        waitFor("Sun spot")
        ui.onNode(hasText("Sun spot") and hasClickAction()).performScrollTo().performClick()
        ui.onNodeWithContentDescription("Remove: East").performScrollTo().performClick()
        waitFor("No choices yet.")
        val actual = runBlocking { memory.list(space, "plants").associateBy { it.key } }
        assertEquals(kept.data, actual.getValue(kept.key).data)
        assertEquals(none.data, actual.getValue(none.key).data)
    }

    @Test @Config(qualifiers="da-rDK-w640dp-h360dp-land")
    fun aPanelKeepsTheWholeSpokenRowAndItsChoiceActionsAtDoubleSize() {
        val session = OwnFieldsSession(memory, editor, true, { true })
        runBlocking { session.apply(FieldEdit.Add("Præmie", FieldKind.Choice, "Bladguld", false, false)) }
        setup()
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                StiklingTheme { OwnFieldsPage(model, view, editor, true) {} }
            }
        } }
        ui.waitUntil(15000) { pump(); model.rows(editor)?.size == 1 }
        ui.onNode(hasText("Mere") and hasClickAction()).assertExists()
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Præmie"))
        val row = ui.onNode(hasText("Præmie") and hasText("Valg: Bladguld") and
            hasText("På ingen planter endnu") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals("Rediger felt", row.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        row.performClick()
        ui.onNodeWithContentDescription("Omdøb: Bladguld").performScrollTo().assertHasClickAction()
        ui.onNodeWithContentDescription("Fjern: Bladguld").performScrollTo().assertHasClickAction()
        assertEquals(0, saved.get())
    }

    @Test fun failedSaveKeepsDraftAndRetryCreatesExactlyOneRow() {
        show(); openAdd()
        ui.onNode(hasSetTextAction()).performTextInput("Awards")
        fail = true; click("Add field")
        waitFor("Couldn't save that. Try again.")
        ui.onNode(hasSetTextAction()).assertTextContains("Awards")
        fail = false; click("Add field")
        waitFor("On no plants yet"); ui.onNodeWithText("Awards").assertExists()
        assertEquals(1, saved.get())
    }

    @Test fun standaloneEntryRestoresThroughRestartWithoutDependingOnMenuWiring() {
        val app = ui.activity.application as StiklingApplication
        app.testStatus().value = SyncStatus(active = editor, localLoaded = true)
        val restart = Restart(ui)
        restart.show { OwnFieldsScreen(view, {}) }
        openAdd()
        ui.onNode(hasSetTextAction()).performTextInput("Awards")
        click("Choice")
        ui.onAllNodes(hasSetTextAction())[1].performTextInput("Gold")
        restart.now()
        waitFor("Choices, one per line")
        ui.onAllNodes(hasSetTextAction())[0].assertTextContains("Awards")
        ui.onAllNodes(hasSetTextAction())[1].assertTextContains("Gold")
        click("Add field")
        waitFor("Choice: Gold")
        ui.onNodeWithText("Awards").assertExists()
    }

    @Test fun savedInstanceRestoresAChoiceDraftWithoutThePreviousViewModel() {
        var registry = SaveableStateRegistry(null) { true }
        fun install() {
            ui.activityRule.scenario.onActivity { a ->
                // Deliberately new: a real killed process cannot retain its old ViewModel.
                model = OwnFieldsViewModel(a.application).apply {
                    current = { editor }; openStore = { store }; notifyWrite = { saved.incrementAndGet() }
                }
                a.setContent {
                    CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                        StiklingTheme { OwnFieldsPage(model, view, editor, false) {} }
                    }
                }
            }
        }
        install(); openAdd()
        ui.onNode(hasSetTextAction()).performTextInput("Season")
        click("Choice")
        ui.onAllNodes(hasSetTextAction())[1].performTextInput("Early")
        val entries = ui.runOnIdle { registry.performSave() }
        ui.activityRule.scenario.onActivity { it.setContent { Text("Stopped") } }
        waitFor("Stopped")
        registry = SaveableStateRegistry(entries) { true }
        install(); waitFor("Choices, one per line")
        ui.onAllNodes(hasSetTextAction())[0].assertTextContains("Season")
        ui.onAllNodes(hasSetTextAction())[1].assertTextContains("Early")
        click("Add field")
        waitFor("Choice: Early"); assertEquals(1, saved.get())
    }

    @Test @Config(qualifiers="en-rGB-w640dp-h360dp-land")
    fun aLongFieldCanBeEditedWithDoubleSizeTextInLandscape() {
        setup()
        ui.activityRule.scenario.onActivity { a -> a.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                StiklingTheme { OwnFieldsPage(model, view, editor, false) {} }
            }
        } }
        ui.waitUntil(15000) { pump(); model.rows(editor) != null }
        // LazyColumn has not composed the offscreen button at 200%. Scroll the list first,
        // as a person would, then interact with the real control.
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Add a field"))
        ui.onNodeWithText("Add a field").performClick()
        ui.onNode(hasSetTextAction()).performScrollTo().performTextInput("Long field name")
        click("Add field")
        ui.waitUntil(15000) { pump(); model.rows(editor)?.singleOrNull()?.name == "Long field name" }
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Long field name"))
        ui.onNodeWithText("Long field name").assertExists()
        assertEquals(1, saved.get())
    }

    @Test fun discardNeedsConfirmationAndDoesNotSave() {
        show(); openAdd()
        ui.onNode(hasSetTextAction()).performTextInput("Unsaved field")
        click("Cancel"); ui.onNodeWithText("Leave").performClick()
        waitFor("No fields of your own yet.")
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(0); assertEquals(0, saved.get())
    }

    @Test fun doubleTapWhileOpeningTheStoreRunsOnlyOneSave() {
        show(); openAdd()
        val gate = CompletableDeferred<Unit>()
        blocked = gate
        ui.runOnIdle {
            val command = FieldEdit.Add("Awards", FieldKind.Text, "", false, false)
            model.save(editor, false, "same opening", command)
            model.save(editor, false, "same opening", command)
            assertEquals(editor, model.writing)
        }
        gate.complete(Unit)
        ui.waitUntil(15000) { pump(); saved.get() == 1 && model.writing == null }
        assertEquals(1, runBlocking { memory.list(space, "ownFields") }.size)
    }

    @Test fun changingOwnerWhileStoreOpensCannotWriteOrRunSync() {
        setup(); val gate = CompletableDeferred<Unit>(); blocked = gate
        ui.runOnIdle { model.save(editor, false, "old form", FieldEdit.Add("Wrong collection", FieldKind.Text, "", false, false)) }
        ui.waitUntil(15000) { pump(); opened.get() == 1 }
        active = ActiveRecords(Login("other"), role = CollectionRole.Viewer)
        gate.complete(Unit)
        ui.waitUntil(15000) { pump(); model.writing == null }
        assertTrue(runBlocking { memory.list(space, "ownFields") }.isEmpty()); assertEquals(0, saved.get())
    }

    @Test fun aCommittedFieldNotifiesItsOwnCollectionAfterSwitchingToAnotherOne() {
        val first = ActiveRecords(Login("field-editor"), "person-1", "collection-a", CollectionRole.Editor)
        val second = first.copy(collectionId = "collection-b")
        val selected = MutableStateFlow(first)
        val notified = CopyOnWriteArrayList<ActiveRecords>()
        val switchingStore = object : RecordStore by store {
            override suspend fun saveLocal(records: List<RawRecord>) {
                store.saveLocal(records)
                // Switch after both the field and its change mark are stored, before the caller resumes.
                selected.value = second
            }
        }
        setup()
        ui.activityRule.scenario.onActivity { activity ->
            model.current = { selected.value }
            model.openStore = { switchingStore }
            model.notifyWrite = { notified.add(it) }
            activity.setContent {
                val owner by selected.collectAsState()
                StiklingTheme {
                    RecordsPage(owner) { OwnFieldsPage(model, CollectionView(owner.space), owner, false) {} }
                }
            }
        }
        openAdd()
        ui.onNode(hasSetTextAction()).performTextInput("Awards")
        click("Add field")
        ui.waitUntil(15000) {
            pump()
            selected.value == second && model.writing == null && model.rows(second) != null
        }
        runBlocking {
            val field = memory.list(first.space, "ownFields").single()
            assertEquals("Awards", field.data.getValue("name").jsonPrimitive.content)
            assertEquals(listOf(field.key), memory.pending(first.space, setOf("ownFields"), 4, null).map { it.key })
            assertTrue(memory.list(second.space, "ownFields").isEmpty())
            assertTrue(memory.pending(second.space, setOf("ownFields"), 4, null).isEmpty())
        }
        assertNull(model.outcome)
        ui.onAllNodesWithText("Awards").assertCountEquals(0)
        ui.onNodeWithText("No fields of your own yet.").assertExists()
        assertEquals("Only the collection with the committed change must be notified.", listOf(first), notified.toList())
    }

    @Test fun helperAndViewerSeeNoFieldsAndCannotOpenTheStore() {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            active = ActiveRecords(Login("synthetic"), role = role)
            show()
            ui.onNodeWithText("More").assertExists()
            ui.onAllNodesWithText("Your fields").assertCountEquals(0)
            ui.onAllNodesWithText("Add a field").assertCountEquals(0)
        }
        assertEquals(0, opened.get()); assertEquals(0, saved.get())
    }
    @Test fun newlySyncedMultiplePicksRequireTheRealConfirmationButton() {
        val session = OwnFieldsSession(memory, editor, false, { true })
        val field = runBlocking {
            session.apply(FieldEdit.Add("Season", FieldKind.Choice, "Green\nGold", false, true))
            session.load().single()
        }
        show(); waitFor("Season"); click("Season")
        waitFor("Allow several picks")
        // The visible count is still zero, but another device has added a multi-pick value.
        val plant = """{"id":"abcdef00-1234-4567-89ab-000000000001","nickname":"Lily","createdAt":"2024-01-03T11:00:00Z","updatedAt":"2024-01-03T11:00:00Z","ownFields":{"FIELD":VALUE}}"""
            .replace("FIELD", field.id).replace("VALUE", kotlinx.serialization.json.JsonPrimitive("Green\nGold").toString())
        runBlocking { memory.saveLocal(listOf(RawRecord.read(space, "plants", plant))) }
        click("Allow several picks")
        waitFor("Allow one pick")
        assertEquals(0, saved.get())
        assertTrue(runBlocking { session.load().single().severalPicks })
        ui.onNodeWithText("1 plant has more than one pick. It keeps them until you change them.").assertExists()
        click("Allow one pick")
        ui.waitUntil(15000) { pump(); model.rows(editor)?.singleOrNull()?.severalPicks == false && model.writing == null }
        assertEquals(1, saved.get())
        assertFalse(runBlocking { session.load().single().severalPicks })
    }

    @Test fun newerRenameNeedsAnExplicitChoiceAndKeepingItNeverEnqueuesAnotherWrite() {
        val session = OwnFieldsSession(memory, editor, false, { true })
        val original = runBlocking {
            session.apply(FieldEdit.Add("Reading", FieldKind.Text, "", false, false))
            session.catalog().records.values.single()
        }
        show(); waitFor("Reading"); click("Reading")
        ui.onNode(hasSetTextAction()).performTextReplacement("My draft")
        runBlocking { session.apply(FieldEdit.Rename(original, "Newer name")) }
        click("Rename"); waitFor("There is a newer version")
        assertEquals(0, saved.get())
        click("The newer one"); click("Rename")
        ui.waitUntil(15000) { pump(); model.writing == null && model.question.question == null }
        assertEquals("Newer name", runBlocking { session.load().single().name })
        assertEquals(0, saved.get())
    }

    @Test fun leavingARemotelyDeletedFieldDoesNotSaveOrBringItBack() {
        val session = OwnFieldsSession(memory, editor, false, { true })
        val original = runBlocking {
            session.apply(FieldEdit.Add("Reading", FieldKind.Text, "", false, false))
            session.catalog().records.values.single()
        }
        show(); waitFor("Reading"); click("Reading")
        ui.onNode(hasSetTextAction()).performTextReplacement("My draft")
        runBlocking { session.apply(FieldEdit.Remove(original.key.id)) }
        click("Rename"); waitFor("This was deleted somewhere else"); click("Leave it deleted")
        waitFor("No fields of your own yet.")
        assertEquals(0, saved.get())
        assertTrue(runBlocking { session.load().isEmpty() })
    }
    @Test fun deletedBeforeFirstKeystrokeStillOffersExplicitRecoveryAfterProcessStop() {
        val session = OwnFieldsSession(memory, editor, false, { true })
        val original = runBlocking {
            session.apply(FieldEdit.Add("Reading", FieldKind.Choice, "Green", false, false))
            session.catalog().records.values.single()
        }
        var registry = SaveableStateRegistry(null) { true }
        fun install() {
            ui.activityRule.scenario.onActivity { a ->
                model = OwnFieldsViewModel(a.application).apply {
                    current = { editor }; openStore = { store }; notifyWrite = { saved.incrementAndGet() }
                }
                a.setContent {
                    CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                        StiklingTheme { OwnFieldsPage(model, view, editor, false) {} }
                    }
                }
            }
        }
        install(); waitFor("Reading"); click("Reading")
        ui.onAllNodes(hasSetTextAction())[0].assertTextContains("Reading")
        val entries = ui.runOnIdle { registry.performSave() }
        ui.activityRule.scenario.onActivity { it.setContent { Text("Stopped") } }
        waitFor("Stopped")
        runBlocking { session.apply(FieldEdit.Remove(original.key.id)) }
        registry = SaveableStateRegistry(entries) { true }
        install(); waitFor("That field is gone.")
        ui.onNode(hasSetTextAction()).assertTextContains("Reading")
        ui.onNode(hasSetTextAction()).performTextReplacement("Restored reading")
        click("Rename"); waitFor("This was deleted somewhere else")
        assertEquals(0, saved.get())
        assertTrue(runBlocking { session.load().isEmpty() })
        click("Undo the deletion and save")
        ui.waitUntil(15000) { pump(); model.rows(editor)?.singleOrNull()?.name == "Restored reading" && model.writing == null }
        assertEquals(1, saved.get())
        assertEquals(original.key.id, runBlocking { session.load().single().id })
        assertEquals(listOf("Green"), runBlocking { session.load().single().choices })
    }

    @Test fun renameBeforeFirstKeystrokeKeepsTheOpenedNameAndRequiresChoosing() {
        val session = OwnFieldsSession(memory, editor, false, { true })
        val original = runBlocking {
            session.apply(FieldEdit.Add("Reading", FieldKind.Text, "", false, false))
            session.catalog().records.values.single()
        }
        show(); waitFor("Reading"); click("Reading")
        ui.onNode(hasSetTextAction()).assertTextContains("Reading")
        runBlocking { session.apply(FieldEdit.Rename(original, "Newer name")) }
        ui.runOnIdle { model.load(editor, false) }
        ui.waitUntil(15000) { pump(); model.rows(editor)?.singleOrNull()?.name == "Newer name" }
        ui.onNode(hasSetTextAction()).assertTextContains("Reading")
        ui.onNode(hasSetTextAction()).performTextReplacement("My draft")
        click("Rename"); waitFor("There is a newer version")
        assertEquals(0, saved.get())
        click("The newer one"); click("Rename")
        ui.waitUntil(15000) { pump(); model.writing == null && model.question.question == null }
        ui.onNode(hasSetTextAction()).assertTextContains("Newer name")
        assertEquals(0, saved.get())
    }


    private fun addedElsewhere(name: String, kind: FieldKind = FieldKind.Text, choices: String = "") =
        runBlocking {
            val session = OwnFieldsSession(memory, editor, false, { true })
            session.apply(FieldEdit.Add(name, kind, choices, false, false))
            session.load().single { it.name == name }.id
        }

    private val changedMessage get() = ui.activity.getString(R.string.own_fields_screen_changed)

    @Test fun addingAFieldWorksOnTheSecondTryAfterAnotherOneArrived() {
        show(); openAdd()
        ui.onNode(hasSetTextAction()).performTextInput("Awards")
        addedElsewhere("Season")
        click("Add field")
        waitFor(changedMessage)
        assertEquals(0, saved.get())
        click("Add field")
        ui.waitUntil(15000) { pump(); saved.get() == 1 && model.writing == null }
        assertEquals(setOf("Awards", "Season"),
            runBlocking { OwnFieldsSession(memory, editor, false, { true }).load().map { it.name }.toSet() })
    }

    @Test fun aTypedChoiceCanBeAddedAfterTheFieldWasRenamedInTheSameSheet() {
        addedElsewhere("Season", FieldKind.Choice, "Green")
        show(); waitFor("Season"); click("Season")
        ui.onAllNodes(hasSetTextAction())[1].performScrollTo().performTextInput("Gold")
        ui.onAllNodes(hasSetTextAction())[0].performScrollTo().performTextReplacement("Flower colour")
        // The first says "Rename" for the field, the other is the choice's own.
        ui.onAllNodesWithText("Rename")[0].performScrollTo().performClick()
        ui.waitUntil(15000) { pump(); saved.get() == 1 && model.writing == null && model.outcome == null &&
            model.rows(editor)?.singleOrNull()?.name == "Flower colour" }
        click("Add")
        ui.waitUntil(15000) { pump(); saved.get() == 2 && model.writing == null }
        ui.onAllNodesWithText(changedMessage).assertCountEquals(0)
        assertEquals(listOf("Green", "Gold"),
            runBlocking { OwnFieldsSession(memory, editor, false, { true }).load().single().choices })
    }

    @Test fun aTypedChoiceCanBeAddedOnTheSecondTryAfterTheFieldChangedElsewhere() {
        val id = addedElsewhere("Season", FieldKind.Choice, "Green")
        show(); waitFor("Season"); click("Season")
        ui.onAllNodes(hasSetTextAction())[1].performScrollTo().performTextInput("Gold")
        runBlocking { OwnFieldsSession(memory, editor, false, { true }).apply(FieldEdit.Several(id, true)) }
        click("Add")
        waitFor(changedMessage)
        assertEquals(0, saved.get())
        click("Add")
        ui.waitUntil(15000) { pump(); saved.get() == 1 && model.writing == null }
        assertEquals(listOf("Green", "Gold"),
            runBlocking { OwnFieldsSession(memory, editor, false, { true }).load().single().choices })
    }

    @Test fun aQuestionAboutTheKindIsNotAnsweredByRename() {
        val id = addedElsewhere("Reading")
        show(); waitFor("Reading"); click("Reading")
        click("Number")
        runBlocking {
            OwnFieldsSession(memory, editor, false, { true }).apply(FieldEdit.Kind(id, FieldKind.Date, FieldKind.Text))
        }
        click("Change to Number")
        waitFor("There is a newer version")
        ui.onNodeWithText("Rename").assertIsNotEnabled()
        assertEquals(0, saved.get())
    }

    private fun addChoiceField(choices: String) {
        show(); openAdd()
        ui.onNode(hasSetTextAction()).performTextInput("Season")
        click("Choice")
        ui.onAllNodes(hasSetTextAction())[1].performTextInput(choices)
        click("Add field")
    }

    @Test fun aChoiceThatIsTooLongSaysSo() {
        addChoiceField("x".repeat(41))
        waitFor("A choice can be at most 40 characters.")
        assertEquals(0, saved.get())
    }

    @Test fun tooManyChoicesSaySo() {
        addChoiceField((1..51).joinToString("\n") { "Choice $it" })
        waitFor("A field can have at most 50 choices.")
        assertEquals(0, saved.get())
    }
}
