package app.stikling.propagations

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FailedBatchPanelTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun batch(n: Int, name: String, stage: String, medium: String, type: String = "Cutting") = RawRecord.read(
        MainSpaces.collection, "propagations", """{"id":"ff000000-0000-4000-8000-${n.toString().padStart(12, '0')}",
        "nickname":"$name","type":"$type","stage":"$stage","medium":"$medium","startedOn":"2026-03-01"}""")
    private fun waitFor(text: String) = ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    @After fun close() = runBlocking { app.records.close() }

    @Test fun failedProfileReadsRootedPeersOutsideTheFinishedFilterAndRefreshesWhenAThirdOneRoots() {
        runBlocking { app.records.open().saveLocal(listOf(batch(1, "Window cutting", "Failed", "Perlite"),
            batch(2, "Glass one", "Rooted", "Water"), batch(3, "Glass two", "Rooted", "Water"),
            batch(4, "Seed tray", "Rooted", "Water", "Seed"))) }
        ui.onNodeWithText("Propagate").performClick()
        val finished = ui.activity.getString(R.string.prop_list_progress_finished)
        waitFor(finished)
        ui.onNodeWithText(finished).performClick()
        waitFor("Window cutting")
        ui.onNodeWithText("Window cutting").performClick()
        val two = ui.activity.getString(R.string.failed_batch_too_few, 3, 2)
        waitFor(two)
        ui.onNodeWithText(two).assertIsDisplayed()
        runBlocking { app.records.open().saveLocal(listOf(batch(5, "Glass three", "Rooted", "Water"))) }
        ui.runOnIdle { app.collectionView.value = CollectionView(revision = app.collectionView.value.revision + 1) }
        val three = ui.activity.getString(R.string.failed_batch_compared, 3)
        waitFor(three)
        ui.onNodeWithText(three).assertIsDisplayed()
        ui.onNodeWithText(two).assertDoesNotExist()
        val medium = ui.activity.getString(R.string.failed_batch_medium,
            ui.activity.getString(R.string.prop_medium_perlite), 0, 3, ui.activity.getString(R.string.prop_medium_water))
        ui.onNodeWithText(medium).performScrollTo().assertIsDisplayed()
    }
}
