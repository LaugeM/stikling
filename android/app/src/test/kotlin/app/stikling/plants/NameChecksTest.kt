package app.stikling.plants

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.care.CareKind
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.model.NameQualifier
import app.stikling.core.plants.DiaryCare
import app.stikling.core.plants.DiaryEntry
import app.stikling.core.plants.DiaryNote
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.page
import app.stikling.core.plantform.PlantAction
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.timeline.BringBackChoice
import app.stikling.core.today.NoteShown
import app.stikling.core.today.PlantCareEntry
import app.stikling.edits.FormQuestion
import app.stikling.plantform.FormPlace
import app.stikling.plantform.LocalFormPlace
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.UnsavedForms
import app.stikling.plantform.UnsavedFormsDialog
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.record
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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

/** The name checks against the in-memory store, with no Android. Today is Thursday 17 December 2026. */
class NameChecksTest {
    private val store = MemoryRecordStore()
    private val clock = object : Clock { override fun now(): Instant = TodayRecords.now }
    private var made = 0
    private var told = 0

    @Test
    fun aRestoredSheetCannotAppendItsNameCheckTwice() = runBlocking {
        store.put("plants", unsure)
        assertTrue(page().checkName(day(0), "key", null, id(71)))
        assertTrue(page().checkName(day(0), "key", null, id(71)))
        assertEquals(1, rows("nameChecks").size)
        assertTrue(page().checkName(day(0), "key", null, id(72)))
        assertEquals(2, rows("nameChecks").size)
    }

    private val unsure = """{"id":"${id(1)}","nickname":"Fern","nameQualifier":"Cf"}"""
    private val sure = """{"id":"${id(1)}","nickname":"Fern"}"""
    private val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
    private val viewer = ActiveRecords(Login(null), id(98), id(97), CollectionRole.Viewer)

    private fun photo(number: Int, plant: Int = 1, reference: Boolean = false) =
        """{"id":"${id(number)}","subjectType":"Plant","subjectId":"${id(plant)}","isReference":$reference}"""

    private suspend fun page(active: ActiveRecords = ActiveRecords()) = PlantPageSession(
        store, clock, TimeZone.UTC, "en", id(1), active,
        isCurrent = { true }, saved = { told++ }, newId = { id(9000 + ++made) },
    ).also { it.load() }

    private suspend fun rows(kind: String, space: RecordSpace = MainSpaces.collection) =
        store.list(space, kind).map { it.data }

    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    @Test
    fun aCheckIsAppendedAsANewRowAndEarlierChecksAreKept() = runBlocking {
        store.put("plants", unsure)
        val page = page()

        assertTrue(page.checkName(day(0), "key", null))
        assertTrue(page.checkName(day(-2), " SELLERTAG ", null))
        assertTrue(page.checkName(day(-3), "unexpected", null))

        // Every check is a fresh row; the earlier ones are not touched
        val checks = rows("nameChecks")
        assertEquals(setOf(id(9001), id(9002), id(9003)), checks.map { it.text("id") }.toSet())
        val first = checks.single { it.text("id") == id(9001) }
        assertEquals(id(1), first.text("plantId"))
        assertEquals(day(0).toString(), first.text("checkedOn"))
        assertEquals("key", first.text("how"))
        assertEquals(null, first.text("photoId"))
        assertEquals("sellerTag", checks.single { it.text("id") == id(9002) }.text("how"))
        assertEquals("other", checks.single { it.text("id") == id(9003) }.text("how"))

        assertEquals(JustSaved.NameCheck(false), page.state.saved)
        assertEquals(3, page.state.writes)
        assertEquals(3, told)
        val history = page.state.nameChecks!!
        assertTrue(history.needsChecking)
        assertEquals(listOf(day(0), day(-2), day(-3)), history.checks.map { it.checkedOn })
    }

    @Test
    fun aCheckOfANameThatIsSureNowIsNotSaved() = runBlocking {
        store.put("plants", sure)
        val page = page()

        assertFalse(page.state.nameChecks!!.shown)
        assertFalse(page.checkName(day(0), "key", null))
        assertEquals(SaveProblem.NameChanged, page.state.problem)
        assertTrue(rows("nameChecks").isEmpty())
        assertEquals(0, page.state.writes)
        assertEquals(0, told)
    }

