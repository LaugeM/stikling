package app.stikling.plants

import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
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
import app.stikling.account.Login
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.describe
import app.stikling.core.sync.CollectionRole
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
import org.junit.Assert.*
import org.robolectric.Shadows.shadowOf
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
    private val store: RecordStore = memory
    private val language get() = app.getString(R.string.today_language)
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
        override suspend fun describe() = PlantReader(store, active.space, TimeZone.UTC).describe(id(1), language)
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
        val photos = PagePhotos(app.media, active.space) { false }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                if (alive) {
                    CompositionLocalProvider(LocalSaveableStateRegistry provides registry, LocalOpenProblem provides problems) {
                        StiklingTheme {
                            PlantPageScreen(state, active.canLog, language, photos, actions, PlantLinks({ left++ }, R.string.plants_back, { opened += it }, {}, {},
                                edit = {}.takeIf { active.canEdit }, young = { opened += "young"; Unit }.takeIf { active.canEdit }, story = { }), space = active.space)
                        }
                    }
                }
            }
        }
        ui.waitForIdle()
    }

    private fun start() {
        session = PlantPageSession(store, object : Clock { override fun now() = TodayRecords.now }, TimeZone.UTC, language, id(1), active,
            isCurrent = { true }, saved = {}, changed = { state = session.state }, newId = { id(9000 + ++made) }, question = actions.question)
        runBlocking { session.load() }
        state = session.state
    }

    /** The phone is turned: the screen starts over from what it saved, and the session goes on. */
    private fun turn(restart: Boolean = false) {
        val saved = ui.runOnUiThread { registry.performSave() }
        ui.runOnUiThread { alive = false }
        ui.waitForIdle()
        if (restart) start()
        ui.runOnUiThread {
            registry = SaveableStateRegistry(saved) { true }
            alive = true
        }
        ui.waitForIdle()
    }

    private fun tappable(text: String) = ui.onNode(hasText(text) and hasClickAction())
    private fun tap(text: String) { tappable(text).performScrollTo().performClick(); ui.waitForIdle() }
    private fun menu(vararg rows: String) {
        ui.onNodeWithContentDescription(app.getString(R.string.plant_form_actions)).performClick()
        ui.waitForIdle()
        rows.forEach(::tap)
    }

    private fun watering(notes: String) = put("careLogs",
        """{"id":"${id(30)}","plantId":"${id(1)}","kind":"Watered","occurredOn":"${day(-2)}","notes":"$notes"}""")

    private fun button(res: Int) = tappable(app.getString(res))
    private fun hit(res: Int) = tap(app.getString(res))
    private fun openDescription() {
        menu()
        if (active.canEdit) hit(R.string.story_share_and_print)
        hit(R.string.plant_describe_menu)
    }

    private fun preview(expected: String) {
        ui.waitUntil(10000) { ui.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(expected).assertExists()
    }

    /** Inspect Android's local clipboard and the chooser intent held by Robolectric. No receiver is invoked. */
    private fun copyAndPrepare(expected: String) {
        preview(expected)
        hit(R.string.plant_describe_copy)
        assertEquals(expected, ui.activity.getSystemService(ClipboardManager::class.java)!!.primaryClip?.getItemAt(0)?.text?.toString())
        hit(R.string.plant_describe_share)
        val chooser = shadowOf(ui.activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val payload = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, payload.action)
        assertEquals("text/plain", payload.type)
        assertEquals(expected, payload.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(setOf(Intent.EXTRA_TEXT), payload.extras!!.keySet())
    }

    @Test fun anEditorCopiesAndPreparesPreciselyWhatWasReviewedWithoutNamesOfPlacesInLately() {
        active = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Editor)
        put("places", """{"id":"${id(20)}","name":"Secret hall","windows":["South"]}""")
        put("pots", """{"id":"${id(21)}","name":"Cup","group":"Inner"}""")
        put("soilMixes", """{"id":"${id(22)}","name":"Air mix","unit":"Parts","ingredients":[{"name":" bark ","amount":2},{"name":"grit","amount":1}]}""")
        put("placeReadings", """{"id":"${id(23)}","placeId":"${id(20)}","day":"${day(-1)}","lux":1200,"humidityPercent":60,"notes":"Secret note"}""")
        put("timeline", """{"id":"${id(24)}","subjectId":"${id(1)}","subjectType":"Plant","kind":"Change","occurredAt":"${day(-1)}T12:00:00Z","text":"Moved to Secret hall"}""")
        put("problems", """{"id":"${id(25)}","subjectId":"${id(1)}","startedOn":"${day(-5)}","signs":["Drooping"],"note":"Leaf curled"}""")
        put("problemUpdates", """{"id":"${id(26)}","problemId":"${id(25)}","occurredOn":"${day(-2)}","trend":"Better","did":["MovedIt"],"note":"Unfurled"}""")
        watering("Secret watering note")
        show(""","pricePaid":79.50,"origin":"Purchased","source":"Secret nursery","tags":["Trade"],"placeId":"${id(20)}","innerPotId":"${id(21)}","soilMixId":"${id(22)}","light":"Medium","likesWater":"DryPartly","likesHumidity":"High","lowestTemperature":7.5,"growingSeason":"Summer","restHow":"Drier","acquiredOn":"${day(-5)}" """)
        openDescription()
        val public = listOf("Fern", "Grows in: Soil, Cup. In Air mix (2 × bark, 1 × grit)", "Light: Medium light",
            "Where it stands: 1,200 lux, 60% · 16 Dec · South window",
            "Likes: Dry out partly · High humidity · down to 7.5 °C. Rests in winter, kept drier", "Watered 2 days ago",
            "Lately: arrived 5 days ago, moved yesterday", "Problem: Drooping, since 12 Dec (5 days). Leaf curled",
            "  15 Dec: Better. Moved it. Unfurled").joinToString("\n")
        copyAndPrepare(public)
        val privateLabels = listOf(R.string.plant_describe_part_room, R.string.plant_describe_part_came_from,
            R.string.plant_describe_part_price, R.string.plant_describe_part_tags)
        privateLabels.forEach { button(it).assertIsOff(); hit(it) }
        val optedIn = public.replace("Fern\n", "Fern\nRoom: Secret hall\n") + "\nPurchased · 12 Dec 2026 · Secret nursery\nPaid 79.5\nTags: Trade"
        turn(restart = true)
        copyAndPrepare(optedIn)
        hit(R.string.plant_actions_back)
        hit(R.string.story_share_and_print)
        hit(R.string.plant_describe_menu)
        preview(public)
        privateLabels.forEach { button(it).assertIsOff() }
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun privateSectionsAreOptInForAViewerInDanishAtDoubleSize() = danishReader(CollectionRole.Viewer)

    private fun danishReader(role: CollectionRole) {
        active = ActiveRecords(Login(null), id(98), id(99), role)
        show(""","origin":"Purchased","pricePaid":7.5,"source":"Private","light":"Medium","likesWater":"DryPartly","likesHumidity":"High","lowestTemperature":7.5,"acquiredOn":"${day(-2)}" """)
        openDescription()
        val expected = "Fern\nVokser i: Jord\nLys: Moderat lys\nKan lide: Må tørre lidt ud · Høj luftfugtighed · ned til 7,5 °C\nFor nylig: ankom for 2 dage siden"
        copyAndPrepare(expected)
        button(R.string.plant_describe_part_came_from).assertIsOff()
        val label = app.getString(R.string.plant_describe_part_lately)
        val layout = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
        val text = layout.single()
        assertTrue(text.lineCount > 0)
        assertFalse(text.didOverflowHeight)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
        hit(R.string.plant_describe_part_price)
        copyAndPrepare(expected + "\nBetalt 7,5")
    }

    @Test fun aHelperCanCopyAnEmptyPlantWithoutItsStaleGiftPriceOrHiddenParts() {
        active = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
        show(""","origin":"Unknown","pricePaid":77,"source":"   ","goodMonths":{"Repotting":[3]}""")
        openDescription()
        val initial = "Fern\nGrows in: Soil"
        copyAndPrepare(initial)
        listOf(R.string.plant_describe_part_light, R.string.plant_describe_part_likes, R.string.plant_describe_part_lately,
            R.string.plant_describe_part_came_from, R.string.plant_describe_part_price).forEach { button(it).assertDoesNotExist() }
        hit(R.string.plant_describe_part_name)
        hit(R.string.plant_describe_part_pot)
        preview("Tick at least one part.")
        button(R.string.plant_describe_copy).assertIsNotEnabled()
        button(R.string.plant_describe_share).assertIsNotEnabled()
    }

    @Test fun aSecondCollectionWithTheSameIdNeverInheritsThePriceTick() {
        show(""","pricePaid":100""")
        openDescription()
        preview("Fern\nGrows in: Soil")
        hit(R.string.plant_describe_part_price)
        preview("Fern\nGrows in: Soil\nPaid 100")
        active = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Viewer)
        put("plants", """{"id":"${id(1)}","nickname":"Other fern","pricePaid":200}""")
        start()
        copyAndPrepare("Other fern\nGrows in: Soil")
        button(R.string.plant_describe_part_price).assertIsOff()
    }

    @Test fun aKnownBotanicalAndEverydayNameDoesNotExposeTheNickname() {
        show(""","genus":"Monstera","species":"deliciosa" """)
        openDescription()
        copyAndPrepare("Monstera deliciosa (Swiss cheese plant)\nGrows in: Soil")
    }

    @Test fun anOfflineOwnerCanReopenTheSheetAfterChangingATick() {
        watering("")
        show()
        openDescription()
        copyAndPrepare("Fern\nGrows in: Soil\nWatered 2 days ago")
        hit(R.string.plant_describe_part_name)
        turn()
        copyAndPrepare("Grows in: Soil\nWatered 2 days ago")
    }
}
