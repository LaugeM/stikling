package app.stikling.catalogue

import androidx.compose.ui.test.*
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NumberErrorsTest : GardenUiHarness() {
    private fun open(action:String) {
        waitFor(action);rule.onNodeWithText(action).performScrollTo().performClick()
        rule.waitUntil(12000){rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()}
    }
    private fun type(label:String,value:String) {
        rule.onNode(hasSetTextAction() and hasText(label)).performScrollTo().performTextReplacement(value)
        rule.waitForIdle()
    }

    @Test fun aRecipeNamesBothUnreadableFieldsAndKeepsItsOtherErrors() {
        show{RecipesScreen(it,back={})};open("Add recipe")
        type("Throw away after (months)","3,5")
        type("Days before eating","3,5")
        waitFor("Throw away after (months): enter a whole number.")
        waitFor("Days before eating: enter a whole number.")
        waitFor("Give the recipe a name.")
    }

    @Test @Config(sdk=[34],qualifiers="da-rDK-w412dp-h907dp")
    fun theDanishRecipeErrorsNameTheFields() {
        show{RecipesScreen(it,back={})};open("Tilføj opskrift")
        type("Smid ud efter (måneder)","3,5")
        type("Dage før spisning","3,5")
        waitFor("Smid ud efter (måneder): skriv et helt tal.")
        waitFor("Dage før spisning: skriv et helt tal.")
    }

    @Test fun aFeedNamesTheMonthsFieldAndKeepsItsOtherErrors() {
        show{FeedsScreen(it,{},{})};open("+ Add a feed")
        type("Throw away after (months)","3,5")
        waitFor("Throw away after (months): enter a whole number.")
        waitFor("Give the feed a name.")
    }

    @Test fun aProductNamesTheDoseFieldsAndKeepsItsOtherErrors() {
        show{ProductsScreen(it,back={})};open("+ Add a product")
        type("Dose","x")
        type("How much water the dose is for","y")
        waitFor("Dose: enter a number.")
        waitFor("How much water the dose is for: enter a number.")
        waitFor("Give the product a name.")
    }

    @Test fun aSoilMixNamesTheIngredientAmountAndKeepsItsOtherErrors() {
        show{SoilScreen(it,{})};open("+ Add a mix")
        rule.onNodeWithText("Parts").performScrollTo().performClick()
        rule.onNodeWithText("+ Something else").performScrollTo().performClick()
        type("How much Ingredient 1","3,5,1")
        waitFor("How much Ingredient 1: enter a number.")
        waitFor("Give the mix a name.")
    }
}
