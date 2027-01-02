package app.stikling.readings

import org.junit.Assert.assertThrows
import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.SyncStatus
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.photos.PhotoTarget
import app.stikling.photos.TestPhotos
import app.stikling.reachItem
import app.stikling.rooms.RoomsScreen
import app.stikling.testStatus
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The shelf photos on a room's page: a strip of the first six, All photos, tapping one, and adding one there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomPhotoStripTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val restart by lazy { Restart(ui) }
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private fun id(n: Int) = "a3000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun row(kind: String, n: Int, fields: String) = RawRecord.read(space, kind, "{\"id\":\"" + id(n) + "\"," + fields + "}")
    private fun store(vararg rows: RawRecord) = runBlocking { app.records.open().saveLocal(rows.toList()) }
    private fun photos() = runBlocking { app.records.open().list(space, "photos") }

    private fun photo(n: Int, takenAt: String) =
        row("photos", n, "\"subjectType\":\"Place\",\"subjectId\":\"" + id(1) + "\",\"takenAt\":\"" + takenAt + "\"")

    @Before fun seed() {
        app.testStatus().value = SyncStatus(active = ActiveRecords(), localLoaded = true)
        // The screens read the collection the app keeps open, and the records here are in the main one
        app.collectionView.value = CollectionView(space)
        store(row("places", 1, "\"name\":\"Green room\""), photo(3, "2026-03-01T10:00:00Z"), photo(4, "2026-03-02T10:00:00Z"))
    }

    @After fun close() = runBlocking { app.records.close() }

    private fun shown(text: String) {
        ui.waitUntil("Shows $text", 20_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    /** The room page reads the view the app keeps, as the tabs do, so it follows the revision a local write raises. */
    private fun openRoom(opened: MutableList<String> = mutableListOf()) {
        restart.show {
            val view by app.collectionView.collectAsState()
            RoomsScreen(view, onBack = {}, openPage = { opened += it })
        }
        val roomMenu = hasContentDescription("More about Green room")
        ui.waitUntil("Shows the automatically opened room",20_000) { ui.onAllNodes(roomMenu).fetchSemanticsNodes().size == 1 }
        ui.reachItem("photos",20_000)
        shown("Add a photo")
    }

    /** Raises the revision the same way the app does after a local write. */
    private fun raiseRevision() {
        ui.runOnIdle { app.collectionView.value = app.collectionView.value.let { it.copy(revision = it.revision + 1) } }
    }

    private fun tiles() = ui.onAllNodes(hasContentDescription("Shelf photo from", substring = true))

    private fun waitForTiles(count: Int) {
        ui.waitUntil("Shows $count shelf photos", 20_000) { tiles().fetchSemanticsNodes().size == count }
    }

    @Test fun theRoomShowsItsPhotosAsAStripAndTappingOneOpensIt() {
        val opened = mutableListOf<String>()
        openRoom(opened)
        waitForTiles(2)
        // A room with six photos or fewer has no All photos link
        ui.onAllNodesWithText("All photos").assertCountEquals(0)
        val newest = ui.onNode(hasContentDescription("Shelf photo from 2 Mar 2026"))
        newest.assertHeightIsAtLeast(48.dp)
        newest.performClick()
        assertEquals(listOf("shelfphoto:${id(4)}?from-room=${id(1)}"), opened)
    }

    @Test fun moreThanSixPhotosAddsAllPhotosWhichOpensTheRoomsPhotos() {
        val opened = mutableListOf<String>()
        // Six photos still fit the strip; a seventh brings All photos
        store(*(5..8).map { n -> photo(n, "2026-03-0${n - 2}T10:00:00Z") }.toTypedArray())
        openRoom(opened)
        ui.waitUntil("Shows the strip", 20_000) { tiles().fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText("All photos").assertCountEquals(0)

        store(photo(9, "2026-03-09T10:00:00Z"))
        raiseRevision()
        ui.waitUntil("Shows All photos", 20_000) {
            ui.onAllNodesWithText("All photos").fetchSemanticsNodes().isNotEmpty()
        }
        // The strip ends with the sixth newest, and the oldest is only under All photos
        val strip = ui.onNode(hasScrollToIndexAction() and hasAnyChild(hasContentDescription("Shelf photo from", substring = true)))
        strip.performScrollToNode(hasContentDescription("Shelf photo from 2 Mar 2026"))
        assertThrows(AssertionError::class.java) { strip.performScrollToNode(hasContentDescription("Shelf photo from 1 Mar 2026")) }
        ui.onNode(hasText("All photos") and hasClickAction()).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf("shelf:${id(1)}"), opened)
    }

    @Test fun aPhotoChosenOnTheRoomPageIsStoredOnTheRoomAndShowsInTheStrip() {
        openRoom()
        waitForTiles(2)
        val uri = Uri.parse("content://gallery.test/room")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(TestPhotos.jpeg()) }
        ui.onNode(hasText("Add a photo") and hasClickAction()).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        ui.onNodeWithText("Choose from gallery").performClick()
        ui.activityRule.scenario.onActivity {
            val picker = shadowOf(it).nextStartedActivityForResult
            shadowOf(it).receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(uri))
        }
        ui.waitUntil("The photo is stored on the room", 20_000) { photos().size == 3 }
        val added = photos().single { it.key.id != id(3) && it.key.id != id(4) }
        assertEquals(JsonPrimitive(id(1)), added.data["subjectId"])
        assertEquals(JsonPrimitive("Place"), added.data["subjectType"])
        // The strip shows it because storing the photo raised the revision the room page reads
        waitForTiles(3)
    }

    @Test fun aPhotoThatFailsSaysWhatWentWrongAndWritesNothing() {
        openRoom()
        waitForTiles(2)
        ui.runOnIdle { app.photos.noApp(PhotoTarget(space, SubjectType.Place, id(1))) }
        shown("There is no app on the phone that can do that.")
        assertEquals(2, photos().size)
    }
}
