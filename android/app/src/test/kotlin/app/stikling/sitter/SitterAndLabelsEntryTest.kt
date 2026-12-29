package app.stikling.sitter

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.labels.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Assert.assertEquals

@RunWith(RobolectricTestRunner::class) @Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp") @GraphicsMode(GraphicsMode.Mode.NATIVE)
class SitterAndLabelsEntryTest{
    @get:Rule val app=createAndroidComposeRule<MainActivity>()
    private fun waitFor(s:String){app.waitUntil(15_000){app.onAllNodesWithText(s,substring=true).fetchSemanticsNodes().isNotEmpty()}}
    @Test fun emptyLabelSelectionDoesNotOfferPrinting(){
        app.activityRule.scenario.onActivity{it.setContent{StiklingTheme{LabelsPage(null,null){}}}}
        waitFor("Pick plants or cuttings");app.onNodeWithText("Print").assertDoesNotExist()
    }
    @Test fun awayOpensSheetAndReturnsToItAfterAddingDates() {
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Away and quiet time").performScrollTo().performClick()
        waitFor("Sheet for a plant-sitter")
        app.onNodeWithText("Sheet for a plant-sitter").performClick()
        waitFor("Add when you're away")
        app.onNodeWithText("Add").performScrollTo().performClick()
        waitFor("Leaving")
        app.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("Change")
        app.onNodeWithText("Change").performScrollTo().performClick()
        waitFor("Leaving")
    }
    @Test fun sitterWithoutAwayCanOpenNewAway(){
        var route=""
        app.activityRule.scenario.onActivity{it.setContent{StiklingTheme{SitterSheet({route=it},{})}}}
        waitFor("Add when you're away");app.onNodeWithText("Add").performScrollTo().performClick();assertEquals("away/new",route)
    }
}
