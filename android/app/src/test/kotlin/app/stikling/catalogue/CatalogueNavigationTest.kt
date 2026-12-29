package app.stikling.catalogue

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.sync.CollectionRole
import app.stikling.pots.PotHelperApplication
import app.stikling.pots.PotViewerApplication
import app.stikling.reminders.reminderScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Tests the real MainActivity destinations and both the visible and Android ways back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CatalogueNavigationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun text(id: Int) = ui.activity.getString(id)
    private fun waitFor(s: String) = ui.waitUntil(15_000) {
        ui.onAllNodesWithText(s).fetchSemanticsNodes().isNotEmpty()
    }
    private fun menu() = ui.onNode(hasScrollAction() and hasAnyDescendant(hasText(text(R.string.more))))
    private fun menuRow(s: String) = ui.onNode(hasText(s) and hasClickAction()).performScrollTo()
    private fun supplyRow(s: String) {
        val target = hasText(s) and hasClickAction()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(target)
        ui.onNode(target).performClick()
    }
    private fun begin(expected: CollectionRole? = null) {
        waitFor(text(R.string.more))
        ui.waitUntil(15_000) {
            app.sync.state.value.localLoaded && app.sync.state.value.active?.let {
                if (expected == null) it.canEdit else it.role == expected
            } == true
        }
        ui.onNodeWithText(text(R.string.more)).performClick()
        waitFor(text(R.string.more_all_supplies))
    }
    private fun back() = ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
    private fun namedBack(label: Int) {
        ui.onNode(hasText(text(label)) and hasClickAction()).performScrollTo().performClick()
    }

    @After fun close() = runBlocking {
        app.sync.hidden()
        if (app is PotViewerApplication || app is PotHelperApplication) {
            app.account.signOut()
            withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        }
        app.records.close()
    }

    @Test fun allFourMenuEntriesOpenAndReturnToTheExactSamePlace() {
        begin()
        for ((title, intro) in listOf(
            R.string.feeds_treat_recipes_link to R.string.feeds_recipes_intro,
            R.string.soil_mixes_mixes_title to R.string.soil_mixes_mixes_intro,
            R.string.feeds_products_title to R.string.feeds_products_intro,
            R.string.feeds_feeds_title to R.string.feeds_feeds_intro,
        )) {
            val row = menuRow(text(title))
            ui.waitForIdle()
            val oldPosition = menu().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
            row.performClick()
            waitFor(text(intro))
            back()
            waitFor(text(R.string.more_all_supplies))
            ui.waitUntil(10_000) {
                menu().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() == oldPosition
            }
        }
    }

    @Test @Config(qualifiers = "da-rDK-w360dp-h640dp")
    fun suppliesFeedsProductsAndBackKeepTheirDanishParentsAtDoubleTextSize() {
        org.robolectric.RuntimeEnvironment.setFontScale(2f)
        try {
            ui.activityRule.scenario.recreate()
            begin()
            menuRow(text(R.string.more_all_supplies)).performClick()
            waitFor(text(R.string.supplies_supplies_supplies_intro))
            supplyRow(text(R.string.feeds_feeds_title))
            waitFor(text(R.string.feeds_feeds_intro))
            // The introduction is there before the list has been read.
            val products = hasText(text(R.string.feeds_products_link)) and hasClickAction()
            ui.waitUntil(15_000) { ui.onAllNodes(products).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(products).performScrollTo().performClick()
            waitFor(text(R.string.feeds_products_intro))
            namedBack(R.string.feeds_feeds_title)
            waitFor(text(R.string.feeds_feeds_intro))
            namedBack(R.string.supplies_supplies_back_to_supplies)
            // The retained grid may be below its introduction.
            supplyRow(text(R.string.pots_title))
            waitFor(text(R.string.pots_intro))
            namedBack(R.string.supplies_supplies_back_to_supplies)
            supplyRow(text(R.string.orders_list_title))
            waitFor(text(R.string.orders_list_intro))
            namedBack(R.string.supplies_supplies_back_to_supplies)
            supplyRow(text(R.string.feeds_treat_recipes_link))
            waitFor(text(R.string.feeds_recipes_intro))
        } finally { org.robolectric.RuntimeEnvironment.setFontScale(1f) }
    }

    @Test @Config(application = PotViewerApplication::class)
    fun viewerReadsFeedsAndRecipesWithoutEditorActions() = restricted(CollectionRole.Viewer)

    @Test @Config(application = PotHelperApplication::class)
    fun helperReadsFeedsAndRecipesWithoutEditorActions() = restricted(CollectionRole.Helper)

    private fun restricted(role: CollectionRole) {
        begin(role)
        for (res in listOf(R.string.pots_title, R.string.feeds_products_title, R.string.soil_mixes_mixes_title))
            ui.onNodeWithText(text(res)).assertDoesNotExist()
        menuRow(text(R.string.more_all_supplies)).performClick()
        waitFor(text(R.string.supplies_supplies_supplies_intro))
        // Scroll to the last row: an absent editor row above the fold must not give a false pass.
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text(R.string.feeds_treat_recipes_link)))
        val grid = ui.onNode(hasScrollToIndexAction())
        for (res in listOf(R.string.pots_title, R.string.feeds_products_title, R.string.soil_mixes_mixes_title)) {
            val missing = runCatching { grid.performScrollToNode(hasText(text(res))) }.exceptionOrNull()
            assertTrue("No editor row for ${text(res)}", missing is AssertionError)
        }
        supplyRow(text(R.string.feeds_feeds_title))
        waitFor(text(R.string.feeds_feeds_empty_title))
        ui.onNodeWithText(text(R.string.feeds_feeds_add_button)).assertDoesNotExist()
        ui.onNodeWithText(text(R.string.feeds_products_link)).assertDoesNotExist()
        back()
        supplyRow(text(R.string.feeds_treat_recipes_link))
        waitFor(text(R.string.feeds_recipes_none))
        ui.onNodeWithText(text(R.string.feeds_recipes_add_button)).assertDoesNotExist()
    }
}
