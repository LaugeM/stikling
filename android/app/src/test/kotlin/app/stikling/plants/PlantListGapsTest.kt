package app.stikling.plants

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import app.stikling.round.RoomRoundOrigin
import app.stikling.round.RoundRequest
import app.stikling.testStatus
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import app.stikling.watering.LocalCardRound
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the plant list shows for a search, and the round it starts for the place it is filtered to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantListGapsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun closeStore() = runBlocking { app.records.close() }

    private fun asRole(role: CollectionRole) = ActiveRecords(Login(id(9)), id(9), id(8), role)

    /** A room with a shelf in it, a room without spots, and the plants in each. */
    private fun seed(role: CollectionRole) = runBlocking {
        val space = asRole(role).space
        app.records.open().saveLocal(listOf(
            record("places", """{"id":"${id(5)}","name":"Kitchen"}""", space),
            record("places", """{"id":"${id(6)}","name":"Shelf","roomId":"${id(5)}"}""", space),
            record("places", """{"id":"${id(7)}","name":"Halway"}""", space),
            record("plants", """{"id":"${id(1)}","nickname":"Fern","placeId":"${id(6)}"}""", space),
            record("plants", """{"id":"${id(2)}","nickname":"Mint","placeId":"${id(7)}"}""", space),
            record("wishes", """{"id":"${id(40)}","name":"Fern wish"}""", space),
            record("wishes", """{"id":"${id(41)}","name":"Fern got","gotOn":"2026-10-02"}""", space),
        ))
    }

    /** The list as a room's page opens it, filtered to that room or spot. */
    private fun showAs(role: CollectionRole, place: String? = null, startRound: (RoundRequest) -> Unit) {
        val owner = asRole(role)
        app.testStatus().value = app.testStatus().value.copy(active = owner)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalCardRound provides startRound) {
                        PlantsScreen(app, CollectionView(owner.space), initialPlace = place)
                    }
                }
            }
        }
    }

    private fun await(text: String) = ui.waitUntil("Shows $text", 10_000) {
        ui.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun search(text: String) {
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextReplacement(text)
    }

    @Test
    fun aSearchAlsoFindsTheOpenWishesAndOpensTheOneTapped() {
        seed(CollectionRole.Editor)
        showAs(CollectionRole.Editor) {}
        await("Fern")
        search("fern")
        ui.waitUntil("Shows the wishes that match", 10_000) {
            ui.onAllNodes(hasText(app.getString(R.string.list_on_wishlist))).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText("Fern wish"))
        // The wish that was got is on no list of the ones still wanted
        ui.onNodeWithText("Fern got").assertDoesNotExist()
        ui.onNodeWithText("Fern wish").performClick()
        await(app.getString(R.string.wishes_wish_edit_title))
    }

    @Test
    fun aHelperIsShownTheWishOnTheWishlistWithTheSameSearch() {
        seed(CollectionRole.Helper)
        runBlocking {
            app.records.open().saveLocal(listOf(record("wishes", """{"id":"${id(42)}","name":"Lemon"}""", asRole(CollectionRole.Helper).space)))
        }
        showAs(CollectionRole.Helper) {}
        await("Fern")
        search("fern")
        await(app.getString(R.string.list_on_wishlist))
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText("Fern wish"))
        ui.onNodeWithText("Fern wish").performClick()
        await(app.getString(R.string.wishes_wishlist_search_label))
        await("Fern wish")
        ui.onNodeWithText("Lemon").assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.wishes_wish_edit_title)).assertDoesNotExist()
    }

    @Test
    fun aSearchThatFindsNoWishSaysNothingAboutThem() {
        seed(CollectionRole.Editor)
        showAs(CollectionRole.Editor) {}
        await("Fern")
        search("mint")
        await("Mint")
        ui.onNodeWithText(app.getString(R.string.list_on_wishlist)).assertDoesNotExist()
        ui.onNodeWithText("Fern wish").assertDoesNotExist()
    }

    @Test
    fun aHelperWalksTheRoundOfThePickedShelf() {
        seed(CollectionRole.Helper)
        val started = mutableListOf<RoundRequest>()
        showAs(CollectionRole.Helper, place = id(6)) { started += it }
        await("Fern")
        await(app.getString(R.string.list_go_round))
        ui.onNodeWithText(app.getString(R.string.list_go_round)).performClick()
        assertEquals(listOf(RoundRequest.Room(id(6), origin = RoomRoundOrigin.Plants)), started)
    }

    @Test
    fun aRoomWithoutSpotsWalksJustThatRoom() {
        seed(CollectionRole.Editor)
        val started = mutableListOf<RoundRequest>()
        showAs(CollectionRole.Editor, place = id(7)) { started += it }
        await("Mint")
        await(app.getString(R.string.list_go_round))
        ui.onNodeWithText(app.getString(R.string.list_go_round)).performClick()
        assertEquals(listOf(RoundRequest.Room(id(7), origin = RoomRoundOrigin.Plants)), started)
    }

    @Test
    fun aRoomWithShelvesOfItsOwnIsWalkedOneShelfAtATime() {
        seed(CollectionRole.Editor)
        val started = mutableListOf<RoundRequest>()
        showAs(CollectionRole.Editor, place = id(5)) { started += it }
        await("Fern")
        await(app.getString(R.string.plants_about_room, "Kitchen"))
        // As on the web, the room itself has no round until one of its shelves is picked
        ui.onNodeWithText(app.getString(R.string.list_go_round)).assertDoesNotExist()
        assertEquals(emptyList<RoundRequest>(), started)
    }

    @Test
    fun aViewerIsNotOfferedTheRound() {
        seed(CollectionRole.Viewer)
        val started = mutableListOf<RoundRequest>()
        showAs(CollectionRole.Viewer, place = id(7)) { started += it }
        await("Mint")
        await(app.getString(R.string.plants_about_room, "Halway"))
        ui.onNodeWithText(app.getString(R.string.list_go_round)).assertDoesNotExist()
        assertEquals(emptyList<RoundRequest>(), started)
    }
}
