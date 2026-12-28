package app.stikling.pots

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.core.pots.LibraryFamily
import app.stikling.core.pots.LibraryKind
import app.stikling.core.pots.LibraryPot
import app.stikling.core.pots.LibraryRow
import app.stikling.core.pots.PotsLibrary
import app.stikling.pressBackInSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PotFitSheetTest {

    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')

    private fun row(n: Int, kind: LibraryKind, family: String, top: String?,
                    bottom: String? = null, height: String? = null, rim: String? = null,
                    owned: Int = 1, inUse: Int = 0) = LibraryRow(
        id(n), LibraryPot(kind = kind, name = family, topCm = top, bottomCm = bottom,
            heightCm = height, rimMm = rim, owned = owned),
        family, inUse, 0, emptyList(), null, false, 0, 0)

    private fun library(vararg rows: LibraryRow): PotsLibrary {
        val families = rows.groupBy { it.pot.kind }.mapValues { (_, ofKind) ->
            ofKind.groupBy { it.family }.map { (name, ofFamily) -> LibraryFamily(name, ofFamily) }
        }
        return PotsLibrary(LibraryKind.Inner, families, emptyMap(), false)
    }

    private fun show(library: PotsLibrary, startPotId: String? = null, onDismiss: () -> Unit = {}) {
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme { PotFitSheet(library, startPotId, onDismiss) }
            }
        }
    }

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

    @Test
    fun theLinkSaysDoesItFit() {
        assertEquals("Does it fit?", app.activity.resources.getString(R.string.pots_pot_fit_link))
    }

    @Test
    fun theGroupsAndTheirDetailsAreShown() {
        show(library(
            row(1, LibraryKind.Inner, "Clear pot", "13"),
            row(2, LibraryKind.Outer, "Blue glazed", "15"),
            row(3, LibraryKind.Outer, "Wide bowl", "20"),
            row(4, LibraryKind.Outer, "Small cube", "12"),
        ))
        waitFor("Goes in")
        app.onNodeWithText("Goes in").assertExists()
        app.onNodeWithText("Too narrow").assertExists()
        app.onNodeWithText("Hangs on its rim").assertDoesNotExist()
        app.onNodeWithText("Blue glazed, 15 cm").assertExists()
        app.onNodeWithText("Wide bowl, 20 cm").assertExists()
        app.onNodeWithText("Small cube, 12 cm").assertExists()
        app.onNodeWithText("2 cm to spare", substring = true).assertExists()
        app.onNodeWithText("7 cm to spare", substring = true).assertExists()
        // No rim is filled in, so the outside width is used
        app.onAllNodesWithText("Going by the outside width, since the rim isn't filled in.",
            substring = true).assertCountEquals(2)
        // The best fit is listed first
        assertTrue(app.onNodeWithText("Blue glazed, 15 cm").fetchSemanticsNode().boundsInRoot.top <
            app.onNodeWithText("Wide bowl, 20 cm").fetchSemanticsNode().boundsInRoot.top)
    }

    @Test
    fun aTightFitIsSaidInsteadOfTheSpareWidth() {
        show(library(
            row(1, LibraryKind.Inner, "Clear pot", "13"),
            row(2, LibraryKind.Outer, "Blue glazed", "13.2"),
        ))
        waitFor("A tight fit")
        app.onNodeWithText("A tight fit", substring = true).assertExists()
        app.onAllNodesWithText("to spare", substring = true).assertCountEquals(0)
    }

    @Test
    fun aPotThatHangsOnItsRimIsCountedBelowTheRim() {
        show(library(
            row(1, LibraryKind.Inner, "Clear pot", "13", rim = "6"),
            row(2, LibraryKind.Outer, "Blue glazed", "13.5", rim = "4"),
            row(3, LibraryKind.Outer, "Small cube", "11"),
        ))
        waitFor("Hangs on its rim")
        app.onNodeWithText("Hangs on its rim").assertExists()
        app.onNodeWithText("0.9 cm to spare", substring = true).assertExists()
        app.onNodeWithText("Too narrow").assertExists()
        // The rim is filled in on the outer pot that hangs, so the outside width is not used
        app.onAllNodesWithText("Going by the outside width", substring = true).assertCountEquals(0)
    }

    @Test
    fun aWidthIsTypedWhenThereAreNoNurseryPots() {
        show(library(row(1, LibraryKind.Outer, "Blue glazed", "15")))
        waitFor("Across the top, outside (cm)")
        app.onNodeWithText("Nursery pot").assertDoesNotExist()
        app.onNodeWithText("Type a width").assertDoesNotExist()
        type("Across the top, outside (cm)", "13")
        waitFor("Goes in")
        app.onNodeWithText("2 cm to spare", substring = true).assertExists()
    }

    @Test
    fun aWidthThatIsNotAboveZeroShowsNoGroups() {
        show(library(row(1, LibraryKind.Outer, "Blue glazed", "15")))
        waitFor("Across the top, outside (cm)")
        type("Across the top, outside (cm)", "0")
        app.waitForIdle()
        app.onNodeWithText("Goes in").assertDoesNotExist()
        app.onNodeWithText("None of your outer pots are free.").assertDoesNotExist()
        type("Across the top, outside (cm)", "abc")
        app.waitForIdle()
        app.onNodeWithText("Goes in").assertDoesNotExist()
    }

    @Test
    fun aWidthCanBeTypedInsteadOfPickingAPot() {
        show(library(
            row(1, LibraryKind.Inner, "Clear pot", "10"),
            row(2, LibraryKind.Outer, "Blue glazed", "15"),
        ))
        waitFor("Goes in")
        app.onNodeWithText("5 cm to spare", substring = true).assertExists()
        app.onNodeWithText("Type a width").performClick()
        waitFor("Across the top, outside (cm)")
        waitForGone("Goes in")
        type("Across the top, outside (cm)", "14")
        waitFor("1 cm to spare")
        app.onNodeWithText("Goes in").assertExists()
    }

    @Test
    fun noneFreeIsSaidWhenNoOuterPotIsFree() {
        show(library(
            row(1, LibraryKind.Inner, "Clear pot", "13"),
            row(2, LibraryKind.Outer, "Blue glazed", "15", inUse = 1),
        ))
        waitFor("None of your outer pots are free.")
        app.onNodeWithText("Goes in").assertDoesNotExist()
    }

    @Test
    fun oneOuterPotWithoutASizeIsCountedInWords() {
        show(library(
            row(1, LibraryKind.Inner, "Clear pot", "13"),
            row(2, LibraryKind.Outer, "Blue glazed", "15"),
            row(3, LibraryKind.Outer, "Mystery pot", null),
        ))
        waitFor("1 outer pot without a size isn't included.")
    }

    @Test
    fun twoOuterPotsWithoutASizeAreCountedInWords() {
        show(library(
            row(1, LibraryKind.Inner, "Clear pot", "13"),
            row(2, LibraryKind.Outer, "Blue glazed", "15"),
            row(3, LibraryKind.Outer, "Mystery pot", null),
            row(4, LibraryKind.Outer, "Unknown box", null),
        ))
        waitFor("2 outer pots without a size aren't included.")
    }

    @Test
    fun theSheetStartsOnTheAskedPotAndAnotherCanBePicked() {
        show(library(
            row(1, LibraryKind.Inner, "Clear pot", "10"),
            row(2, LibraryKind.Inner, "Big pot", "20"),
            row(3, LibraryKind.Outer, "Blue glazed", "15"),
        ), startPotId = id(2))
        waitFor("Too narrow")
        app.onNodeWithText("Big pot, 20 cm").assertIsSelected()
        app.onNodeWithText("Clear pot, 10 cm").performClick()
        waitFor("Goes in")
        app.onNodeWithText("5 cm to spare", substring = true).assertExists()
        app.onNodeWithText("Clear pot, 10 cm").assertIsSelected()
    }

    @Test
    fun theWarningsAboutBottomAndHeightAreShown() {
        show(library(
            row(1, LibraryKind.Inner, "Clear pot", "13", bottom = "12", height = "12"),
            row(2, LibraryKind.Outer, "Blue glazed", "15", bottom = "10", height = "10", rim = "2"),
        ))
        waitFor("Goes in")
        app.onNodeWithText("1.6 cm to spare", substring = true).assertExists()
        app.onNodeWithText("The bottom is the tight spot, so it may stop before reaching the floor.",
            substring = true).assertExists()
        app.onNodeWithText("Stands 2 cm taller than the pot.", substring = true).assertExists()
        app.onAllNodesWithText("Going by the outside width", substring = true).assertCountEquals(0)
    }

    @Test
    fun theGroupsAreOrderedByHowWellThePotFits() {
        show(library(
            row(1, LibraryKind.Inner, "Clear pot", "13", rim = "6"),
            row(2, LibraryKind.Outer, "Wide bowl", "14"),
            row(3, LibraryKind.Outer, "Blue glazed", "13", rim = "4"),
            row(4, LibraryKind.Outer, "Small cube", "11"),
        ))
        waitFor("Too narrow")
        val goesIn = app.onNodeWithText("Goes in").fetchSemanticsNode().boundsInRoot.top
        val hangs = app.onNodeWithText("Hangs on its rim").fetchSemanticsNode().boundsInRoot.top
        val narrow = app.onNodeWithText("Too narrow").fetchSemanticsNode().boundsInRoot.top
        assertTrue(goesIn < hangs)
        assertTrue(hangs < narrow)
    }

    @Test
    fun backDismissesTheSheet() {
        var dismissed = false
        show(library(
            row(1, LibraryKind.Inner, "Clear pot", "13"),
            row(2, LibraryKind.Outer, "Blue glazed", "15"),
        ), onDismiss = { dismissed = true })
        waitFor("Goes in")
        app.pressBackInSheet()
        app.waitUntil(10_000) { dismissed }
        assertTrue(dismissed)
    }
}
