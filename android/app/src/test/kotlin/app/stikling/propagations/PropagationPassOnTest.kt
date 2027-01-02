package app.stikling.propagations

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.plants.OpenPages
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The offer to send whoever got a cutting its history, on the propagation's profile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PropagationPassOnTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val batchId = "abcdef00-1234-4567-89ab-000000000001"

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun await(what: SemanticsMatcher) =
        ui.waitUntil(15_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }

    private fun open(extra: String) {
        runBlocking {
            app.records.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection, "propagations",
                """{"id":"$batchId","nickname":"Basil","type":"Cutting","medium":"Water","initialCount":3,
                    "startedOn":"2026-03-01","stage":"Rooted"$extra}""")))
        }
        val restart = Restart(ui)
        restart.show { OpenPages(app, CollectionView(), listOf("propagation:$batchId"), R.string.back) {} }
        await(hasText("Care"))
    }

    private fun sendHistory() = hasText(ui.activity.getString(R.string.pass_on_send)) and hasClickAction() and isEnabled()

    @Test
    fun onceAUnitWasGivenAwayTheProfileOffersToSendItsHistory() {
        open(""","givenAwayCount":1""")
        await(sendHistory())
        ui.onNode(sendHistory()).performClick()
        // Signed out on this phone, so it says an account is needed
        await(hasText(ui.activity.getString(R.string.pass_on_needs_account)))
    }

    @Test
    fun aCuttingNoneWasGivenAwayFromIsNotOfferedAnything() {
        open("")
        await(hasText("Care"))
        ui.onNode(sendHistory()).assertDoesNotExist()
    }
}
