package app.stikling

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.edits.sheetOwner
import app.stikling.ownfields.OwnFieldsViewModel
import app.stikling.plants.PlantsScreen
import app.stikling.removed.RemovedViewModel
import app.stikling.tags.TagsViewModel
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayUi
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A list must survive not only the back stack, but also the empty first frame before the local read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreColdListTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private fun text(id: Int) = app.getString(id)
    private fun number(n: Int) = n.toString().padStart(2, '0')
    private fun row(kind: String, data: String) = RawRecord.read(space, kind, data)

    private fun enter(title: Int, rows: List<RawRecord>): Restart {
        val application = app
        ui.waitUntil(12_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            application.sync.state.value.active?.space == space
        }
        runBlocking { application.records.open().saveLocal(rows) }
        val restart = Restart(ui)
        restart.show {
            val sync by application.sync.state.collectAsState()
            val view by application.collectionView.collectAsState()
            StiklingApp(application.account, TodayUi.Loading, sync, {}, view,
                plants = { add, added -> PlantsScreen(application, view, add, added) },
                onStartRound = {}, systemColours = false, systemColoursAvailable = false, onSystemColoursChanged = {})
        }
        ui.onNodeWithText(text(R.string.more)).performClick()
        ui.onNodeWithText(text(title)).performScrollTo().performClick()
        return restart
    }

    private fun cold(title: Int, ready: Int, waiting: SemanticsMatcher, rows: List<RawRecord>, name: String,
        prepare: (ViewModelStoreOwner, ActiveRecords, suspend () -> RecordStore) -> Unit) {
        val records = runBlocking { app.records.open() }
        val restart = enter(title, rows)
        ui.awaitNode(hasText(text(ready)))
        val far = ui.scrollFar(hasText("$name 30"), hasText("$name 01"))
        val active = checkNotNull(app.sync.state.value.active)
        restart.stop() // Destroy the view models too.
        val gate = CompletableDeferred<Unit>()
        try {
            restart.start { owner -> prepare(owner, active) { gate.await(); records } }
            ui.awaitNode(waiting)
            ui.settle() // The short loading list really got a layout before the records were released.
        } finally { gate.complete(Unit) }
        ui.assertKept(far)
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        val menuRow = hasText(text(title)) and hasClickAction()
        ui.awaitNode(menuRow)
        ui.onNode(menuRow).assertIsDisplayed()
    }

    @Test fun ownFieldsReopenAtTheFieldBeingRead() {
        val fields = (1..30).map { n -> row("ownFields",
            """{"id":"${id(n)}","name":"Trait ${number(n)}","kind":"Text"}""") }
        cold(R.string.plant_form_fields, R.string.own_fields_add_plus, hasText(text(R.string.own_kinds_loading)), fields,
            "Trait") { fresh, active, read ->
            ViewModelProvider(fresh, OwnFieldsViewModel.Factory)["own-fields|${active.sheetOwner}", OwnFieldsViewModel::class.java]
                .openStore = read
        }
    }

    @Test fun tagsReopenAtTheTagBeingRead() {
        val plants = (1..30).map { n -> row("plants",
            """{"id":"${id(n)}","nickname":"One fern $n","tags":["Label ${number(n)}"]}""") }
        cold(R.string.plant_form_tags, R.string.tags_rooms_tags_hint, hasText(text(R.string.tags_loading)), plants,
            "Label") { fresh, active, read ->
            val key = "tags|${active.space.owner.name}|${active.space.id}"
            ViewModelProvider(fresh, TagsViewModel.Factory)[key, TagsViewModel::class.java].openStore = read
        }
    }

    @Test fun recentlyRemovedReopensAtTheSameTombstone() {
        val now = Clock.System.now()
        val deleted = (1..30).map { n -> row("plants",
            """{"id":"${id(n)}","nickname":"Removed ${number(n)}","deletedAt":"${now - n.minutes}"}""") }
        val application = app
        cold(R.string.recently_removed_removed_title, R.string.recently_removed_removed_intro,
            hasContentDescription(text(R.string.loading)), deleted, "Removed") { fresh, active, read ->
            val factory = viewModelFactory { initializer { RemovedViewModel(application, read) } }
            ViewModelProvider(fresh, factory)["removed|${active.space.owner.name}|${active.space.id}", RemovedViewModel::class.java]
        }
    }

    @Test fun tidyPlantReturnsToItsRowEvenWhenTheReportHasToWaitForSync() {
        val plants = (1..20).map { n -> row("plants", """{"id":"${id(n)}","nickname":"Fern ${number(n)}"}""") }
        enter(R.string.tidy_up_title, plants)
        ui.awaitNode(hasText(text(R.string.tidy_up_intro)))
        val far = ui.scrollFar(hasText("Fern 18"))
        ui.onNode(far).performClick()
        ui.awaitNode(hasContentDescription(text(R.string.plant_form_actions)))
        val records = runBlocking { app.records.open() }
        runBlocking {
            records.withPullLock {
                ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                ui.awaitNode(hasContentDescription(text(R.string.loading)))
                ui.awaitNode(hasText(text(R.string.tidy_up_title)))
                ui.settle()
            }
        }
        ui.assertKept(far)
    }

    @After fun close() = runBlocking { app.records.close() }
}
