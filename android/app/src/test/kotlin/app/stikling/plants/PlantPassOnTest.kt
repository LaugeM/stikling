package app.stikling.plants

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The offer to send whoever got a plant its history, on the plant's own page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantPassOnTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun await(what: SemanticsMatcher) =
        ui.waitUntil(15_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(text: String) {
        val node = hasText(text) and hasClickAction() and isEnabled()
        await(node)
        ui.onNode(node).performClick()
    }

    private fun offer() = hasText(ui.activity.getString(R.string.pass_on_needs_account))

    /** Opens the plant's page and marks it as gone the way the menu offers. Returns the open pages. */
    private fun markAsGone(choice: String, button: String, page: MutableState<List<String>>): Restart {
        runBlocking {
            app.records.open().saveLocal(listOf(record("plants", """{"id":"${id(1)}","nickname":"Fern"}""")))
        }
        page.value = listOf("plant:${id(1)}")
        val restart = Restart(ui)
        restart.show { OpenPages(app, CollectionView(), page.value, R.string.back) { page.value = it } }
        val menu = hasContentDescription("More about this plant")
        await(menu)
        ui.onNode(menu).performClick()
        tap("It's not here any more")
        tap(choice)
        await(hasSetTextAction())
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("A neighbour")
        await(hasSetTextAction() and hasText("A neighbour"))
        tap(button)
        return restart
    }

    @Test
    fun givingItAwayOffersToSendItsHistory() {
        markAsGone("Gave it away or sold it", "Mark as given away", mutableStateOf(listOf()))
        await(offer())
    }

    @Test
    fun itDiedSoThereIsNothingToSend() {
        markAsGone("It died", "Mark as died", mutableStateOf(listOf()))
        await(hasText("Died", substring = true))
        ui.onNode(offer()).assertDoesNotExist()
        ui.onNode(hasText(ui.activity.getString(R.string.pass_on_intro))).assertDoesNotExist()
    }

    @Test
    fun theOfferStaysWhenThePhoneIsTurned() {
        val restart = markAsGone("Gave it away or sold it", "Mark as given away", mutableStateOf(listOf()))
        await(offer())
        restart.turn()
        await(offer())
    }

    @Test
    fun notNowClosesItAndItIsNotOfferedAgainWhenThePageOpensLater() {
        val pages = mutableStateOf(listOf("plant:${id(1)}"))
        val restart = markAsGone("Gave it away or sold it", "Mark as given away", pages)
        await(offer())
        tap("Not now")
        ui.waitForIdle()
        ui.onNode(offer()).assertDoesNotExist()
        // The app is started again and the page opened later: it is not offered a second time
        restart.stop()
        restart.start()
        await(hasContentDescription("More about this plant"))
        ui.onNode(offer()).assertDoesNotExist()
    }
}
