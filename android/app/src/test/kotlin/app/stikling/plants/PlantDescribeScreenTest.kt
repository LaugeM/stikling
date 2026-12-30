package app.stikling.plants

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.care.CareKind
import app.stikling.core.plantform.PlantAction
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plants.DiaryCare
import app.stikling.core.plants.DiaryEntry
import app.stikling.core.plants.DiaryNote
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.NoteShown
import app.stikling.core.today.PlantCareEntry
import app.stikling.core.timeline.BringBackChoice
import app.stikling.edits.FormQuestion
import app.stikling.problems.LocalOpenProblem
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.IOException
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The describe sheet, opened from the plant's menu. Today is 17 December 2026. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantDescribeScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val memory = MemoryRecordStore()
    private var broken = false
    private val store = object : RecordStore by memory {
        override suspend fun saveLocal(records: List<RawRecord>) {
            if (broken) throw IOException("The disk is full.")
            memory.saveLocal(records)
        }
    }
    private var active = ActiveRecords()
    private var made = 0
    private var left = 0
    private val opened = mutableListOf<String>()
    private lateinit var session: PlantPageSession
    private var alive by mutableStateOf(true)
    private var registry = SaveableStateRegistry(emptyMap()) { true }
    private var state by mutableStateOf(PlantPageState(today = TodayRecords.today))

    /** Every tap goes through the session and is saved in the store at once. */
    private val actions = object : PlantPageActions {
        private fun run(what: suspend PlantPageSession.() -> Unit) = runBlocking { session.what() }
        override fun retry() = run { load() }
        override fun messageSeen() = session.messageSeen()
        override fun water(kind: CareKind) = run { water(kind) }
        override fun undoWatering(logId: String) = run { undoWatering(logId) }
        override fun addNote(text: String, day: LocalDate, measures: MeasureDraft, id: String, bringBack: BringBackChoice, picked: List<JsonObject>) =
            run { addNote(text, day, measures, id, bringBack, picked) }
        override fun logCare(entry: PlantCareEntry, opening: String) = run { logCare(entry, opening) }
        override fun logReservoir(level: Int, day: LocalDate, notes: String?, opening: String) = run { logReservoir(level, day, notes, opening) }
        override val question = FormQuestion()
        override fun correcting(entryId: String?) = run { correcting(entryId) }
        override fun correctCare(logId: String, was: (DiaryCare) -> PlantCareEntry, correct: (DiaryCare) -> PlantCareEntry) =
            run { correctCare(logId, was, correct) }
        override fun correctNote(
            entryId: String, measures: MeasureDraft, bringBack: (DiaryNote) -> BringBackChoice?, was: NoteShown, picked: List<JsonObject>?,
            correct: (DiaryNote, LocalDate) -> Pair<String?, LocalDate>,
        ) {
            run { correctNote(entryId, measures, bringBack, was, picked, correct) }
        }
        override fun delete(entry: DiaryEntry) = run { delete(entry) }
        override fun setStatus(changes: JsonObject) = run { setStatus(changes) }
        override fun leaving(open: Boolean) = run { leaving(open) }
        override fun leave(form: PlantDeparture) = run { leave(form) }
        override fun act(action: PlantAction) = run { act(action) }
        override fun offers() = run { readOffers() }
    }

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun put(kind: String, vararg rows: String) = runBlocking { memory.saveLocal(rows.map { record(kind, it, active.space) }) }

    /** The page of plant 1, a fern with [more] fields. */
    private fun show(more: String = "", problems: ((String) -> Unit)? = null) {
        put("plants", """{"id":"${id(1)}","nickname":"Fern","future":{"kept":true}$more}""")
        start()
        val photos = PagePhotos(app.media, MainSpaces.collection) { false }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                if (alive) {
                    CompositionLocalProvider(LocalSaveableStateRegistry provides registry, LocalOpenProblem provides problems) {
                        StiklingTheme {
                            PlantPageScreen(state, active.canLog, "en", photos, actions, PlantLinks({ left++ }, R.string.plants_back, { opened += it }, {}, {},
                                edit = {}.takeIf { active.canEdit }, young = { opened += "young"; Unit }.takeIf { active.canEdit }, story = { }))
                        }
                    }
                }
            }
        }
        ui.waitForIdle()
    }

    private fun start() {
        session = PlantPageSession(store, object : Clock { override fun now() = TodayRecords.now }, TimeZone.UTC, "en", id(1), active,
            isCurrent = { true }, saved = {}, changed = { state = session.state }, newId = { id(9000 + ++made) }, question = actions.question)
        runBlocking { session.load() }
        state = session.state
    }

    /** The phone is turned: the screen starts over from what it saved, and the session goes on. */
    private fun turn() {
        val saved = ui.runOnUiThread { registry.performSave() }
        ui.runOnUiThread { alive = false }
        ui.waitForIdle()
        ui.runOnUiThread {
            registry = SaveableStateRegistry(saved) { true }
            alive = true
        }
        ui.waitForIdle()
    }

    private fun tappable(text: String) = ui.onNode(hasText(text) and hasClickAction())
    private fun tap(text: String) { tappable(text).performScrollTo().performClick(); ui.waitForIdle() }
    private fun menu(vararg rows: String) {
        ui.onNodeWithContentDescription("More about this plant").performClick()
        ui.waitForIdle()
        rows.forEach(::tap)
    }

    private fun watering(notes: String) = put("careLogs",
        """{"id":"${id(30)}","plantId":"${id(1)}","kind":"Watered","occurredOn":"${day(-2)}","notes":"$notes"}""")

    @Test
    fun theSheetOpensFromTheMenuAndATickTakesItsLineOut() {
        watering("")
        show()
        menu("Share and print", "Describe my plant")
        ui.onNodeWithText("Fern\nGrows in: Soil\nWatered 2 days ago").assertExists()
        tap("Name")
        ui.onNodeWithText("Grows in: Soil\nWatered 2 days ago").assertExists()
        ui.onNodeWithText("Fern\nGrows in: Soil\nWatered 2 days ago").assertDoesNotExist()
        // A turn of the phone keeps the sheet and the ticks
        turn()
        ui.onNodeWithText("Grows in: Soil\nWatered 2 days ago").assertExists()
    }
}
