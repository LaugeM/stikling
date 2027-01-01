package app.stikling.today

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.awaitUiSignal
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.ServerCopy
import app.stikling.core.storage.storedUpdatedAt
import app.stikling.core.sync.CollectionRole
import app.stikling.reachItem
import app.stikling.reminders.reminderScope
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

internal class MonthHelper : CombinedTodayApp(CollectionRole.Helper) { override val todayClock get() = firstDay }
internal class MonthViewer : CombinedTodayApp(CollectionRole.Viewer) { override val todayClock get() = firstDay }

/** The actual Today tab, the spoken navigation action and the Plants list it opens, without a server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w320dp-h640dp", fontScale = 2f, application = MonthHelper::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GoodMonthHintTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as CombinedTodayApp

    @After fun close() = runBlocking {
        app.sync.hidden()
        app.account.signOut()
        withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        app.records.close()
    }

    private fun seed() {
        ui.awaitUiSignal("Cached collection", 20_000) { app.sync.state.value.active?.space == app.space }
        val month = firstDay.now().toLocalDateTime(TimeZone.currentSystemDefault()).month.ordinal + 1
        val next = month % 12 + 1
        val plants = listOf(
            """{"id":"${id(901)}","nickname":"Mint","goodMonths":{"Cuttings":[$month,$month],"Dividing":[$month]}}""",
            """{"id":"${id(902)}","nickname":"Fern","goodMonths":{"Cuttings":[$month],"Repotting":[$month]}}""",
            """{"id":"${id(903)}","nickname":"Bean","goodMonths":{"Pruning":[$month]}}""",
            """{"id":"${id(904)}","nickname":"Other month","goodMonths":{"Pruning":[$next]}}""",
            """{"id":"${id(905)}","nickname":"Left","status":"Sold","goodMonths":{"Dividing":[$month]}}""",
        )
        runBlocking {
            val store = app.records.open()
            store.saveFromServer(plants.map { ServerCopy(record("plants", it, app.space), null) })
            val settings = record("settings", """{"id":"$SETTINGS_ID","goodMonthsLine":true}""", app.person)
            assertEquals(setOf(settings.key), store.saveFromServer(listOf(ServerCopy(settings, storedUpdatedAt(store.find(settings.key))))))
        }
        app.collectionView.value = app.collectionView.value.let { it.copy(revision = it.revision + 1) }
    }

    private fun checkText(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val text = layouts.single()
        assertFalse("$label: height", text.didOverflowHeight)
        assertTrue("$label: no measured lines", text.lineCount > 0)
        for (i in 0 until text.lineCount) {
            assertFalse("$label: ellipsis", text.isLineEllipsized(i))
            assertTrue("$label: width", text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
    }

    private fun records() = runBlocking {
        val store = app.records.open()
        listOf("plants", "careLogs", "timeline", "putOffs").associateWith { kind ->
            store.list(app.space, kind).associate { it.key to it.json }
        }
    }

    private fun open(kind: Int, vararg matching: Int) {
        ui.reachItem("goodMonths:head", 20_000)
        val lead = app.getString(R.string.today_good_month_for)
        assertFalse(SemanticsProperties.Heading in ui.onNodeWithText(lead).fetchSemanticsNode().config)
        checkText(lead)
        val label = app.getString(R.string.today_good_month_for_kind,
            app.getString(kind).lowercase(app.resources.configuration.locales[0]),
            app.resources.getQuantityString(R.plurals.today_plants, matching.size, matching.size))
        val link = ui.onNode(hasText(label) and hasClickAction())
        link.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals(app.getString(R.string.today_month_spoken_hint, label))
        assertEquals(app.getString(R.string.today_month_show_in_plants), link.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        checkText(label)
        val before = records()
        link.performClick()
        ui.reachItem(id(matching.first()), 20_000)
        ui.onNode(hasText(app.getString(R.string.plants)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertIsSelected()
        val index = ui.onNode(hasScrollToIndexAction()).fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
        for (n in listOf(1, 2, 6, 901, 902, 903, 904, 905)) assertEquals("plant $n", n in matching, index(id(n)) >= 0)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.reachItem("goodMonths:head", 20_000)
        assertEquals(before, records())
    }

    @Test fun helperCanFollowTwoDifferentHintsInEnglish() {
        seed()
        open(R.string.today_good_month_cuttings, 901, 902)
        open(R.string.today_good_month_dividing, 901)
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2f, application = MonthViewer::class)
    fun viewerCanFollowTwoDifferentHintsInDanish() {
        seed()
        open(R.string.today_good_month_repotting, 902)
        open(R.string.today_good_month_pruning, 903)
    }
}
