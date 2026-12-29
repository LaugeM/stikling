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

    @Test fun restoringTheUnacknowledgedCanAndChangingItsVolumeDoesNotQuoteTheWrongStock() {
        val product="22222222-2222-4222-a222-222222222222"
        add("products","Synthetic product")
        add("supplies","Synthetic stock", ""","productId":"$product","unit":"3","kind":"Mixing" """)
        add("feeds","Synthetic feed", ""","products":[{"productId":"$product","name":"Synthetic product",
            "amount":2,"unit":"Millilitres","per":1,"perUnit":"Litres"}] """)
        var registry by mutableStateOf(androidx.compose.runtime.saveable.SaveableStateRegistry(null) { true })
        var alive by mutableStateOf(true)
        var owner by mutableStateOf<androidx.lifecycle.ViewModelStoreOwner>(rule.activity)
        show { v -> if (alive) CompositionLocalProvider(
            androidx.compose.runtime.saveable.LocalSaveableStateRegistry provides registry,
            androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner provides owner
        ) { FeedsScreen(v,{},{}) } }
        waitFor("Synthetic feed")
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