    @Test
    fun aCheckFromTomorrowOrWithABadPhotoIdIsRefused() = runBlocking {
        store.put("plants", unsure)
        val page = page()

        assertFalse(page.checkName(day(1), "key", null))
        assertEquals(SaveProblem.Refused, page.state.problem)
        assertFalse(page.checkName(day(0), "key", "not a guid"))
        assertEquals(SaveProblem.Refused, page.state.problem)
        assertTrue(rows("nameChecks").isEmpty())
        assertEquals(0, page.state.writes)
    }

    @Test
    fun thePlantsOwnPhotoIsKeptAsEvidenceAndAnotherOnesIsLeftOff() = runBlocking {
        store.put("plants", unsure)
        store.put("photos", photo(2), photo(3, plant = 2), photo(4, reference = true))
        val page = page()

        assertTrue(page.checkName(day(0), "key", id(2)))
        assertEquals(JustSaved.NameCheck(false), page.state.saved)
        assertTrue(page.checkName(day(-1), "key", id(3)))
        assertEquals(JustSaved.NameCheck(true), page.state.saved)
        assertTrue(page.checkName(day(-2), "key", id(4)))
        assertEquals(JustSaved.NameCheck(true), page.state.saved)

        val checks = rows("nameChecks")
        assertEquals(id(2), checks.single { it.text("checkedOn") == day(0).toString() }.text("photoId"))
        assertEquals(null, checks.single { it.text("checkedOn") == day(-1).toString() }.text("photoId"))
        assertEquals(null, checks.single { it.text("checkedOn") == day(-2).toString() }.text("photoId"))
    }

    @Test
    fun aHelperAndAViewerCannotCheckTheName() = runBlocking {
        for (who in listOf(helper, viewer)) {
            store.saveLocal(listOf(record("plants", unsure, who.space)))
            val page = page(active = who)

            assertFalse(page.checkName(day(0), "key", null))
            assertEquals(SaveProblem.Refused, page.state.problem)
            assertTrue(rows("nameChecks", who.space).isEmpty())
            assertEquals(0, page.state.writes)
        }
    }

    @Test
    fun theHistoryIsNewestFirstAndSkipsDeletedAndOtherPlantsChecks() = runBlocking {
        store.put("plants", unsure)
        store.put("nameChecks",
            """{"id":"${id(10)}","plantId":"${id(1)}","checkedOn":"${day(-1)}","how":"key","createdAt":"2026-12-01T10:00:00Z"}""",
            """{"id":"${id(11)}","plantId":"${id(1)}","checkedOn":"${day(-1)}","how":"person","createdAt":"2026-12-02T10:00:00Z"}""",
            """{"id":"${id(12)}","plantId":"${id(1)}","checkedOn":"${day(-1)}","how":"other","createdAt":"2026-12-01T10:00:00Z"}""",
            """{"id":"${id(13)}","plantId":"${id(1)}","checkedOn":"${day(-3)}","how":"key","createdAt":"2026-12-03T10:00:00Z"}""",
            """{"id":"${id(14)}","plantId":"${id(2)}","checkedOn":"${day(0)}","how":"key"}""",
            """{"id":"${id(15)}","plantId":"${id(1)}","checkedOn":"${day(0)}","how":"key","deletedAt":"2026-12-10T10:00:00Z"}""")
        val page = page()

        val history = page.state.nameChecks!!
        assertTrue(history.needsChecking)
        assertTrue(history.shown)
        assertEquals(listOf(id(11), id(12), id(10), id(13)), history.checks.map { it.id })
        assertEquals(id(11), history.latest?.id)
        assertEquals("person", history.latest?.how)
    }

    @Test
    fun aSureNameWithKeptChecksStillShowsThem() = runBlocking {
        store.put("plants", sure)
        store.put("nameChecks", """{"id":"${id(10)}","plantId":"${id(1)}","checkedOn":"${day(-1)}","how":"key"}""")
        val page = page()

        val history = page.state.nameChecks!!
        assertFalse(history.needsChecking)
        assertTrue(history.shown)
        assertEquals(1, history.checks.size)
    }

