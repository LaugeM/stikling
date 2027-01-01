package app.stikling.plants

import app.stikling.Look
import app.stikling.applyFormats
import app.stikling.core.settings.ClockStyle
import app.stikling.core.settings.DateStyle
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.care.CareKind
import app.stikling.core.plantform.MoveStep
import app.stikling.core.plantform.PlantAction
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plantform.PlantStanding
import app.stikling.core.plants.DiaryCare
import app.stikling.core.plants.DiaryEntry
import app.stikling.core.plants.DiaryNote
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.NoteShown
import app.stikling.core.today.PlantCareEntry
import app.stikling.core.timeline.BringBackChoice
import app.stikling.edits.FormQuestion
import app.stikling.pressBackInSheet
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
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The menu, its sheets and the marks on the page, with the real session behind them. Today is 17 December 2026. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantActionsScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val memory = MemoryRecordStore()
    private var broken = false
    /** Holds back how a save went, as when it takes time. */
    private var slow = false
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
        /** What a tap starts isn't done until it is let go. */
        var held: MutableList<() -> Unit>? = null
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
            val save = { run { correctNote(entryId, measures, bringBack, was, picked, correct) } }
            val waiting = held ?: return save()
            slow = true
            state = state.copy(busy = true)
            waiting += save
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
    private fun show(more: String = "", breeding: ((String) -> Unit)? = null, problems: ((String) -> Unit)? = null) {
        put("plants", """{"id":"${id(1)}","nickname":"Fern","future":{"kept":true}$more}""")
        start()
        val photos = PagePhotos(app.media, MainSpaces.collection) { false }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                if (alive) {
                    CompositionLocalProvider(LocalSaveableStateRegistry provides registry, LocalOpenProblem provides problems) {
                        StiklingTheme {
                            PlantPageScreen(state, active.canLog, "en", photos, actions, PlantLinks({ left++ }, R.string.plants_back, { opened += it }, {}, {},
                                edit = {}.takeIf { active.canEdit }, young = { opened += "young"; Unit }.takeIf { active.canEdit }, breeding = breeding))
                        }
                    }
                }
            }
        }
        ui.waitForIdle()
    }

    @Test
    fun eachCrossingActionPassesTheActualPlantOnTheRightSide() {
        val routes = mutableListOf<String>()
        show(breeding = { routes += it })
        menu("Crossing and swapping", "Record a cross, as pod parent")
        menu("Crossing and swapping", "Collect pollen")
        menu("Crossing and swapping", "Record a cross, as pollen parent")
        assertEquals(listOf("crosses/new?pod=" + id(1), "pollen/new?plant=" + id(1), "crosses/new?pollen=" + id(1)), routes)
        assertTrue(history().isEmpty())
    }

    @Test
    fun aPlantIsCheckedForPestsFromTheMenuAndThePageSaysWhen() {
        put("pestTreatments", """{"id":"${id(60)}","plantId":"${id(1)}","kind":"Checked","occurredOn":"${day(-1)}"}""")
        val pages = mutableListOf<String>()
        show(problems = { pages += it })
        tap("About this plant")
        ui.onNode(hasText("Checked for pests") and hasText("Yesterday")).assertExists()
        menu("Health", "Check for pests")
        assertEquals(listOf("checkPlant:" + id(1)), pages)
    }

    private fun start() {
        session = PlantPageSession(store, object : Clock { override fun now() = TodayRecords.now }, TimeZone.UTC, "en", id(1), active,
            isCurrent = { true }, saved = {}, changed = { state = if (slow) state.copy(busy = true) else session.state }, newId = { id(9000 + ++made) }, question = actions.question)
        runBlocking { session.load() }
        state = session.state
    }

    /** Android ends the process and starts it again: only what the screen saved is left. */
    private fun restart() = turn { start() }

    /** The phone is turned: the screen starts over from what it saved, and the session goes on. */
    private fun turn(meanwhile: () -> Unit = {}) {
        val saved = ui.runOnUiThread { registry.performSave() }
        ui.runOnUiThread { alive = false }
        ui.waitForIdle()
        ui.runOnUiThread {
            meanwhile()
            registry = SaveableStateRegistry(saved) { true }
            alive = true
        }
        ui.waitForIdle()
    }

    private fun plant(n: Int = 1) = runBlocking { memory.list(active.space, "plants") }.first { it.key.id == id(n) }.data
    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun history() = runBlocking { memory.list(active.space, "timeline") }.map { it.data }
    private fun tappable(text: String) = ui.onNode(hasText(text) and hasClickAction())
    private fun tap(text: String) { tappable(text).performScrollTo().performClick(); ui.waitForIdle() }
    /** The button at the bottom of a sheet, which doesn't scroll. */
    private fun save(text: String = "Save") { tappable(text).performClick(); ui.waitForIdle() }
    private fun menu(vararg rows: String) {
        ui.onNodeWithContentDescription("More about this plant").performClick()
        ui.waitForIdle()
        rows.forEach(::tap)
    }
    private fun shown(text: String) = ui.onNodeWithText(text).assertExists()

    private fun written(text: String, more: String = "") = put("timeline",
        """{"id":"${id(50)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Note","text":"$text","occurredAt":"${day(-1)}T10:00:00Z","future":1$more}""")
    private fun watering(notes: String) = put("careLogs",
        """{"id":"${id(30)}","plantId":"${id(1)}","kind":"Watered","occurredOn":"${day(-2)}","notes":"$notes"}""")
    private fun correct(entry: String, typed: String) {
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("$entry. More about this entry"))
        ui.onNodeWithContentDescription("$entry. More about this entry").performClick()
        ui.onNodeWithText("Correct entry").performClick()
        ui.waitForIdle()
        ui.onNode(hasSetTextAction()).performScrollTo().performTextReplacement(typed)
    }

    @Test
    fun theDiaryShowsTheChosenDateAndLocalTime() {
        written("New leaf")
        val local = java.time.Instant.parse("${day(-1)}T10:00:00Z").atZone(java.time.ZoneId.systemDefault())
        val time = java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US).format(local)
        try {
            show()
            turn { Look(dates = DateStyle.YearFirst, clock = ClockStyle.TwelveHour).applyFormats() }
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(day(-1).toString()))
            shown(day(-1).toString())
            shown(time)
        } finally {
            Look().applyFormats()
        }
    }

    @Test
    fun aNoteThatWasChangedElsewhereIsAskedAboutBeforeItsCorrectionIsSaved() {
        written("New leaf")
        show()
        correct("Note", "Two leaves")
        written("Three leaves", ""","edits":[{"text":"New leaf"}]""")
        save()
        assertEquals("Three leaves", history().single().text("text"))
        shown("There is a newer version")
        tappable("Three leaves").assertExists()

        tap("What you typed")
        save()
        val entry = history().single()
        assertEquals(listOf("Two leaves", "1"), listOf("text", "future").map { entry.text(it) })
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun theSheetClosesWhenThePhoneIsTurnedWhileAnAnsweredCorrectionIsSaved() {
        written("New leaf")
        show()
        correct("Note", "Two leaves")
        written("Three leaves")
        save()
        tap("What you typed")
        val held = mutableListOf<() -> Unit>()
        actions.held = held
        save()
        assertTrue(state.busy)
        turn()
        ui.runOnUiThread {
            slow = false
            held.single()()
        }
        ui.waitForIdle()
        assertEquals("Two leaves", history().single().text("text"))
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun aTextThatIsKeptKeepsItsMention() {
        val mention = """{"type":"Plant","id":"${id(2)}","name":"Moss"}"""
        written("New leaf by @Moss", ""","mentions":[$mention]""")
        show()
        correct("Note", "Two leaves by @Moss")
        written("New leaf")
        save()
        tap("What you typed")
        save()
        assertEquals(Json.parseToJsonElement("[$mention]"), history().single()["mentions"])
    }

    @Test
    fun aNoteComesBackOnTheDayThatWasShown() {
        written("New leaf")
        show()
        correct("Note")
        tap("Bring it back")
        put("timeline", """{"id":"${id(50)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Note","text":"New leaf",
            "occurredAt":"${day(-3)}T10:00:00Z"}""")
        save()
        val entry = history().single()
        assertEquals("2027-12-16", entry.text("comesBackOn"))
        assertTrue(entry.text("occurredAt")!!.startsWith("${day(-3)}"))
    }

    @Test
    fun aDayToComeBackIsAskedAboutWhenTheTextWasTakenOutElsewhere() {
        written("New leaf")
        show()
        correct("Note")
        tap("Bring it back")
        put("timeline", """{"id":"${id(50)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Change","event":"Measured",
            "text":"Measured: 10 cm tall","lines":[{"key":"Measured","args":[]}],"occurredAt":"${day(-1)}T10:00:00Z"}""")
        put("measurements", """{"id":"${id(60)}","entryId":"${id(50)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Height",
            "value":10,"measuredAt":"${day(-1)}T10:00:00Z"}""")
        save()
        assertEquals(null, history().single().text("comesBackOn"))
        shown("• A note needs some text to come back.")

        tap("As it was when you opened it")
        save()
        assertEquals(listOf("Note", "New leaf", "2027-12-16"), listOf("kind", "text", "comesBackOn").map { history().single().text(it) })
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun careThatWasChangedElsewhereIsAskedAboutBeforeItsCorrectionIsSaved() {
        fun log() = runBlocking { memory.list(active.space, "careLogs") }.single().data
        watering("Rain")
        show()
        correct("Watered", "Tap water")
        put("careLogs", """{"id":"${id(30)}","plantId":"${id(1)}","kind":"Watered","occurredOn":"${day(-3)}","notes":"Filtered"}""")
        save()
        assertEquals("Filtered", log().text("notes"))
        shown("There is a newer version")

        tap("The newer one")
        save()
        assertEquals(listOf("Filtered", "${day(-3)}"), listOf("notes", "occurredOn").map { log().text(it) })
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun aNoteDeletedWhileItIsCorrectedCanComeBack() {
        written("New leaf")
        show()
        correct("Note", "Two leaves")
        // Sync leaves only the dates of a deleted record
        put("timeline", """{"id":"${id(50)}","updatedAt":"${day(0)}T01:00:00Z","deletedAt":"${day(0)}T01:00:00Z"}""")
        ui.runOnUiThread { runBlocking { session.load() } }
        ui.waitForIdle()
        save()
        shown("This was deleted somewhere else")
        assertNull(history().single().text("text"))

        tap("Undo the deletion and save")
        val entry = history().single()
        assertEquals(listOf("Two leaves", "1", null), listOf("text", "future", "deletedAt").map { entry.text(it) })
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun howAPlantLeftIsAskedAboutWhenItWasMarkedElsewhereMeanwhile() {
        show()
        menu("It's not here any more", "Gave it away or sold it")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("A neighbour")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","status":"Died","causeOfDeath":"Rot","notes":"Newer"}""")
        save("Mark as given away")
        assertEquals(listOf("Died", null), listOf("status", "leftTo").map { plant().text(it) })
        shown("There is a newer version")
        shown("It died · What happened: Rot")

        tap("What you typed")
        save("Mark as given away")
        assertEquals(listOf("GivenAway", "A neighbour", null, "Newer"), listOf("status", "leftTo", "causeOfDeath", "notes").map { plant().text(it) })
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun aPlantDeletedWhileItIsMarkedAsGoneCanComeBack() {
        show()
        menu("It's not here any more", "Gave it away or sold it")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("A neighbour")
        // Sync leaves only the dates of a deleted record
        put("plants", """{"id":"${id(1)}","updatedAt":"${day(0)}T01:00:00Z","deletedAt":"${day(0)}T01:00:00Z"}""")
        ui.runOnUiThread { runBlocking { session.load() } }
        ui.waitForIdle()
        save("Mark as given away")
        shown("This was deleted somewhere else")
        assertNull(plant().text("status"))

        tap("Undo the deletion and save")
        assertEquals(listOf("Fern", "GivenAway", "A neighbour", null), listOf("nickname", "status", "leftTo", "deletedAt").map { plant().text(it) })
    }

    @Test
    fun theStarIsFilledForAFavouriteAndEmptyAgain() {
        show()
        ui.onNodeWithContentDescription("Favourite").assertIsOff().performClick()
        assertEquals("true", plant().text("favourite"))
        ui.onNodeWithContentDescription("Favourite").assertIsOn().performClick()
        assertEquals("false", plant().text("favourite"))
        assertEquals("""{"kept":true}""", plant()["future"].toString())
        assertTrue(history().isEmpty())
    }

    @Test
    fun aPlantIsMovedToASpotAndToARoomThatIsMadeOnTheWay() {
        put("places", """{"id":"${id(20)}","name":"Kitchen"}""", """{"id":"${id(21)}","name":"Sill","roomId":"${id(20)}"}""")
        show()
        menu("Move")
        // Nothing is moved yet
        tappable("Move").assertIsNotEnabled()
        tap("Kitchen")
        tap("Sill")
        save("Move")
        assertEquals(id(21), plant().text("placeId"))
        shown("It's saved.")

        menu("Move")
        tap("+ New room")
        tappable("Move").assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).performTextInput("Hall")
        save("Move")
        val hall = runBlocking { memory.list(MainSpaces.collection, "places") }.first { it.data.text("name") == "Hall" }
        assertEquals(hall.key.id, plant().text("placeId"))
    }

    @Test
    fun quarantineStartsWithTheLengthFromTheSettingsAndEndsWithATap() {
        runBlocking { memory.saveLocal(listOf(record("settings", """{"id":"11111111-1111-1111-1111-111111111111","quarantineDays":30}""", MainSpaces.person))) }
        show()
        menu("Health", "Quarantine")
        ui.onNode(hasSetTextAction()).assertTextContains("30").performTextReplacement("400")
        shown("Write a number from 1 to 365.")
        tappable("Put in quarantine").assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).performTextReplacement("21")
        save("Put in quarantine")
        assertEquals("${day(0)}", plant().text("quarantinedSince"))
        assertEquals("21", plant().text("quarantineDays"))
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Since today · day 0 of 21"))

        menu("Health", "End quarantine")
        assertNull(plant().text("quarantinedSince"))
        assertEquals(2, history().size)
    }

    @Test
    fun readingTheMoveGuideKeepsTheUnsavedFormWithoutStartingTracking() {
        show()
        menu("Pot", "Moving to semi-hydro")
        ui.onNode(hasSetTextAction()).performTextReplacement("11")
        tap("How to move to semi-hydro")
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("Moving a plant to semi-hydro").fetchSemanticsNodes().isNotEmpty()
        }
        ui.pressBackInSheet()
        ui.onNode(hasSetTextAction()).assertTextContains("11")
        tappable("Start tracking").assertIsEnabled()
        assertNull(plant().text("transitionSince"))
    }

    @Test
    fun theMoveToSemiHydroIsTickedCorrectedAndStopped() {
        show()
        menu("Pot", "Moving to semi-hydro")
        tap("PON")
        save("Start tracking")
        assertEquals("Pon", plant().text("transitionTo"))
        // The usual number of weeks isn't stored, as on the web
        assertNull(plant().text("transitionCheckWeeks"))

        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Stop tracking"))
        ui.onNode(hasText("Roots washed") and isToggleable()).assertIsOff().performClick()
        assertEquals("${day(0)}", plant().text("rootsWashedOn"))
        ui.onNode(hasText("Roots washed") and isToggleable()).assertIsOn().performClick()
        tap("Untick")
        assertNull(plant().text("rootsWashedOn"))
        ui.onNode(hasText("First new leaf") and isToggleable()).performClick()
        assertEquals("${day(0)}", plant().text("firstNewLeafOn"))

        list.performScrollToNode(hasText("Stop tracking"))
        tap("Stop tracking")
        shown("Stop tracking the move? The dates ticked so far are cleared. The history keeps what happened.")
        assertNotNull(plant().text("transitionSince"))
        tap("Stop tracking")
        assertNull(plant().text("transitionSince"))
        assertNull(plant().text("firstNewLeafOn"))
    }

    @Test
    fun aPlantRestsAndWakesUp() {
        show()
        menu("Dormant")
        save("Mark as dormant")
        assertEquals("${day(0)}", plant().text("dormantSince"))
        menu("It's woken up")
        assertNull(plant().text("dormantSince"))
    }

    @Test
    fun aFlagWaitsForAMonthAndIsReadyAgainWhenItIsDone() {
        show()
        menu("Health", "Flag it")
        tappable("Flag it").assertIsNotEnabled()
        tap("Look closer")
        tap("Later")
        save("Flag it")
        assertEquals("Look closer", plant()["attention"]!!.jsonObject.text("reason"))
        assertEquals("2027-01", plant()["attentionLater"]!!.jsonObject.text("from"))
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("from January 2027"))
        // It isn't there to be done yet
        tappable("Done").assertDoesNotExist()

        tappable("Change").performClick()
        tap("Now")
        ui.onNode(hasSetTextAction()).assertTextContains("Look closer").performTextReplacement("Needs a stake")
        save()
        assertEquals("Needs a stake", plant()["attention"]!!.jsonObject.text("reason"))
        assertEquals(JsonNull, plant()["attentionLater"])
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("flagged today"))
        tappable("Done").performClick()
        ui.waitForIdle()
        assertEquals(JsonNull, plant()["attention"])
        assertTrue(history().isEmpty())
    }

    @Test
    fun passingOnAPlantLeadsOnToHowItLeft() {
        show(""","origin":"GrownFromSeed"""")
        menu("Health", "Keep or pass")
        tappable("Save").assertIsNotEnabled()
        tap("Pass")
        ui.onNode(hasSetTextAction()).performScrollTo().performTextInput("Weak roots")
        tap("2")
        save()
        assertEquals(listOf("Pass", "Weak roots", "2"), listOf("verdict", "verdictReason", "verdictRating").map { plant().text(it) })
        assertEquals("Active", plant().text("status") ?: "Active")
        save("Mark as died")
        assertEquals("Died", plant().text("status"))
        assertEquals("Culled", plant().text("leftBecause"))
        shown("Passed · 2 of 5 · Weak roots")
    }

    @Test
    fun aVerdictIsOnlyAskedAboutWhereTheWebAsksAndCanBeCleared() {
        show()
        menu("Health")
        tappable("Keep or pass").assertDoesNotExist()
        put("plants", """{"id":"${id(1)}","nickname":"Fern","verdict":"Keep","verdictRating":4}""")
        runBlocking { session.load() }
        ui.waitForIdle()
        tap("Keep or pass")
        tap("Clear the choice")
        assertNull(plant().text("verdict"))
        assertNull(plant().text("verdictRating"))
    }

    @Test
    fun aPlantIsOfferedForSwapWithOneTap() {
        show()
        menu("For swap")
        ui.onNodeWithText("Not offered").assertIsSelected()
        ui.onNodeWithText("Cuttings to spare").performClick()
        ui.waitForIdle()
        assertEquals("CuttingsToSpare", plant().text("spare"))
        shown("Cuttings to spare")
    }

    @Test
    fun tagsAndWhatItNeedsAHandWithAreChangedWithoutTheOthers() {
        show(""","tags":["Rare"],"notes":"Shade"""")
        menu("Tags and marks", "Tags")
        tap("Variegated")
        // A sync brings another tag while the sheet is open
        put("plants", """{"id":"${id(1)}","nickname":"Fern","tags":["Rare","Gift"],"notes":"Sun"}""")
        runBlocking { session.load() }
        ui.waitForIdle()
        save()
        assertEquals(listOf("Rare", "Gift", "Variegated"), plant()["tags"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("Sun", plant().text("notes"))

        menu("Tags and marks", "Needs a hand")
        tap("High up")
        save()
        // Under the name, and in the history
        ui.onAllNodesWithText("Needs a hand: High up").assertCountEquals(2)
    }

    @Test
    fun theNoteFromAParentIsOfferedOnlyWhenThePlantHasNone() {
        put("plants", """{"id":"${id(2)}","nickname":"Mother","nameNote":"AB 100"}""")
        show(""","parentPlantId":"${id(2)}"""")
        menu("Tags and marks", "Add AB 100 to its name")
        assertEquals("AB 100", plant().text("nameNote"))
        menu("Tags and marks")
        ui.onAllNodesWithText("Add AB 100 to its name").assertCountEquals(0)
    }

    @Test
    fun thePublicPageIsOnlyMentionedWithAnAccount() {
        show()
        menu("Tags and marks")
        ui.onAllNodesWithText("On your public page").assertCountEquals(0)
    }

    @Test
    fun aPlantIsKeptOffThePublicPage() {
        active = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Editor)
        show()
        menu("Tags and marks")
        ui.onNodeWithText("On your public page").assertIsOn().performClick()
        assertEquals("true", plant().text("hiddenFromPublicPage"))
        // The switch stays in view with what was picked
        ui.onNodeWithText("On your public page").assertIsOff()
    }

    @Test
    fun someOfThePlantsInAPotDieOrAreGivenAway() {
        show(""","count":4""")
        shown("4 in this pot")
        menu("Pot", "Some died")
        ui.onNode(hasSetTextAction()).assertTextContains("1").performTextReplacement("4")
        tappable("Save").assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).performTextReplacement("2")
        save()
        assertEquals("2", plant().text("count"))

        menu("Pot", "Gave some away")
        ui.onNode(hasSetTextAction() and hasText("Who to (optional)")).performTextInput("A friend")
        save()
        assertEquals("1", plant().text("count") ?: "1")
        // The sheet has nothing to do for one plant, and it is still said that it was saved
        shown("It's saved.")
        assertTrue(history().any { "Gave 1 to A friend, 1 left" in it.toString() })
        menu("Pot")
        tappable("Some died").assertDoesNotExist()
    }

    @Test
    fun someArePottedUpOnTheirOwnWithNumberedNames() {
        show(""","genus":"Aloe","count":4""")
        menu("Pot", "Potted some up on their own")
        // At least one stays in the pot, so the whole pot can't be split off
        ui.onNode(hasSetTextAction() and hasText("1")).performTextReplacement("4")
        shown("Write a number from 1 to 3.")
        tappable("Save").assertIsNotEnabled()
        ui.onNode(hasSetTextAction() and hasText("4")).performTextReplacement("2")
        // Several are numbered so they can be told apart
        ui.onNode(hasSetTextAction() and hasText("Nickname (optional)")).performTextInput("Baby")
        shown("Numbered when there are several, e.g. \"Baby 1\".")
        save()
        assertEquals("2", plant().text("count"))
        shown("It's saved.")
        val children = runBlocking { memory.list(active.space, "plants") }.map { it.data }.filter { it.text("parentPlantId") == id(1) }
        assertTrue(opened.isEmpty())
        assertEquals(listOf("Baby 1", "Baby 2"), children.mapNotNull { it.text("nickname") }.sorted())
    }

    @Test
    fun splittingOffOneIsNotNumberedAndTheRowHidesWhenOneIsLeft() {
        show(""","count":2""")
        menu("Pot", "Potted some up on their own")
        // This plant has no genus, so the new plant needs a nickname.
        tappable("Save").assertIsNotEnabled()
        ui.onNode(hasSetTextAction() and hasText("Nickname")).performTextInput("Baby")
        ui.onNodeWithText("Numbered when there are several", substring = true).assertDoesNotExist()
        save()
        assertEquals("1", plant().text("count") ?: "1")
        val children = runBlocking { memory.list(active.space, "plants") }.map { it.data }.filter { it.text("parentPlantId") == id(1) }
        assertEquals("Baby", children.single().text("nickname"))
        assertEquals(listOf(children.single().text("id")), opened)
        // With one left there is nothing to split off, like the other rows
        menu("Pot")
        tappable("Potted some up on their own").assertDoesNotExist()
        tappable("Some died").assertDoesNotExist()
        tappable("Gave some away").assertDoesNotExist()
    }

    @Test
    fun aLossThatWasLoggedElsewhereIsSaidAndNotCountedTwice() {
        show(""","count":5""")
        menu("Pot", "Some died")
        ui.onNode(hasSetTextAction()).performTextReplacement("2")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","count":3}""")
        save()
        ui.onNodeWithText("It wasn't saved, because the plant", substring = true).assertExists()
        assertEquals("3", plant().text("count"))
        // It says how many there are now, and saving again is about them
        ui.onNodeWithText("How many (of 3)").assertExists()
        save()
        assertEquals("1", plant().text("count") ?: "1")
    }

    @Test
    fun aRefusedSaveIsSaidAlsoWhenTheSheetNoLongerFitsThePlant() {
        show(""","count":5""")
        menu("Pot", "Some died")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","count":5,"status":"GivenAway"}""")
        save()
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithText("It wasn't saved, because the plant", substring = true).assertExists()
        assertEquals("5", plant().text("count"))
    }

    @Test
    fun aFlagFromTomorrowElsewhereIsNotCountedBackwards() {
        show(""","attention":{"reason":"Look closer","since":"${day(1)}"}""")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("flagged today", substring = true))
    }

    @Test
    fun aPlantIsPottedTogetherWithAnotherAndTakenOutAgain() {
        put("plants", """{"id":"${id(2)}","nickname":"Ivy"}""", """{"id":"${id(3)}","nickname":"Gone","status":"Died"}""")
        show()
        menu("Pot", "Pot together")
        tappable("Pot together").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Into another plant's pot: Choose a plant").performClick()
        ui.waitForIdle()
        // A plant that isn't here has no pot to share
        ui.onAllNodesWithText("Gone").assertCountEquals(0)
        ui.onNode(hasText("Ivy") and hasClickAction()).performClick()
        ui.waitForIdle()
        save("Pot together")
        assertEquals(id(2), plant().text("pottedWithPlantId"))
        assertEquals("2", plant(2).text("count"))

        ui.onNodeWithText("Potted with Ivy since 17 December 2026").performClick()
        assertEquals(listOf(id(2)), opened)
        // The rest of the menu is for a plant on its own
        menu()
        tappable("Health").assertDoesNotExist()
        tap("Take it out again")
        save("Take it out")
        assertNull(plant().text("pottedWithPlantId"))
        assertEquals("1", plant(2).text("count") ?: "1")
    }

    @Test
    fun aPlantIsDeletedAfterAQuestionThatNamesWhatStandsInItsPot() {
        put("plants", """{"id":"${id(2)}","nickname":"Ivy","pottedWithPlantId":"${id(1)}"}""")
        show(""","count":2""")
        menu("It's not here any more", "Delete plant")
        shown("Ivy potted in with it will be taken out and get their own place in the list again.")
        ui.onNodeWithText("Cancel").performClick()
        assertNull(plant().text("deletedAt"))
        menu("It's not here any more", "Delete plant")
        ui.onNodeWithText("Delete").performClick()
        ui.waitForIdle()
        assertNotNull(plant().text("deletedAt"))
        assertNull(plant(2).text("pottedWithPlantId"))
        // The page is left, and doesn't say that the plant is missing
        assertEquals(1, left)
        ui.onAllNodesWithText("This plant isn't in the collection", substring = true).assertCountEquals(0)
    }

    @Test
    fun aDatabaseErrorKeepsWhatWasTypedAndSavingAgainWorks() {
        show()
        menu("Health", "Flag it")
        ui.onNode(hasSetTextAction()).performTextInput("Needs a stake")
        broken = true
        save("Flag it")
        ui.onNodeWithText("It couldn't be saved.", substring = true).assertIsDisplayed()
        ui.onNode(hasSetTextAction()).assertTextContains("Needs a stake")
        assertNull(plant().text("attention"))
        broken = false
        save("Flag it")
        assertEquals("Needs a stake", plant()["attention"]!!.jsonObject.text("reason"))
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun aFlagThatWasDoneElsewhereIsSaidAndCanBeSavedAnyway() {
        show(""","attention":{"reason":"Look closer","since":"${day(-3)}"}""")
        menu("Health", "Change the flag")
        ui.onNode(hasSetTextAction()).performTextReplacement("Needs a stake")
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        save()
        ui.onNodeWithText("It wasn't saved, because the plant", substring = true).assertIsDisplayed()
        ui.onNode(hasSetTextAction()).assertTextContains("Needs a stake")
        save("Flag it")
        assertEquals("Needs a stake", plant()["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun aFlagRaisedElsewhereIsShownBeforeItIsReplaced() {
        show(""","attention":{"reason":"Look closer","since":"${day(-3)}"}""")
        menu("Health", "Change the flag")
        ui.onNode(hasSetTextAction()).performTextReplacement("Needs a stake")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"Spots on a leaf","since":"${day(-1)}"}}""")
        save()
        ui.onNodeWithText("It now says: Spots on a leaf.", substring = true).assertExists()
        assertEquals("Spots on a leaf", plant()["attention"]!!.jsonObject.text("reason"))
        save()
        assertEquals("Needs a stake", plant()["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun aFlagRewordedElsewhereIsShownBeforeItIsReplaced() {
        show(""","attention":{"reason":"Look closer","since":"${day(-3)}"}""")
        menu("Health", "Change the flag")
        ui.onNode(hasSetTextAction()).performTextReplacement("Needs a stake")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"Spots on a leaf","since":"${day(-3)}"}}""")
        save()
        ui.onNodeWithText("It now says: Spots on a leaf.", substring = true).assertExists()
        assertEquals("Spots on a leaf", plant()["attention"]!!.jsonObject.text("reason"))
        save()
        assertEquals("Needs a stake", plant()["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun aHelperAndAViewerSeeHowThePlantStandsAndCannotChangeIt() {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            active = ActiveRecords(Login(null), id(98), id(99), role)
            show(""","needsAHand":["Heavy"],"attention":{"reason":"Look closer","since":"${day(-3)}"},"transitionSince":"${day(-8)}","transitionTo":"Leca"""")
            shown("Needs a hand: Heavy")
            ui.onAllNodesWithContentDescription("Favourite").assertCountEquals(0)
            ui.onAllNodesWithContentDescription("More about this plant").assertCountEquals(0)
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Moving to LECA"))
            ui.onNode(hasText("Roots washed") and isToggleable()).assertIsNotEnabled()
            ui.onAllNodesWithText("Stop tracking").assertCountEquals(0)
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Look closer"))
            for (button in listOf("Change", "Done")) tappable(button).assertDoesNotExist()
        }
    }

    @Test
    fun aPlantThatLeftCanComeBackOrBeDeleted() {
        show(""","status":"GivenAway"""")
        menu()
        shown("Change what happened")
        shown("Delete plant")
        tappable("Health").assertDoesNotExist()
        tap("Back in the collection")
        assertEquals("Active", plant().text("status"))
    }

    @Test
    fun whatIsFilledInSurvivesThatAndroidEndsTheProcess() {
        put("places", """{"id":"${id(20)}","name":"Kitchen"}""")
        show(""","count":5,"verdict":"Keep"""")
        menu("Health", "Flag it")
        ui.onNode(hasSetTextAction()).performTextInput("Needs a stake")
        tap("Later")
        restart()
        ui.onNode(hasSetTextAction()).assertTextContains("Needs a stake")
        save("Flag it")
        assertEquals("2027-01", plant()["attentionLater"]!!.jsonObject.text("from"))

        // The form reads what there is to pick from again, and still knows how the plant was when it opened
        menu("Move")
        tap("+ New room")
        ui.onNode(hasSetTextAction()).performTextInput("Hall")
        restart()
        ui.onNode(hasSetTextAction()).assertTextContains("Hall")
        save("Move")
        assertNotNull(plant().text("placeId"))
        assertEquals("5", plant().text("count"))

        menu("Pot", "Some died")
        ui.onNode(hasSetTextAction()).performTextReplacement("3")
        restart()
        ui.onNode(hasSetTextAction()).assertTextContains("3")
        save()
        assertEquals("2", plant().text("count"))
    }

    /** Taps [button] while the save has no answer yet, presses Back at once, and then lets the save fail. */
    private fun saveAndLeaveBeforeItFails(button: String) {
        broken = true
        slow = true
        save(button)
        assertTrue(state.busy)
        val failed = session.state
        ui.pressBackInSheet()
        ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
        ui.runOnUiThread {
            slow = false
            state = failed
        }
        ui.waitForIdle()
        broken = false
    }

    @Test
    fun aFlagThatFailsAfterBackIsStillThereWhenItsSheetOpensAgain() {
        show(""","verdict":"Undecided"""")
        menu("Health", "Flag it")
        ui.onNode(hasSetTextAction()).performTextInput("Needs a stake")
        saveAndLeaveBeforeItFails("Flag it")

        // Another sheet in between starts with its own fields
        menu("Health", "Keep or pass")
        ui.onNodeWithText("Needs a stake").assertDoesNotExist()
        ui.pressBackInSheet()
        ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        menu("Health", "Flag it")
        ui.onNode(hasSetTextAction()).assertTextContains("Needs a stake")
        save("Flag it")
        assertEquals("Needs a stake", plant()["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun twoActionsThatFailAreBothStillThere() {
        show(""","verdict":"Undecided"""")
        menu("Health", "Flag it")
        ui.onNode(hasSetTextAction()).performTextInput("Needs a stake")
        saveAndLeaveBeforeItFails("Flag it")
        menu("Health", "Keep or pass")
        ui.onNode(hasSetTextAction()).performScrollTo().performTextInput("Weak roots")
        saveAndLeaveBeforeItFails("Save")

        menu("Health", "Flag it")
        ui.onNode(hasSetTextAction()).assertTextContains("Needs a stake")
        save("Flag it")
        assertEquals("Needs a stake", plant()["attention"]!!.jsonObject.text("reason"))
        menu("Health", "Keep or pass")
        ui.onNode(hasSetTextAction()).assertTextContains("Weak roots")
        save()
        assertEquals("Weak roots", plant().text("verdictReason"))
    }

    @Test
    fun aFlagThatFailedAndWasDroppedStartsOver() {
        show()
        menu("Health", "Flag it")
        ui.onNode(hasSetTextAction()).performTextInput("Needs a stake")
        saveAndLeaveBeforeItFails("Flag it")
        menu("Health", "Flag it")
        ui.pressBackInSheet()
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        menu("Health", "Flag it")
        ui.onNodeWithText("Needs a stake").assertDoesNotExist()
    }

    @Test
    fun aButtonCannotBeTappedAgainWhileItSaves() {
        show(""","count":5""")
        menu("Pot", "Some died")
        state = state.copy(busy = true)
        tappable("Save").assertIsNotEnabled()
        // A write that went through for something else leaves the sheet open
        state = state.copy(busy = false, writes = state.writes + 1)
        tappable("Save").assertIsEnabled()
    }

    /** The line is on screen, and a screen reader says it when it comes. */
    private fun says(line: String) = ui.onNodeWithText(line, substring = true).assertIsDisplayed()
        .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))

    @Test
    fun aFlagFromElsewhereThatWaitsAlsoSaysUntilWhen() {
        show(""","attention":{"reason":"Look closer","since":"${day(-3)}"}""")
        menu("Health", "Change the flag")
        ui.onNode(hasSetTextAction()).performTextReplacement("Needs a stake")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"Spots on a leaf","since":"${day(-1)}"},
            "attentionLater":{"flagSince":"${day(-1)}","from":"2027-03"}}""")
        save()
        says("It now says: Spots on a leaf, from March 2027.")

        restart()
        says("It now says: Spots on a leaf, from March 2027.")
        ui.onNode(hasSetTextAction()).assertTextContains("Needs a stake")
        save()
        assertEquals("Needs a stake", plant()["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun aRestFromElsewhereIsShownAndCanBeReplaced() {
        show()
        menu("Dormant")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","dormantSince":"${day(-4)}"}""")
        save("Mark as dormant")
        says("It now says: Dormant · Since")
        assertEquals("${day(-4)}", plant().text("dormantSince"))
        save("Mark as dormant")
        assertEquals("${day(0)}", plant().text("dormantSince"))
        shown("It's saved.")
    }

    @Test
    fun aQuarantineFromElsewhereIsShownAndItsDayCanBeReplaced() {
        show()
        menu("Health", "Quarantine")
        ui.onNode(hasSetTextAction()).performTextReplacement("21")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","quarantinedSince":"${day(-4)}","quarantineDays":30}""")
        save("Put in quarantine")
        says("It now says: Quarantine · Since")
        says("day 4 of 30. If you save, yours replaces it.")
        // The length from the other device is kept, so there is none to write
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals("${day(-4)}", plant().text("quarantinedSince"))
        save("Put in quarantine")
        assertEquals(listOf("${day(0)}", "30"), listOf("quarantinedSince", "quarantineDays").map { plant().text(it) })
        shown("It's saved.")
    }

    @Test
    fun aQuarantineFromElsewhereOnTheSameDayCanGetAnotherLength() {
        show()
        menu("Health", "Quarantine")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","quarantinedSince":"${day(0)}","quarantineDays":30}""")
        save("Put in quarantine")
        says("It now says: Quarantine · ")
        // The sheet has the same, so there is nothing to save yet
        ui.onNode(hasSetTextAction()).assertTextContains("30")
        tappable("Put in quarantine").assertIsNotEnabled()
        ui.onNodeWithText("If you save", substring = true).assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("45")
        ui.onNodeWithText("If you save, yours replaces it.", substring = true).assertExists()
        save("Put in quarantine")
        assertEquals(listOf("${day(0)}", "45"), listOf("quarantinedSince", "quarantineDays").map { plant().text(it) })
        shown("It's saved.")
    }

    @Test
    fun twoChangesFromElsewhereInARowAreShownAndCanBeReplaced() {
        fun fern(reason: String) = """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"$reason","since":"${day(-3)}"}}"""
        show(""","attention":{"reason":"Look closer","since":"${day(-3)}"}""")
        menu("Health", "Change the flag")
        ui.onNode(hasSetTextAction()).performTextReplacement("Needs a stake")
        for (reason in listOf("Spots on a leaf", "Dry moss")) {
            put("plants", fern(reason))
            save()
            says("It now says: $reason. If you save, yours replaces it.")
        }
        save()
        assertEquals("Needs a stake", plant()["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun whatAnotherDeviceRemovedIsStillSaidWhenThePhoneIsTurned() {
        show(""","attention":{"reason":"Look closer","since":"${day(-3)}"}""")
        menu("Health", "Change the flag")
        ui.onNode(hasSetTextAction()).performTextReplacement("Needs a stake")
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        save()
        says("Another device has removed it in the meantime.")
        turn()
        says("Another device has removed it in the meantime.")
        ui.onNode(hasSetTextAction()).assertTextContains("Needs a stake")
    }

    /** On a phone on its side with large text, the question scrolls to its [end] and both buttons stay. */
    private fun assertTheQuestionIsReadToTheEnd(end: String) {
        val scrolls = ui.onNode(hasScrollAction() and hasAnyDescendant(hasText(end, substring = true)))
        scrolls.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        ui.waitForIdle()
        val box = scrolls.fetchSemanticsNode().boundsInRoot
        val text = ui.onNodeWithText(end, substring = true).fetchSemanticsNode()
        assertTrue(box.height > 0 && text.positionInRoot.y + text.size.height <= box.bottom + 1)
        ui.onNodeWithText("Delete").assertIsDisplayed()
        ui.onNodeWithText("Cancel").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rGB-w907dp-h412dp-land", fontScale = 2.0f)
    fun theQuestionBeforeADeleteCanBeReadToTheEnd() {
        show()
        menu("It's not here any more", "Delete plant")
        assertTheQuestionIsReadToTheEnd("You can put it back from Recently removed under More within 30 days.")
    }

    @Test
    fun aMoveStartedElsewhereIsSaidAndKeepsItsSteps() {
        show()
        menu("Pot", "Moving to semi-hydro")
        tap("PON")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","transitionSince":"${day(-4)}","transitionTo":"Leca","rootsWashedOn":"${day(-3)}"}""")
        val before = plant()
        save("Start tracking")
        says("Another device has started the move in the meantime: to LECA, since")
        ui.onNode(hasText("Start tracking") and hasClickAction()).assertDoesNotExist()
        save("Close")
        assertEquals(before, plant())
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Another device has started", substring = true).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Stop tracking"))
        ui.onNode(hasText("Roots washed") and isToggleable()).assertIsOn()
    }

    @Test
    fun aMoveThatWasStartedAndSettledElsewhereCanBeFollowedByAnother() {
        show()
        menu("Pot", "Moving to semi-hydro")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","transitionSince":"${day(-90)}","transitionTo":"Leca","rootsWashedOn":"${day(-90)}",
            "firstWaterRootOn":"${day(-60)}","firstNewLeafOn":"${day(-50)}"}""")
        save("Start tracking")
        assertEquals("${day(0)}", plant().text("transitionSince"))
        assertEquals(listOf(null, null, null), listOf("rootsWashedOn", "firstWaterRootOn", "firstNewLeafOn").map { plant().text(it) })
    }

    @Test
    fun doneOnAFlagThatWasRewordedElsewhereLeavesIt() {
        show(""","attention":{"reason":"Look closer","since":"${day(-3)}"}""")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"Spots on a leaf","since":"${day(-3)}"}}""")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Done"))
        tap("Done")
        assertEquals("Spots on a leaf", plant()["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun aVerdictFromElsewhereIsShownBeforeItIsReplaced() {
        show(""","verdict":"Undecided"""")
        menu("Health", "Keep or pass")
        ui.onNode(hasSetTextAction()).performScrollTo().performTextInput("Weak roots")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","verdict":"Keep","verdictRating":4}""")
        save()
        says("It now says: Kept · 4 of 5.")
        assertEquals("Keep", plant().text("verdict"))

        restart()
        says("It now says: Kept · 4 of 5.")
        // The reason was typed for the answer the sheet has, so it isn't put on the other device's
        save()
        assertEquals(listOf("Undecided", "Weak roots", null), listOf("verdict", "verdictReason", "verdictRating").map { plant().text(it) })
    }

    @Test
    fun anAnswerPickedHereIsSavedWithTheRestOfTheSheet() {
        show(""","verdict":"Keep","verdictReason":"Dark leaves","verdictRating":4""")
        menu("Health", "Keep or pass")
        tap("Undecided")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","verdict":"Pass","verdictReason":"Dark leaves","verdictRating":2}""")
        save()
        says("It now says: Passed")
        save()
        assertEquals(listOf("Undecided", "Dark leaves", "4"), listOf("verdict", "verdictReason", "verdictRating").map { plant().text(it) })
    }

    @Test
    fun aStepAnotherDeviceGaveAnotherDayIsShownBeforeItIsUnticked() {
        fun moving(washed: Int) = """{"id":"${id(1)}","nickname":"Fern","transitionSince":"${day(-10)}","transitionTo":"Leca","rootsWashedOn":"${day(washed)}"}"""
        show(""","transitionSince":"${day(-10)}","transitionTo":"Leca","rootsWashedOn":"${day(-3)}"""")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Stop tracking"))
        ui.onNode(hasText("Roots washed") and isToggleable()).performClick()
        put("plants", moving(-6))
        tap("Untick")
        says("It now says: 11 December.")
        assertEquals("${day(-6)}", plant().text("rootsWashedOn"))
        // Nothing was picked here, so there is nothing to save
        tappable("Save").assertIsNotEnabled()
        tap("Untick")
        assertNull(plant().text("rootsWashedOn"))
    }

    @Test
    fun whatAnotherDeviceRemovedIsSaidBeforeItIsPutBack() {
        show(""","verdict":"Keep","verdictRating":4,"attention":{"reason":"Look closer","since":"${day(-3)}"}""")
        menu("Health", "Keep or pass")
        tap("5")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"Look closer","since":"${day(-3)}"}}""")
        save()
        says("Another device has removed it in the meantime.")
        assertNull(plant().text("verdict"))
        restart()
        says("Another device has removed it in the meantime.")
        save()
        assertEquals(listOf("Keep", "5"), listOf("verdict", "verdictRating").map { plant().text(it) })

        menu("Health", "Change the flag")
        ui.onNode(hasSetTextAction()).performTextReplacement("Needs a stake")
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        save()
        says("Another device has removed it in the meantime.")
        assertNull(plant()["attention"])
        save("Flag it")
        assertEquals("Needs a stake", plant()["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun aDayAnotherDeviceRemovedIsKnownAsRemoved() {
        fun removed(draft: ActionDraft) = draft.after(StoredMarks(), day(0)).removed
        assertTrue(removed(ActionDraft(sheet = "act:step", step = MoveStep.RootsWashed, day = day(-1), was = day(-3))))
        assertTrue(removed(ActionDraft(sheet = "act:dormant", wasResting = day(-3))))
        assertTrue(removed(ActionDraft(sheet = "act:quarantine", wasQuarantined = day(-3))))
        assertFalse(removed(ActionDraft(sheet = "act:dormant")))
        assertFalse(ActionDraft(sheet = "act:dormant", wasResting = day(-3)).after(StoredMarks(restingSince = day(-4)), day(0)).removed)
    }

    @Test
    fun aPickedDayStaysAndOneThatWasLeftAloneFollowsTheStep() {
        val stored = record("plants", """{"id":"${id(1)}","nickname":"Fern","transitionSince":"${day(-10)}","transitionTo":"Leca","rootsWashedOn":"${day(-6)}"}""")
        val standing = PlantStanding.read(stored, emptyList(), TimeZone.UTC)!!
        val start = ActionDraft(day = day(-3), step = MoveStep.RootsWashed, move = day(-10), was = day(-3))
        val opened = start.copy(opened = start)

        val left = opened.after(standing.marks(day(0)), day(0))
        assertEquals(day(-6) to day(-6), left.day to left.was)
        assertFalse(left.isChanged)
        val picked = opened.copy(day = day(-1)).after(standing.marks(day(0)), day(0))
        assertEquals(day(-1) to day(-6), picked.day to picked.was)
        assertTrue(picked.isChanged && picked.replaces)
    }

    @Test
    fun aDayOfQuarantineOrRestThatWasLeftAloneFollowsWhatIsStored() {
        fun start(sheet: String, day: LocalDate?) = ActionDraft(day = day, sheet = sheet).let { it.copy(opened = it) }
        val first = StoredMarks(restingSince = day(-6))
        // Today is what was chosen when nothing was stored, so it stays
        val resting = start("act:dormant", null).after(first, day(0))
        assertEquals(null to day(-6), resting.day to resting.wasResting)
        // The day that was shown is no choice of its own
        val left = resting.copy(day = day(-6)).after(StoredMarks(restingSince = day(-8)), day(0))
        assertEquals(day(-8) to day(-8), left.day to left.wasResting)

        val quarantined = start("act:quarantine", day(-6)).after(StoredMarks(quarantinedSince = day(-6)), day(0)).after(StoredMarks(quarantinedSince = day(-8)), day(0))
        assertEquals(day(-8) to day(-8), quarantined.day to quarantined.wasQuarantined)
        val picked = start("act:quarantine", day(-1)).after(StoredMarks(quarantinedSince = day(-6)), day(0)).after(StoredMarks(quarantinedSince = day(-8)), day(0))
        assertEquals(day(-1) to day(-8), picked.day to picked.wasQuarantined)
    }

    private fun note(text: String, on: Int = -1) = put("timeline",
        """{"id":"${id(50)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Note","text":"$text","occurredAt":"${day(on)}T10:00:00Z"}""")

    private fun care(kind: String, more: String) =
        put("careLogs", """{"id":"${id(30)}","plantId":"${id(1)}","kind":"$kind","occurredOn":"${day(-2)}",$more}""")

    private fun correct(entry: String) {
        val more = hasContentDescription("$entry. More about this entry")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(more)
        ui.onNode(more).performClick()
        ui.onNodeWithText("Correct entry").performClick()
        ui.waitForIdle()
    }

    private fun stored(kind: String) = runBlocking { memory.list(active.space, kind) }.single().data

    @Test
    fun correctionsToTwoEntriesThatFailAreBothStillThere() {
        note("New leaf")
        care("Watered", """"notes":"Rain"""")
        show()
        correct("Note")
        ui.onNode(hasSetTextAction()).performTextReplacement("Two leaves")
        saveAndLeaveBeforeItFails("Save")
        correct("Watered")
        ui.onNode(hasSetTextAction()).performTextReplacement("Tap water")
        saveAndLeaveBeforeItFails("Save")

        correct("Note")
        ui.onNode(hasSetTextAction()).assertTextContains("Two leaves")
        save()
        assertEquals("Two leaves", stored("timeline").text("text"))
        correct("Watered")
        ui.onNode(hasSetTextAction()).assertTextContains("Tap water")
        save()
        assertEquals("Tap water", stored("careLogs").text("notes"))
    }

    @Test
    fun aCorrectionGoesOverTheEntryAsItIsStoredAndNotAsThePageHasIt() {
        note("New leaf")
        care("Watered", """"notes":"Rain"""")
        show()
        // Both are saved by a sync that the page hasn't read yet
        correct("Note")
        ui.onNode(hasSetTextAction()).performTextReplacement("Two leaves")
        note("New leaf", on = -3)
        save()
        assertEquals("Two leaves", stored("timeline").text("text"))
        assertTrue(stored("timeline").text("occurredAt")!!.startsWith("${day(-3)}"))

        correct("Watered")
        ui.onNode(hasSetTextAction()).performTextReplacement("Tap water")
        put("careLogs", """{"id":"${id(30)}","plantId":"${id(1)}","kind":"Watered","occurredOn":"${day(-5)}","notes":"Rain"}""")
        save()
        assertEquals(listOf("Tap water", "${day(-5)}"), listOf("notes", "occurredOn").map { stored("careLogs").text(it) })
    }

    @Test
    fun anAmountIsSavedTogetherWithItsUnit() {
        care("Harvested", """"harvestAmount":100,"harvestUnit":"Grams"""")
        show()
        correct("Harvested")
        ui.onNode(hasSetTextAction() and hasText("Amount (g)")).performTextReplacement("5")
        care("Harvested", """"harvestAmount":3,"harvestUnit":"Pieces"""")
        save()
        tap("What you typed")
        save()
        assertEquals(listOf("5", "Grams"), listOf("harvestAmount", "harvestUnit").map { stored("careLogs").text(it) })
    }

    @Test
    fun aHarvestUnitFromANewerVersionStaysUntilAnotherIsPicked() {
        val harvest = { listOf("harvestAmount", "harvestUnit", "notes").map { stored("careLogs").text(it) } }
        care("Harvested", """"harvestAmount":3,"harvestUnit":"Bunches","notes":"Basil"""")
        show()
        correct("Harvested")
        ui.onNode(hasSetTextAction() and hasText("Basil")).performTextReplacement("Thai basil")
        save()
        assertEquals(listOf("3", "Bunches", "Thai basil"), harvest())

        correct("Harvested")
        ui.onNode(hasSetTextAction() and hasText("Amount")).performTextReplacement("4")
        save()
        assertEquals(listOf("4", "Bunches", "Thai basil"), harvest())

        correct("Harvested")
        tap("pieces")
        ui.onNode(hasSetTextAction() and hasText("Amount (pieces)")).performTextReplacement("5")
        save()
        assertEquals(listOf("5", "Pieces", "Thai basil"), harvest())
    }

    @Test
    fun aRatingPickedHereIsSavedWithTheReasonOnTheSheet() {
        show(""","verdict":"Keep","verdictReason":"Dark leaves","verdictRating":4""")
        menu("Health", "Keep or pass")
        tap("5")
        put("plants", """{"id":"${id(1)}","nickname":"Fern","verdict":"Keep","verdictReason":"Weak roots","verdictRating":2}""")
        save()
        says("It now says: Kept · 2 of 5")
        assertEquals("2", plant().text("verdictRating"))
        save()
        assertEquals(listOf("Dark leaves", "5"), listOf("verdictReason", "verdictRating").map { plant().text(it) })
    }

    @Test
    fun aMonthFromElsewhereIsShownBeforeTheFlagStopsWaiting() {
        fun fern(reason: String, from: String) = """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"$reason","since":"${day(-3)}"},
            "attentionLater":{"flagSince":"${day(-3)}","from":"$from"}}"""
        show(""","attention":{"reason":"Look closer","since":"${day(-3)}"},"attentionLater":{"flagSince":"${day(-3)}","from":"2027-01"}""")
        menu("Health", "Change the flag")
        tap("Now")
        put("plants", fern("Spots on a leaf", "2027-03"))
        save()
        says("It now says: Spots on a leaf, from March 2027.")
        assertEquals("2027-03", plant()["attentionLater"]!!.jsonObject.text("from"))
        // The words weren't touched here, so they are the other device's
        save()
        assertEquals("Spots on a leaf", plant()["attention"]!!.jsonObject.text("reason"))
        assertEquals(JsonNull, plant()["attentionLater"])
    }

    @Test
    fun aFlagWhoseDayHasComeIsSavedTheFirstTime() {
        show(""","attention":{"reason":"Look closer","since":"${day(-3)}"},"attentionLater":{"flagSince":"${day(-3)}","from":"${day(-1)}"}""")
        menu("Health", "Change the flag")
        tap("Later")
        save()
        assertEquals("2027-01", plant()["attentionLater"]!!.jsonObject.text("from"))
        assertEquals("Look closer", plant()["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun aNoteIsSetToComeBackFromItsSheetAndTheChoiceSurvivesARestart() {
        show()
        save("Note")
        ui.onNode(hasSetTextAction()).performTextInput("Repot.")
        tap("Bring it back")
        tap("On a day…")
        restart()
        ui.onNodeWithText("Day it comes back").assertExists()
        save("Add note")
        assertEquals("2027-12-17", history().single().text("comesBackOn"))
    }

    @Test
    fun aNoteOfOnlyPhotosKeepsItsDayWhenItIsSavedUnchanged() {
        put("photos", """{"id":"${id(41)}","subjectType":"Plant","subjectId":"${id(1)}","takenAt":"${day(-9)}T10:00:00Z"}""")
        put("timeline", """{"id":"${id(50)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Note","photoIds":["${id(41)}"],
            "occurredAt":"${day(-9)}T10:00:00Z","comesBackOn":"${day(9)}"}""")
        show()
        ui.onNode(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).performScrollToNode(hasContentDescription("Note. More about this entry"))
        ui.onNodeWithContentDescription("Note. More about this entry").performClick()
        ui.onNodeWithText("Correct entry").performClick()
        ui.waitForIdle()

        ui.onNodeWithText("Day it comes back").assertExists()
        ui.onNode(hasSetTextAction()).performTextInput("Repot.")
        ui.onNodeWithText("Day it comes back").assertExists()
        ui.onNode(hasSetTextAction()).performTextReplacement("")
        ui.onNodeWithText("Day it comes back").assertExists()
        save()
        assertEquals("${day(9)}", history().single().text("comesBackOn"))
    }

    @Test
    fun aCorrectionAsksBeforeAChosenDayIsDroppedAndKeepsADayThatHasPassed() {
        put("timeline", """{"id":"${id(50)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Note","text":"Repot.",
            "occurredAt":"${day(-9)}T10:00:00Z","comesBackOn":"${day(-3)}","cameBackDoneOn":"${day(-2)}"}""")
        show()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Note. More about this entry"))
        ui.onNodeWithContentDescription("Note. More about this entry").performClick()
        ui.onNodeWithText("Correct entry").performClick()
        ui.waitForIdle()

        // The stored day has passed and is still fine to save
        ui.onNodeWithText("Pick a day after today.").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("Repot soon.")
        save()
        assertEquals(listOf("Repot soon.", "${day(-3)}", "${day(-2)}"),
            listOf("text", "comesBackOn", "cameBackDoneOn").map { history().single().text(it) })

        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Note. More about this entry"))
        ui.onNodeWithContentDescription("Note. More about this entry").performClick()
        ui.onNodeWithText("Correct entry").performClick()
        ui.waitForIdle()
        tap("Don't bring it back")
        restart()
        ui.pressBackInSheet()
        ui.onNodeWithText("Leave without saving?").assertExists()
        ui.onNodeWithText("Keep editing").performClick()
        save()
        assertNull(history().single().text("comesBackOn"))
    }

    @Test
    fun backAsksBeforeWhatIsTypedInAnActionIsDropped() {
        show()
        menu("Health", "Flag it")
        ui.onNode(hasSetTextAction()).performTextInput("Needs a stake")
        ui.pressBackInSheet()
        ui.onNodeWithText("Leave without saving?").assertExists()
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("Needs a stake")

        ui.pressBackInSheet()
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        assertNull(plant()["attention"])
    }
}
