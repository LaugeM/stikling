package app.stikling.catalogue

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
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
class ProductPanelTest : GardenUiHarness() {
    @Test fun savedProductIsListedWithItsNameAndDose(){
        add("products","Synthetic A", ""","defaultDose":1,"per":1,"unit":"Grams","perUnit":"Litres" """)
        show{ProductsScreen(it,back={})}; waitFor("Synthetic A");rule.onNodeWithText("Synthetic A").assertExists()
        rule.onNodeWithText("1 g/L").assertExists()
        rule.onNodeWithText(" · not logged yet",substring=true).assertExists()
    }

    @Test fun saveAsksAboutTheChangedNameAndKeepsTheRemoteNoteAfterMineIsChosen() {
        add("products","Opening")
        show { ProductsScreen(it,back={}) };waitFor("Opening")
        rule.onNodeWithText(app.getString(R.string.rooms_edit)).performScrollTo().performClick()
        val field=hasSetTextAction() and hasText(app.getString(R.string.plant_form_name))
        rule.waitUntil(12000) { rule.onAllNodes(field).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(field).performTextReplacement("Mine")
        add("products","Remote", ""","notes":"Remote note","extra":42""")
        fun save()=rule.onNode(hasClickAction() and hasText(app.getString(R.string.feeds_save_changes))).performScrollTo().performClick()
        save();waitFor(app.getString(R.string.newer_title))
        fun row()=runBlocking {app.records.open().list(space,"products").single().data}
        Assert.assertEquals("Remote",row().txt("name"))
        rule.onNode(hasClickAction() and hasText(app.getString(R.string.newer_mine))).performScrollTo().performClick()
        save()
        // The field can't be typed in while the form saves, so it also seems gone before the row is written
        rule.waitUntil(12000) {
            shadowOf(Looper.getMainLooper()).idle()
            row().txt("name")=="Mine" && rule.onAllNodes(field).fetchSemanticsNodes().isEmpty()
        }
        Assert.assertEquals("Mine",row().txt("name"));Assert.assertEquals("Remote note",row().txt("notes"))
        Assert.assertEquals(JsonPrimitive(42),row()["extra"])
    }
    @Test @Config(sdk=[34],qualifiers="da-rDK-w412dp-h907dp")
    fun aNewerDoseIsAskedAboutWithACommaInDanishAndStoredWithAPoint() {
        add("products","Silica", ""","defaultDose":0.5""")
        show { ProductsScreen(it,back={}) };waitFor("Silica")
        rule.onNodeWithText(app.getString(R.string.rooms_edit)).performScrollTo().performClick()
        val field=hasSetTextAction() and hasText(app.getString(R.string.feeds_product_usual_dose))
        rule.waitUntil(12000) { rule.onAllNodes(field).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(field).assertTextContains("0,5").performTextReplacement("1,5")
        add("products","Silica", ""","defaultDose":2.5""")
        rule.onNode(hasClickAction() and hasText(app.getString(R.string.feeds_save_changes))).performScrollTo().performClick()
        waitFor(app.getString(R.string.newer_title))
        rule.onNodeWithText("2,5",substring=true).assertExists()
        rule.onAllNodesWithText("2.5",substring=true).assertCountEquals(0)
        Assert.assertEquals("2.5",runBlocking { app.records.open().list(space,"products").single().data }.txt("defaultDose"))
    }

    @Test fun anUnreadableProductShowsTheReadingErrorAndRetryCanRecover() {
        add("products","Synthetic unreadable", ""","per":null""")
        show { ProductsScreen(it,back={}) }
        val error=app.getString(R.string.problems_app_read_failed)
        waitFor(error)
        rule.onNodeWithText("Synthetic unreadable").assertDoesNotExist()
        add("products","Repaired product", ""","per":1""")
        rule.onNodeWithText(app.getString(R.string.plants_retry)).performScrollTo().performClick()
        waitFor("Repaired product")
        rule.onNodeWithText(error).assertDoesNotExist()
    }
}