    @Test
    fun onlyAnUnsureNameNeedsCheckingAndUnknownWaysReadAsOther() {
        assertTrue(NameChecks.needsChecking(NameQualifier.Cf))
        assertTrue(NameChecks.needsChecking(NameQualifier.Aff))
        assertTrue(NameChecks.needsChecking(NameQualifier.Sp))
        assertFalse(NameChecks.needsChecking(NameQualifier.Unknown))
        assertFalse(NameChecks.needsChecking(null))

        assertEquals("sellerTag", NameChecks.knownHow(" SELLERTAG "))
        assertEquals("key", NameChecks.knownHow("Key"))
        assertEquals("other", NameChecks.knownHow("unexpected"))
        assertEquals(null, NameChecks.knownHow(null))
        assertEquals(null, NameChecks.knownHow("  "))
    }
}

/** The name check panel and sheet on the plant page. No photos can be read here, so thumbnails say so. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NameChecksScreenTest {
    private val submissions = mutableListOf<String>()
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val asked = mutableListOf<String>()
    private val forms = UnsavedForms({})
    private var state by mutableStateOf(PlantPageState(today = TodayRecords.today))

    private val actions = object : PlantPageActions {
        override fun retry() { asked += "retry" }
        override fun messageSeen() { state = state.copy(saved = null, problem = null) }
        override fun water(kind: CareKind) = Unit
        override fun undoWatering(logId: String) = Unit
        override fun addNote(text: String, day: LocalDate, measures: MeasureDraft, id: String, bringBack: BringBackChoice, picked: List<JsonObject>) = Unit
        override fun checkName(day: LocalDate, how: String?, photoId: String?, opening: String) { submissions += opening; asked += "check $day $how $photoId" }
        override fun logCare(entry: PlantCareEntry, opening: String) = Unit
        override fun logReservoir(level: Int, day: LocalDate, notes: String?, opening: String) = Unit
        override val question = FormQuestion()
        override fun correcting(entryId: String?) = Unit
        override fun correctCare(logId: String, was: (DiaryCare) -> PlantCareEntry, correct: (DiaryCare) -> PlantCareEntry) = Unit
        override fun correctNote(entryId: String, measures: MeasureDraft, bringBack: (DiaryNote) -> BringBackChoice?, was: NoteShown, picked: List<JsonObject>?, correct: (DiaryNote, LocalDate) -> Pair<String?, LocalDate>) = Unit
        override fun delete(entry: DiaryEntry) = Unit
        override fun setStatus(changes: JsonObject) = Unit
        override fun leaving(open: Boolean) = Unit
        override fun leave(form: PlantDeparture) = Unit
        override fun act(action: PlantAction) = Unit
        override fun offers() = Unit
    }

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun show(checks: NameCheckHistory?, edit: Boolean = true, plant: String = "", photo: String? = null,
        saved: JustSaved? = null, problem: SaveProblem? = null) {
        val store = MemoryRecordStore()
        val page = runBlocking {
            store.put("plants", """{"id":"${id(1)}","nickname":"Fern"$plant}""")
            if (photo != null) store.put("photos", photo)
            PlantReader(store, MainSpaces.collection, TimeZone.UTC).page(id(1), "en", id(98), CollectionRole.Editor, TodayRecords.today)!!
        }
        state = PlantPageState(PlantPagePhase.Ready, page, TodayRecords.today, saved = saved, problem = problem, nameChecks = checks)
        val photos = PagePhotos(app.media, MainSpaces.collection) { false }
        val editLink: (() -> Unit)? = if (edit) ({ asked += "edit" }) else null
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme { CompositionLocalProvider(LocalUnsavedForms provides forms, LocalFormPlace provides FormPlace.Plants) {
                    PlantPageScreen(state, true, "en", photos, actions,
                        PlantLinks({ asked += "back" }, R.string.plants_back, {}, {}, {}, editLink))
                    UnsavedFormsDialog(forms)
                } }
            }
        }
    }

    private fun button(text: String) = ui.onNode(hasText(text) and hasClickAction())

    @Test
    fun anEditorIsInvitedToCheckAnUnsureName() {
        show(NameCheckHistory(true, emptyList()), plant = ",\"nameQualifier\":\"Cf\"")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Not checked yet"))
        ui.onNodeWithText("Name check").assertExists()
        button("Check the name").assertExists()
    }

    @Test
    fun thePanelIsHiddenWhenTheNameIsSureAndNoCheckIsKept() {
        show(NameCheckHistory(false, emptyList()))
        // The panel would be the second item, on the first screen, so it is composed now if it is there at all
        ui.onAllNodesWithText("Name check").assertCountEquals(0)
        ui.onAllNodesWithText("Not checked yet").assertCountEquals(0)
        ui.onAllNodesWithText("Check the name").assertCountEquals(0)
    }

    @Test
    fun aReaderSeesTheLatestCheckButNotTheLink() {
        show(NameCheckHistory(true, listOf(NameCheckRow(id(80), day(-2), "key", null, null))), edit = false,
            plant = ",\"nameQualifier\":\"Cf\"")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Last checked", substring = true))
        ui.onNodeWithText("A key", substring = true).assertExists()
        ui.onAllNodesWithText("All checks (1)").assertCountEquals(1)
        ui.onAllNodesWithText("Check the name").assertCountEquals(0)
    }

    @Test
    fun theHistoryUnfoldsAndAMissingPhotoIsSaid() {
        show(NameCheckHistory(true, listOf(
            NameCheckRow(id(80), day(-1), "key", null, null),
            NameCheckRow(id(81), day(-3), "person", id(71), null),
        )), plant = ",\"nameQualifier\":\"Cf\"")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("All checks (2)"))
        // The older check is folded away until the history is opened
        ui.onAllNodesWithText("Someone who knows", substring = true).assertCountEquals(0)
        button("All checks (2)").performClick()
        ui.onNodeWithText("Someone who knows", substring = true).assertExists()
        ui.onNodeWithText("The photo is no longer here").assertExists()
    }

    @Test
    fun retryingTheSameSheetKeepsItsKeyButChangingTheMethodIsANewEntry() {
        show(NameCheckHistory(true, emptyList()), plant = ",\"nameQualifier\":\"Cf\"")
        button("Check the name").performScrollTo().performClick()
        button("Save").performClick()
        // The fake got the first request but returned no completion; the sheet stays open.
        button("Save").performClick()
        ui.runOnIdle { assertEquals(submissions[0], submissions[1]) }
        ui.onNodeWithText("A key").performClick()
        button("Save").performClick()
        ui.runOnIdle { assertTrue(submissions[0] != submissions[2]) }
    }

    @Test
    fun theFormSavesADayAWayAndAnEvidencePhoto() {
        show(NameCheckHistory(true, emptyList()), plant = ",\"nameQualifier\":\"Cf\"",
            photo = """{"id":"${id(70)}","subjectType":"Plant","subjectId":"${id(1)}","takenAt":"${day(-3)}T10:00:00Z"}""")
        button("Check the name").performScrollTo()
        button("Check the name").performClick()
        ui.onNodeWithText("Day checked").assertExists()
        ui.onNodeWithText("How it was checked").assertExists()
        ui.onNodeWithText("Evidence photo (optional)").assertExists()
        ui.onNodeWithText("The name itself stays as it is. Every check is kept.").assertExists()
        button("Save").assertIsEnabled()

        ui.onNodeWithText("A key").performClick()
        ui.onNodeWithContentDescription("Evidence photo 1", substring = true).performScrollTo().performClick()
        button("Save").performClick()
        assertEquals(listOf("check ${day(0)} key ${id(70)}"), asked)
    }

    @Test
    fun aNameThatBecameSureIsSaidAndNothingIsSaved() {
        show(NameCheckHistory(true, emptyList()), plant = ",\"nameQualifier\":\"Cf\"")
        button("Check the name").performScrollTo()
        button("Check the name").performClick()
        state = state.copy(problem = SaveProblem.NameChanged)
        ui.onNodeWithText("The name is not unsure any more, so nothing was saved.").assertExists()
    }

    @Test
    fun theSavedLineSaysTheCheckIsSaved() {
        show(NameCheckHistory(true, emptyList()), plant = ",\"nameQualifier\":\"Cf\"", saved = JustSaved.NameCheck(false))
        ui.onNodeWithText("The check is saved.").assertExists()
        state = state.copy(saved = JustSaved.NameCheck(true))
        ui.onNodeWithText("That photo is no longer here, so the check was saved without it.").assertExists()
    }
}
