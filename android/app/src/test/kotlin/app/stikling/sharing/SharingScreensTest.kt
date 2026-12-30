package app.stikling.sharing

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.problems.Body
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a sync, a slow server and a long page do to the sharing screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SharingScreensTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val store = MemoryRecordStore()
    private val active = ActiveRecords()

    private fun plant(n: Int, name: String, more: String = "") = runBlocking {
        store.saveLocal(listOf(record("plants",
            """{"id":"${id(n)}","nickname":"$name","updatedAt":"2026-01-0${n}T00:00:00Z"$more}""")))
    }

    private fun show(content: @Composable () -> Unit) {
        app.activityRule.scenario.onActivity { it.setContent { StiklingTheme { content() } } }
        app.waitForIdle()
    }

    private fun synced() {
        val view = (app.activity.application as StiklingApplication).collectionView
        view.value = view.value.copy(revision = view.value.revision + 1)
        app.waitForIdle()
    }

    private fun waitFor(text: String) =
        app.waitUntil(10_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun aSyncKeepsTheChosenPartAndTheOpenQuestion() {
        plant(1, "Traded", ""","tags":["Trade"]""")
        plant(2, "Private")
        val published = mutableListOf<PageFilter?>()
        show {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                CollectionPages(store, active, "en", emptyList(), {}, {}, { published += it })
            }
        }
        waitFor("Preview on this phone (2)")
        app.onNodeWithText("Tag").performScrollTo().performClick()
        app.onNode(hasSetTextAction() and hasText("Tag")).performScrollTo().performTextReplacement("Trade")
        waitFor("Preview on this phone (1)")
        app.onNodeWithText("Publish page").performScrollTo().performClick()
        val question = hasText("Tag · Trade", substring = true)
        app.onNode(question).assertIsDisplayed()

        plant(3, "New from another phone", ""","tags":["Trade"]""")
        synced()
        waitFor("Preview on this phone (2)")
        app.onNode(question).assertIsDisplayed()
        app.onAllNodesWithText("Publish page").let { it[it.fetchSemanticsNodes().lastIndex] }.performClick()
        app.waitForIdle()
        assertEquals(listOf<PageFilter?>(PageFilter("Tag", "Trade")), published)
    }

    @Test
    fun tagPreviewAndPublishUseTheSameTidiedTagAsTheWeb() {
        plant(1, "Mint", ""","tags":["For swap"]""")
        plant(2, "Sage", ""","tags":[" for   SWAP "]""")
        val published = mutableListOf<PageFilter?>()
        show {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                CollectionPages(store, active, "en", emptyList(), {}, {}, { published += it })
            }
        }
        waitFor("Preview on this phone (2)")
        app.onNodeWithText("Tag").performScrollTo().performClick()
        app.onNode(hasSetTextAction() and hasText("Tag")).performScrollTo().performTextReplacement("For   swap")
        waitFor("Preview on this phone (2)")
        app.onNodeWithText("Publish page").performScrollTo().performClick()
        app.onNodeWithText("Tag · For swap", substring = true).assertIsDisplayed()
        app.onAllNodesWithText("Publish page").let { it[it.fetchSemanticsNodes().lastIndex] }.performClick()
        app.runOnIdle { assertEquals(listOf(PageFilter("Tag", "For swap")), published) }
    }

    @Test
    fun theVisibilityListFollowsASyncSoTheNextTickIsSaved() {
        plant(1, "Before")
        show { VisibilityScreen(store, active, { true }, {}, "en") {} }
        waitFor("Before")
        plant(1, "After")
        synced()
        waitFor("After")
        val row = app.onNode(isToggleable() and hasText("After"))
        row.assertIsOn()
        row.performClick()
        app.waitUntil(10_000) { runBlocking { store.list(active.space, "plants").single().hidden() } }
        app.waitForIdle()
        app.onNodeWithText("Could not confirm the change. Reload the list and check again.").assertDoesNotExist()
        app.waitUntil(10_000) { runCatching { row.assertIsOff() }.isSuccess }
    }

    @Test
    fun aMessageShowsWhileTheEndOfALongPageIsOnScreen() {
        show {
            SharingPage("Wait for sync") {
                repeat(60) { Body("Line $it") }
            }
        }
        app.onNodeWithText("Line 59").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("Wait for sync").assertIsDisplayed()
    }

    @Test
    fun waitingForTheServerSaysSoAndCanBeStopped() {
        var stopped = 0
        show { SharingWait { stopped++ } }
        app.onNodeWithText("Contacting the server…").assertIsDisplayed()
        app.onNodeWithText("Cancel").performClick()
        assertEquals(1, stopped)
    }

    @Test
    fun onlyThePhotosOfTheLinkThatWaitAreCounted() = runBlocking {
        val media = MemoryMediaStore { Clock.System.now() }
        val preview = LinkPreview("Hoya", null, null, null, listOf(5, 6).map { LinkPhoto(id(it), null, null) })
        assertEquals(0, waitingPhotos(media, active.space, preview))
        for (n in listOf(6, 7)) media.putPhoto(active.space, id(n), byteArrayOf(1), byteArrayOf(2))
        assertEquals(1, waitingPhotos(media, active.space, preview))
    }
}
