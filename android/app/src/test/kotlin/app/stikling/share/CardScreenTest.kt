package app.stikling.share

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.stats.YearPhoto
import app.stikling.core.settings.DateStyle
import app.stikling.core.sync.PhotoSize
import app.stikling.applyFormats
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import app.stikling.core.storage.RawRecord
import app.stikling.numbers.YearFiles
import app.stikling.numbers.YearSaveController
import app.stikling.numbers.rememberYearSaveController
import app.stikling.numbers.YearMediaAccess
import app.stikling.problems.Page
import app.stikling.sharing.ShareSheet
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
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
class CardScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val owner = ActiveRecords()
    private val media get() = YearMediaAccess(app.activity.application as StiklingApplication, owner) { owner }

    @Test fun aShareCardReadsItsPhotosWithThePersonsSelectedDateOrder(): Unit = runBlocking {
        val access = media
        val plant = id(537)
        val photo = id(538)
        access.app.records.open().saveLocal(listOf(
            record("plants", """{"id":"$plant","genus":"Mentha"}""", owner.space),
            record("photos", """{"id":"$photo","subjectType":"Plant","subjectId":"$plant","takenAt":"2026-12-09T12:00:00Z"}""", owner.space),
        ))
        // readCard checks the available local photo, not bitmap decoding.
        access.app.media.putFetchedPhoto(owner.space, photo, PhotoSize.Thumbnail, byteArrayOf(1, 2, 3))
        val previous = access.app.look.state.value
        try {
            previous.copy(dates = DateStyle.YearFirst).applyFormats()
            val source = readCard(app.activity, access, owner.space, plant, propagation = false)
            assertEquals("2026-12-09", source.photos.single().date)
        } finally {
            previous.applyFormats()
        }
    }

    @Test @Config(qualifiers = "da-rDK-w360dp-h800dp", fontScale = 2.0f)
    fun noPhotoPreviewAndJpegKeepZeroNextToDaysWithMe() {
        val application = app.activity.application as StiklingApplication
        val plant = id(63)
        val today = java.time.LocalDate.now()
        runBlocking {
            application.records.open().saveLocal(listOf(record("plants",
                """{"id":"$plant","nickname":"Prøveplante","acquiredOn":"$today","status":"Active"}""")))
        }
        try {
            val restart = Restart(app)
            restart.show(application, listOf("plant:$plant"))
            fun waitFor(m: SemanticsMatcher) = app.waitUntil(20_000) { app.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
            val menu = hasContentDescription(application.getString(R.string.plant_form_actions))
            waitFor(menu)
            app.onNode(menu).performClick()
            fun tap(res: Int) {
                val m = hasText(application.getString(res)) and hasClickAction()
                waitFor(m)
                app.onNode(m).performScrollTo().performClick()
            }
            tap(R.string.story_share_and_print)
            tap(R.string.publish_share)
            val label = "0 dage hos mig"
            waitFor(hasContentDescription(label, substring = true))
            // Use the editable name as a ruler: the name and figure have the same type size in this renderer.
            val name = hasText("Prøveplante") and hasSetTextAction()
            app.onNode(name).performScrollTo().performTextReplacement(label)
            restart.now()
            waitFor(hasText(label) and hasSetTextAction())
            val root = File(application.cacheDir, "year-cards")
            fun made() = root.walkTopDown().filter { it.name == "stikling-1-card.jpg" }.toSet()
            val old = made()
            tap(R.string.share_card_make)
            waitFor(hasText(application.getString(R.string.numbers_year_save)) and hasClickAction())
            val bitmap = checkNotNull(BitmapFactory.decodeFile((made() - old).single().path))
            try {
                val widths = inkLineWidths(bitmap)
                assertTrue("Expected a title and figure before the footer: $widths", widths.size >= 2)
                assertTrue("Extra space in the exported figure: $widths", kotlin.math.abs(widths[0] - widths[1]) <= 2)
            } finally { bitmap.recycle() }
        } finally { runBlocking { application.records.close() } }
    }

    /** Bounding width of each nonblank band of ink. Threshold leaves JPEG ringing out. */
    private fun inkLineWidths(bitmap: Bitmap): List<Int> = buildList {
        val row = IntArray(bitmap.width)
        var left = row.size
        var right = -1
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            val from = row.indexOfFirst { Color.green(it) < 150 }
            if (from >= 0) {
                left = minOf(left, from)
                right = maxOf(right, row.indexOfLast { Color.green(it) < 150 })
            } else if (right >= 0) {
                add(right - left + 1)
                left = row.size
                right = -1
            }
        }
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aRestoredSeedKeepsItsHistoryOnTheDanishCard() {
        val application = app.activity.application as StiklingApplication
        app.waitUntil(10_000) { application.sync.state.value.active != null }
        val active = checkNotNull(application.sync.state.value.active)
        val id = "55000000-0000-4000-8000-000000000057"
        runBlocking {
            application.records.open().saveLocal(listOf(RawRecord.read(active.space, "propagations",
                """{"id":"$id","nickname":"Basilikum","type":3,"stage":"failed","startedOn":"2026-03-01",
                    "firstGerminatedOn":"2026-03-06","finishedOn":"2026-04-04"}""")))
        }
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { ShareSheet(active, id, true) {} } }
        }
        val sentence = "Frø, spirede på 5 dage i vand. Den klarede den ikke."
        app.waitUntil(10_000) { app.onAllNodesWithText(sentence).fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText(sentence).performScrollTo().assertIsDisplayed()
        app.onNodeWithText("2:3").performScrollTo().performClick()
        app.onNodeWithText("Frø").assertExists()
        app.onNodeWithText("Vand").assertExists()
    }

    @Test fun pictureCanBeEditedWithoutPublishing() {
        val access = media
        val source = CardSource("Mint", null, CardWords("A gift", 3, "days"), emptyList(), null, 0)
        val export = CardExport()
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { Page { CardEditor(source, access, owner, export, rememberYearSaveController(access.ownerIdentity), null) } } }
        }
        app.onNodeWithText("A gift").performScrollTo().performTextReplacement("New words")
        app.onNodeWithText("2:3").performScrollTo().performClick()
        app.onNodeWithText("New words").assertExists()
        app.onNodeWithText("Make picture").performScrollTo().performClick()
        app.waitUntil("Picture ready", 10000) { app.onAllNodesWithText("Save").fetchSemanticsNodes().isNotEmpty() }
        val plan = source.plan(CardMode.Picture, "2:3", Speed.Normal, "Mint", "New words", emptyList())
        val file = checkNotNull(export.file(plan))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        assertEquals(1000, bounds.outWidth)
        assertEquals(1500, bounds.outHeight)
        assertEquals("image/jpeg", bounds.outMimeType)
        app.onNodeWithText("Save").assertIsEnabled()
        app.onNodeWithText("Share").assertIsEnabled()
        app.runOnIdle { export.clear() }
        assertFalse(file.exists())
        app.onNodeWithText("Time-lapse").assertDoesNotExist()
    }

    @Test fun aSavedMessageGoesWhenTheCardIsAnother() {
        val access = media
        val source = CardSource("Mint", null, CardWords("A gift", 3, "days"), emptyList(), null, 0)
        val export = CardExport()
        val message = mutableStateOf<Int?>(null)
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { Page {
                CardEditor(source, access, owner, export,
                    YearSaveController(false, message.value, {}, {}, { message.value = null }, { _, _, _ -> }), null)
            } } }
        }
        app.waitForIdle()
        app.runOnIdle { message.value = R.string.numbers_year_saved }
        val saved = app.activity.getString(R.string.numbers_year_saved)
        app.onNodeWithText(saved).assertExists()
        app.onNodeWithText("2:3").performScrollTo().performClick()
        app.onNodeWithText(saved).assertDoesNotExist()
    }

    @Test fun turningThePhoneIsNotAnotherCardButOpeningAgainIs() {
        val source = CardSource("Mint", null, CardWords("A gift", 3, "days"), emptyList(), null, 0)
        val plan = source.plan(CardMode.Picture, "1:1", Speed.Normal, "Mint", "A gift", emptyList())
        val export = CardExport()
        assertTrue(export.isNew(plan))
        assertFalse(export.isNew(plan))
        assertTrue(export.isNew(plan.copy(speed = Speed.Fast)))
        export.leave()
        assertTrue(export.isNew(plan.copy(speed = Speed.Fast)))
    }

    @Test fun aPhotoThatComesWhileThePageIsOpenIsUsed() {
        val access = media
        val before = CardSource("Mint", null, CardWords("A gift", 3, "days"), emptyList(), null, 0)
        val source = mutableStateOf(before)
        val export = CardExport()
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { Page {
                CardEditor(source.value, access, owner, export, rememberYearSaveController(access.ownerIdentity), null)
            } } }
        }
        app.waitForIdle()
        app.runOnIdle {
            source.value = before.copy(photos = listOf(CardPhoto(YearPhoto("one"), "1 May 2026")), cover = "one")
        }
        // The card above grows when it is drawn, so a tap on a place on the screen can miss
        val noPhoto = hasText("No photo")
        app.waitUntilExactlyOneExists(noPhoto and isNotSelected() and isEnabled(), 10_000)
        app.onNode(noPhoto).performSemanticsAction(SemanticsActions.OnClick)
        app.waitUntilExactlyOneExists(noPhoto and isSelected(), 10_000)
        app.onNode(noPhoto).performSemanticsAction(SemanticsActions.OnClick)
        app.waitUntilExactlyOneExists(noPhoto and isNotSelected(), 10_000)
    }

    @Test fun aPhotoThatComesAfterTheCardIsMadeDoesNotChangeIt() {
        val access = media
        val before = CardSource("Mint", null, CardWords("A gift", 3, "days"), emptyList(), null, 0)
        val source = mutableStateOf(before)
        val export = CardExport()
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { Page {
                CardEditor(source.value, access, owner, export, rememberYearSaveController(access.ownerIdentity), null)
            } } }
        }
        app.onNodeWithText("Make picture").performScrollTo().performClick()
        app.waitUntil("Picture ready", 10000) { app.onAllNodesWithText("Save").fetchSemanticsNodes().isNotEmpty() }
        app.runOnIdle {
            source.value = before.copy(photos = listOf(CardPhoto(YearPhoto("one"), "1 May 2026")), cover = "one")
        }
        app.onNodeWithText("No photo").assertIsSelected()
        app.onNodeWithText("Save").assertExists()
    }

    @Test fun cancellingAnIncompleteFileRemovesItsFolder(): Unit = runBlocking {
        var folder: File? = null
        try {
            YearFiles(media).export("stikling.mp4") {
                folder = it.parentFile
                it.writeText("partial")
                throw CancellationException()
            }
            fail()
        } catch (_: CancellationException) {
            assertFalse(checkNotNull(folder).exists())
        }
    }
}
