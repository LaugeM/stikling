package app.stikling.sitter

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.care.*
import app.stikling.core.model.Place
import app.stikling.core.model.Plant
import app.stikling.core.model.SITTER_SHEET_ID
import app.stikling.core.model.VisitPattern
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.storage.*
import app.stikling.core.today.Places
import app.stikling.core.today.TodayData
import kotlinx.coroutines.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.boolean
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h720dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SitterPendingScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val temp = TemporaryFolder()

    private fun waitFor(label: String) = ui.waitUntil(15_000) {
        ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }

    // A deleted-choice warning repeats the field name as its heading. Interact with the choice, not the heading.
    private fun choice(label: String) = ui.onNode(hasText(label) and isToggleable())

    private fun leaveAndReturn(how: String) {
        val app = ui.activity.application as StiklingApplication
        val live = RawRecord.read(MainSpaces.collection, "sitterSheets",
            """{"id":"$SITTER_SHEET_ID","hidePlaces":false,"future":"kept"}""")
        fun store(row: RawRecord) = runBlocking { app.records.open().saveLocal(listOf(row)) }
        store(live)
        val restart = Restart(ui)
        var atSheet by mutableStateOf(true)
        restart.show {
            if (atSheet) SitterSheet(onNavigate = { atSheet = false }, onBack = { atSheet = false })
            else Button(onClick = { atSheet = true }) { Text("Return to the test sheet") }
        }
        val places = ui.activity.getString(R.string.sitter_sheet_show_places)
        val warning = ui.activity.getString(R.string.sitter_choices_not_saved)
        val print = ui.activity.getString(R.string.sitter_sheet_print)
        waitFor(places)
        choice(places).assertIsOn()
        store(RawRecord.read(live.key.space, live.key.kind,
            """{"id":"$SITTER_SHEET_ID","deletedAt":"2026-01-03T08:00:00Z","updatedAt":"2026-01-03T08:00:00Z"}"""))
        choice(places).performScrollTo().performClick()
        waitFor(warning)
        ui.onNode(hasText(places) and !isToggleable()).assertExists()
        choice(places).assertIsOff()
        ui.onNodeWithText(print).performScrollTo().assertIsEnabled()
        when (how) {
            "turn" -> restart.turn()
            "process" -> restart.now()
            "navigate" -> {
                ui.onNodeWithText("Add").performScrollTo().performClick()
                ui.onNodeWithText("Return to the test sheet").performClick()
            }
            else -> error("unknown test")
        }
        waitFor(warning)
        choice(places).assertIsOff()
        // A refresh unrelated to the draft really ran: the renamed plant now appears on the paper.
        store(RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"f8610000-0000-4000-8000-000000000001","nickname":"Refreshed synthetic fern"}"""))
        val view = app.collectionView.value
        app.collectionView.value = view.copy(revision = view.revision + 1)
        waitFor("Refreshed synthetic fern")
        ui.onNodeWithText(warning).assertExists()
        choice(places).assertIsOff()
        ui.onNodeWithText(print).performScrollTo().assertIsEnabled()
        // Restore the synthetic row externally: retry can now merge without undoing a deletion.
        store(live)
        ui.onNodeWithText("Save").performScrollTo().performClick()
        ui.waitUntil(15_000) { ui.onAllNodesWithText(warning).fetchSemanticsNodes().isEmpty() }
        val row = runBlocking { app.records.open().find(live.key)!! }
        assertTrue(row.data.webField("hidePlaces")!!.jsonPrimitive.boolean)
        assertEquals("kept", row.data.webField("future")!!.jsonPrimitive.content)
    }

    @Test fun rotatingTheOpenSheetKeepsTheFailedChoiceAndSaveButton() = leaveAndReturn("turn")
    @Test fun aNewProcessKeepsTheFailedChoiceAndSaveButton() = leaveAndReturn("process")
    @Test fun followingAnAwayLinkAndReturningKeepsTheFailedChoiceAndSaveButton() = leaveAndReturn("navigate")

    @Test fun aNewerLayoutBetweenOpeningAndTurningStillAsksBeforeSavingChart() {
        val app = ui.activity.application as StiklingApplication
        fun sheet(layout: String) = RawRecord.read(MainSpaces.collection, "sitterSheets",
            """{"id":"$SITTER_SHEET_ID","layout":"$layout"}""")
        val opened = sheet("Labels")
        runBlocking { app.records.open().saveLocal(listOf(opened)) }
        val restart = Restart(ui)
        restart.show { SitterSheet({}, {}) }
        waitFor("Plant labels")
        ui.onNodeWithText("Plant labels").assertIsSelected()
        val newer = sheet("Visits")
        val witness = RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"f8610000-0000-4000-8000-000000000002","nickname":"Before rotation"}""")
        runBlocking { app.records.open().saveLocal(listOf(newer, witness)) }
        val view = app.collectionView.value
        app.collectionView.value = view.copy(revision = view.revision + 1)
        waitFor("Before rotation") // the newer snapshot really did arrive
        restart.turn()
        waitFor("Before rotation")
        ui.onNodeWithText("Chart").performScrollTo().performClick()
        waitFor(ui.activity.getString(R.string.newer_title))
        assertEquals("Visits", runBlocking { app.records.open().find(opened.key)!!.data.webField("layout")!!.jsonPrimitive.content })
    }

    private fun newerLayoutAcrossProcess(withPendingPlaces: Boolean) {
        val app = ui.activity.application as StiklingApplication
        fun sheet(body: String) = RawRecord.read(MainSpaces.collection, "sitterSheets",
            """{"id":"$SITTER_SHEET_ID",$body}""")
        fun store(vararg rows: RawRecord) = runBlocking { app.records.open().saveLocal(rows.toList()) }
        val first = sheet(""""layout":"Labels","hidePlaces":false""")
        store(first)
        val restart = Restart(ui)
        restart.show { SitterSheet({}, {}) }
        waitFor("Plant labels")
        ui.onNodeWithText("Plant labels").assertIsSelected()
        val places = app.getString(R.string.sitter_sheet_show_places)
        val warning = app.getString(R.string.sitter_choices_not_saved)
        if (withPendingPlaces) {
            store(sheet(""""deletedAt":"2026-01-03T08:00:00Z","updatedAt":"2026-01-03T08:00:00Z""""))
            choice(places).performScrollTo().performClick()
            waitFor(warning)
            choice(places).assertIsOff()
        }
        // A separate device saves Visits, also bringing the sheet back if Places was pending.
        val witness = RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"f8610000-0000-4000-8000-000000000003","nickname":"Process witness fern"}""")
        store(sheet(""""layout":"Visits","hidePlaces":false"""), witness)
        val view = app.collectionView.value
        app.collectionView.value = view.copy(revision = view.revision + 1)
        waitFor("Process witness fern")
        restart.now() // unlike turn(), discards the original view-model store
        waitFor("Process witness fern")
        if (withPendingPlaces) {
            waitFor(warning)
            choice(places).assertIsOff()
            ui.onNodeWithText("Save").performScrollTo().performClick()
            ui.waitUntil(15_000) { ui.onAllNodesWithText(warning).fetchSemanticsNodes().isEmpty() }
            val saved = runBlocking { app.records.open().find(first.key)!! }
            assertTrue(saved.data.webField("hidePlaces")!!.jsonPrimitive.boolean)
            assertEquals("Visits", saved.data.webField("layout")!!.jsonPrimitive.content)
        }
        ui.onNodeWithText("Chart").performScrollTo().performClick()
        waitFor(app.getString(R.string.newer_title))
        val unchanged = runBlocking { app.records.open().find(first.key)!! }
        assertEquals("Visits", unchanged.data.webField("layout")!!.jsonPrimitive.content)
    }

    @Test fun restoringTheProcessStillAsksBeforeOverwritingTheOtherDevicesLayout() =
        newerLayoutAcrossProcess(withPendingPlaces = false)

    @Test fun savingAnotherRecoveredChoiceDoesNotRebaseTheUntouchedLayoutAfterProcessDeath() =
        newerLayoutAcrossProcess(withPendingPlaces = true)

    @Test fun aFailedReceiptShowsPreviousChoicesAndPausesThePublicPaperUntilRetry() {
        val app = ui.activity.application as StiklingApplication
        val restart = Restart(ui)
        restart.show { SitterSheet({}, {}) }
        val label = ui.activity.getString(R.string.sitter_sheet_show_places)
        val print = ui.activity.getString(R.string.sitter_sheet_print)
        val cannotKeep = ui.activity.getString(R.string.sitter_choice_receipt_failed)
        waitFor(label)
        val path = java.io.File(SitterNotes.folder(app.noBackupFilesDir, MainSpaces.collection), "pending-choices.next")
        path.mkdirs()
        val blocker = java.io.File(path, "synthetic-blocker").apply { writeText("test only") }
        try {
            choice(label).performScrollTo().performClick()
            waitFor(cannotKeep)
            choice(label).assertIsOn()
            ui.onNodeWithText(print).performScrollTo().assertIsNotEnabled()
            ui.onNodeWithText(app.getString(R.string.wishes_wishlist_share_as_text)).assertIsNotEnabled()
            ui.onNodeWithText(app.getString(R.string.sitter_sheet_title)).assertDoesNotExist()
        } finally {
            blocker.delete(); path.delete()
        }
        ui.onNodeWithText("Save").performScrollTo().performClick()
        ui.waitUntil(15_000) { ui.onAllNodesWithText(cannotKeep).fetchSemanticsNodes().isEmpty() }
        choice(label).assertIsOff()
    }

    @Test fun thePrintAndSharePaperNeverUsesJustHiddenPlacesWhileStorageIsHeldOrFailed() = runBlocking {
        val words = SitterAndroidWords(ui.activity, Locale.UK, PlantFormUnits())
        val day = LocalDate(2026, 12, 20)
        val room = Place("room", name = "Synthetic private room")
        val spot = Place("spot", name = "Synthetic private shelf", roomId = room.id)
        val plant = Plant("p1", nickname = "Test fern", placeId = spot.id)
        val collection = TodayData(plants = listOf(plant), places = Places(listOf(room, spot)),
            stretches = listOf(AwayStretch("trip", LocalDate(2026, 12, 21), LocalDate(2026, 12, 25))))
        for (layout in SitterLayout.entries) {
            val data = SitterData(SitterChoices(layout = layout, visits = VisitPattern.EveryDay), null, collection, emptyMap(), emptySet())
            val q = SitterChoiceQueue(SitterChoiceJournal(temp.newFolder()), this) { true }
            q.restore()
            q.loaded(Any(), 0, data)
            fun page() = SitterPageRules.build(q.paper(data), day, TimeZone.UTC, words)
            assertTrue(sitterPdfText(page(), words).contains(spot.name))
            val old = q.generation
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            q.choose("places", "false", data) { _, _ ->
                entered.complete(Unit); release.await(); error("synthetic blocked storage")
            }
            assertNotEquals(old, q.generation) // invalidates a printer already preparing the previous sheet
            fun safe() {
                for (out in listOf(sitterPdfText(page(), words), page().shareText(words))) {
                    assertTrue(out.contains("Test fern"))
                    assertFalse(out.contains(room.name))
                    assertFalse(out.contains(spot.name))
                }
            }
            safe()
            entered.await()
            safe()
            release.complete(Unit)
            coroutineContext.job.children.toList().joinAll()
            assertTrue(q.failed)
            safe()
        }
    }
}
