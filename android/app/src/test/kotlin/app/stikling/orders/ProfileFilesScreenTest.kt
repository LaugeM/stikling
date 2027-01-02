package app.stikling.orders

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import app.stikling.*
import app.stikling.R
import app.stikling.core.storage.RawRecord
import app.stikling.plants.PlantLinks
import app.stikling.photos.PhotoConverter
import app.stikling.photos.PhotoException
import app.stikling.photos.PhotoProblem
import java.io.File
import app.stikling.plants.PlantPageRoute
import app.stikling.propagations.PropagationRoute
import app.stikling.today.TodayRecords.id
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Both actual launch routes, without a network or an external file provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileFilesScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val parent = id(41)
    private val plantFile = "Receipt for the fern at the kitchen window.pdf"
    private val cuttingFile = "Care card.pdf"

    @After fun close() = runBlocking { app.records.close() }

    private fun open(cutting: Boolean) {
        ui.waitUntil(20_000) { app.sync.state.value.active != null }
        val active = checkNotNull(app.sync.state.value.active)
        fun record(kind: String, data: String) = RawRecord.read(active.space, kind, data)
        fun file(n: Int, type: String, name: String) = record("files",
            """{"id":"${id(n)}","subjectType":"$type","subjectId":"$parent","name":"$name","contentType":"application/pdf","size":8}""")
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("plants", """{"id":"$parent","nickname":"Test fern"}"""),
                record("propagations", """{"id":"$parent","name":"Test cutting","type":"Cutting","startedOn":"2026-03-03"}"""),
                file(42, "Plant", plantFile), file(43, "Propagation", cuttingFile)))
        }
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    if (cutting) PropagationRoute(CollectionView(active.space, 1), start = parent) { _, _ -> }
                    else PlantPageRoute(app, parent, active, 1L, PlantLinks({}, R.string.plants_back, {}, {}, {}, edit = {}))
                }
            }
        } }
        // The gallery and promises cards load asynchronously above the files card. Wait for promises on the
        // cutting page before scrolling to profile-files so a late expansion cannot push files out of composition.
        if (cutting) {
            ui.waitUntil(20_000) {
                try {
                    ui.onNode(hasScrollToIndexAction()).performScrollToKey("promises")
                    ui.onAllNodesWithText(app.getString(R.string.promises_sellers_promises_heading))
                        .fetchSemanticsNodes().isNotEmpty()
                } catch (_: AssertionError) { false } catch (_: IllegalArgumentException) { false }
            }
        }
        showProfileFiles(fileOptions(if (cutting) cuttingFile else plantFile))
    }

    private fun fileOptions(name: String) = hasContentDescription(app.getString(R.string.order_file_options, name))

    /**
     * The files card is the last item of the list, so a section above it that finishes loading after the page opens
     * can push it off the screen and out of the composition. A bare scroll only finds an item that is composed.
     */
    private fun showProfileFiles(what: SemanticsMatcher) = ui.waitUntil(20_000) {
        try {
            ui.onNode(hasScrollToIndexAction()).performScrollToKey("profile-files")
            ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()
        } catch (_: AssertionError) { false } catch (_: IllegalArgumentException) { false }
    }

    /** Opens the file's menu without the layout moving under the tap while the list is still filling in. */
    private fun clickFileOptions(name: String) {
        showProfileFiles(fileOptions(name))
        ui.onNode(fileOptions(name)).performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test fun plantFileFitsAtDoubleTextSizeAndOpensItsOwnOptions() {
        open(false)
        showProfileFiles(hasText(plantFile))
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(plantFile, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val text = layouts.single()
        assertFalse(text.didOverflowHeight)
        assertTrue(text.lineCount > 0)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
        ui.onNodeWithText(cuttingFile).assertDoesNotExist()
        clickFileOptions(plantFile)
        ui.onNodeWithText(app.getString(R.string.order_file_rename)).assertExists()
        ui.onNodeWithText(app.getString(R.string.order_file_save_to_device)).assertExists()
    }

    @Test @Config(qualifiers = "da-rDK-w360dp-h800dp")
    fun cuttingUsesItsOwnMetadataAndAsksBeforeDeleting() {
        open(true)
        ui.onNodeWithText(plantFile).assertDoesNotExist()
        clickFileOptions(cuttingFile)
        ui.onNodeWithText(app.getString(R.string.problems_app_delete)).performScrollTo().performClick()
        ui.onNodeWithText(app.getString(R.string.order_file_ask), substring = true).assertExists()
        assertEquals(2, runBlocking { app.records.open().list(checkNotNull(app.sync.state.value.active).space, "files").size })
    }

    @Test fun attachmentDecoderClassifiesEmptyAndTruncatedImagesWithoutChangingThePhotoInbox() {
        val image = File.createTempFile("attachment-regression", ".png", app.cacheDir)
        try {
            for (bytes in listOf(ByteArray(0), byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47))) {
                image.writeBytes(bytes)
                assertTrue(runCatching { attachmentImage(image) }.exceptionOrNull() is AttachmentUnreadableImage)
                val ordinaryPhoto = runCatching { PhotoConverter.convert(image) }.exceptionOrNull()
                assertTrue(ordinaryPhoto is PhotoException)
                assertEquals(PhotoProblem.Unreadable,
                    (ordinaryPhoto as PhotoException).problem)
            }
        } finally {
            image.delete()
        }
        assertFalse(runCatching { attachmentImage(image) }.exceptionOrNull() is AttachmentUnreadableImage)
    }
}
