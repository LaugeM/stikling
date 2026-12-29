package app.stikling.catalogue

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.core.settings.DateStyle
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.pots.PotViewerApplication
import app.stikling.pots.PotHelperApplication
import app.stikling.pots.PotRoleApplication
import app.stikling.reminders.reminderScope
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SoilPanelTest : GardenUiHarness() {
    @Test fun soilMixCardDisplaysTheRecipeAndItsBatchAction(){
        add("soilMixes","Synthetic S", ""","unit":"Parts","ingredients":[{"name":"Perlite","amount":2}] """)
        show{SoilScreen(it,{})};waitFor("Synthetic S")
        rule.onNodeWithText("2 × Perlite").assertExists()
        rule.onNode(hasClickAction() and hasText("Mix a batch")).assertExists()
    }

    @Test @Config(sdk=[34],qualifiers="da-rDK-w412dp-h907dp")
    fun danishSoilCardAndProductShowAmountsWithADecimalComma(){
        add("soilMixes","Blanding", ""","unit":"Parts","ingredients":[{"name":"Perlite","amount":2.5}] """)
        add("soilBatches","Portion", ""","soilMixId":"22222222-2222-4222-a222-222222222222","mixedOn":"2026-03-14" """)
        add("batchMixings","Del", ""","batchId":"22222222-2222-4222-a222-222222222222","mixedOn":"2026-03-14","litres":1.5""")
        show{SoilScreen(it,{})};waitFor("Blanding")
        rule.onNodeWithText("2,5 × Perlite").assertExists()
        val batch=dayText("2026-03-14","da",DateStyle.DayFirst)+" · 1,5 L"
        rule.onNode(hasClickAction() and hasText(batch)).performScrollTo().performClick()
        rule.waitForIdle()
        // The batch's button and the line for its one mixing
        rule.onAllNodesWithText(batch).assertCountEquals(2)
    }

    @Test @Config(sdk=[34],qualifiers="da-rDK-w412dp-h907dp")
    fun danishProductCardShowsItsNutrientsWithADecimalComma(){
        add("products","Gødning", ""","nutrients":[{"nutrient":"Nitrogen","percent":1.5}]""")
        show{ProductsScreen(it,back={})};waitFor("Gødning")
        rule.onNodeWithText("NPK 1,5-0-0").assertExists()
    }
}
