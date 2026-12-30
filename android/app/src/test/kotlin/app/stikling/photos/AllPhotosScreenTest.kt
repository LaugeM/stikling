package app.stikling.photos

import androidx.activity.compose.setContent
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.RecordsPage
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AllPhotosScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val active get() = runBlocking { app.sync.active() }
    private lateinit var previousZone: TimeZone

    @Before fun readDaysInUtc() {
        previousZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After fun closeStore() {
        TimeZone.setDefault(previousZone)
        runBlocking { app.records.close() }
    }

    // Reading semantics services the paused Robolectric main looper while a coroutine loads records.
    private fun pump() { ui.onAllNodes(isRoot()).fetchSemanticsNodes() }

    private fun waitFor(text: String) = ui.waitUntil(20_000) {
        pump(); ui.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForDescription(text: String) = ui.waitUntil(20_000) {
        pump(); ui.onAllNodesWithContentDescription(text, substring = false).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForPhoto(name: String) = ui.waitUntil(20_000) {
        pump(); ui.onAllNodesWithContentDescription("$name,", substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForNoPhoto(name: String) = ui.waitUntil(20_000) {
        pump(); ui.onAllNodesWithContentDescription("$name,", substring = true).fetchSemanticsNodes().isEmpty()
    }

    private fun seed(vararg records: RawRecord) = runBlocking {
        app.records.open().saveLocal(records.toList())
    }

    private fun show(view: MutableState<CollectionView>, openPhoto: (SubjectType, String, String) -> Unit = { _, _, _ -> }) {
        val owner = active
        ui.activityRule.scenario.onActivity { a -> a.setContent {
            StiklingTheme { RecordsPage(owner) { AllPhotosScreen(view.value, {}, openPhoto) } }
        } }
    }

    private fun show(openPhoto: (SubjectType, String, String) -> Unit = { _, _, _ -> }) =
        show(mutableStateOf(CollectionView(MainSpaces.collection, 0)), openPhoto)

    private fun room(number: Int, name: String) =
        record("places", """{"id":"${id(number)}","name":"$name"}""")

    private fun spot(number: Int, name: String, inRoom: Int) =
        record("places", """{"id":"${id(number)}","name":"$name","roomId":"${id(inRoom)}"}""")

    private fun plant(number: Int, name: String, place: Int? = null, tag: String? = null): RawRecord {
        val placeField = place?.let { ",\"placeId\":\"${id(it)}\"" } ?: ""
        val tagField = tag?.let { ",\"tags\":[\"$it\"]" } ?: ""
        return record("plants", """{"id":"${id(number)}","nickname":"$name"$placeField$tagField}""")
    }

    private fun cutting(number: Int, name: String, place: Int? = null): RawRecord {
        val placeField = place?.let { ",\"placeId\":\"${id(it)}\"" } ?: ""
        return record("propagations", """{"id":"${id(number)}","nickname":"$name"$placeField}""")
    }

    private fun photo(number: Int, subject: Int, takenAt: String, kind: String = "Plant") =
        record("photos", """{"id":"${id(number)}","subjectType":"$kind","subjectId":"${id(subject)}","takenAt":"$takenAt"}""")

    @Test fun photosAreGroupedByMonthAndATileOpensItsSubjectAtThatPhoto() {
        seed(
            room(5, "Kitchen"),
            plant(1, "Alice", place = 5),
            plant(2, "Mint", place = 5),
            photo(11, 1, takenAt = "2026-02-20T12:00:00+00:00"),
            photo(12, 2, takenAt = "2026-03-10T12:00:00+00:00"),
        )
        val opened = mutableListOf<Triple<SubjectType, String, String>>()
        show(openPhoto = { kind, subjectId, photoId -> opened += Triple(kind, subjectId, photoId) })
        waitFor("All photos")
        waitFor("March 2026")
        waitFor("February 2026")
        ui.onNodeWithContentDescription("Mint, 10 Mar 2026").performClick()
        ui.onNodeWithContentDescription("Alice, 20 Feb 2026").performClick()
        assertEquals(
            listOf(
                Triple(SubjectType.Plant, id(2), id(12)),
                Triple(SubjectType.Plant, id(1), id(11)),
            ),
            opened,
        )
    }

    @Test fun anOldTagListDoesNotHideThePictureFromTheGalleryOrItsTagFilter() {
        seed(record("plants", """{"id":"${id(1)}","nickname":"Fern","tags":[null,"indoors"]}"""),
            photo(11, 1, "2026-03-15T12:00:00Z"))
        val opened = mutableListOf<String>()
        show { _, owner, _ -> opened += owner }
        waitForPhoto("Fern")
        ui.onNodeWithContentDescription("Tag: All tags").performClick()
        ui.onNode(hasText("indoors") and hasAnyAncestor(isPopup())).performClick()
        waitForDescription("Tag: indoors")
        ui.onNodeWithContentDescription("Fern, 15 Mar 2026").performClick()
        assertEquals(listOf(id(1)), opened)
    }

    @Test fun aPickedPlantShowsOnlyItsOwnPhotos() {
        seed(
            room(5, "Kitchen"),
            plant(1, "Alice", place = 5),
            plant(2, "Mint", place = 5),
            photo(11, 1, takenAt = "2026-03-15T12:00:00+00:00"),
            photo(12, 2, takenAt = "2026-03-10T12:00:00+00:00"),
        )
        show()
        waitFor("All photos")
        waitForPhoto("Alice")
        waitForPhoto("Mint")
        ui.onNodeWithContentDescription("Plant: All plants").performClick()
        ui.onNode(hasText("Alice") and hasAnyAncestor(isPopup())).performClick()
        waitForNoPhoto("Mint")
        waitForPhoto("Alice")
        waitForDescription("Plant: Alice")
    }

    @Test fun aRoomIncludesItsSpotsAndATagLeavesCuttingsOut() {
        seed(
            room(5, "Kitchen"),
            spot(6, "Windowsill", inRoom = 5),
            plant(1, "Alice", place = 6, tag = "Window"),
            plant(2, "Mint", place = 5),
            plant(4, "Fern"),
            cutting(3, "Cutting", place = 5),
            photo(11, 1, takenAt = "2026-03-15T12:00:00+00:00"),
            photo(12, 2, takenAt = "2026-03-10T12:00:00+00:00"),
            photo(13, 4, takenAt = "2026-03-08T12:00:00+00:00"),
            photo(14, 3, takenAt = "2026-03-05T12:00:00+00:00", kind = "Propagation"),
        )
        show()
        waitFor("All photos")
        waitForPhoto("Fern")
        // The room has the photos of the plants in it and in its spots, but not of plants elsewhere
        ui.onNodeWithContentDescription("Room: All rooms").performClick()
        ui.onNode(hasText("Kitchen") and hasAnyAncestor(isPopup())).performClick()
        waitForNoPhoto("Fern")
        waitForPhoto("Alice")
        waitForPhoto("Mint")
        waitForPhoto("Cutting")
        // A tag is on plants only, so the cutting's photo is left out under one
        ui.onNodeWithContentDescription("Tag: All tags").performClick()
        ui.onNode(hasText("Window") and hasAnyAncestor(isPopup())).performClick()
        waitForNoPhoto("Cutting")
        waitForNoPhoto("Mint")
        waitForPhoto("Alice")
        waitForDescription("Tag: Window")
    }

    @Test fun anEmptyCollectionSaysWherePhotosShow() {
        show()
        waitFor("Photos you add to plants and cuttings show here.")
        ui.onNodeWithText("See your plants").assertExists()
    }

    @Test fun aPhotoThatArrivesWithASyncShowsWithoutLeavingThePage() {
        seed(
            room(5, "Kitchen"),
            plant(1, "Alice", place = 5),
            photo(11, 1, takenAt = "2026-03-15T12:00:00+00:00"),
        )
        val view = mutableStateOf(CollectionView(MainSpaces.collection, 0))
        show(view)
        waitFor("March 2026")
        seed(photo(12, 1, takenAt = "2026-04-02T12:00:00+00:00"))
        ui.runOnIdle { view.value = CollectionView(MainSpaces.collection, 1) }
        waitFor("April 2026")
        waitForDescription("Alice, 2 Apr 2026")
        waitForDescription("Alice, 15 Mar 2026")
    }

    @Test fun aPickedFilterSurvivesTurningThePhone() {
        seed(
            room(5, "Kitchen"),
            plant(1, "Alice", place = 5),
            plant(2, "Mint", place = 5),
            photo(11, 1, takenAt = "2026-03-15T12:00:00+00:00"),
            photo(12, 2, takenAt = "2026-03-10T12:00:00+00:00"),
        )
        ui.onNodeWithText("Plants").performClick()
        waitFor("Alice")
        ui.onNodeWithText("All photos").performScrollTo().performClick()
        waitFor("Back to plants")
        waitForDescription("Plant: All plants")
        ui.onNodeWithContentDescription("Plant: All plants").performClick()
        ui.onNode(hasText("Alice") and hasAnyAncestor(isPopup())).performClick()
        waitForNoPhoto("Mint")
        waitForDescription("Plant: Alice")
        ui.activityRule.scenario.recreate()
        waitFor("Back to plants")
        waitForDescription("Plant: Alice")
        ui.onAllNodesWithContentDescription("Mint,", substring = true).assertCountEquals(0)
    }

    @Test fun aLongHistoryShowsEarlierMonthsOnDemand() {
        val days = (0..12).map { back ->
            java.time.YearMonth.of(2026, 3).minusMonths(back.toLong()).atDay(15).toString()
        }
        seed(
            room(5, "Kitchen"),
            plant(1, "Alice", place = 5),
            *days.mapIndexed { index, day -> photo(100 + index, 1, takenAt = "${day}T12:00:00+00:00") }.toTypedArray(),
        )
        show()
        waitFor("March 2026")
        // Twelve months are shown at first; the thirteenth waits behind the button
        ui.onAllNodesWithText("March 2025").assertCountEquals(0)
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText("Show earlier"))
        ui.onNodeWithText("Show earlier").performScrollTo().performClick()
        ui.onAllNodesWithText("Show earlier").assertCountEquals(0)
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToIndex(0)
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText("March 2025"))
        ui.onNodeWithText("March 2025").assertExists()
    }
}
