package app.stikling.dictionary

import app.stikling.reachItem
import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.core.dictionary.NoteName
import app.stikling.core.names.NoteLevel
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.pots.PotHelperApplication
import app.stikling.pots.PotRoleTest
import app.stikling.pots.PotViewerApplication
import java.time.Duration
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val TIMES = """"createdAt":"2026-01-01T00:00:00.0000000+00:00","updatedAt":"2026-01-01T00:00:00.0000000+00:00","deletedAt":null"""

private fun recordId(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

private fun plant(n: Int, nickname: String, name: String, space: RecordSpace = MainSpaces.collection, more: String = "") =
    RawRecord.read(space, "plants", """{"id":"${recordId(n)}","nickname":"$nickname",$name,"status":"Active",$TIMES$more}""")

private const val MONSTERA = """"genus":"Monstera","species":"deliciosa""""

/** The pages with the names that come with the app, opened from More as a person does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DictionaryScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun pump() { ui.onAllNodes(isRoot()).fetchSemanticsNodes() }
    private fun waitFor(text: String, substring: Boolean = false) = ui.waitUntil(30_000) {
        pump()
        ui.onAllNodesWithText(text, substring).fetchSemanticsNodes().isNotEmpty()
    }
    private fun put(vararg rows: RawRecord) {
        runBlocking { app.records.open().saveLocal(rows.toList()) }
        app.collectionView.value = CollectionView(MainSpaces.collection, System.nanoTime())
    }
    private fun openMore(row: String, more: String = "More") {
        ui.onNodeWithText(more).performClick()
        waitFor(row)
        ui.onNodeWithText(row).performScrollTo().performClick()
    }
    /** Scrolls the page with [tag] to a row and taps it. */
    private fun tap(tag: String, text: String) {
        ui.waitUntil(30_000) { pump(); runCatching { ui.onNodeWithTag(tag).performScrollToNode(hasText(text)) }.isSuccess }
        ui.onNodeWithText(text).performClick()
    }
    /** Taps "Add a note". The button is there before the note is read, and does nothing until then. */
    private fun writeNote() {
        val button = hasText("Add a note") and isEnabled()
        ui.waitUntil(30_000) { pump(); runCatching { ui.onNodeWithTag("dictionary-name").performScrollToNode(button) }.isSuccess }
        ui.onNode(button).performClick()
    }
    private fun search(text: String) {
        ui.waitUntil(30_000) { pump(); ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextReplacement(text)
    }
    private fun notes() = runBlocking { app.records.open().list(MainSpaces.collection, "nameNotes") }

    @After fun close() = runBlocking { app.records.close() }

    @Test
    fun aNameIsFoundReadAndNotedAndTheNoteShowsOnThePlant() {
        put(plant(1, "Window one", MONSTERA))
        openMore("Plant dictionary")
        search("monstera deliciosa")
        tap("dictionary", "Monstera deliciosa")
        waitFor("Grows wild in")
        ui.onNodeWithText("Araceae").assertExists()
        waitFor("Yours")
        writeNote()
        waitFor("Save")
        ui.onNode(hasSetTextAction()).performTextReplacement("Mine like it tight")
        // Turning the phone keeps what was typed
        ui.activityRule.scenario.recreate()
        waitFor("Mine like it tight")
        ui.onNodeWithText("Save").performScrollTo().performClick()
        ui.waitUntil(20_000) { pump(); notes().isNotEmpty() && ui.onAllNodesWithText("Save").fetchSemanticsNodes().isEmpty() }
        assertEquals("monstera deliciosa", notes().single().data["key"]?.jsonPrimitive?.contentOrNull)
        waitFor("Mine like it tight")
        tap("dictionary-name", "Window one")
        waitFor("Species note: Mine like it tight")
        ui.onNodeWithText("Species note: Mine like it tight").assertHeightIsAtLeast(48.dp).performClick()
        waitFor("Grows wild in")
    }

    @Test
    fun aNoteChangedElsewhereIsAskedAboutInTheSheet() {
        openMore("Plant dictionary")
        search("monstera deliciosa")
        tap("dictionary", "Monstera deliciosa")
        // The areas are read last and move the rest of the page, so a tap before that can miss
        waitFor("Grows wild in")
        waitFor("Yours")
        writeNote()
        waitFor("Save")
        ui.onNode(hasSetTextAction()).performTextReplacement("Mine")
        val id = NoteName(NoteLevel.Species, "monstera deliciosa").id
        runBlocking {
            app.records.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection, "nameNotes",
                """{"id":"$id","level":"Species","key":"monstera deliciosa","text":"Theirs",$TIMES}""")))
        }
        ui.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("Theirs", substring = true)
        assertEquals("Theirs", notes().single().data["text"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun savingWhileANoteHasBeenDeletedForSyncLeavesTheChoiceToTheEditor() {
        val id = NoteName(NoteLevel.Species, "monstera deliciosa").id
        val old = RawRecord.read(MainSpaces.collection, "nameNotes",
            """{"id":"$id","level":"Species","key":"monstera deliciosa","text":"Earlier note",$TIMES}""")
        put(old)
        openMore("Plant dictionary")
        search("monstera deliciosa")
        tap("dictionary", "Monstera deliciosa")
        // The native range loads above the note and can move Edit while the test taps it.
        waitFor("Grows wild in")
        tap("dictionary-name", "Edit")
        waitFor("Save")
        ui.onNode(hasSetTextAction()).performTextReplacement("My revision")
        val gone = RawRecord.read(MainSpaces.collection, "nameNotes", old.json.replace(
            """"updatedAt":"2026-01-01T00:00:00.0000000+00:00","deletedAt":null""",
            """"updatedAt":"2026-02-01T00:00:00Z","deletedAt":"2026-02-01T00:00:00Z","DeletedAt":null"""))
        runBlocking { app.records.open().saveLocal(listOf(gone)) }
        ui.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("This was deleted somewhere else")
        assertEquals(gone, notes().single())
        ui.onNodeWithText("Leave it deleted").performScrollTo().performClick()
        assertEquals(gone, notes().single())
    }

    @Test
    fun aTripToTheBackgroundKeepsTheDraftAndReadsTheAreasAgain() {
        openMore("Plant dictionary")
        search("monstera deliciosa")
        tap("dictionary", "Monstera deliciosa")
        waitFor("Grows wild in")
        writeNote()
        waitFor("Save")
        ui.onNode(hasSetTextAction()).performTextReplacement("Half a thought")
        // TalkBack says both what is typed and which note it is
        ui.onNode(hasSetTextAction() and hasText("Half a thought") and hasText("Your note on Monstera deliciosa")).assertExists()
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        // Longer than the areas and the search are kept for
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor("Half a thought")
        ui.onNodeWithText("Save").performScrollTo().performClick()
        ui.waitUntil(20_000) { pump(); notes().isNotEmpty() && ui.onAllNodesWithText("Save").fetchSemanticsNodes().isEmpty() }
        ui.waitUntil(30_000) { pump(); runCatching { ui.onNodeWithTag("dictionary-name").performScrollToNode(hasText("Grows wild in")) }.isSuccess }
    }

    @Test
    fun aNewPlantBeginsWithTheNameOfThePage() {
        openMore("Plant dictionary")
        search("monstera deliciosa")
        tap("dictionary", "Monstera deliciosa")
        waitFor("Add as plant")
        ui.onNodeWithText("Add as plant").performClick()
        ui.waitUntil(30_000) { pump(); ui.onAllNodes(hasSetTextAction() and hasText("deliciosa")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction() and hasText("Monstera")).assertExists()
    }

    @Test
    fun aBigFamilyIsJumpedThroughByLetter() {
        openMore("Plant dictionary")
        tap("dictionary", "Araceae")
        ui.waitUntil(30_000) { pump(); ui.onAllNodes(hasTestTag("letters")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasTestTag("letters")).performScrollToNode(hasContentDescription("Go to M"))
        ui.onNodeWithContentDescription("Go to M").assertHeightIsAtLeast(48.dp).performClick()
        waitFor("Monstera")
        ui.onNodeWithText("Monstera").assertIsDisplayed().performClick()
        ui.reachItem("species", 30_000)
        waitFor("Filter the species")
        ui.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("adansonii")
        waitFor("Monstera adansonii")
        // Back is where the list was left
        ui.onNodeWithTag("dictionary-name").performScrollToNode(hasText("Back"))
        ui.onNode(hasText("Back") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        waitFor("Monstera")
        ui.onNodeWithText("Monstera").assertIsDisplayed()
    }

    @Test
    fun anOldGenusLeadsToTheOneItIsNow() {
        openMore("Plant dictionary")
        search("absolmsia")
        ui.waitUntil(30_000) { pump(); ui.onAllNodesWithText("Absolmsia is now Hoya").fetchSemanticsNodes().isNotEmpty() }
        search("no such plant at all")
        waitFor("Nothing in the dictionary matches “no such plant at all”.")
    }

    @Test
    fun yourCollectionIsCountedAndOpensTheListsBehindTheBars() {
        put(plant(1, "Window one", MONSTERA), plant(2, "Window two", MONSTERA), plant(3, "Nameless", """"genus":null"""),
            plant(4, "Hanging", """"genus":"Hoya","species":"carnosa""""))
        openMore("Your collection")
        waitFor("genera")
        ui.onNodeWithText("With you longest").assertExists()
        tap("collection-page", "Monstera")
        waitFor("Window one", substring = true)
        ui.onNodeWithText("Window two", substring = true).assertExists()
        ui.onNodeWithText("Hanging", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Back").performClick()
        tap("collection-page", "No genus")
        waitFor("Nameless", substring = true)
        ui.onNodeWithText("Window one", substring = true).assertDoesNotExist()
    }

    @Test
    fun theFiguresOfYourCollectionOpenTheWholeLists() {
        put(plant(1, "Window one", MONSTERA), plant(2, "Hanging", """"genus":"Hoya","species":"carnosa""""),
            RawRecord.read(MainSpaces.collection, "propagations",
                """{"id":"${recordId(9)}","nickname":"Jar cutting","genus":"Hoya","method":"StemCutting","startedOn":"2026-01-02","count":2,"stage":"Started",$TIMES}"""))
        // A search left in the list of plants is not kept, since the figure counts all of them
        ui.onNodeWithText("Plants").performClick()
        waitFor("Window one", substring = true)
        search("Hanging")
        ui.waitUntil(30_000) { pump(); ui.onAllNodesWithText("Window one", substring = true).fetchSemanticsNodes().isEmpty() }
        openMore("Your collection")
        waitFor("genera")
        ui.onNodeWithText("genera").assertHasNoClickAction()
        ui.onNodeWithText("plants").assertHasClickAction().performClick()
        waitFor("Window one", substring = true)
        ui.onNodeWithText("Hanging", substring = true).assertExists()
        for (figure in listOf("rooting now", "rooted this year")) {
            // Back leads to the figures again
            ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
            waitFor("genera")
            tap("collection-page", figure)
            waitFor("Jar cutting", substring = true)
        }
        // A list picked in the menu goes back to Today
        ui.onNodeWithText("Plants").performClick()
        waitFor("Window one", substring = true)
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntil(30_000) { pump(); ui.onAllNodesWithText("Window one", substring = true).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("genera").assertDoesNotExist()
    }

    @Test
    fun anEmptyCollectionOffersAPlant() {
        openMore("Your collection")
        waitFor("or import a list")
        ui.onNodeWithText("Browse the plant dictionary").performClick()
        waitFor("Groups")
        tap("dictionary", "Plant names")
        waitFor("Catalogue of Life", substring = true)
    }

    @Test
    @Config(qualifiers = "da-rDK-w740dp-h360dp-land")
    fun everythingCanBeReachedInDanishAtDoubleTextSizeInLandscape() {
        RuntimeEnvironment.setFontScale(2f)
        openMore("Planteordbog", "Mere")
        ui.waitUntil(30_000) { pump(); ui.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(30_000) { pump(); runCatching { ui.onNodeWithTag("dictionary").performScrollToNode(hasSetTextAction()) }.isSuccess }
        search("monstera")
        tap("dictionary", "Monstera")
        ui.waitUntil(30_000) { pump(); runCatching { ui.onNodeWithTag("dictionary-name").performScrollToNode(hasText("Tilføj en note")) }.isSuccess }
        ui.onNodeWithText("Tilføj en note").assertHeightIsAtLeast(48.dp).performClick()
        waitFor("Gem")
        ui.onNode(hasSetTextAction() and !hasText("Filtrér arterne")).performScrollTo().performTextReplacement("Står trangt")
        ui.onNodeWithText("Gem").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        ui.waitUntil(20_000) { pump(); notes().isNotEmpty() }
        waitFor("Står trangt")
    }
}

/** Someone who can't edit reads it all, with nothing to change it by. */
abstract class DictionaryReadOnly : PotRoleTest() {
    @Test
    fun theNotesAreReadButNotWritten() {
        val app = ui.activity.application as StiklingApplication
        val space = runBlocking { app.sync.active() }.space
        val id = NoteName(NoteLevel.Species, "monstera deliciosa").id
        runBlocking {
            app.records.open().saveLocal(listOf(plant(1, "Window one", MONSTERA, space), RawRecord.read(space, "nameNotes",
                """{"id":"$id","level":"Species","key":"monstera deliciosa","text":"Theirs",$TIMES}""")))
        }
        app.collectionView.value = CollectionView(space, System.nanoTime())
        fun waitFor(text: String) = ui.waitUntil(30_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("More").performClick()
        waitFor("Plant dictionary")
        ui.onNodeWithText("Plant dictionary").performScrollTo().performClick()
        ui.waitUntil(30_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextReplacement("monstera deliciosa")
        ui.waitUntil(30_000) { runCatching { ui.onNodeWithTag("dictionary").performScrollToNode(hasText("Monstera deliciosa")) }.isSuccess }
        ui.onNodeWithText("Monstera deliciosa").performClick()
        waitFor("Theirs")
        for (text in listOf("Edit", "Add a note", "Add as plant", "Add to wishlist")) ui.onNodeWithText(text).assertDoesNotExist()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", application = PotViewerApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DictionaryViewerScreenTest : DictionaryReadOnly()

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", application = PotHelperApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DictionaryHelperScreenTest : DictionaryReadOnly()
