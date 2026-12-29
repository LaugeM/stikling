package app.stikling.catalogue

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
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

}
