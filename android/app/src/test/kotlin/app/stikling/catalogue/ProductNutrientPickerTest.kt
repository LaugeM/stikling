package app.stikling.catalogue

import androidx.compose.ui.test.*
import app.stikling.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "da-rDK-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductNutrientPickerTest : GardenUiHarness() {
    @Test fun theListStartsFoldedAndClosesWhenANutrientIsPicked() {
        show { ProductsScreen(it, back = {}) }
        fun label(id: Int) = app.getString(id)
        fun tap(id: Int) {
            val text = label(id)
            waitFor(text)
            rule.onNode(hasClickAction() and hasText(text)).performScrollTo().performClick()
        }
        tap(R.string.feeds_product_add_button)
        waitFor(label(R.string.feeds_product_kind_hint))
        rule.onNodeWithText(label(R.string.feeds_product_measured_in)).assertExists()
        val iron = hasClickAction() and hasText(label(R.string.feeds_nutrient_iron))
        rule.onNode(iron).assertDoesNotExist()
        tap(R.string.feeds_product_add_nutrient)
        tap(R.string.feeds_nutrient_iron)
        rule.onNodeWithText(label(R.string.feeds_product_add_nutrient)).assertExists()
        val field = hasSetTextAction() and hasText(label(R.string.feeds_nutrient_iron) + " (%)")
        rule.onNode(field).performScrollTo().performTextReplacement("7,5")
        tap(R.string.feeds_product_add_nutrient)
        rule.onNode(iron).assertDoesNotExist()
        rule.onNode(field and hasText("7,5")).assertExists()
    }
}
