package app.stikling.plants

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.testStatus
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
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
class PlantFilterFeedbackTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun closeStore() = runBlocking { app.records.close() }

    private fun plant(n: Int, name: String, status: String, tag: String = "fern") = record("plants",
        """{"id":"${id(n)}","nickname":"$name","status":"$status","tags":["$tag"]}""")

    private fun label(res: Int) = app.getString(res)
    private fun await(text: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun bring(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(matcher)
        return ui.onNode(matcher).performScrollTo()
    }
    private fun pick(res: Int) = bring(hasText(label(res)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
    private fun find(res: Int) = bring(hasText(label(res)))
    private fun openPlants() {
        ui.onNodeWithText(label(R.string.plants)).performClick()
        await(label(R.string.plants_grid))
    }

    @Test
    fun clearingOnlyTheCollectorCodeKeepsTheSelectedGoneReason() {
        val application = app
        runBlocking { application.records.open().saveLocal(listOf(
            plant(1, "Hall fern", "Sold"), plant(2, "Live fern", "Active"),
        )) }
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { PlantsScreen(application, CollectionView(), initialCode = "ABC 123") } }
        }
        await(label(R.string.plants_grid))
        pick(R.string.plants_gone).performClick()
        pick(R.string.plants_status_sold).performClick()
        find(R.string.plants_no_match).assertIsDisplayed()
        find(R.string.plants_clear).performClick()
        pick(R.string.plants_status_sold).assertIsSelected()
        bring(hasText("Hall fern")).assertIsDisplayed()
        ui.onNodeWithText(label(R.string.plants_clear)).assertDoesNotExist()
    }

    @Test
    fun clearingBothMatchingAndEmptyCombinationsKeepsGoneAndItsReason() {
        val saved = record("savedViews", """{"id":"${id(20)}","name":"Small sales","filters":"status=Gone&gone=Sold&tag=small"}""")
        runBlocking { app.records.open().saveLocal(listOf(
            plant(1, "Blue fern", "Sold", "small"), plant(2, "Hall fern", "Sold"),
            plant(3, "Dead fern", "Died", "small"), plant(4, "Live fern", "Active", "small"), saved,
        )) }
        openPlants()
        for (search in listOf("Blue", "no such name")) {
            bring(hasText("Small sales")).performClick()
            bring(hasSetTextAction()).performTextReplacement(search)
            if (search == "Blue") bring(hasText("Blue fern")).assertIsDisplayed()
            else find(R.string.plants_no_match).assertIsDisplayed()
            ui.onNodeWithText("Hall fern").assertDoesNotExist()
            find(R.string.plants_clear).assertHasClickAction().assertHeightIsAtLeast(48.dp).performClick()
            pick(R.string.plants_gone).assertIsSelected()
            pick(R.string.plants_status_sold).assertIsSelected()
            bring(hasText("Hall fern")).assertIsDisplayed()
            ui.onNodeWithText("Live fern").assertDoesNotExist()
            ui.onNodeWithText("Dead fern").assertDoesNotExist()
            ui.onNodeWithText(label(R.string.plants_clear)).assertDoesNotExist()
            bring(hasText("Small sales")).assertIsNotSelected()
        }
        pick(R.string.plants_status_active).performClick()
        bring(hasText("Live fern")).assertIsDisplayed()
        pick(R.string.plants_gone).performClick()
        pick(R.string.plants_status_sold).assertIsSelected()
    }

    @Test
    fun statusWithoutOtherFiltersExplainsWhyNothingIsShownAndDoesNotOfferToClear() {
        runBlocking { app.records.open().saveLocal(listOf(plant(1, "Live fern", "Active"))) }
        openPlants()
        pick(R.string.plants_gone).performClick()
        find(R.string.plant_filter_none_gone).assertIsDisplayed()
        for ((reason, explanation) in listOf(R.string.plants_status_died to R.string.plant_filter_none_died,
            R.string.plants_status_given_away to R.string.plant_filter_none_given_away,
            R.string.plants_status_sold to R.string.plant_filter_none_sold)) {
            pick(reason).performClick()
            find(explanation).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            ui.onNodeWithText(label(R.string.plants_clear)).assertDoesNotExist()
        }
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun theDanishEmptyExplanationAndResetFitAtDoubleTextSize() {
        runBlocking { app.records.open().saveLocal(listOf(plant(1, "Solgt bregne", "Sold"))) }
        openPlants()
        fun fits(res: Int) {
            find(res)
            val layout = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(label(res), useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            val text = layout.single()
            assertFalse(text.didOverflowHeight)
            assertTrue(text.lineCount > 0)
            for (i in 0 until text.lineCount) {
                assertFalse(text.isLineEllipsized(i))
                assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
            }
        }
        fits(R.string.plant_filter_none_active)
        bring(hasSetTextAction()).performTextReplacement("ukendt")
        fits(R.string.plants_no_match)
        fits(R.string.plants_clear)
        find(R.string.plants_clear).performClick()
        fits(R.string.plant_filter_none_active)
        pick(R.string.plants_status_active).assertIsSelected()
    }

    @Test
    fun anEmptySharedCollectionNeverSuggestsThatAViewerOrHelperCanAddPlants() {
        val application = app
        val viewer = ActiveRecords(Login(id(7)), id(7), id(8), CollectionRole.Viewer)
        val state = application.testStatus()
        val membership = Membership(id(8), "Test shelf", CollectionRole.Viewer, ownerName = "Sam")
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { PlantsScreen(application, CollectionView(viewer.space)) } }
        }
        state.value = state.value.copy(active = viewer, memberships = listOf(membership))
        fun noEditorOffer() {
            for (res in listOf(R.string.plants_text, R.string.plant_form_add,
                R.string.plant_list_intro, R.string.plant_list_first_add)) {
                ui.onNodeWithText(label(res)).assertDoesNotExist()
            }
        }
        await(application.getString(R.string.plant_filter_empty_owner, "Sam"))
        noEditorOffer()
        state.value = state.value.copy(active = viewer.copy(role = CollectionRole.Helper), memberships = emptyList())
        await(label(R.string.plant_filter_empty_shared))
        noEditorOffer()
        state.value = state.value.copy(active = viewer.copy(role = CollectionRole.Editor))
        await(label(R.string.plant_form_add))
        find(R.string.plant_form_add).assertHasClickAction()
        find(R.string.plant_list_intro).assertIsDisplayed()
        find(R.string.plant_list_first_add).assertHasClickAction()
    }
}
