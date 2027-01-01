package app.stikling.plants

import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.awaitUiSignal
import app.stikling.reachItem
import app.stikling.testStatus
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.core.care.NotLoggedStretch
import app.stikling.core.edits.NotLoggedResult
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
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
class NotLoggedPeriodScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private fun d(n: Int) = LocalDate(2026, 12, n)
    private val newest = NotLoggedStretch(d(4), d(9))

    private val app get() = ui.activity.application as StiklingApplication

    @After fun closeStore() = runBlocking { app.records.close() }

    @Test fun thePlantPageSavesDatesInTheActualCollectionWithoutChangingTheOverlappingPeriod() {
        val active = ActiveRecords()
        val id = "11111111-1111-1111-1111-111111111111"
        val status = app.testStatus()
        status.value = status.value.copy(active = active)
        val plant = RawRecord.read(active.space, "plants", """{"id":"$id","nickname":"Fern","notLogged":[
            {"from":"2020-12-01","to":"2020-12-08","other":1},{"from":"2020-12-04","to":"2020-12-09","future":2}]}""")
        runBlocking { app.records.open().saveLocal(listOf(plant)) }
        Restart(ui).show { OpenPages(app, CollectionView(active.space), listOf("plant:$id"), R.string.back) {} }
        ui.reachItem("not-logged", 15_000)
        val period = "Not logged 4 Dec 2020 - 9 Dec 2020, left out of the pace"
        ui.onNodeWithText(period).assertIsDisplayed()
        val edit = SemanticsMatcher("Change the displayed period") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == "Change: $period"
        }
        ui.onNode(hasText("Change") and edit).performScrollTo().performClick()
        chooseThirdOfDecember(2020)
        ui.onNodeWithText("Save").assertIsDisplayed().assertIsEnabled().performClick()
        ui.awaitUiSignal("The edited period is saved", 15_000) {
            runBlocking { app.records.open().find(plant.key) }?.data?.webField("notLogged")?.jsonArray
                ?.any { it.jsonObject.webField("from")?.jsonPrimitive?.content == "2020-12-03" } == true
        }
        val periods = runBlocking { app.records.open().find(plant.key) }!!.data.webField("notLogged")!!.jsonArray
        assertEquals(2, periods.size)
        assertEquals(plant.data.webField("notLogged")!!.jsonArray.first(), periods.first())
        assertEquals("2", periods.last().jsonObject["future"].toString())
    }

    private fun chooseThirdOfDecember(year: Int) {
        ui.onNodeWithText("From").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Switch to text input mode").performClick()
        ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("0312$year")
        ui.onNodeWithText("Choose date").performClick()
    }

    @Test fun anEditorOpensTheExactDatesShownEvenWithAnOverlap() {
        var picked: NotLoggedStretch? = null
        ui.runOnUiThread { ui.activity.setContent { StiklingTheme {
            NotLoggedPeriodLine(listOf(newest, NotLoggedStretch(d(2), d(9))), true) {
                picked = it.notLoggedTarget()
            }
        } } }
        ui.onNodeWithText("Change").performClick()
        ui.runOnIdle { assertEquals(newest, picked) }
    }

    @Test fun theReadOnlyProfileAtLargeTextShowsThePeriodAndNoEditOrDelete() {
        ui.runOnUiThread { ui.activity.setContent { StiklingTheme {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                NotLoggedPeriodLine(listOf(newest), false) { error("Viewers cannot edit") }
            }
        } } }
        ui.onNodeWithText("Not logged 4 Dec 2026 - 9 Dec 2026, left out of the pace").assertIsDisplayed()
        ui.onAllNodes(hasClickAction()).assertCountEquals(0)
    }

    @Test fun dateDraftSurvivesProcessRestorationButNotAChangeOfCollection() {
        var owner by mutableStateOf("alpha")
        val restore = StateRestorationTester(ui)
        ui.activityRule.scenario.onActivity { it.findViewById<ViewGroup>(android.R.id.content).removeAllViews() }
        val sends = mutableListOf<Pair<NotLoggedStretch, NotLoggedStretch>>()
        restore.setContent { StiklingTheme {
            NotLoggedPeriodSheet(newest, "same-plant", owner, "visit", d(10), true, {}) { old, new ->
                sends += old to new
                NotLoggedResult.Saved
            }
        } }
        ui.onNodeWithText("Save").assertIsNotEnabled()
        chooseThirdOfDecember(2026)
        ui.onNodeWithText("Save").assertIsEnabled()
        restore.emulateSavedInstanceStateRestore()
        ui.onNodeWithText("Save").assertIsEnabled()
        ui.runOnIdle { owner = "beta" }
        ui.onNodeWithText("Save").assertIsNotEnabled()
        ui.runOnIdle { assertEquals(emptyList<Pair<NotLoggedStretch, NotLoggedStretch>>(), sends) }
    }
}
