package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.account.Login
import app.stikling.account.SignIn
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransferEntryNavigationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val application get() = ui.activity.application as StiklingApplication
    private fun word(id: Int) = ui.activity.getString(id)
    private fun visible(id: Int) = ui.waitUntil(20_000) {
        ui.onAllNodesWithText(word(id)).fetchSemanticsNodes().isNotEmpty()
    }
    private fun click(id: Int) {
        visible(id)
        ui.onNode(hasText(word(id)) and hasClickAction()).performScrollTo().performClick()
    }
    private fun back(id: Int) {
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        ui.onNode(hasText(word(id)) and button).performScrollTo().performClick()
    }
    @After fun close() = runBlocking { application.records.close() }

    @Test fun comparisonRemembersWhetherItWasOpenedFromMoreOrWishlist() {
        ui.onNodeWithText(word(R.string.more)).performClick()
        click(R.string.r7_transfer_compare_entrylink)
        visible(R.string.r7_transfer_compare_inputlabel)
        back(R.string.more)
        click(R.string.wishes_wishlist_title)
        click(R.string.r7_transfer_compare_entrylink)
        visible(R.string.r7_transfer_compare_inputlabel)
        ui.activityRule.scenario.recreate()
        visible(R.string.r7_transfer_compare_inputlabel)
        back(R.string.wishes_wishlist_title)
        visible(R.string.wishes_wishlist_title)
        click(R.string.r7_transfer_compare_entrylink)
        visible(R.string.r7_transfer_compare_inputlabel)
    }

    @Test fun bothImportButtonsWorkOnAnEmptyListAndReturnToTheirOwnTab() {
        ui.onNodeWithText(word(R.string.plants)).performClick()
        click(R.string.r7_transfer_account_importtitle)
        visible(R.string.r7_transfer_account_importpastelabel)
        back(R.string.plants)
        visible(R.string.r7_transfer_account_importtitle)
        ui.onNodeWithText(word(R.string.propagate)).performClick()
        click(R.string.r7_transfer_tidy_importpropstitle)
        visible(R.string.r7_transfer_account_importpastelabel)
        back(R.string.propagate)
        visible(R.string.r7_transfer_tidy_importpropstitle)
    }

    @Test fun onlyEditorsGetMoveEntryButHelperAndViewerCanCompare() {
        val role = mutableStateOf(CollectionRole.Viewer)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val active = ActiveRecords(login = Login("Synthetic"), role = role.value)
                StiklingTheme {
                    MorePage(application.account, SignIn(false, false) {}, SyncStatus(active = active),
                        refresh = {}, onOpen = {})
                }
            }
        }
        for (r in listOf(CollectionRole.Viewer, CollectionRole.Helper, CollectionRole.Editor)) {
            ui.runOnIdle { role.value = r }
            ui.onNodeWithText(word(R.string.r7_transfer_compare_entrylink)).assertExists()
            val moving = ui.onNodeWithText(word(R.string.r7_transfer_moving_rowtitle))
            if (r == CollectionRole.Editor) moving.assertExists() else moving.assertDoesNotExist()
        }
        val moving = moreEntries.indexOfFirst { it.page?.invoke() == MovingHomePage }
        val shelf = moreEntries.indexOfFirst { it.page?.invoke() == ShelfPhotosDestination }
        val compare = moreEntries.indexOfFirst { it.page?.invoke() == CompareWithFriendPage }
        assertTrue(shelf >= 0 && moving == shelf + 1)
        assertTrue(compare in 1 until moreEntries.indexOfFirst { it.group == MoreGroup.Rooms })
    }

    @Test fun oldRoomCardOpensPlacementAndReturnsToRoomsWithoutWriting() {
        val room = "10000000-0000-4000-8000-000000000001"
        val plant = "10000000-0000-4000-8000-000000000002"
        val before = listOf(
            RawRecord.read(MainSpaces.collection, "places", """{"id":"$room","name":"Old room","leftOn":"2026-01-01"}"""),
            RawRecord.read(MainSpaces.collection, "plants", """{"id":"$plant","nickname":"Synthetic guest","placeId":"$room"}"""),
        )
        runBlocking { application.records.open().saveLocal(before) }
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { RoomsWithPages(CollectionView(revision = 1)) {} } }
        }
        val label = word(R.string.r7_transfer_moving_stilltoplace_one).replace("{0}", "1")
        ui.waitUntil(20_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(label).performScrollTo().performClick()
        visible(R.string.r7_transfer_moving_placetitle)
        // There is no current room, so a separate "Rooms" action is shown as well.
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntil(20_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        runBlocking { for (raw in before) assertEquals(raw, application.records.open().find(raw.key)) }
    }

    @Test fun todayPlacementReturnsToTodayNotRoomsOrMore() {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    StiklingApp(application.account, app.stikling.today.TodayUi.Ready(
                        date = "Thursday", counts = "One plant", upcoming = null, away = null, back = null,
                        todo = emptyList(), worthALook = app.stikling.today.SectionUi("worthALook", "Worth a look"), stillToPlace = 1,
                    ), SyncStatus(active = ActiveRecords(), localLoaded = true), refresh = {}, collection = CollectionView(),
                        plants = { _, _ -> }, onStartRound = {}, systemColours = false,
                        systemColoursAvailable = false, onSystemColoursChanged = {})
                }
            }
        }
        val label = word(R.string.r7_transfer_moving_stilltoplace_one).replace("{0}", "1")
        ui.onNodeWithText(label).performScrollTo().performClick()
        visible(R.string.r7_transfer_moving_placetitle)
        back(R.string.today)
        ui.onNodeWithText(label).assertExists()
    }
}

/** Which compare links the app opens, with no Android around it. */
class TransferEntryLinkTest {
    @Test fun onlyLocalValidSubjectLinksAreRouted() {
        val id = "10000000-0000-4000-8000-000000000002"
        assertEquals("plant:$id", localComparePage("plants/$id"))
        assertEquals("propagation:$id", localComparePage("propagations/$id"))
        for (link in listOf("https://example.invalid/plants/$id", "plants/other", "plants/$id/edit", "rooms/$id", "/plants/$id")) {
            assertNull(localComparePage(link))
        }
    }
}
