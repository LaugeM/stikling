package app.stikling.plants

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantsScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun await(text: String) {
        ui.waitUntil("Shows $text", 10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun seed(space: RecordSpace, name: String) = runBlocking {
        app.records.open().saveLocal(listOf(
            record("places", """{"id":"${id(5)}","name":"Kitchen"}""", space),
            record("plants", """{"id":"${id(1)}","nickname":"$name","notes":"By the window","placeId":"${id(5)}"}""", space),
            record("plants", """{"id":"${id(2)}","nickname":"Mint"}""", space),
            record("careLogs", """{"id":"${id(3)}","plantId":"${id(1)}","kind":"Watered","occurredOn":"2026-03-01"}""", space),
            record("photos", """{"id":"${id(4)}","subjectId":"${id(1)}","description":"New leaf"}""", space),
        ))
    }

    @Test
    fun aWebViewOpensTheFilteredTableAndCanBeUndoneAfterDeletion() {
        seed(MainSpaces.collection, "Aloe")
        runBlocking {
            app.records.open().saveLocal(listOf(record("savedViews",
                """{"id":"${id(20)}","name":"My shelf","filters":"room=${id(5)}","layout":"Table","columns":"Name,Room","future":42}""",
                MainSpaces.collection)))
        }
        ui.onNodeWithText("Plants").performClick()
        await("My shelf")
        ui.onNodeWithText("My shelf").performClick()
        await("Columns")
        ui.onNodeWithContentDescription("Name: Mint").assertDoesNotExist()
        ui.onNodeWithContentDescription("Name: Aloe").assertExists()
        ui.onNodeWithText("Views").performClick()
        await("Delete My shelf")
        ui.onNodeWithText("Delete My shelf").performClick()
        await("Undo")
        ui.onNodeWithText("Undo").performClick()
        await("Delete My shelf")
        runBlocking {
            val restored = app.records.open().list(MainSpaces.collection, "savedViews").single()
            assertEquals("42", restored.data["future"].toString())
            assertEquals("null", restored.data["deletedAt"].toString())
        }
    }

    @Test
    fun floweringIsReadableOnTheListGridAndStatusColumn() {
        val space = MainSpaces.collection
        seed(space, "Aloe")
        val today = java.time.LocalDate.now().toString()
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("floweringMarks", """{"id":"${id(19)}","plantId":"${id(1)}","stage":"InFlower","on":"$today"}""", space),
                record("savedViews", """{"id":"${id(20)}","name":"Plant table","layout":"Table","columns":"Name,Status"}""", space),
            ))
        }
        ui.onNodeWithText("Plants").performClick()
        await("In flower")
        ui.onNodeWithText("Grid view").performClick()
        await("In flower")
        ui.onNodeWithText("Plant table").performClick()
        ui.waitUntil("Shows the status badge in the table", 10_000) {
            ui.onAllNodesWithContentDescription("In flower", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun aSyncAfterPickingTheHostDoesNotSilentlySellItsChangedPotMate() {
        val space = MainSpaces.collection
        fun mate(name: String) = record("plants", """{"id":"${id(2)}","nickname":"$name","pottedWithPlantId":"${id(1)}"}""", space)
        runBlocking { app.records.open().saveLocal(listOf(
            record("plants", """{"id":"${id(1)}","nickname":"Aloe"}""", space), mate("Mint"))) }
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNodeWithText("Select").performClick()
        ui.onNodeWithText("Select all shown").performClick()
        await("Actions for selected plants (1)")
        runBlocking { app.records.open().saveLocal(listOf(mate("Mint from the other device"),
            record("plants", """{"id":"${id(3)}","nickname":"New arrival"}""", space))) }
        app.collectionView.value = CollectionView(space, app.collectionView.value.revision + 1)
        await("New arrival") // The pull has redrawn the list before the status sheet opens.
        ui.onNodeWithText("Actions for selected plants (1)").performClick()
        await("Change status")
        ui.onNodeWithText("Change status").performClick()
        ui.onNodeWithText("Sold").performClick()
        ui.onNodeWithText("Save").performClick()
        await("Apply change")
        runBlocking { assertEquals(0, app.records.open().list(space, "timeline").size) }
        ui.onNodeWithText("Apply change").performClick()
        ui.waitUntil("Both plants left and the other device's edit survived", 10_000) {
            runBlocking {
                val rows = app.records.open().list(space, "plants")
                rows.count { "\"Sold\"" in it.json } == 2 && rows.any { it.key.id == id(2) && "Mint from the other device" in it.json }
            }
        }
    }

    @Test
    fun aLocalVideoKeepsItsCaptionAndPauseWhenThePhoneTurns() {
        val space = MainSpaces.collection
        seed(space, "Aloe")
        val bytes = ByteArrayOutputStream().apply {
            Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        runBlocking {
            app.records.open().saveLocal((6..7).map { n ->
                record("photos", """{"id":"${id(n)}","subjectId":"${id(1)}","takenAt":"2026-03-0${n}T12:00:00Z"}""", space)
            })
            for (n in listOf(4, 6, 7)) app.media.putFetchedPhoto(space, id(n), PhotoSize.Thumbnail, bytes)
        }
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNodeWithText("Aloe").performClick()
        await("About this plant")
        ui.onNodeWithContentDescription("More about this plant").performClick()
        await("Share and print")
        ui.onNodeWithText("Share and print").performScrollTo().performClick()
        await("Share")
        ui.onNodeWithText("Share").performScrollTo().performClick()
        await("Time-lapse")
        ui.onNodeWithText("Share a link").assertExists()
        ui.onNodeWithText("Time-lapse").performScrollTo().performClick()
        if (ui.onAllNodesWithText("Pause preview").fetchSemanticsNodes().isNotEmpty()) {
            ui.onNodeWithText("Pause preview").performScrollTo().performClick()
        }
        ui.onNodeWithText("Caption").performScrollTo().performTextReplacement("New leaves")
        ui.onNodeWithText("Play preview").assertExists()
        ui.activityRule.scenario.recreate()
        await("Play preview")
        ui.onNodeWithText("New leaves").assertExists()
        ui.onNodeWithText("9:16").assertIsSelected()
    }

    @Test
    fun sharingShowsOnlyTheFilteredNamesAndNoPrivateNotes() {
        seed(MainSpaces.collection, "Aloe")
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNode(hasSetTextAction()).performTextInput("Alo")
        ui.onNodeWithText("Share as text").performClick()
        await("What will be shared")
        ui.onNodeWithText("Aloe\n\nKept in Stikling, stikling.app").assertExists()
        ui.onNodeWithText("By the window", substring = true).assertDoesNotExist()
    }

    @Test
    fun wateringFromACardOnlyLogsThatPlant() {
        seed(MainSpaces.collection, "Aloe")
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNodeWithContentDescription("Log care or a note for Mint").performClick()
        await("Water")
        ui.onNodeWithText("Water").performClick()
        await("Log it")
        ui.onNodeWithText("Log it").performClick()
        ui.waitUntil("Added one watering for Mint", 10_000) {
            runBlocking {
                val logs = app.records.open().list(MainSpaces.collection, "careLogs")
                logs.size == 2 && logs.any { id(2) in it.json && "Watered" in it.json }
            }
        }
    }

    @Test
    fun aColdNightOffersOnlyPlantsAboveTheThreshold() {
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("plants", """{"id":"${id(1)}","nickname":"Aloe","lowestTemperature":10}""", MainSpaces.collection),
                record("plants", """{"id":"${id(2)}","nickname":"Mint","lowestTemperature":5}""", MainSpaces.collection),
            ))
        }
        ui.onNodeWithText("Plants").performClick()
        await("Cold night")
        ui.onNodeWithText("Cold night").performClick()
        await("Aloe, minimum 10°C")
        ui.onNodeWithText("Mint, minimum 5°C").assertDoesNotExist()
        ui.onNodeWithContentDescription("Aloe, minimum 10°C").performClick()
        ui.onNodeWithText("Move selected plants (1)").performClick()
        await("New room or room / spot")
    }

    @Test
    fun aRemovedPlantDoesNotSilentlyTurnTwoSelectionsIntoOne() {
        val space = MainSpaces.collection
        seed(space, "Aloe")
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNodeWithText("Select").performClick()
        ui.onNodeWithText("Select all shown").performClick()
        await("Actions for selected plants (2)")
        runBlocking { app.records.open().saveLocal(listOf(
            record("plants", """{"id":"${id(2)}","deletedAt":"2026-03-04T12:30:00Z"}""", space))) }
        app.collectionView.value = CollectionView(space, app.collectionView.value.revision + 1)
        await("One of the selected plants is no longer available. Select the plants again. Nothing was saved.")
        ui.onNodeWithText("Actions for selected plants (1)").assertDoesNotExist()
        runBlocking { assertEquals(0, app.records.open().list(space, "timeline").size) }
    }

    @Test
    fun aColdNightPickThatStopsMatchingDoesNotMoveOnlyTheOtherPlant() {
        val space = MainSpaces.collection
        fun mint(degrees: Int) = record("plants", """{"id":"${id(2)}","nickname":"Mint","lowestTemperature":$degrees}""", space)
        runBlocking { app.records.open().saveLocal(listOf(
            record("plants", """{"id":"${id(1)}","nickname":"Aloe","lowestTemperature":10}""", space), mint(9))) }
        ui.onNodeWithText("Plants").performClick()
        await("Cold night")
        ui.onNodeWithText("Cold night").performClick()
        await("Aloe, minimum 10°C")
        ui.onNodeWithContentDescription("Aloe, minimum 10°C").performClick()
        ui.onNodeWithContentDescription("Mint, minimum 9°C").performClick()
        await("Move selected plants (2)")
        runBlocking { app.records.open().saveLocal(listOf(mint(4))) }
        app.collectionView.value = CollectionView(space, app.collectionView.value.revision + 1)
        await("One of the selected plants is no longer available. Select the plants again. Nothing was saved.")
        ui.onNodeWithText("Move selected plants (1)").assertDoesNotExist()
    }

    @Test
    fun aNoteForTheSelectionReachesBothPlants() {
        seed(MainSpaces.collection, "Aloe")
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNodeWithText("Select").performClick()
        ui.onNodeWithText("Select all shown").performClick()
        ui.onNodeWithText("Actions for selected plants (2)").performClick()
        await("Add a note")
        ui.onNodeWithText("Add a note").performClick()
        await("Save")
        ui.onAllNodes(hasSetTextAction()).onLast().performTextInput("Fresh leaves")
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil("Both notes are saved", 10_000) {
            runBlocking { app.records.open().list(MainSpaces.collection, "timeline").count { "Fresh leaves" in it.json } == 2 }
        }
    }

    @Test
    fun labelsIncludeBothPicksAndBackKeepsTheSelection() {
        seed(MainSpaces.collection, "Aloe")
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNodeWithText("Select").performClick()
        ui.onNodeWithText("Select all shown").performClick()
        ui.onNodeWithText("Labels").performClick()
        await("How to print")
        ui.onNodeWithText("Leave out Aloe").assertExists()
        ui.onNodeWithText("Leave out Mint").assertExists()
        ui.onNodeWithText("Back").performClick()
        await("2 selected")
    }

    @Test
    fun aSinglePlantLabelReturnsToItsProfile() {
        seed(MainSpaces.collection, "Aloe")
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNodeWithText("Aloe").performClick()
        await("About this plant")
        ui.onNodeWithContentDescription("More about this plant").performClick()
        await("Print a label")
        ui.onNodeWithText("Print a label").performScrollTo().performClick()
        await("Leave out Aloe")
        ui.onNodeWithText("Leave out Mint").assertDoesNotExist()
        ui.onNodeWithText("Back").performClick()
        await("About this plant")
    }

    @Test
    fun profileAndTabNavigationKeepSearchAndGrid() {
        seed(MainSpaces.collection, "Aloe")
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNodeWithText("Grid view").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Alo")
        ui.onNodeWithText("Mint").assertDoesNotExist()
        ui.onNodeWithText("Aloe").performClick()
        await("About this plant")
        ui.onNodeWithContentDescription("Photo unavailable on this device").assertExists()
        ui.onNodeWithText("About this plant").performScrollTo().performClick()
        ui.onNodeWithText("By the window").assertExists()
        // The care entry in the diary, not the button that logs one
        val entry = hasText("Watered") and !hasClickAction()
        // The photo at the top can be scrolled as well, so the page itself is the first of the two
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(entry)
        ui.onNode(entry).assertIsDisplayed()
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToIndex(0)
        ui.onNodeWithContentDescription("Back to plants").performClick()
        ui.onNodeWithText("Today").performClick()
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNodeWithText("List view").assertExists()
        ui.onNodeWithText("Mint").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("missing")
        ui.onNodeWithText("No plants match.").assertExists()
        ui.onNodeWithText("Clear filters").performClick()
        ui.onNodeWithText("Mint").assertExists()
    }

    @Test
    fun theListSaysWhichFiltersAreOnAndLeavesOutEmptyPhotos() {
        seed(MainSpaces.collection, "Aloe")
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNodeWithText("In collection").assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        ui.onNodeWithText("Gone").assertIsNotSelected()
        // Mint has no photo, and its row has nothing to say about that
        ui.onAllNodesWithContentDescription("No photo yet").assertCountEquals(0)
        ui.onNodeWithText("2 plants").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
        ui.onNodeWithText("Filters").assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)).performClick()
        ui.onNodeWithText("Filters").assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))
        ui.onNodeWithText("All rooms").performClick()
        ui.onNode(hasText("All rooms") and hasAnyAncestor(isPopup())).assertIsSelected()
        ui.onNode(hasText("Kitchen") and hasAnyAncestor(isPopup())).assertIsNotSelected()
    }

    @Test
    fun aPickedRoomLeadsToItsPageAndItsShelfPhotos() {
        seed(MainSpaces.collection, "Aloe")
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNodeWithText("Shelf photos").assertDoesNotExist()
        ui.onNodeWithText("Filters").performClick()
        ui.onNodeWithText("All rooms").performClick()
        ui.onNode(hasText("Kitchen") and hasAnyAncestor(isPopup())).performClick()
        ui.onNodeWithText("Shelf photos").performClick()
        await("Back to plants")
        ui.onNodeWithText("Back to plants").performClick()
        await("About Kitchen")
        ui.onNodeWithText("About Kitchen").performClick()
        await("About the room")
    }

    @Test
    fun roomFilterSurvivesSystemBack() {
        seed(MainSpaces.collection, "Aloe")
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        ui.onNodeWithText("Filters").performClick()
        ui.onNodeWithText("All rooms").performClick()
        ui.onNode(hasText("Kitchen") and hasAnyAncestor(isPopup())).performClick()
        ui.onNodeWithText("Mint").assertDoesNotExist()
        ui.onNodeWithText("Aloe").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Back to plants").fetchSemanticsNodes().isNotEmpty() }
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        await("Search plants")
        ui.onNodeWithText("Aloe").assertExists()
        ui.onNodeWithText("Mint").assertDoesNotExist()
    }

    @Test
    fun addPlantOpensTheFormAndReportsBackOnce() {
        var added = 0
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val view by app.collectionView.collectAsStateWithLifecycle()
                    PlantsScreen(app, view, addPlant = true, onAdded = { added++ })
                }
            }
        }
        ui.waitUntil(10_000) {
            ui.onAllNodesWithContentDescription("Back to plants").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, added)
    }

    @Test
    @Config(qualifiers = "da-rDK-w1024dp-h768dp-night")
    fun aRevisionLoadsPhotosAndASpaceChangeReplacesEvenMatchingIds() {
        // Exercise the tab with two test spaces without changing the app's sign-in.
        val application = app
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val view by application.collectionView.collectAsStateWithLifecycle()
                    rememberSaveableStateHolder().SaveableStateProvider(view.space.id) { PlantsScreen(application, view) }
                }
            }
        }
        await("Ingen planter endnu")
        seed(MainSpaces.collection, "Aloe")
        val bytes = ByteArrayOutputStream().apply {
            Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        runBlocking {
            app.media.putFetchedPhoto(MainSpaces.collection, id(4), PhotoSize.Thumbnail, bytes)
        }
        app.collectionView.value = CollectionView(revision = 1)
        await("Aloe")
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("New leaf").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Aloe").performClick()
        // The facts are open beside the diary on a wide screen
        await("Om planten")
        ui.onNodeWithContentDescription("Tilbage til planter").assertExists()
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText("By the window"))
        ui.onNodeWithText("By the window").assertIsDisplayed()
        val other = RecordSpace(RecordOwner.Collection, id(20))
        seed(other, "Basilikum")
        app.collectionView.value = CollectionView(other, 2)
        await("Basilikum")
        ui.onNodeWithText("Aloe").assertDoesNotExist()
        ui.onNodeWithText("By the window").assertDoesNotExist()
        ui.onAllNodesWithContentDescription("New leaf").assertCountEquals(0)
        ui.onNodeWithContentDescription("Fotoet mangler på denne enhed").assertExists()
    }

    @Test
    fun aRevisionRefreshesInPlaceAndLoadsNewlyFetchedPhotos() {
        val application = app
        seed(MainSpaces.collection, "Aloe")
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val view by application.collectionView.collectAsStateWithLifecycle()
                    PlantsScreen(application, view)
                }
            }
        }
        await("Aloe")
        // Before the thumbnail arrives on disk, the placeholder icon is shown.
        ui.onNodeWithContentDescription("Photo unavailable on this device").assertExists()

        // Add a second plant and a fetched thumbnail, then bump revision in the same space.
        val bytes = ByteArrayOutputStream().apply {
            Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        runBlocking {
            app.records.open().saveLocal(listOf(record("plants", """{"id":"${id(30)}","nickname":"Pothos"}""", MainSpaces.collection)))
            app.media.putFetchedPhoto(MainSpaces.collection, id(4), PhotoSize.Thumbnail, bytes)
        }
        app.collectionView.value = CollectionView(MainSpaces.collection, revision = 1)
        await("Pothos")
        ui.onNodeWithText("Aloe").assertExists()
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("New leaf").fetchSemanticsNodes().isNotEmpty() }
    }
}
