package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.today.TodayUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreStackTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun restore(stack: MoreStack): MoreStack = with(MoreStack.saver) {
        val saved = checkNotNull(SaverScope { true }.save(stack))
        checkNotNull(restore(saved))
    }

    @Test
    fun moreHasHeadingsForTheGroupsWithPages() {
        app.onNodeWithText("More").performClick()
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        for (title in listOf("CARE", "COLLECTION", "ROOMS", "SUPPLIES", "LOOK UP", "SETTINGS")) {
            app.onNodeWithText(title).assert(heading)
        }
        app.onNodeWithText("All supplies").assertExists()
        app.onNodeWithText("Sellers").assertExists()
    }

    @Test
    fun sellersGoesBackToThePageThatOpenedIt() {
        fun waitFor(text: String) = app.waitUntil(10_000) {
            app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        val intro = app.activity.getString(R.string.promises_sellers_supplies_sellers_intro)
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Sellers").performScrollTo().performClick()
        waitFor(intro)
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        app.onNode(hasText("More") and button).performClick()
        app.onNodeWithText("All supplies").performScrollTo().performClick()
        waitFor("Sellers")
        app.onNodeWithText("Sellers").performClick()
        waitFor(intro)
        app.onNodeWithText("Supplies").performClick()
        waitFor("Shopping list")
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h640dp", fontScale = 2f)
    fun bothSupplyLinksOpenDirectlyAndReturnToMore() {
        val more = app.activity.getString(R.string.more)
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        fun text(id: Int) = app.activity.getString(id)
        fun ready(id: Int) = app.waitUntil(12_000) {
            app.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()
        }
        app.onNodeWithText(more).performClick()
        for ((title, content) in listOf(
            R.string.supplies_stock_shopping_page_title to R.string.supplies_stock_shopping_add_label,
            R.string.supplies_stock_shopping_stock_link to R.string.supplies_stock_stock_intro,
        )) {
            ready(R.string.more_all_supplies)
            app.onNodeWithText(text(title)).performScrollTo().performClick()
            ready(content)
            app.activityRule.scenario.recreate()
            ready(content)
            app.onNode(hasText(more) and button).performScrollTo().performClick()
        }
        ready(R.string.more_all_supplies)
        assertEquals(MoreDestination.Stock, appPage("stock")?.page?.invoke())
        assertEquals(MoreDestination.ShoppingList, appPage("shopping-list?from=supplies")?.page?.invoke())
    }

    @Test
    fun restoresTheStackSavedBeforeTheMenuWasGrouped() {
        val saved = """[
            {"type":"app.stikling.MoreDestination.Settings"},
            {"type":"app.stikling.MoreDestination.Supplies"},
            {"type":"app.stikling.MoreDestination.Sellers"},
            {"type":"app.stikling.MoreDestination.Away","fromToday":true,"editId":"trip"}
        ]"""
        val stack = checkNotNull(MoreStack.saver.restore(saved))
        assertEquals(MoreDestination.Away(true, "trip"), stack.current)
        stack.pop()
        assertEquals(MoreDestination.Sellers, stack.current)
        assertEquals(MoreDestination.Supplies, stack.previous)
        stack.closeCollectionPages()
        assertEquals(MoreDestination.Settings, stack.current)
    }

    @Test
    fun backUnwindsRestoredPagesAndKeepsTheAwayRequest() {
        val stack = MoreStack()
        stack.push(MoreDestination.Supplies)
        stack.push(MoreDestination.Supplies)
        stack.push(MoreDestination.Sellers)
        val restored = restore(stack)
        assertEquals(MoreDestination.Sellers, restored.current)
        restored.pop()
        assertEquals(MoreDestination.Supplies, restored.current)
        restored.pop()
        assertNull(restored.current)
        val away = MoreDestination.Away(fromToday = true, editId = "trip")
        restored.push(away)
        assertEquals(away, restore(restored).current)
        restored.push(MoreDestination.Settings)
        restored.closeCollectionPages()
        assertEquals(MoreDestination.Settings, restored.current)
    }

    @Test
    fun selectingATabChangingSpaceOrSigningOutClosesTheCollectionPage() {
        val collection = mutableStateOf(CollectionView())
        val sync = mutableStateOf(SyncStatus(signedIn = true, localLoaded = true, lastSuccess = 1L))
        app.activityRule.scenario.onActivity { activity ->
            val account = (activity.application as StiklingApplication).account
            activity.setContent {
                StiklingTheme {
                    StiklingApp(
                        account, TodayUi.Loading, sync.value, refresh = {}, collection = collection.value,
                        plants = { _, _ -> }, onStartRound = {}, systemColours = false,
                        systemColoursAvailable = false, onSystemColoursChanged = {},
                    )
                }
            }
        }
        val unavailable = app.activity.getString(R.string.sync_no_collection)
        fun openRooms() {
            app.onNodeWithText("Rooms").performScrollTo().performClick()
            app.onNodeWithText(unavailable).assertExists()
        }
        app.onNodeWithText("More").performClick()
        // Changing space while on the More menu must leave its rows working
        collection.value = CollectionView(RecordSpace(RecordOwner.Collection, "first"))
        openRooms()
        app.onNodeWithText("Today").performClick()
        app.onNodeWithText("More").performClick()
        openRooms()
        collection.value = CollectionView(RecordSpace(RecordOwner.Collection, "another"))
        openRooms()
        sync.value = sync.value.copy(signedIn = false)
        app.onNodeWithText("Rooms").assertExists()
        app.onNodeWithText(unavailable).assertDoesNotExist()
        // Settings stays open when the collection changes
        app.onNodeWithText("Settings").performScrollTo().performClick()
        app.onNodeWithText("Rooms").assertDoesNotExist()
        collection.value = CollectionView(RecordSpace(RecordOwner.Collection, "third"))
        app.onNodeWithText("Rooms").assertDoesNotExist()
    }

    @Test
    fun restoringWithStartupDefaultsKeepsTheOpenCollectionPage() {
        val accountSpace = RecordSpace(RecordOwner.Collection, "signed-in")
        val collection = mutableStateOf(CollectionView(accountSpace))
        val sync = mutableStateOf(SyncStatus(signedIn = true, localLoaded = true, lastSuccess = 1L))
        app.activityRule.scenario.onActivity { activity ->
            val account = (activity.application as StiklingApplication).account
            activity.setContent {
                StiklingTheme {
                    StiklingApp(
                        account, TodayUi.Loading, sync.value, refresh = {}, collection = collection.value,
                        plants = { _, _ -> }, onStartRound = {}, systemColours = false,
                        systemColoursAvailable = false, onSystemColoursChanged = {},
                    )
                }
            }
        }
        val unavailable = app.activity.getString(R.string.sync_no_collection)
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Rooms").performScrollTo().performClick()
        app.onNodeWithText(unavailable).assertExists()

        // Simulate startup defaults before the account's space finishes loading
        sync.value = SyncStatus()
        collection.value = CollectionView()
        app.waitForIdle()
        // Then the account's loaded state arrives
        collection.value = CollectionView(accountSpace)
        sync.value = SyncStatus(signedIn = true, localLoaded = true, lastSuccess = 1L)
        app.onNodeWithText(unavailable).assertExists()
    }
}
