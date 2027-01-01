package app.stikling.plants

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.care.CareKind
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.plantform.PlantAction
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plants.DiaryCare
import app.stikling.core.plants.DiaryEntry
import app.stikling.core.plants.DiaryNote
import app.stikling.core.plants.PlantPage
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.page
import app.stikling.core.storage.MainSpaces
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.NoteShown
import app.stikling.core.today.PlantCareEntry
import app.stikling.core.timeline.BringBackChoice
import app.stikling.edits.FormQuestion
import app.stikling.plantform.FormPlace
import app.stikling.plantform.LocalFormPlace
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.UnsavedForms
import app.stikling.plantform.UnsavedFormsDialog
import app.stikling.pressBackInSheet
import app.stikling.settings.LocalUnits
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantPageScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val asked = mutableListOf<String>()
    private val careOpenings = mutableListOf<String>()
    private val forms = UnsavedForms({})
    private var state by mutableStateOf(PlantPageState(today = TodayRecords.today))

    private val actions = object : PlantPageActions {
        override fun retry() { asked += "retry" }
        override fun messageSeen() { state = state.copy(saved = null, problem = null) }
        override fun water(kind: CareKind) { asked += "water $kind" }
        override fun undoWatering(logId: String) { asked += "undo $logId" }
        override fun addNote(text: String, day: LocalDate, measures: MeasureDraft, id: String, bringBack: BringBackChoice, picked: List<JsonObject>) {
            asked += "note $text $day" + measures.typed.entries.joinToString("") { " ${it.key}=${it.value}" }
        }
        override fun logCare(entry: PlantCareEntry, opening: String) { careOpenings += opening; asked += "care ${entry.kind} ${entry.moisture} ${entry.occurredOn}" }
        override fun logReservoir(level: Int, day: LocalDate, notes: String?, opening: String) { asked += "level $level" }
        override val question = FormQuestion()
        override fun correcting(entryId: String?) = Unit
        override fun correctCare(logId: String, was: (DiaryCare) -> PlantCareEntry, correct: (DiaryCare) -> PlantCareEntry) {
            asked += "correct $logId ${correct(stored(logId).second as DiaryCare).notes}"
        }
        override fun correctNote(
            entryId: String, measures: MeasureDraft, bringBack: (DiaryNote) -> BringBackChoice?, was: NoteShown, picked: List<JsonObject>?,
            correct: (DiaryNote, LocalDate) -> Pair<String?, LocalDate>,
        ) {
            val (day, entry) = stored(entryId)
            val (text, on) = correct(entry as DiaryNote, day)
            asked += "correct $entryId $text $on" + measures.typed.entries.joinToString("") { " ${it.key}=${it.value}" }
        }
        private fun stored(id: String) = state.page!!.diary.firstNotNullOf { day -> day.entries.find { it.id == id }?.let { day.day to it } }
        override fun delete(entry: DiaryEntry) { asked += "delete ${entry.id}" }
        override fun setStatus(changes: JsonObject) { asked += "status $changes" }
        override fun leaving(open: Boolean) = Unit
        override fun leave(form: PlantDeparture) { asked += "status ${form.changes}" }
        override fun act(action: PlantAction) { asked += "act $action" }
        override fun offers() { asked += "offers" }
    }

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun page(role: CollectionRole = CollectionRole.Editor, plant: String = "", note: String = "New leaf", noted: Int = -1, care: String = "Rain",
        noteDeleted: Boolean = false, ownMeasure: String? = null, comingBack: String = "", photo: String? = null,
        morePhotos: List<String> = emptyList(), cuttings: Boolean = false, language: String = "en", harvests: List<String> = emptyList()): PlantPage {
        val store = MemoryRecordStore()
        return runBlocking {
            store.put("plants", """{"id":"${id(1)}","nickname":"Fern"$plant}""")
            store.put("timeline", """{"id":"${id(50)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Note","text":"$note","occurredAt":"${day(noted)}T10:00:00Z"${if (noteDeleted) ""","deletedAt":"${day(0)}T10:00:00Z"""" else ""}$comingBack}""")
            store.put("careLogs", """{"id":"${id(30)}","plantId":"${id(1)}","kind":"Watered","occurredOn":"${day(-2)}","notes":"$care"}""")
            if (harvests.isNotEmpty()) store.put("careLogs", *harvests.toTypedArray())
            if (cuttings) store.put("propagations",
                """{"id":"${id(20)}","parentPlantId":"${id(1)}","type":"Cutting","initialCount":3,"startedOn":"${day(-1)}"}""",
                """{"id":"${id(21)}","parentPlantId":"${id(1)}","type":"Seed","initialCount":20,"startedOn":"${day(0)}"}""")
            val pictures = listOfNotNull(photo) + morePhotos
            if (pictures.isNotEmpty()) store.put("photos", *pictures.toTypedArray())
            if (ownMeasure != null) store.put("ownMeasureKinds", """{"id":"${id(60)}","name":"$ownMeasure","isLength":true}""")
            PlantReader(store, MainSpaces.collection, TimeZone.UTC).page(id(1), language, id(98), role, TodayRecords.today)!!
        }
    }

    private fun show(role: CollectionRole = CollectionRole.Editor, plant: String = "", comingBack: String = "", photo: String? = null, cuttings: Boolean = false,
        units: PlantFormUnits = PlantFormUnits(), language: String = "en") {
        state = PlantPageState(PlantPagePhase.Ready, page(role, plant, comingBack = comingBack, photo = photo, cuttings = cuttings, language = language), TodayRecords.today)
        val photos = PagePhotos(app.media, MainSpaces.collection) { false }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme { CompositionLocalProvider(LocalUnsavedForms provides forms, LocalFormPlace provides FormPlace.Plants, LocalUnits provides units) {
                    PlantPageScreen(state, role != CollectionRole.Viewer, language, photos, actions, PlantLinks({ asked += "back" }, R.string.plants_back, {}, {}, {}),
                        canMeasure = role == CollectionRole.Editor)
                    UnsavedFormsDialog(forms)
                } }
            }
        }
    }

    private fun button(text: String) = ui.onNode(hasText(text) and hasClickAction())
    private fun menu(entry: String, item: String) {
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("$entry. More about this entry"))
        ui.onNodeWithContentDescription("$entry. More about this entry").performClick()
        ui.onNodeWithText(item).performClick()
    }

    @Test
    fun aViewerCanReadTheLastCuttingAndCountWithoutOpeningAnythingEditable() {
        show(role = CollectionRole.Viewer, cuttings = true)
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("about")
        ui.onNodeWithText("About this plant").performClick()
        ui.onNodeWithText("Last taken yesterday · 3 in the last year").assertExists()
    }

    @Test
    fun aboutShowsTheChosenWaterInEnglishAndClearsItWhenSwitchingPlant() =
        shownWater("About this plant", "Water", "Gets rain water")

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp", fontScale = 2f)
    fun aboutShowsTheChosenWaterInDanishAtLargeTextAndClearsItWhenSwitchingPlant() =
        shownWater("Om planten", "Vand", "Får regnvand")

    private fun shownWater(about: String, label: String, gets: String) {
        val language = ui.activity.getString(R.string.today_language)
        show(role = CollectionRole.Viewer, plant = ""","waterType":"Rain"""", language = language)
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("about")
        ui.onNodeWithText(about).performClick()
        ui.onNode(hasText(label) and hasText(gets)).assertExists()
        val other = runBlocking {
            val store = MemoryRecordStore()
            store.put("plants", """{"id":"${id(2)}","notes":"Blue pot","waterType":"Future"}""")
            PlantReader(store, MainSpaces.collection, TimeZone.UTC).page(id(2), language,
                id(98), CollectionRole.Viewer, TodayRecords.today)!!
        }
        ui.runOnIdle { state = state.copy(page = other) }
        // The second plant's facts are open, not merely folded away.
        ui.onNodeWithText("Blue pot").assertExists()
        ui.onNodeWithText(gets).assertDoesNotExist()
    }

    @Test
    fun aViewerCanReadSeparateHarvestUnitsAndTheYearUpdatesAtMidnight() {
        show(role = CollectionRole.Viewer)
        val rows = listOf(
            """{"id":"${id(61)}","plantId":"${id(1)}","kind":"Harvested","occurredOn":"2026-11-02","harvestUnit":"Grams","harvestAmount":40.5}""",
            """{"id":"${id(62)}","plantId":"${id(1)}","kind":"Harvested","occurredOn":"2026-12-03","harvestUnit":"Pieces","harvestAmount":1}""",
        )
        val profile = page(CollectionRole.Viewer, harvests = rows)
        ui.runOnIdle { state = state.copy(page = profile, today = LocalDate(2026,12,31)) }
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("harvest")
        val year = "This year: 40.5 g and 1 piece over 2 harvests"
        ui.onNode(hasText("Harvested") and hasText(year)).assertIsDisplayed()
        ui.runOnIdle { state = state.copy(today = LocalDate(2027,1,1)) }
        ui.onNodeWithText(year).assertDoesNotExist()
        ui.onNode(hasText("Harvested") and hasText("29 days ago", substring = true)).assertExists()
    }

    @Test
    @Config(qualifiers = "da-rDK-w320dp-h720dp", fontScale = 2f)
    fun theDanishHarvestWrapsAtDoubleSizeAndOnlyTheWeightBecomesOunces() {
        show(role = CollectionRole.Viewer, units = PlantFormUnits(inches = true, danish = true), language = "da")
        val profile = page(CollectionRole.Viewer, harvests = listOf(
            """{"id":"${id(61)}","plantId":"${id(1)}","kind":"Harvested","occurredOn":"2026-12-17","harvestUnit":"Grams","harvestAmount":28.349523125}""",
            """{"id":"${id(62)}","plantId":"${id(1)}","kind":"Harvested","occurredOn":"2026-12-17","harvestUnit":"Pieces","harvestAmount":2}""",
        ))
        ui.runOnIdle { state = state.copy(page = profile) }
        val year = "I år: 1,0 oz og 2 stk. fordelt på 2 gange"
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("harvest")
        ui.onNode(hasText("Høstet") and hasText(year)).assertExists()
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(year, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val layout = layouts.single()
        assertFalse(layout.didOverflowHeight)
        assertTrue(layout.lineCount > 0)
        for (i in 0 until layout.lineCount) {
            assertFalse(layout.isLineEllipsized(i))
            assertTrue(layout.getLineRight(i) - layout.getLineLeft(i) <= layout.size.width + 1)
        }
    }

    @Test
    fun aReferencePhotoIsShownApartFromTheDiaryAndOpens() = aReferencePhoto()

    @Test
    @Config(qualifiers = "en-rGB-w1000dp-h800dp")
    fun aReferencePhotoIsShownOnAWideScreenToo() = aReferencePhoto()

    /** The small photo, by what TalkBack says a tap on it does. */
    private val referencePhoto = SemanticsMatcher("opens a reference photo") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open reference photo"
    }

    private fun aReferencePhoto() {
        show(photo = """{"id":"${id(70)}","subjectType":"Plant","subjectId":"${id(1)}","isReference":true,
            "takenAt":"${day(-3)}T10:00:00Z","description":"A grown one in a shop"}""")
        // On a wide screen the diary has the second of the two columns.
        val list = ui.onAllNodes(hasScrollToIndexAction()).onLast()
        list.performScrollToNode(hasText("Reference · not this plant"))
        list.performScrollToNode(referencePhoto)
        ui.onNodeWithText("A grown one in a shop", substring = true).assertDoesNotExist()
        ui.onNode(referencePhoto).performClick()
        ui.onNodeWithText("A grown one in a shop", substring = true).assertExists()
        ui.onNodeWithContentDescription("Close photo").performClick()
        ui.onNodeWithText("A grown one in a shop", substring = true).assertDoesNotExist()
    }

    // Set to take the page out of the composition and put it back, as a turn of the phone saves and restores it
    private var pageShown by mutableStateOf(true)

    /** The page with a photo asked for from All photos, inside a holder that keeps it across being taken away. */
    private fun showHeld(openPhoto: String, vararg photoJson: String) {
        state = PlantPageState(PlantPagePhase.Ready, page(morePhotos = photoJson.toList()), TodayRecords.today)
        val photos = PagePhotos(app.media, MainSpaces.collection) { false }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme { CompositionLocalProvider(LocalUnsavedForms provides forms, LocalFormPlace provides FormPlace.Plants) {
                    val holder = rememberSaveableStateHolder()
                    if (pageShown) holder.SaveableStateProvider("plant") {
                        PlantPageScreen(state, true, "en", photos, actions,
                            PlantLinks({ asked += "back" }, R.string.plants_back, {}, {}, {}), openPhoto = openPhoto)
                    }
                    UnsavedFormsDialog(forms)
                } }
            }
        }
    }

    @Test
    fun aRestoredCareSheetSendsTheSameOpeningButANewVisitDoesNot() {
        showHeld("")
        button("Care").performClick()
        button("Log it").assertIsDisplayed().performClick()
        // The fake writer received the tap but never delivered its completion to the form.
        ui.runOnIdle { pageShown = false }
        ui.waitForIdle()
        ui.runOnIdle { pageShown = true }
        button("Log it").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(careOpenings[0], careOpenings[1]) }
        closeSheet()
        button("Care").performClick()
        button("Log it").assertIsDisplayed().performClick()
        ui.runOnIdle { assertTrue(careOpenings[2] != careOpenings[0]) }
    }

    @Test
    fun aPhotoAskedForFromAllPhotosOpensOnceAndStaysClosed() {
        showHeld(id(71),
            """{"id":"${id(70)}","subjectId":"${id(1)}","takenAt":"${day(-1)}T10:00:00Z","description":"Newest leaf"}""",
            """{"id":"${id(71)}","subjectId":"${id(1)}","takenAt":"${day(-3)}T10:00:00Z","description":"Oldest leaf"}""")
        // The viewer opens at the photo asked for, not at the cover
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Close photo").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Oldest leaf", substring = true).assertExists()
        ui.onNodeWithContentDescription("Close photo").performClick()
        ui.onNodeWithContentDescription("Close photo").assertDoesNotExist()
        ui.onNodeWithText("Oldest leaf", substring = true).assertDoesNotExist()
        // Away and back again, as a turn of the phone would save and restore the page: it stays closed
        pageShown = false
        ui.waitForIdle()
        pageShown = true
        ui.waitForIdle()
        ui.onNodeWithText("Fern").assertExists()
        ui.onNodeWithContentDescription("Close photo").assertDoesNotExist()
        ui.onNodeWithText("Oldest leaf", substring = true).assertDoesNotExist()
    }

    @Test
    fun aPhotoAskedForThatIsNotOnThePageOpensNothing() {
        showHeld(id(99),
            """{"id":"${id(70)}","subjectId":"${id(1)}","takenAt":"${day(-1)}T10:00:00Z","description":"Newest leaf"}""")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Fern").fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        // As on the web, nothing happens when the photo isn't on this page
        ui.onNodeWithContentDescription("Close photo").assertDoesNotExist()
        ui.onNodeWithText("Fern").assertExists()
    }

    @Test
    fun backWorksWhenThePageGetsReadyUnderTheFinger() {
        show()
        val ready = state
        state = PlantPageState(today = TodayRecords.today)
        val back = ui.onNodeWithContentDescription(app.getString(R.string.plants_back))
        back.performTouchInput { down(center) }
        ui.waitForIdle()

        state = ready
        ui.waitForIdle()
        back.performTouchInput { up() }
        ui.waitForIdle()

        assertEquals(listOf("back"), asked)
        ui.onNodeWithText("Fern").assertExists()
    }

    @Test
    fun aNoteStaysOpenWithItsTextUntilItIsSaved() {
        show()
        button("Note").performClick()
        button("Add note").assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).performTextInput("It flowers")
        button("Add note").performClick()
        assertEquals(listOf("note It flowers ${day(0)}"), asked)

        state = state.copy(busy = true)
        button("Add note").assertIsNotEnabled()
        state = state.copy(busy = false, problem = SaveProblem.Failed)
        ui.onNodeWithText("It couldn't be saved.", substring = true).assertIsDisplayed()
        ui.onNode(hasSetTextAction()).assertTextContains("It flowers")

        button("Add note").performClick()
        state = state.copy(problem = null, saved = JustSaved.Note, writes = 1)
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithText("The note is in the diary.").assertIsDisplayed()
        // The next one starts empty
        button("Note").performClick()
        button("Add note").assertIsNotEnabled()
    }

    @Test
    fun aFormOpenedWhileAnotherTapIsSavedStaysOpen() {
        show()
        ui.onNodeWithContentDescription("Watered today").performClick()
        button("Note").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Text")
        state = state.copy(writes = 1, saved = JustSaved.Watering(id(31), null))

        ui.onNode(hasSetTextAction()).assertTextContains("Text")
        assertEquals(listOf("water Watered"), asked)
    }

    @Test
    fun aMeterReadingNeedsItsNumber() {
        show()
        button("Care").performClick()
        button("Moisture reading").performScrollTo().performClick()
        button("Log it").assertIsNotEnabled()
        button("7").performScrollTo().performClick()
        button("Log it").performClick()

        assertEquals(listOf("care MoistureReading 7 ${day(0)}"), asked)
    }

    @Test
    fun aWateringJustLoggedCanBeUndone() {
        show()
        state = state.copy(saved = JustSaved.Watering(id(31), "Mix"), writes = 1)
        ui.onNodeWithText("Logged: Watered, with Mix").assertIsDisplayed()
        button("Undo").performClick()
        assertEquals(listOf("undo ${id(31)}"), asked)
    }

    @Test
    fun anEntryIsCorrectedFromItsTextAndDeletedOnlyAfterAQuestion() {
        show()
        menu("Note", "Correct entry")
        ui.onNode(hasSetTextAction()).assertTextContains("New leaf")
        ui.onNode(hasSetTextAction()).performTextReplacement("Two leaves")
        button("Save").performClick()
        state = state.copy(writes = 1)
        menu("Watered", "Delete entry")
        assertEquals(listOf("correct ${id(50)} Two leaves ${day(-1)}"), asked)
        ui.onNodeWithText("Keep it").performClick()
        menu("Watered", "Delete entry")
        ui.onNodeWithText("Delete").performClick()
        assertEquals("delete ${id(30)}", asked.last())
        assertEquals(2, asked.size)
    }

    @Test
    fun aCorrectionThatWasNotTouchedFollowsWhatAnotherDeviceSaves() {
        show()
        menu("Note", "Correct entry")
        state = state.copy(page = page(note = "Two leaves"))
        ui.onNode(hasSetTextAction()).assertTextContains("Two leaves")
        ui.pressBackInSheet()
        ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()

        menu("Watered", "Correct entry")
        state = state.copy(page = page(care = "Tap water"))
        button("Save").performClick()
        assertEquals(listOf("correct ${id(30)} Tap water"), asked)
    }

    @Test
    fun aCorrectionThatWasPutBackFollowsWhatAnotherDeviceSaves() {
        show()
        menu("Note", "Correct entry")
        ui.onNode(hasSetTextAction()).performTextReplacement("Two leaves")
        ui.onNode(hasSetTextAction()).performTextReplacement("New leaf")
        state = state.copy(page = page(note = "Three leaves"))
        ui.onNode(hasSetTextAction()).assertTextContains("Three leaves")
    }

    @Test
    fun aCorrectionSavesOnlyWhatWasChangedInIt() {
        show()
        menu("Note", "Correct entry")
        ui.onNode(hasSetTextAction()).performTextReplacement("Two leaves")
        // Another device gives the note another day
        state = state.copy(page = page(noted = -3))
        button("Save").performClick()
        assertEquals(listOf("correct ${id(50)} Two leaves ${day(-3)}"), asked)
    }

    @Test
    fun aCorrectionTypesAfterTheExistingNote() {
        show()
        menu("Note", "Correct entry")
        ui.onNode(hasSetTextAction()).performTextInput("!")
        ui.onNode(hasSetTextAction()).assertTextContains("New leaf!")
    }

    @Test
    fun aNoteAnsweredWithDoneSaysItCameBack() {
        show(comingBack = ""","comesBackOn":"2027-12-24","cameBackDoneOn":"2026-12-17"""")

        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Came back on 24 December 2027"))
        ui.onNodeWithText("Came back on 24 December 2027").assertExists()
        ui.onNodeWithText("Comes back on 24 December 2027").assertDoesNotExist()
    }

    @Test
    fun aViewerOnlyReads() {
        show(CollectionRole.Viewer)
        ui.onNodeWithText("New leaf").assertExists()
        for (gone in listOf("Care", "Watered")) ui.onNode(hasText(gone) and hasClickAction()).assertDoesNotExist()
        ui.onAllNodes(hasContentDescription("More about this entry", substring = true)).assertCountEquals(0)
    }

    @Test
    fun aPlantThatLeftCanGetANoteButNoCare() {
        show(plant = ""","status":"GivenAway"""")
        ui.onNodeWithText("Given away. The diary is still here.").assertExists()
        button("Note").assertExists()
        ui.onNode(hasText("Care") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun aPageThatCannotBeReadOffersToTryAgain() {
        show()
        state = PlantPageState(PlantPagePhase.Failed, today = TodayRecords.today)
        button("Try again").performClick()
        ui.onNodeWithContentDescription("Back to plants").performClick()
        assertEquals(listOf("retry", "back"), asked)
    }

    private fun await(what: SemanticsMatcher) = ui.waitUntil(15_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun whatIsTypedSurvivesTurningThePhoneAndIsSavedOnce() {
        runBlocking { app.records.open().saveLocal(listOf(record("plants", """{"id":"${id(1)}","nickname":"Fern"}"""))) }
        ui.onNodeWithText("Plants").performClick()
        await(hasText("Fern"))
        ui.onNodeWithText("Fern").performClick()
        await(hasText("Note") and hasClickAction())
        button("Note").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Half written")

        ui.activityRule.scenario.recreate()

        await(hasSetTextAction())
        ui.onNode(hasSetTextAction()).assertTextContains("Half written")
        button("Add note").performClick()
        await(hasText("The note is in the diary."))
        ui.onNodeWithText("Half written").assertExists()
        val notes = runBlocking { app.records.open().list(MainSpaces.collection, "timeline") }
        assertEquals(1, notes.size)
        assertTrue(notes.single().json.contains("Half written"))
    }

    @Test
    fun theRoomAndAYoungPlantOpenAndLeadBackToThePlant() {
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("places", """{"id":"${id(5)}","name":"Kitchen"}"""),
                record("plants", """{"id":"${id(1)}","nickname":"Fern","placeId":"${id(5)}"}"""),
                record("plants", """{"id":"${id(2)}","nickname":"Young","parentPlantId":"${id(1)}"}"""),
            ))
        }
        ui.onNodeWithText("Plants").performClick()
        await(hasText("Fern"))
        ui.onNodeWithText("Fern").performClick()
        await(hasContentDescription("Kitchen. Open the room"))
        ui.onNodeWithContentDescription("Kitchen. Open the room").performClick()
        await(hasText("Back"))
        ui.onNodeWithText("Back").performClick()

        await(hasText("About this plant"))
        ui.onNodeWithText("About this plant").performScrollTo().performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Young"))
        ui.onNodeWithText("Young").performClick()
        await(hasText("Grown from") or hasText("Nothing in the diary yet", substring = true))
        ui.onNodeWithContentDescription("Kitchen. Open the room").assertDoesNotExist()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        await(hasContentDescription("Kitchen. Open the room"))
    }

    @Test
    fun aFingerThatSlidesOffBackWhileThePageLoadsStaysOnThePage() {
        show()
        val ready = state
        state = PlantPageState(today = TodayRecords.today)
        val back = ui.onNodeWithContentDescription(app.getString(R.string.plants_back))
        back.performTouchInput {
            down(center)
            moveTo(Offset(center.x, height * 6f))
        }
        ui.waitForIdle()

        state = ready
        ui.waitForIdle()
        back.performTouchInput { up() }
        ui.waitForIdle()

        assertTrue(asked.isEmpty())
        ui.onNodeWithText("Fern").assertExists()
    }

    @Test
    fun backAsksBeforeACorrectionIsDropped() {
        show()
        menu("Note", "Correct entry")
        ui.onNode(hasSetTextAction()).performTextReplacement("Two leaves")
        ui.pressBackInSheet()
        ui.onNodeWithText("Leave without saving?").assertExists()
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("Two leaves")

        ui.pressBackInSheet()
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        assertTrue(asked.isEmpty())
        // What was dropped isn't there the next time
        menu("Note", "Correct entry")
        ui.onNode(hasSetTextAction()).assertTextContains("New leaf")
    }

    private fun closeSheet() {
        ui.pressBackInSheet()
        ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
    }

    /** The guard knows of something typed on the plant's page. */
    private fun keepsText() = "plant-note|${id(1)}" in forms.save()

    private fun tapBack() = ui.onNodeWithContentDescription(app.getString(R.string.plants_back)).performClick()

    @Test
    fun leavingThePageAsksAboutANoteWhoseSheetWasClosed() {
        show()
        button("Note").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Half written")
        closeSheet()
        tapBack()
        ui.onNodeWithText("Leave without saving?").assertExists()
        assertTrue(asked.isEmpty())
        ui.onNodeWithText("Keep editing").performClick()
        button("Note").performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("Half written")
        closeSheet()

        // The phone's own Back asks too
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Leave without saving?").assertExists()
        assertTrue(asked.isEmpty())
        ui.onNodeWithText("Leave").performClick()
        ui.runOnIdle { assertEquals(listOf("back"), asked) }
        ui.runOnIdle { assertFalse(keepsText()) }
    }

    @Test
    fun leavingThePageAsksAboutCareWhoseSheetWasClosed() {
        show()
        button("Note").performClick()
        closeSheet()
        tapBack()
        // Nothing was typed
        ui.runOnIdle { assertEquals(listOf("back"), asked) }
        button("Care").performClick()
        ui.onAllNodes(hasSetTextAction()).onLast().performScrollTo().performTextInput("Rain water")
        closeSheet()
        tapBack()
        ui.onNodeWithText("Leave without saving?").assertExists()
        assertEquals(listOf("back"), asked)
    }

    @Test
    fun openingTheBoxesForReadingsIsNothingToAskAbout() {
        show(plant = ""","medium":"Leca"""")
        button("Care").performClick()
        button("Add EC and pH").performScrollTo().performClick()
        ui.onNode(hasText("Add EC and pH")).assertDoesNotExist()
        closeSheet()
        ui.runOnIdle { assertFalse(keepsText()) }
        button("Care").performClick()
        button("Rotated").performScrollTo().performClick()
        ui.runOnIdle { assertTrue(keepsText()) }
        closeSheet()
        tapBack()
        ui.onNodeWithText("Leave without saving?").assertExists()
        assertTrue(asked.isEmpty())
    }

    @Test
    fun backWaitsWhileANoteIsBeingSaved() {
        show()
        button("Note").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("It flowers")
        button("Add note").performClick()
        state = state.copy(busy = true)
        closeSheet()
        asked.clear()
        tapBack()
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
        assertTrue(asked.isEmpty())

        // It wasn't saved, so now there is something to ask about
        state = state.copy(busy = false, problem = SaveProblem.Failed)
        ui.waitForIdle()
        tapBack()
        ui.onNodeWithText("Leave without saving?").assertExists()
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aCorrectionOfAnEntryDeletedElsewhereClosesAndSaysSo() {
        show()
        menu("Note", "Correct entry")
        ui.onNode(hasSetTextAction()).performTextReplacement("Two leaves")
        ui.runOnIdle { assertTrue(keepsText()) }
        state = state.copy(page = page(noteDeleted = true))
        ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("It wasn't saved, because the entry is no longer here.").assertExists()

        // Nothing of it is left to ask about
        ui.runOnIdle { assertFalse(keepsText()) }
        button("Note").performClick()
        ui.pressBackInSheet()
        ui.onNodeWithText("It wasn't saved, because the entry is no longer here.").assertDoesNotExist()
        assertTrue(asked.isEmpty())
    }

    @Test
    fun anUntouchedCorrectionOfAnEntryDeletedElsewhereJustCloses() {
        show()
        menu("Note", "Correct entry")
        state = state.copy(page = page(noteDeleted = true))
        ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("It wasn't saved, because the entry is no longer here.").assertDoesNotExist()
    }

    @Test
    fun backClosesACorrectionThatChangesNothing() {
        show()
        menu("Note", "Correct entry")
        ui.pressBackInSheet()
        ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
        assertTrue(asked.isEmpty())

        // Another device changed the note since, and the next correction starts from that
        state = state.copy(page = page(note = "Three leaves"))
        menu("Note", "Correct entry")
        ui.onNode(hasSetTextAction()).assertTextContains("Three leaves")
    }

    private fun box(label: String) = ui.onNode(hasSetTextAction() and hasText(label))

    @Test
    fun anOddLastBoxHasTheWholeRow() {
        show()
        state = state.copy(page = page(ownMeasure = "Longest aerial root"))
        button("Note").performClick()
        ui.onNodeWithText("Measure").performClick()
        box("Longest aerial root (cm)").performScrollTo().assertWidthIsAtLeast(340.dp)
    }

    @Test
    fun measurementsAreSentWithoutANote() {
        show()
        button("Note").performClick()
        ui.onNodeWithText("Measure").performClick()
        box("Height (cm)").performScrollTo().performTextInput("12.5")
        button("Add measurements").performClick()

        assertEquals(listOf("note  ${day(0)} Height=12.5"), asked)
    }

    @Test
    fun aWrongNumberIsSaidAtItsBoxAndNothingIsSent() {
        show()
        button("Note").performClick()
        ui.onNodeWithText("Measure").performClick()
        box("Leaves").performScrollTo().performTextInput("2.5")
        button("Add measurements").performClick()

        ui.onNodeWithText("A count has to be a whole number.", useUnmergedTree = true).assertExists()
        box("Leaves").assertIsFocused()
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aCorrectionCanMeasureToo() {
        show()
        menu("Note", "Correct entry")
        ui.onNodeWithText("Measure").performScrollTo().performClick()
        box("Width (cm)").performScrollTo().performTextInput("4")
        button("Save").performClick()

        assertEquals(listOf("correct ${id(50)} New leaf ${day(-1)} Width=4"), asked)
    }

    @Test
    fun aHelperWritesANoteAndIsNotOfferedToMeasure() {
        show(CollectionRole.Helper)
        button("Note").performClick()
        ui.onNode(hasSetTextAction()).assertExists()
        ui.onNodeWithText("Measure").assertDoesNotExist()
    }

    @Test
    fun aMeasurementSurvivesTurningThePhoneAndIsSavedOnce() {
        runBlocking { app.records.open().saveLocal(listOf(record("plants", """{"id":"${id(1)}","nickname":"Fern"}"""))) }
        ui.onNodeWithText("Plants").performClick()
        await(hasText("Fern"))
        ui.onNodeWithText("Fern").performClick()
        await(hasText("Note") and hasClickAction())
        button("Note").performClick()
        ui.onNodeWithText("Measure").performClick()
        box("Height (cm)").performScrollTo().performTextInput("12.5")

        ui.activityRule.scenario.recreate()

        await(hasText("Height (cm)"))
        box("Height (cm)").assertTextContains("12.5")
        button("Add measurements").performClick()
        await(hasText("The measurements are in the diary."))
        val saved = runBlocking { app.records.open().list(MainSpaces.collection, "measurements") }
        assertEquals(1, saved.size)
    }
}
