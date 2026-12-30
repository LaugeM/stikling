package app.stikling.problems

import android.net.Uri
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.Look
import app.stikling.applyFormats
import app.stikling.core.plants.PlantPicture
import app.stikling.core.settings.DateStyle
import app.stikling.plants.DiaryText
import app.stikling.today.TodayRecords.put
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.plants.DiaryText
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import app.stikling.photos.PhotoTarget
import app.stikling.photos.TestPhotos
import app.stikling.plantform.FormPlace
import app.stikling.plantform.LocalFormPlace
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.UnsavedFormsDialog
import app.stikling.plantform.rememberUnsavedForms
import app.stikling.problems.ProblemRecords.collection
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val OPENING = "00000000-0000-4000-8000-000000000950"

/** Photos on the forms of a problem, with the app's own store and photo parts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProblemPhotosTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, OPENING, draft = true)
    private val address = Uri.parse("content://gallery.test/leaf")
    private var closed = false

    @Before
    fun seed() = runBlocking { app.records.open().collection() }

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun show(page: String, revision: Long = 0) = ui.activityRule.scenario.onActivity {
        it.setContent {
            StiklingTheme {
                val forms = rememberUnsavedForms()
                UnsavedFormsDialog(forms)
                CompositionLocalProvider(LocalUnsavedForms provides forms, LocalFormPlace provides FormPlace.Problems) {
                    ProblemsRoute(page, ActiveRecords(), CollectionView(revision = revision)) { closed = true }
                }
            }
        }
    }

    private fun await(what: SemanticsMatcher) = ui.waitUntil("Shows ${what.description}", 20_000) {
        shadowOf(Looper.getMainLooper()).idle()
        ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()
    }

    private fun addPhoto(button: String = "Save") {
        await(hasText(button) and hasClickAction())
        shadowOf(app.contentResolver).registerInputStreamSupplier(address) { ByteArrayInputStream(TestPhotos.jpeg()) }
        app.photos.add(listOf(address), target)
        await(hasContentDescription("Photo to add"))
        ui.waitForIdle()
    }

    private fun all(kind: String) = runBlocking { app.records.open().list(MainSpaces.collection, kind) }.map { it.data }

    private fun save(label: String = "Save") {
        val button = hasText(label) and hasClickAction() and isEnabled()
        await(button)
        ui.onNode(button).performScrollTo().performClick()
    }

    private fun awaitClosed() = ui.waitUntil(20_000) {
        shadowOf(Looper.getMainLooper()).idle()
        closed
    }

    @Test
    fun problemAndCasePicturesKeepTheirDatesAndCaseCaptions() = runBlocking {
        val first = "00000000-0000-4000-8000-000000000abc"
        val second = "00000000-0000-4000-8000-000000000def"
        app.records.open().put("photos",
            """{"id":"$first","TakenAt":"2026-04-15T12:00:00Z"}""",
            """{"id":"$second","takenAt":"2026-05-01T01:00:00+02:00"}""",
        )
        val photos = ProblemPhotos(app, CollectionView())
        val line = photos.dated(listOf(PlantPicture(first.uppercase(), null, null))).single()
        assertEquals(Instant.parse("2026-04-15T12:00:00Z"), line.takenAt)
        val case = photos.dated(listOf(PlantPicture(second, null, "Fern"), PlantPicture(first, null, "Fig")))
        assertEquals(PlantPicture(second, Instant.parse("2026-04-30T23:00:00Z"), "Fern"), case.first())
        assertEquals(line.takenAt, case.last().takenAt)
        try {
            Look(dates = DateStyle.YearFirst).applyFormats()
            val day = line.takenAt!!.toLocalDateTime(TimeZone.currentSystemDefault()).date
            assertEquals(day.toString(), DiaryText(app.resources, "en").fullDate(day))
        } finally {
            app.look.state.value.applyFormats()
        }
    }

    @Test
    fun aPhotoAloneIsAnUpdate() {
        show("update:${ProblemRecords.yellow}:$OPENING")
        addPhoto()

        save()

        awaitClosed()
        val photo = all("photos").single()
        assertEquals(ProblemRecords.fern, photo["subjectId"]!!.jsonPrimitive.content)
        val line = all("timeline").single { it["id"] == all("problemUpdates").single()["timelineEntryId"] }
        assertEquals(listOf(photo["id"]), line["photoIds"]!!.jsonArray.toList())
        assertTrue(app.photos.state.value.waiting.orEmpty().isEmpty())
    }

    @Test
    fun aPhotoOnANewProblemIsOnItsFirstLine() {
        show("report:${ProblemRecords.fig}:$OPENING")
        addPhoto()
        ui.onNodeWithText("Spots on leaves").performScrollTo().performClick()

        save()

        await(hasText("What happened"))
        await(hasContentDescription("Fig", substring = true))
        val photo = all("photos").single()
        assertEquals(ProblemRecords.fig, photo["subjectId"]!!.jsonPrimitive.content)
    }

    @Test
    fun aPhotoOnATreatmentGoesOnThePlantAndShowsOnTheCase() {
        show("treat:${ProblemRecords.thrips}:$OPENING")
        addPhoto("Log treatment")
        ui.onNodeWithContentDescription("Photos of: Fern").assertExists()

        save("Log treatment")

        awaitClosed()
        val photo = all("photos").single()
        assertEquals(ProblemRecords.fern, photo["subjectId"]!!.jsonPrimitive.content)
        val line = all("timeline").single()
        assertEquals(all("pestTreatments").single()["id"], line["pestTreatmentId"])
        assertEquals(listOf(photo["id"]), line["photoIds"]!!.jsonArray.toList())

        show("case:${ProblemRecords.thrips}")
        // Under Photos and on the row of the treatment. The chip that says it was seen on the plant names it too.
        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodes(hasContentDescription("Fern", substring = true) and hasClickAction() and !hasText("Seen here")).fetchSemanticsNodes().size == 2
        }
    }

    @Test
    fun aSavedCasePhotoKeepsItsOwnDateAndCaptionWhenOpenedFromItsThumbnail() {
        show("treat:${ProblemRecords.thrips}:$OPENING")
        addPhoto("Log treatment")
        save("Log treatment")
        awaitClosed()
        runBlocking {
            val store = app.records.open()
            val photo = store.list(MainSpaces.collection, "photos").single()
            store.saveLocal(listOf(RawRecord.read(photo.key.space, photo.key.kind, JsonObject(photo.data + mapOf(
                "takenAt" to JsonPrimitive("2026-03-16T12:00:00Z"), "description" to JsonPrimitive("Pale underside"),
            )).toString())))
        }
        // The direct fixture write bypasses the app's normal collection revision notification.
        // Reopening the case with its changed revision makes the retained model reload the actual photo.
        assertEquals(JsonPrimitive("Pale underside"), all("photos").single()["description"])
        show("case:${ProblemRecords.thrips}", revision = 1)
        val caption = "Fern · Pale underside"
        val thumbnail = hasContentDescription(caption) and hasClickAction()
        await(thumbnail)
        ui.onAllNodes(thumbnail).onFirst().performScrollTo().performClick()
        await(hasText(caption, substring = true))
        // The date depends on the device's year; the view and the test both use its rules.
        val today = LocalDate.parse(java.time.LocalDate.now().toString())
        val day = DiaryText(app.resources, "en").date(LocalDate(2026, 3, 16), today)
        ui.onNodeWithText("$day · $caption").assertExists()
    }

    @Test
    fun aPhotoOnANewCaseMarksThePlantThatWasPicked() {
        show("new::$OPENING")
        await(hasText("One room"))
        ui.onNodeWithText("All plants").performScrollTo().performClick()
        addPhoto("Open case")
        ui.onNodeWithContentDescription("Photos of: Fern").performScrollTo().performClick()
        ui.onNode(hasText("Fig") and isSelectable()).performClick()
        ui.onNodeWithText("Saving marks it as seen here.").assertExists()

        save("Open case")

        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            all("pestCases").size == 3
        }
        val case = all("pestCases").single { it["pest"]!!.jsonPrimitive.content == "SpiderMites" && it["status"]!!.jsonPrimitive.content == "Active" }
        assertEquals(listOf(ProblemRecords.fig), case["foundOnPlantIds"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(ProblemRecords.fig, all("photos").single()["subjectId"]!!.jsonPrimitive.content)
        assertEquals(listOf(all("photos").single()["id"]), all("timeline").single()["photoIds"]!!.jsonArray.toList())
        // The photo leaves the form after the case is saved
        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.photos.state.value.waiting.orEmpty().isEmpty()
        }
    }

    @Test
    fun aRestoredTreatmentWithAWaitingPhotoNeedsAPlantOrExplicitRemoval() {
        shadowOf(app.contentResolver).registerInputStreamSupplier(address) { ByteArrayInputStream(TestPhotos.jpeg()) }
        runBlocking {
            app.photos.add(listOf(address), target)?.join()
            val store = app.records.open()
            val left = store.list(MainSpaces.collection, "plants").map {
                RawRecord.read(it.key.space, it.key.kind, JsonObject(it.data + ("status" to JsonPrimitive("Sold"))).toString())
            }
            store.saveLocal(left)
        }
        show("treat:${ProblemRecords.thrips}:$OPENING")
        await(hasContentDescription("Photo to add"))
        ui.onNode(hasText("Log treatment") and hasClickAction()).assertIsNotEnabled()
        assertTrue(all("pestTreatments").isEmpty())
        assertEquals(1, app.photos.state.value.waiting.orEmpty().size)
    }

    @Test
    fun leavingAFormAsksAboutItsPhotoAndThenDropsIt() {
        show("update:${ProblemRecords.yellow}:$OPENING")
        addPhoto()

        ui.onNode(hasText("Cancel") and hasClickAction()).performScrollTo().performClick()
        ui.onNodeWithText("The photos you added here are removed too.", substring = true).assertExists()
        ui.onNodeWithText("Leave").performClick()

        awaitClosed()
        ui.waitUntil(20_000) { app.photos.state.value.waiting.orEmpty().isEmpty() }
        assertEquals(0, all("photos").size)
        assertEquals(0, all("problemUpdates").size)
    }
}
