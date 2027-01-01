package app.stikling.propagations

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.*
import app.stikling.R
import app.stikling.account.Login
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayUi
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Starts on Today and uses the real Propagate tab. The role and the local store are synthetic. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BatchStageListEntryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val list get() = ui.onNode(hasScrollToIndexAction())
    private fun action(res: Int) = hasText(app.getString(res)) and hasClickAction()
    private val experiment = "experiment:Tray"
    private val started = "stage:Started"
    private val rooted = "stage:Rooted"

    @After fun close() = runBlocking { app.records.close() }

    private fun open(role: CollectionRole, owner: Boolean = false): List<RawRecord> {
        val active = ActiveRecords(Login(id(90)), id(90), id(91), role)
        fun batch(n: Int, name: String, stage: String, day: Int, number: String, extra: String = "") =
            RawRecord.read(active.space, "propagations",
                """{"id":"${id(n)}","nickname":"$name","stage":"$stage","startedOn":"2026-03-0$day","collectionNumber":"$number"$extra}""")
        val rows = listOf(batch(1, "Mint by sink", "Started", 8, "117a"), batch(2, "Mint by bed", "Started", 4, "118b"),
            batch(3, "Rose by sink", "Rooted", 1, "114", ""","type":"Seed""""), batch(4, "Mint trial", "Rooting", 9, "117c", ""","experiment":"Tray""""),
            batch(5, "Mint archive", "Done", 7, "117d"))
        val application = app
        runBlocking { application.records.open().saveLocal(rows) }
        ui.runOnIdle {
            application.testStatus().value = SyncStatus(signedIn = true, localLoaded = true, active = active,
                memberships = listOf(Membership(id(91), "Example windowsill", role, isOwner = owner)))
            application.collectionView.value = CollectionView(active.space, 1)
        }
        Restart(ui).show {
            val status by application.sync.state.collectAsState()
            val view by application.collectionView.collectAsState()
            StiklingApp(application.account, TodayUi.Loading, status, {}, view, plants = { _, _ -> },
                onStartRound = {}, systemColours = false, systemColoursAvailable = false, onSystemColoursChanged = {})
        }
        ui.awaitNode(action(R.string.propagate))
        ui.onNode(action(R.string.propagate)).performClick()
        ui.reachItem(started, 15_000)
        return rows
    }

    private fun control(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        list.performScrollToNode(matcher)
        return ui.onNode(matcher).performScrollTo()
    }

    // Check keys for the whole LazyColumn, not just the current viewport. The old result can remain
    // on screen briefly while the new query is being prepared.
    private fun shows(vararg ordered: String, absent: List<String> = emptyList()) {
        val index = SemanticsProperties.IndexForKey
        ui.waitUntil("Filtered batches and their stage headings", 20_000) {
            val node = ui.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().singleOrNull() ?: return@waitUntil false
            val lookup = node.config[index]
            val positions = ordered.map { lookup(it) }
            positions.first() >= 0 && positions.zipWithNext().all { (a, b) -> b == a + 1 } && absent.all { lookup(it) < 0 }
        }
    }

    private fun countHeading(count: Int, key: String = started, stage: Int = R.string.prop_stage_started) {
        ui.reachItem(key, 10_000)
        val label = app.getString(R.string.prop_list_stage_count, app.getString(stage), count).uppercase()
        ui.awaitNode(hasText(label) and isHeading())
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val text = layouts.single()
        assertTrue(text.lineCount > 0)
        assertFalse(text.didOverflowHeight)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
    }

    private fun unchanged(rows: List<RawRecord>) = runBlocking {
        val store = app.records.open()
        rows.forEach { assertEquals(it, store.find(it.key)) }
    }

    private fun searchAndReset(role: CollectionRole, owner: Boolean = false) {
        val rows = open(role, owner)
        shows(experiment, id(4), started, id(2), id(1), rooted, id(3), absent = listOf(id(5)))
        countHeading(2)
        // The grouping uses the generic stage, even when every ordinary member of that stage is a seed.
        countHeading(1, rooted, R.string.prop_stage_rooted)
        control(hasSetTextAction()).performTextReplacement("Mint #117")
        shows(experiment, id(4), started, id(1), absent = listOf(id(2), id(3), id(5), rooted))
        countHeading(1) // the other matching mint is in the experiment, never counted twice
        control(action(R.string.prop_list_progress_all)).performClick()
        shows(experiment, id(4), id(1), id(5), absent = listOf(started, rooted, "stage:Done", id(2), id(3)))
        control(action(R.string.prop_list_progress_finished)).performClick()
        shows(id(5), absent = listOf(started, rooted, "stage:Done", experiment, id(4), id(1)))
        ui.reachItem(id(5), 10_000)
        ui.onNodeWithText("Mint archive", substring = true).assertIsDisplayed()

        control(action(R.string.prop_list_clear_filters)).performClick()
        shows(experiment, id(4), started, id(2), id(1), rooted, id(3), absent = listOf(id(5)))
        countHeading(2)
        control(action(R.string.prop_list_progress_active)).assertIsSelected()
        assertEquals("", control(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        unchanged(rows)
    }

    private fun picking(role: CollectionRole) {
        val rows = open(role)
        control(action(R.string.label_selection_select)).performClick()
        shows(id(4), started, id(2), id(1), rooted, id(3), absent = listOf(experiment, id(5)))
        ui.reachItem(id(4), 10_000)
        val trial = ui.onNodeWithText("Mint trial", substring = true)
        trial.performClick()
        trial.assertIsOn()
        control(action(R.string.label_selection_done)).performClick()
        shows(experiment, id(4), started, id(2), id(1), rooted, id(3))
        unchanged(rows)
    }

    @Test fun ownerCanSearchAndResetTheStageSectionsOffline() = searchAndReset(CollectionRole.Editor, owner = true)

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun viewerCanSearchAndResetWithDanishHeadingsAtDoubleTextSize() = searchAndReset(CollectionRole.Viewer)

    @Test fun editorPicksInTheDisplayedOrder() = picking(CollectionRole.Editor)
    @Test fun helperPicksInTheDisplayedOrder() = picking(CollectionRole.Helper)
}
