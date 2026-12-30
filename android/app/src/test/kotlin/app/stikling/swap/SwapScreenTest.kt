package app.stikling.swap

import android.content.ClipboardManager
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.plants.PlantsScreen
import app.stikling.today.TodayUi
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SwapScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val application get() = app.activity.application as StiklingApplication
    @After fun close() = runBlocking { application.records.close() }

    @Test fun convertingFromTheListLeavesTheDeletedPlantAlone() {
        val view = CollectionView()
        application.collectionView.value = view
        val gone = "00000000-0000-4000-8000-000000000041"
        val live = "00000000-0000-4000-8000-000000000042"
        val deleted = RawRecord.read(view.space, "plants",
            """{"id":"$gone","nickname":"Gone","tags":["For swap"],"deletedAt":"2026-01-01T10:00:00Z","DeletedAt":null}""")
        runBlocking {
            application.records.open().saveLocal(listOf(deleted, RawRecord.read(view.space, "plants",
                """{"id":"$live","nickname":"Mint","tags":["For swap"]}""")))
        }
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { SwapScreen(view, R.string.more, {}, {}, null) } }
        }
        val convert = hasText(application.getString(R.string.offer_swapconvertitself_one)) and hasClickAction()
        app.waitUntil(15000) { app.onAllNodes(convert).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(convert).performScrollTo().performClick()
        app.waitUntil(15000) { app.onAllNodesWithText("Mint").fetchSemanticsNodes().isNotEmpty() }
        runBlocking {
            Assert.assertEquals(deleted.json, application.records.open().find(deleted.key)!!.json)
        }
    }

    @Test fun convertingFromMoreKeepsTheNoteThatArrivedWhileThePanelWasOpen() {
        val application = this.application
        val space = CollectionView().space
        app.waitUntil(15000) {
            app.onAllNodes(isRoot()).fetchSemanticsNodes()
            application.sync.state.value.active?.space == space
        }
        val id = "00000000-0000-4000-8000-000000000057"
        fun mint(notes: String, n: Int) = RawRecord.read(space, "plants",
            """{"id":"$id","nickname":"Mint","tags":["For swap"],"notes":"$notes","future":[$n]}""")
        runBlocking { application.records.open().saveLocal(listOf(mint("Before", 1))) }
        Restart(app).show {
            val sync by application.sync.state.collectAsState()
            val view by application.collectionView.collectAsState()
            StiklingApp(application.account, TodayUi.Loading, sync, {}, view,
                plants = { add, added -> PlantsScreen(application, view, add, added) },
                onStartRound = {}, systemColours = false, systemColoursAvailable = false, onSystemColoursChanged = {})
        }
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Available for swap").performScrollTo().performClick()
        val convert = hasText(application.getString(R.string.offer_swapconvertitself_one)) and hasClickAction()
        app.waitUntil(15000) { app.onAllNodes(convert).fetchSemanticsNodes().isNotEmpty() }
        val newer = mint("After", 2)
        runBlocking { application.records.open().saveLocal(listOf(newer)) }
        app.onNode(convert).performScrollTo().performClick()
        app.waitUntil(15000) { app.onAllNodesWithText("Mint").fetchSemanticsNodes().isNotEmpty() }
        runBlocking {
            val stored = application.records.open().find(newer.key)!!.data
            Assert.assertEquals(JsonPrimitive("UpForSwap"), stored.webField("spare"))
            Assert.assertEquals(newer.data["notes"], stored["notes"])
            Assert.assertEquals(newer.data["future"], stored["future"])
        }
    }

    @Test fun sharingAgainResetsConsentAndCopiesOnlyThePreview() {
        val view = CollectionView()
        application.collectionView.value = view
        val plant = "00000000-0000-4000-8000-000000000022"
        val promise = "00000000-0000-4000-8000-000000000023"
        runBlocking {
            application.records.open().saveLocal(listOf(
                RawRecord.read(view.space, "plants", """{"id":"$plant","genus":"Aloe","spare":"UpForSwap"}"""),
                RawRecord.read(view.space, "promises", """{"id":"$promise","of":"Plant","subjectId":"$plant","to":"Private","state":"Reserved","price":23}"""),
            ))
        }
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { SwapScreen(view, R.string.more, {}, {}, null) } }
        }
        fun tap(label: String) {
            val button = hasText(label) and hasClickAction()
            app.waitUntil(15000) { app.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
            app.onNode(button).performScrollTo().performClick()
        }
        fun copied() = application.getSystemService(ClipboardManager::class.java)!!.primaryClip!!.getItemAt(0).text.toString()
        tap("Share")
        tap("Text")
        tap(application.getString(R.string.offer_swapsharedetails))
        tap("Copy")
        Assert.assertTrue(copied().contains("Private (23)"))
        tap("Available for swap")
        tap("Share")
        tap("Text")
        tap("Copy")
        Assert.assertFalse(copied().contains("Private"))
        Assert.assertFalse(copied().contains("Aloe"))
        app.onNodeWithText(copied()).assertExists()
    }
}
