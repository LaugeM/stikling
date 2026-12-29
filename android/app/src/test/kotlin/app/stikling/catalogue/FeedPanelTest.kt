package app.stikling.catalogue

import android.os.Looper
import android.os.Parcel
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.core.storage.*
import app.stikling.core.settings.DateStyle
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
class FeedPanelTest : GardenUiHarness() {
    @Test fun feedsWithNoDataShowTheExplanationAndGiveAnEditorAnAction(){
        show{FeedsScreen(it,{}, {})};waitFor("No feeds yet.")
        rule.onNodeWithText("No feeds yet.").assertExists()
        rule.onNode(hasText("+ Add a feed") and hasClickAction()).assertExists()
    }

    @Test fun feedEntryOpensProductsAndReturnsWithoutRequiringAMoreMenu() {
        show { collection ->
            var products by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
            if (products) ProductsScreen(collection, R.string.feeds_feeds_title) { products = false }
            else FeedsScreen(collection, {}, toProducts = { products = true })
        }
        waitFor("No feeds yet.")
        rule.onNodeWithText("Fertiliser and products").performScrollTo().performClick()
        waitFor("+ Add a product")
        rule.onNode(hasClickAction() and hasText("Feed mixes")).performScrollTo().performClick()
        waitFor("No feeds yet.")
    }

    private val product = "22222222-2222-4222-a222-222222222222"
    private fun feed(name: String, amount: Int) =
        add("feeds",name, ""","products":[{"productId":"$product","name":"Synthetic product",
            "amount":$amount,"unit":"Millilitres","per":1,"perUnit":"Litres"}] """)

    private fun restoreCanBeforeItsAcknowledgement(whileClosed: () -> Unit = {}) {
        add("products","Synthetic product")
        add("supplies","Synthetic stock", ""","productId":"$product","unit":"3","kind":"Mixing" """)
        feed("Old",2)
        var registry by mutableStateOf(androidx.compose.runtime.saveable.SaveableStateRegistry(null) { true })
        var alive by mutableStateOf(true)
        var owner by mutableStateOf<androidx.lifecycle.ViewModelStoreOwner>(rule.activity)
        show { v -> if (alive) CompositionLocalProvider(
            androidx.compose.runtime.saveable.LocalSaveableStateRegistry provides registry,
            androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner provides owner
        ) { FeedsScreen(v,{},{}) } }
        waitFor("Old")
        rule.onNodeWithText("Mix a batch").performScrollTo().performClick()
        val field=hasSetTextAction()
        rule.waitUntil(12000) { rule.onAllNodes(field).fetchSemanticsNodes().size == 1 }
        rule.onNode(field).performTextReplacement("1"); rule.waitForIdle()
        // The OS saved the draft here; the database commit succeeds before a later state save.
        rule.onNode(field).assertTextContains("1")
        // performSave() may return live Parcelable state holders. Freeze them while the draft is still open.
        val beforeReceipt=rule.runOnUiThread { withParcel { writeMap(registry.performSave()); marshall() } }
        val save=hasClickAction() and hasText("Save")
        rule.onNode(save).performScrollTo().performClick()
        waitFor("Take it off the stock?")
        assertOneLitreWithoutTakeoff()
        rule.runOnUiThread { alive=false }; rule.waitForIdle()
        whileClosed()
        rule.runOnUiThread {
            owner=object:androidx.lifecycle.ViewModelStoreOwner,androidx.lifecycle.HasDefaultViewModelProviderFactory {
                override val viewModelStore=androidx.lifecycle.ViewModelStore()
                override val defaultViewModelProviderFactory get()=rule.activity.defaultViewModelProviderFactory
                override val defaultViewModelCreationExtras get()=rule.activity.defaultViewModelCreationExtras
            }
            val restored=withParcel {
                unmarshall(beforeReceipt,0,beforeReceipt.size)
                setDataPosition(0)
                @Suppress("DEPRECATION", "UNCHECKED_CAST")
                (readHashMap(FeedPanelTest::class.java.classLoader) as Map<String,List<Any?>>)
            }
            registry=androidx.compose.runtime.saveable.SaveableStateRegistry(restored) { true }
            alive=true
        }
        rule.waitUntil(12000) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.onAllNodes(field and hasText("1")).fetchSemanticsNodes().size==1
        }
        rule.onNodeWithText("Take it off the stock?").assertDoesNotExist()
    }

    @Test fun restoringTheUnacknowledgedCanAndChangingItsVolumeDoesNotQuoteTheWrongStock() {
        restoreCanBeforeItsAcknowledgement()
        val field=hasSetTextAction()
        val save=hasClickAction() and hasText("Save")
        rule.onNode(field).performTextReplacement("5")
        rule.onNode(save).performScrollTo().performClick()
        val changed=app.getString(R.string.garden_changed)
        rule.waitUntil(15000) {
            shadowOf(Looper.getMainLooper()).idle()
            seen(changed) || seen("Take it off the stock?")
        }
        rule.onNodeWithText(changed).assertExists()
        rule.onNodeWithText("Take it off the stock?").assertDoesNotExist()
        assertOneLitreWithoutTakeoff()
    }

    @Test fun reviewingARenamedFeedAfterLosingTheReceiptAnnouncesTheOriginalCanAndDose() {
        restoreCanBeforeItsAcknowledgement { feed("New",4) }
        waitFor("Review updated mix")
        val save = hasClickAction() and hasText("Save")
        rule.onNode(save).assertIsNotEnabled()
        rule.onNodeWithText("Review updated mix").performScrollTo().performClick()
        waitFor("Synthetic product · 4 ml")
        rule.onNode(hasSetTextAction()).assertTextContains("1")
        rule.onNode(save).performScrollTo().performClick()
        waitFor("Take it off the stock?")
        val stored = runBlocking { app.records.open().list(space,"feedMixings").single().data }
        val day = dayText(stored.txt("mixedOn"),"en",DateStyle.DayFirst)
        val receipt = "This can was already saved: Old, 1 L of water, mixed on $day. No new can was added.\nSynthetic product · 2 ml"
        waitFor(receipt)
        rule.onNodeWithText(receipt).assert(SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.LiveRegion,androidx.compose.ui.semantics.LiveRegionMode.Polite))
        rule.onNode(hasSetTextAction() and hasText("2")).assertExists()
        Assert.assertEquals("Old",stored.txt("feedName"))
        Assert.assertEquals("2",stored.rows("doses").single().txt("amount"))
        assertOneLitreWithoutTakeoff()
        rule.onNodeWithText("Leave the stock as it is").performScrollTo().performClick()
        waitFor(receipt)
        rule.onNodeWithText("Take it off the stock?").assertDoesNotExist()
        assertOneLitreWithoutTakeoff()
    }

    private fun <T> withParcel(block: Parcel.() -> T): T {
        val parcel=Parcel.obtain()
        return try { parcel.block() } finally { parcel.recycle() }
    }

    private fun assertOneLitreWithoutTakeoff()=runBlocking {
        val db=app.records.open()
        Assert.assertEquals("1",db.list(space,"feedMixings").single().data.txt("litres"))
        Assert.assertTrue(db.list(space,"supplyEntries").isEmpty())
    }

}
