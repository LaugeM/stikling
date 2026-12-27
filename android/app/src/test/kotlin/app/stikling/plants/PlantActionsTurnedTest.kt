package app.stikling.plants

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import app.stikling.core.storage.RawRecord
import app.stikling.testStatus
import app.stikling.edits.SheetCopy
import app.stikling.edits.deletedElsewhere
import kotlin.time.Instant
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The actions in the real app with its own database, on a phone without an account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantActionsTurnedTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun await(what: SemanticsMatcher) = ui.waitUntil(15_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }
    private fun tap(text: String) {
        val node = hasText(text) and hasClickAction()
        await(node)
        ui.onNode(node).performScrollTo().performClick()
    }
    private fun rows(kind: String) = runBlocking { app.records.open().list(MainSpaces.collection, kind) }

    @Test
    fun aLostOriginalKeepsTheDraftButCannotOverwriteANewerNote() = reopenDraft(false)

    @Test
    fun aDeletedPlantLeavesTheDraftAvailableToCopy() = reopenDraft(true)

    @Test
    fun aDraftReferenceMustBelongToItsSheet() {
        val copy = SheetCopy(app.noBackupFilesDir)
        assertEquals(null, copy.readText("departure", "@other:digest"))
    }

    @Test
    fun aViewerCanStillCopyTheirPlantDraft() = reopenDraft(false, loseAccess = true)

    private fun reopenDraft(deleted: Boolean, loseAccess: Boolean = false) {
        val application = app
        fun note(words: String) = record("timeline", """{"id":"${id(40)}","subjectType":"Plant","subjectId":"${id(1)}",
            "kind":"Note","text":"$words","occurredAt":"2026-03-05T12:00:00Z"}""")
        val editor = if (loseAccess) ActiveRecords(Login(id(7)), id(7), id(8), CollectionRole.Editor) else ActiveRecords()
        val status = application.testStatus()
        status.value = status.value.copy(active = editor)
        runBlocking {
            val rows = listOf(record("plants", """{"id":"${id(1)}","nickname":"Fern"}"""), note("x".repeat(17_000)))
            application.records.open().saveLocal(rows.map { RawRecord.read(editor.space, it.key.kind, it.json) })
        }
        val restart = Restart(ui)
        restart.show { OpenPages(application, CollectionView(editor.space), listOf("plant:${id(1)}"), R.string.back) {} }
        await(hasScrollToIndexAction())
        val menu = hasContentDescription("Note. More about this entry")
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(menu)
        ui.onNode(menu).performClick()
        tap("Correct entry")
        await(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextReplacement("My draft")
        restart.stop()
        if (loseAccess) {
            status.value = status.value.copy(active = editor.copy(role = CollectionRole.Viewer))
            restart.start()
            await(hasText("My draft"))
            ui.onAllNodes(hasText("Save") and isEnabled()).assertCountEquals(0)
            return
        }
        if (deleted) {
            runBlocking { application.records.open().saveLocal(listOf(record("plants",
                """{"id":"${id(1)}","deletedAt":"2026-03-06T12:00:00Z"}"""))) }
            restart.start()
            await(hasText("My draft"))
            ui.onAllNodes(hasText("Save") and isEnabled()).assertCountEquals(0)
            return
        }
        val copies = SheetCopy.folder(application.noBackupFilesDir, MainSpaces.person)
        val originals = copies.listFiles()!!.filter { it.name.endsWith(".shown") || it.name.endsWith(".shown.gz") }
        assertTrue(originals.isNotEmpty())
        originals.forEach { assertTrue(it.delete()) }
        runBlocking { application.records.open().saveLocal(listOf(note("Newer words"))) }
        restart.start()
        await(hasText("My draft"))
        ui.onAllNodes(hasText("Save") and isEnabled()).assertCountEquals(0)
        assertTrue(rows("timeline").single().json.contains("Newer words"))
    }

    @Test
    fun aDepartureReopensAfterAndroidStoppedTheAppAndSyncDeletedThePlant() {
        val application = app
        runBlocking {
            application.records.open().saveLocal(listOf(record("plants",
                """{"id":"${id(1)}","nickname":"Fern","createdAt":"2026-03-01T12:00:00Z","updatedAt":"2026-03-01T12:00:00Z"}""")))
        }
        val restart = Restart(ui)
        restart.show(application, listOf("plant:${id(1)}"))
        val menu = hasContentDescription("More about this plant")
        await(menu)
        ui.onNode(menu).performClick()
        tap("It's not here any more")
        tap("Gave it away or sold it")
        await(hasSetTextAction())
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("A neighbour")
        await(hasSetTextAction() and hasText("A neighbour"))
        restart.stop()
        runBlocking {
            application.records.open().deletedElsewhere(mapOf("plants" to id(1)), by = id(98), at = Instant.parse("2026-03-07T12:00:00Z"))
        }
        restart.start()
        await(hasSetTextAction() and hasText("A neighbour"))
        ui.onNode(hasText("Mark as given away") and hasClickAction()).performClick()
        await(hasText("This was deleted somewhere else"))
        assertTrue(rows("plants").single().json.contains("deletedAt"))
        tap("Undo the deletion and save")
        ui.waitUntil(15_000) { rows("plants").single().json.contains("A neighbour") }
        assertTrue(rows("plants").single().json.contains("Fern"))
    }

    @Test
    fun aSheetKeepsWhatWasTypedWhenThePhoneIsTurnedAndADeletedPlantLeavesTheList() {
        runBlocking { app.records.open().saveLocal(listOf(record("plants", """{"id":"${id(1)}","nickname":"Fern","count":4}"""),
            record("plants", """{"id":"${id(2)}","nickname":"Ivy"}"""))) }
        ui.onNodeWithText("Plants").performClick()
        await(hasText("Fern"))
        ui.onNodeWithText("Fern").performClick()
        val menu = hasContentDescription("More about this plant")
        await(menu)
        ui.onNode(menu).performClick()
        tap("Pot")
        tap("Gave some away")
        await(hasSetTextAction() and hasText("Who to (optional)"))
        ui.onNode(hasSetTextAction() and hasText("Who to (optional)")).performTextInput("A friend")

        ui.activityRule.scenario.recreate()

        await(hasSetTextAction() and hasText("A friend"))
        ui.onNode(hasText("Save") and hasClickAction()).performClick()
        await(hasText("3 in this pot"))
        assertTrue(rows("timeline").single().json.contains("Gave 1 to A friend, 3 left"))

        ui.onNode(menu).performClick()
        tap("It's not here any more")
        tap("Delete plant")
        await(hasText("Delete the plant?"))
        ui.onNodeWithText("Delete").performClick()
        // Back in the list, where only the other one is left
        await(hasText("Ivy"))
        ui.waitUntil(15_000) { ui.onAllNodesWithText("Fern").fetchSemanticsNodes().isEmpty() }
        assertEquals(1, rows("plants").count { it.json.contains("deletedAt") && !it.json.contains("\"deletedAt\":null") })
    }
}
