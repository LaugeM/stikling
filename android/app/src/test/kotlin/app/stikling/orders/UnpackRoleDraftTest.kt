package app.stikling.orders

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.viewModelScope
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnpackRoleDraftTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val editor = ActiveRecords(Login("synthetic"), id(80), id(81), CollectionRole.Editor)
    private val helper = editor.copy(role = CollectionRole.Helper)
    private val viewer = editor.copy(role = CollectionRole.Viewer)
    private val otherPerson = editor.copy(personId = id(82))
    private val otherCollection = editor.copy(collectionId = id(83))
    private val note = "Synthetic arrival note kept for its author"
    private val submit = hasClickAction() and hasText("Unpack 1 item")
    private val records = MemoryRecordStore()

    private fun await(node: SemanticsMatcher) {
        ui.waitUntil(15_000) { ui.onAllNodes(node).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(text: String) {
        val button = hasText(text) and hasClickAction()
        await(button)
        ui.onAllNodes(button).onLast().performScrollTo().performClick()
    }

    private fun seed(who: ActiveRecords, seller: String) = runBlocking {
        records.saveLocal(listOf(
            RawRecord.read(who.space, "orders", """{"id":"${id(1)}","sellerName":"$seller","orderedOn":"2026-11-01"}"""),
            RawRecord.read(who.space, "orderItems", """{"id":"${id(2)}","orderId":"${id(1)}","name":"Sample fern"}"""),
        ))
    }

    private fun snapshot() = runBlocking {
        listOf("orders", "orderItems", "plants", "propagations", "timeline").flatMap { records.list(editor.space, it) }
    }

    /** Like OpenPages, replaces the model when the active member or role changes. Restoration starts with no model. */
    private inner class Host(private val store: RecordStore = records) {
        var active by mutableStateOf(editor)
        private var drawn by mutableStateOf(true)
        private var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        var shown: OrdersViewModel? = null
            private set

        init {
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    if (drawn) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                        val member = active
                        val model = remember(member) {
                            OrdersViewModel(app, member, "en", open = { store }, currentRecords = { active })
                        }
                        SideEffect { shown = model }
                        DisposableEffect(model) { onDispose { model.viewModelScope.cancel() } }
                        LaunchedEffect(model) { model.refresh() }
                        StiklingTheme { OrderPage(model, id(1), false, R.string.orders_list_title, {}, {}, {}) }
                    }
                }
            }
        }

        fun restoreAs(who: ActiveRecords, values: Map<String, List<Any?>> = saved()) {
            ui.runOnIdle { drawn = false }
            ui.waitForIdle()
            ui.runOnIdle {
                active = who
                registry = SaveableStateRegistry(values) { true }
                drawn = true
            }
        }

        fun saved() = ui.runOnIdle { registry.performSave() }
        fun role(who: ActiveRecords) = ui.runOnIdle { active = who }
    }

    private fun dirty(store: RecordStore = records): Host {
        seed(editor, "Example seller")
        val host = Host(store)
        tap("Unpack")
        tap("Cutting")
        tap("More about how it arrived")
        val field = hasSetTextAction() and hasText("Note")
        await(field)
        ui.onNode(field).performScrollTo().performTextReplacement(note)
        await(hasSetTextAction() and hasText(note))
        return host
    }

    @Test fun losingAndRegainingEditAccessPreservesTheNoteAndCuttingChoiceAndNeverWritesWhileReadOnly() {
        val host = dirty()
        val before = snapshot()
        fun paused() {
            await(hasText(app.getString(R.string.plant_page_problem_refused)))
            ui.onNodeWithText(note).assertExists()
            ui.onNode(hasSetTextAction() and hasText(note)).assertDoesNotExist()
            ui.onNode(submit).assertIsNotEnabled().performTouchInput { click() }
            ui.waitForIdle()
            assertNull(checkNotNull(host.shown).job)
            assertEquals(before, snapshot())
        }
        host.role(helper)
        paused()
        host.restoreAs(viewer)
        paused()
        host.role(editor)
        await(hasSetTextAction() and hasText(note))
        ui.onNode(hasText("Cutting") and isSelected()).assertExists()
        ui.onNode(submit).assertIsEnabled()
        assertEquals(before, snapshot())
    }

    @Test fun anotherPersonOrCollectionCannotRestoreTheOriginalMembersDraftEvenIfTheOrderAndItemIdsMatch() {
        val host = dirty()
        val saved = host.saved()
        // First switch within the same composition, where rememberSaveable's inputs must reset.
        seed(otherPerson, "Second seller")
        host.role(otherPerson)
        await(hasText("Order from Second seller"))
        ui.onNodeWithText(note).assertDoesNotExist()
        ui.onNode(submit).assertDoesNotExist()
        // Then simulate a process restoring the old saved bundle, which does not validate inputs for us.
        for ((who, seller) in listOf(otherPerson to "Second seller", otherCollection to "Third seller")) {
            seed(who, seller)
            host.restoreAs(who, saved)
            await(hasText("Order from $seller"))
            ui.onNodeWithText(note).assertDoesNotExist()
            ui.onNode(submit).assertDoesNotExist()
            tap("Unpack")
            tap("More about how it arrived")
            await(hasSetTextAction() and hasText("Note"))
            ui.onNode(hasSetTextAction() and hasText(note)).assertDoesNotExist()
        }
    }

    /** Real click and store path, then dispose the old model with its save callback still suspended. */
    private fun restoreAtCommit(otherNote: String? = null) {
        val persisted = CompletableDeferred<Unit>()
        val backing = records
        val gate = object : RecordStore by backing {
            override suspend fun saveLocal(records: List<RawRecord>) {
                // Both devices derive the same target ID. Only the arrival information distinguishes this copy.
                val durable = records.map { row ->
                    if (otherNote != null && row.key.kind == "propagations")
                        RawRecord.read(editor.space, row.key.kind, JsonObject(row.data + ("arrivalNote" to JsonPrimitive(otherNote))).toString())
                    else row
                }
                backing.saveLocal(durable)
                persisted.complete(Unit)
                awaitCancellation()
            }
        }
        val host = dirty(gate)
        ui.onNode(submit).performClick()
        ui.waitUntil(15_000) { persisted.isCompleted }
        val before = snapshot()
        host.restoreAs(editor, host.saved())
        if (otherNote == null) {
            await(hasText("Now a cutting"))
            ui.waitUntil(15_000) { ui.onAllNodes(hasText("Unpack order from Example seller")).fetchSemanticsNodes().isEmpty() }
            ui.onNode(hasText("already been changed", substring = true)).assertDoesNotExist()
        } else {
            await(hasText("1 item had already been changed", substring = true))
            ui.onNode(hasSetTextAction() and hasText(note)).assertExists()
            ui.onNode(hasText("Cutting") and isSelected()).assertExists()
        }
        assertEquals(1, before.count { it.key.kind == "propagations" })
        assertEquals(before, snapshot())
    }

    @Test fun ownUnpackWithANoteClosesAfterTheCommitEvenWithoutItsCallback() = restoreAtCommit()
    @Test fun anotherDevicesUnpackWithTheSameLinkButDifferentNoteLeavesTheDraftOpen() = restoreAtCommit("Other synthetic note")

    @After fun close() = runBlocking { app.records.close() }
}
