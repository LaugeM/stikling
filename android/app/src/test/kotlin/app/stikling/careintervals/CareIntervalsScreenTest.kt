package app.stikling.careintervals

import app.stikling.Restart
import app.stikling.scrollFar
import app.stikling.assertKept
import app.stikling.awaitNode
import app.stikling.settle
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.model.Plant
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.CareGroupUi
import app.stikling.today.CareItemUi
import app.stikling.today.TodayUi
import app.stikling.today.SectionUi
import app.stikling.today.RowUi
import app.stikling.core.care.CareKind
import app.stikling.today.TodayRecords
import app.stikling.today.Thumb
import app.stikling.today.ThumbKind
import app.stikling.today.TodayScreen
import app.stikling.today.careData
import app.stikling.today.ready
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.time.Clock
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CareIntervalsScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val space = MainSpaces.collection
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private val plant1 = TodayRecords.id(1)
    private val plant2 = TodayRecords.id(2)
    private val feed1 = TodayRecords.id(20)
    private val interval1 = TodayRecords.id(60)
    private val ownWater = TodayRecords.id(42)

    private fun JsonObject.hasValue(key: String) = this[key].let { it != null && it !is JsonNull }
    private val kotlinx.serialization.json.JsonElement?.string: String?
        get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun store(vararg rows: Pair<String, String>): MemoryRecordStore {
        val s = MemoryRecordStore()
        runBlocking {
            s.saveLocal(rows.map { (kind, json) -> RawRecord.read(space, kind, json) })
        }
        return s
    }

    private fun waitFor(text: String) {
        app.waitUntil(5_000) { app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Presses a button once it can be pressed: a tick or an Undo is stored a moment before the card shows it. */
    private fun press(text: String) {
        app.waitUntil(5_000) { app.onAllNodes(hasText(text) and isEnabled() and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText(text).assertIsDisplayed().performClick()
    }

    @Test
    fun emptyListAndReadOnlyRoles() {
        val empty = MemoryRecordStore()
        // Editor sees Add button
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(space),
                        active = ActiveRecords(),
                        openStore = { empty },
                        language = "en",
                        isCurrent = { true },
                        saved = {},
                        onBack = {},
                        clock = clock,
                        zone = TimeZone.UTC,
                    )
                }
            }
        }
        waitFor("No intervals yet.")
        app.onNodeWithText("Add an interval").assertIsDisplayed()

        // Helper sees read-only list without Add button and cannot open edit form
        val populated = store(
            "plants" to """{"id":"$plant1","nickname":"Fern"}""",
            "careIntervals" to """{"id":"$interval1","kind":"Fertilised","every":2,"unit":"Weeks","scope":"Everywhere","startsOn":"2026-12-01","createdAt":"2026-12-01T10:00:00Z"}""",
        )
        val helper = ActiveRecords(Login(TodayRecords.id(7), "c"), TodayRecords.id(7), "c", CollectionRole.Helper)
        val helperStore = MemoryRecordStore().also { s ->
            runBlocking {
                s.saveLocal(populated.list(space, "plants").map { RawRecord.read(helper.space, "plants", it.json) })
                s.saveLocal(populated.list(space, "careIntervals").map { RawRecord.read(helper.space, "careIntervals", it.json) })
            }
        }
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(helper.space),
                        active = helper,
                        openStore = { helperStore },
                        language = "en",
                        isCurrent = { true },
                        saved = {},
                        onBack = {},
                        clock = clock,
                        zone = TimeZone.UTC,
                    )
                }
            }
        }
        waitFor("Fertilise")
        app.onNodeWithText("Every 2 weeks · All plants (1)").assertIsDisplayed()
        app.onNodeWithText("Add an interval").assertDoesNotExist()
        app.onNodeWithText("Fertilise").performClick()
        app.onNodeWithText("Edit interval").assertDoesNotExist()
    }

    @Test
    fun createEditAndDeleteIntervalThroughTheForm() {
        val s = store(
            "plants" to """{"id":"$plant1","nickname":"Fern","tags":["Tropical"]}""",
            "plants" to """{"id":"$plant2","nickname":"Fig","tags":["Tropical"]}""",
            "feeds" to """{"id":"$feed1","name":"Aroid feed","products":[]}""",
        )
        var syncCalls = 0
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(space),
                        active = ActiveRecords(),
                        openStore = { s },
                        language = "en",
                        isCurrent = { true },
                        saved = { syncCalls++ },
                        onBack = {},
                        clock = clock,
                        zone = TimeZone.UTC,
                    )
                }
            }
        }
        waitFor("Add an interval")
        app.onNodeWithText("Add an interval").performClick()
        waitFor("What")

        // Pick Pruned, change Every to 3, pick Tag -> Tropical, type Notes, save.
        app.onNodeWithText("Pruned").performScrollTo().performClick()
        app.onNodeWithText("Every").performScrollTo().performTextClearance()
        app.onNodeWithText("Every").performTextInput("3")
        app.onNodeWithText("A tag").performScrollTo().performClick()
        app.onNodeWithText("Tropical").performScrollTo().performClick()
        app.onNode(hasText("Notes") and hasSetTextAction()).performScrollTo().performTextInput("Sharp shears")
        app.onNodeWithText("Add interval").performScrollTo().performClick()

        // The form's Pruned chip holds "Prune" too, so wait for the line only the list has
        waitFor("Every 3 weeks · Tropical tag (2 plants)")
        app.onNodeWithText("Every 3 weeks · Tropical tag (2 plants)").assertIsDisplayed()
        assertTrue(syncCalls >= 1)
        val saved = runBlocking { s.list(space, RecordKinds.careIntervals.name).single() }
        assertEquals("Pruned", saved.data["kind"].string)
        assertEquals("Tropical", saved.data["tag"].string)
        assertEquals("Sharp shears", saved.data["notes"].string)

        // Open to edit and delete with confirmation.
        app.onNodeWithText("Prune").performClick()
        waitFor("Edit interval")
        app.onNodeWithText("Delete").performScrollTo().performClick()
        waitFor("Delete this interval? Nothing logged is changed.")
        app.onNodeWithText("Delete").performScrollTo().performClick()

        waitFor("No intervals yet.")
        val afterDelete = runBlocking { s.find(RecordKey(space, RecordKinds.careIntervals.name, saved.key.id))!! }
        assertTrue(afterDelete.data.hasValue("deletedAt"))
    }

    @Test
    fun databaseErrorOnSaveKeepsWhatWasTypedAndShowsOrdinaryError() {
        val backing = store("plants" to """{"id":"$plant1","nickname":"Fern"}""")
        val failingSave = object : RecordStore by backing {
            override suspend fun saveLocal(records: List<RawRecord>) {
                throw IllegalStateException("disk full")
            }
        }
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(space),
                        active = ActiveRecords(),
                        openStore = { failingSave },
                        language = "en",
                        isCurrent = { true },
                        saved = {},
                        onBack = {},
                        clock = clock,
                        zone = TimeZone.UTC,
                    )
                }
            }
        }
        waitFor("Add an interval")
        app.onNodeWithText("Add an interval").performClick()
        waitFor("What")
        app.onNode(hasText("Notes") and hasSetTextAction()).performScrollTo().performTextInput("Do not lose this")
        app.onNodeWithText("Add interval").performScrollTo().performClick()

        waitFor("Couldn't save the interval. What you typed is still here.")
        app.onNodeWithText("Do not lose this").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "en-rGB-w412dp-h600dp")
    fun aNewerVersionIsAskedAboutAboveSaveAndTheAnswerIsSaved() {
        val stored = """{"id":"$interval1","kind":"Pruned","every":2,"unit":"Weeks","scope":"Everywhere","notes":"Old","startsOn":"2026-12-01","updatedAt":"2026-12-01T10:00:00Z"}"""
        val s = store("plants" to """{"id":"$plant1","nickname":"Fern"}""", "careIntervals" to stored)
        fun show() = app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(space), active = ActiveRecords(), openStore = { s }, language = "en",
                        isCurrent = { true }, saved = {}, onBack = {}, clock = clock, zone = TimeZone.UTC,
                    )
                }
            }
        }
        show()
        waitFor("All plants (1)")
        app.onNodeWithText("All plants (1)", substring = true).performClick()
        waitFor("Edit interval")
        app.onNode(hasText("Notes") and hasSetTextAction()).performScrollTo().performTextClearance()
        app.onNode(hasText("Notes") and hasSetTextAction()).performTextInput("Typed here")
        runBlocking { s.saveLocal(listOf(RawRecord.read(space, "careIntervals", stored.replace("Old", "From elsewhere")))) }

        app.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("There is a newer version")
        app.settle()
        app.onNodeWithText("There is a newer version").assertIsDisplayed()
        // A screen reader is taken to the question, as on the web
        app.awaitNode(hasText("There is a newer version") and isFocused())

        // Nothing is picked beforehand, and saving without an answer says so and saves nothing
        app.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("You haven't chosen here yet.")
        app.settle()
        app.onNodeWithText("You haven't chosen here yet.").assertIsDisplayed()
        app.awaitNode(hasText("Notes") and isFocused())

        app.activityRule.scenario.recreate()
        show()
        waitFor("There is a newer version")
        app.onNodeWithText("From elsewhere").performScrollTo().performClick()
        app.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("Add an interval")
        val after = runBlocking { s.find(RecordKey(space, "careIntervals", interval1))!!.data }
        assertEquals("From elsewhere", after["notes"].string)
    }

    @Test
    fun oneMovedElsewhereToARoomThatIsGoneShowsTheRoomItAsksFor() {
        val room = TodayRecords.id(70)
        val stored = """{"id":"$interval1","kind":"Pruned","every":2,"unit":"Weeks","scope":"Everywhere","startsOn":"2026-12-01","updatedAt":"2026-12-01T10:00:00Z"}"""
        val s = store("plants" to """{"id":"$plant1","nickname":"Fern"}""", "careIntervals" to stored)
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(space), active = ActiveRecords(), openStore = remember { { s } }, language = "en",
                        isCurrent = { true }, saved = {}, onBack = {}, clock = clock, zone = TimeZone.UTC,
                    )
                }
            }
        }
        waitFor("All plants (1)")
        app.onNodeWithText("All plants (1)", substring = true).performClick()
        waitFor("Edit interval")
        app.onNode(hasText("Notes") and hasSetTextAction()).performScrollTo().performTextInput("Typed here")
        runBlocking {
            s.saveLocal(listOf(
                RawRecord.read(space, "places", """{"id":"$room","name":"Sunroom","deletedAt":"2026-12-02T10:00:00Z"}"""),
                RawRecord.read(space, "careIntervals", stored.replace("\"Everywhere\"", "\"Room\",\"placeId\":\"$room\"")),
            ))
        }

        app.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("Pick the room it covers.")
        app.settle()

        app.onNodeWithText("Pick the room it covers.").assertIsDisplayed()
        app.onNodeWithText("+ New room").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun oneDeletedElsewhereKeepsItsFormAndAsks() {
        val stored = """{"id":"$interval1","kind":"Pruned","every":2,"unit":"Weeks","scope":"Everywhere","startsOn":"2026-12-01","updatedAt":"2026-12-01T10:00:00Z"}"""
        val s = store("plants" to """{"id":"$plant1","nickname":"Fern"}""", "careIntervals" to stored)
        var revision by mutableStateOf(0L)
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(space, revision), active = ActiveRecords(), openStore = remember { { s } },
                        language = "en", isCurrent = { true }, saved = {}, onBack = {}, clock = clock, zone = TimeZone.UTC,
                    )
                }
            }
        }
        waitFor("All plants (1)")
        app.onNodeWithText("All plants (1)", substring = true).performClick()
        waitFor("Edit interval")
        app.onNode(hasText("Notes") and hasSetTextAction()).performScrollTo().performTextInput("Halfway through")
        runBlocking { s.saveLocal(listOf(RawRecord.read(space, "careIntervals", stored.dropLast(1) + ""","deletedAt":"2026-12-02T10:00:00Z"}"""))) }
        revision = 1
        app.waitUntil(5_000) { app.onAllNodesWithText("Delete").fetchSemanticsNodes().isEmpty() }

        app.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("This was deleted somewhere else")
        press("Undo the deletion and save")
        waitFor("Add an interval")
        val after = runBlocking { s.find(RecordKey(space, "careIntervals", interval1))!!.data }
        assertEquals("Halfway through", after["notes"].string)
        assertEquals(false, after.hasValue("deletedAt"))
    }

    @Test
    fun turningThePhoneWhileSavingAddsOneIntervalAndClosesTheForm() {
        val backing = store("plants" to """{"id":"$plant1","nickname":"Fern"}""")
        val gate = CompletableDeferred<Unit>()
        val slowSave = object : RecordStore by backing {
            override suspend fun saveLocal(records: List<RawRecord>) {
                gate.await()
                backing.saveLocal(records)
            }
        }
        fun show() = app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(space),
                        active = ActiveRecords(),
                        openStore = { slowSave },
                        language = "en",
                        isCurrent = { true },
                        saved = {},
                        onBack = {},
                        clock = clock,
                        zone = TimeZone.UTC,
                    )
                }
            }
        }
        show()
        waitFor("Add an interval")
        app.onNodeWithText("Add an interval").performClick()
        waitFor("What")
        app.onNodeWithText("Add interval").performScrollTo().performClick()

        app.activityRule.scenario.recreate()
        show()
        waitFor("What")
        // The first save still runs, so a second tap has nothing to press
        app.onNodeWithText("Add interval").performScrollTo().assertIsNotEnabled()

        gate.complete(Unit)
        waitFor("All plants (1)")
        app.onNodeWithText("Edit interval").assertDoesNotExist()
        assertEquals(1, runBlocking { backing.list(space, RecordKinds.careIntervals.name).size })
    }

    @Test
    fun aChangeInTheCollectionLeavesTheOpenFormInPlaceWhileItReads() {
        val backing = store("plants" to """{"id":"$plant1","nickname":"Fern"}""")
        var gate: CompletableDeferred<Unit>? = null
        var revision by mutableStateOf(0L)
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(space, revision),
                        active = ActiveRecords(),
                        openStore = remember { { gate?.await(); backing } },
                        language = "en",
                        isCurrent = { true },
                        saved = {},
                        onBack = {},
                        clock = clock,
                        zone = TimeZone.UTC,
                    )
                }
            }
        }
        waitFor("Add an interval")
        app.onNodeWithText("Add an interval").performClick()
        waitFor("What")
        app.onNode(hasText("Notes") and hasSetTextAction()).performScrollTo().performTextInput("Halfway through")

        val held = CompletableDeferred<Unit>()
        gate = held
        revision = 1
        app.waitForIdle()
        app.onNode(hasText("Notes") and hasSetTextAction()).assertExists()
        held.complete(Unit)
    }

    @Test
    fun unreadableRecordShowsOrdinaryErrorOnList() {
        val corrupt = store("careIntervals" to """{"id":"$interval1","scope":"UnknownScope"}""")
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(space),
                        active = ActiveRecords(),
                        openStore = { corrupt },
                        language = "en",
                        isCurrent = { true },
                        saved = {},
                        onBack = {},
                        clock = clock,
                        zone = TimeZone.UTC,
                    )
                }
            }
        }
        waitFor("Care intervals couldn't be read.")
        app.onNodeWithText("Try again").assertIsDisplayed()
    }

    @Test
    fun offIntervalOnlyOffersDelete() {
        val s = store(
            "ownCareKinds" to """{"id":"$ownWater","name":"Bottom water","countsAs":"Watered"}""",
            "careIntervals" to """{"id":"$interval1","kind":"Rotated","ownKindId":"$ownWater","every":1,"unit":"Weeks","scope":"Everywhere","startsOn":"2026-12-01"}""",
        )
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(space),
                        active = ActiveRecords(),
                        openStore = { s },
                        language = "en",
                        isCurrent = { true },
                        saved = {},
                        onBack = {},
                        clock = clock,
                        zone = TimeZone.UTC,
                    )
                }
            }
        }
        waitFor("Off: Bottom water now counts as a watering")
        app.onNodeWithText("Bottom water").performClick()
        waitFor("Watering stays with the watering reminder, so this interval does nothing. You can delete it.")
        app.onNodeWithText("Save").assertDoesNotExist()
        app.onNodeWithText("Delete").assertIsDisplayed()
    }

    /** Today with the care group of the two ferns, ticking into [s]. */
    private fun showCareToday(s: MemoryRecordStore) {
        val ui = careData(2).copy(
            plants = listOf(
                Plant(plant1, nickname = "Fern 1"),
                Plant(plant2, nickname = "Fern 2"),
            ),
        ).ready()
        val session = TodayCareSession({ s }, clock, TimeZone.UTC)

        app.activityRule.scenario.onActivity {
            it.setContent {
                val scope = rememberCoroutineScope()
                var careState by remember { mutableStateOf(TodayCareState()) }
                val actions = remember(careState) {
                    object : TodayCareActions {
                        override val canLog = true
                        override val careState = careState
                        override fun logCare(group: CareGroupUi, items: List<CareItemUi>, all: Boolean) {
                            scope.launch {
                                session.log(ActiveRecords(), group, items, all, isCurrent = { true }, saved = {}) { careState = it }
                            }
                        }
                        override fun undoCare(action: DoneCareAction) {
                            scope.launch {
                                session.undo(ActiveRecords(), action, isCurrent = { true }, saved = {}) { careState = it }
                            }
                        }
                        override fun careFocused(id: String) {
                            session.focused(id)
                            careState = session.snapshot()
                        }
                    }
                }
                StiklingTheme { TodayScreen(ui, onStartRound = null, careActions = actions) }
            }
        }
    }

    /** Today with one due group, short enough in its label for the button to crowd the line under it. */
    private fun showPruneCard(fontScale: Float) {
        val items = listOf(plant1 to "Fern", plant2 to "Fig").map { (id, name) ->
            CareItemUi(interval1, id, name, null, RowUi(id, name, thumb = Thumb(ThumbKind.Plant), description = name))
        }
        val group = CareGroupUi(
            "prune", items.map { it.row }, "Prune", "every 4 weeks", CareKind.Pruned, items = items,
        )
        val ui = TodayUi.Ready(
            "Thursday 17 December", "5", null, null, null, listOf(SectionUi("care", "Care", care = listOf(group))), null,
        )
        val actions = object : TodayCareActions {
            override val canLog = true
            override val careState = TodayCareState()
            override fun logCare(group: CareGroupUi, items: List<CareItemUi>, all: Boolean) = Unit
            override fun undoCare(action: DoneCareAction) = Unit
        }
        RuntimeEnvironment.setFontScale(fontScale)
        app.activityRule.scenario.recreate()
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { TodayScreen(ui, onStartRound = null, careActions = actions) } }
        }
    }

    @Test
    fun atLargeTextDoneForAllGoesUnderTheTexts() {
        showPruneCard(fontScale = 2f)

        val texts = app.onNodeWithText("2 plants · every 4 weeks").getUnclippedBoundsInRoot()
        val button = app.onNodeWithText("Done for all").getUnclippedBoundsInRoot()
        assertTrue("the button is beside the texts: $texts $button", button.top >= texts.bottom)
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-rDK-w360dp-h720dp")
    fun atNormalTextDoneForAllStaysBesideTheTextsOnANarrowScreen() {
        showPruneCard(fontScale = 1f)

        val texts = app.onNodeWithText("2 planter · every 4 weeks", substring = true).getUnclippedBoundsInRoot()
        val button = app.onNodeWithText("Gjort for alle").getUnclippedBoundsInRoot()
        assertTrue("the button is under the texts: $texts $button", button.top < texts.bottom && button.left >= texts.right)
    }

    @Test
    @Config(sdk = [34], qualifiers = "en-rGB-w412dp-h480dp")
    fun theDeleteQuestionIsShownWholeOnAShortScreen() {
        val s = store(
            "plants" to """{"id":"$plant1","nickname":"Fern"}""",
            "careIntervals" to """{"id":"$interval1","kind":"Fertilised","every":2,"unit":"Weeks","scope":"Everywhere","startsOn":"2026-12-01"}""",
        )
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(space),
                        active = ActiveRecords(),
                        openStore = { s },
                        language = "en",
                        isCurrent = { true },
                        saved = {},
                        onBack = {},
                        clock = clock,
                        zone = TimeZone.UTC,
                    )
                }
            }
        }
        waitFor("All plants (1)")
        app.onNodeWithText("Fertilise").performClick()
        waitFor("Edit interval")
        app.onNodeWithText("Delete").performScrollTo().performClick()
        waitFor("Delete this interval? Nothing logged is changed.")
        app.waitForIdle()

        val screen = app.onRoot().getUnclippedBoundsInRoot()
        for (button in listOf("Delete", "Cancel")) {
            val bounds = app.onNodeWithText(button).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$button is cut off: $bounds in $screen", bounds.bottom <= screen.bottom)
        }
    }

    @Test
    fun todayCareGroupLogsOnePlantLogsAllAndUndoes() {
        val s = store(
            "plants" to """{"id":"$plant1","nickname":"Fern 1"}""",
            "plants" to """{"id":"$plant2","nickname":"Fern 2"}""",
        )
        showCareToday(s)

        // Tick single plant -> Done + Undo -> Undo restores it.
        app.onNodeWithContentDescription("Fertilise done for Fern 1").assertIsDisplayed().performClick()
        app.waitUntil(5_000) { app.onAllNodesWithContentDescription("Undo Fertilise for Fern 1").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, runBlocking { s.list(space, RecordKinds.careLogs.name).count { !it.data.hasValue("deletedAt") } })
        app.onNodeWithContentDescription("Undo Fertilise for Fern 1").performClick()
        app.waitUntil(5_000) {
            runBlocking { s.list(space, RecordKinds.careLogs.name).none { !it.data.hasValue("deletedAt") } }
        }

        // Done for all -> collapses card -> Undo restores both plants.
        press("Done for all")
        waitFor("Done for 2 plants")
        assertEquals(2, runBlocking { s.list(space, RecordKinds.careLogs.name).count { !it.data.hasValue("deletedAt") } })
        press("Undo")
        waitFor("Done for all")
        assertEquals(0, runBlocking { s.list(space, RecordKinds.careLogs.name).count { !it.data.hasValue("deletedAt") } })
    }

    @Test
    fun aTickAndAnUndoAreReadOutAndFocusGoesOn() {
        val s = store(
            "plants" to """{"id":"$plant1","nickname":"Fern 1"}""",
            "plants" to """{"id":"$plant2","nickname":"Fern 2"}""",
        )
        showCareToday(s)
        fun focused(description: String) = app.waitUntil(5_000) {
            app.onAllNodes(hasContentDescription(description) and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        fun readOut(message: String) = app.waitUntil(5_000) {
            app.onAllNodes(hasContentDescription(message) and SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
                .fetchSemanticsNodes().isNotEmpty()
        }
        fun cardFocused(text: String) = app.waitUntil(5_000) {
            app.onAllNodes(hasText(text) and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }

        app.onNodeWithContentDescription("Fertilise done for Fern 1").performClick()
        readOut("Fertilise: done for Fern 1")
        focused("Fertilise done for Fern 2")
        app.onNodeWithContentDescription("Undo Fertilise for Fern 1").performClick()
        readOut("Fertilise: undone for Fern 1")
        focused("Fertilise done for Fern 1")

        press("Done for all")
        readOut("Fertilise: done for 2 plants")
        cardFocused("Done for 2 plants")
        press("Undo")
        readOut("Fertilise: undone for 2 plants")
        focused("Fertilise done for Fern 1")
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-rDK-w360dp-h720dp-night")
    fun danishDarkNarrowScreenShowsCareIntervals() {
        val s = store(
            "plants" to """{"id":"$plant1","nickname":"Bregne"}""",
            "careIntervals" to """{"id":"$interval1","kind":"Fertilised","every":2,"unit":"Weeks","fromMonth":4,"toMonth":10,"scope":"Everywhere","startsOn":"2026-12-01"}""",
        )
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme(dark = true) {
                    CareIntervalsScreen(
                        collection = CollectionView(space),
                        active = ActiveRecords(),
                        openStore = { s },
                        language = "da",
                        isCurrent = { true },
                        saved = {},
                        onBack = {},
                        clock = clock,
                        zone = TimeZone.UTC,
                    )
                }
            }
        }
        // The heading is there while the list is still being read, so wait for a row of it
        waitFor("Gød")
        app.onNodeWithText("Plejeintervaller").assertIsDisplayed()
        app.onNodeWithText("Gød").assertIsDisplayed()
        app.onNodeWithText("Hver 2. uge · april til oktober · Alle planter (1)").assertIsDisplayed()
    }

    @Test
    fun theListStaysWhereItWasWhenThePageStartsOver() {
        val s = store(*(10..49).flatMap {
            listOf(
                "feeds" to """{"id":"${TodayRecords.id(it + 100)}","name":"Feed $it","products":[]}""",
                "careIntervals" to """{"id":"${TodayRecords.id(it + 200)}","kind":"Fertilised","every":2,"unit":"Weeks","scope":"Everywhere","startsOn":"2026-12-01","feedId":"${TodayRecords.id(it + 100)}","createdAt":"2026-12-01T10:$it:00Z"}""",
            )
        }.toTypedArray())
        var gate = CompletableDeferred(Unit)
        val openStore: suspend () -> RecordStore = { gate.await(); s }
        val view = CollectionView(space)
        val active = ActiveRecords()
        val restart = Restart(app)
        restart.show {
            CareIntervalsScreen(view, active, openStore, "en", isCurrent = { true }, saved = {}, onBack = {},
                clock = clock, zone = TimeZone.UTC)
        }
        fun row(n: Int) = hasText("Feed $n", substring = true)
        app.awaitNode(row(10))
        val far = app.scrollFar(row(10), row(49))

        // The records are held back, so the page is drawn without them first
        gate = CompletableDeferred()
        restart.stop()
        restart.start()
        app.settle()
        gate.complete(Unit)

        app.assertKept(far)
    }

    @Test
    fun whatIsTypedStaysWhenTheAccessToEditEnds() {
        val editor = ActiveRecords(Login(TodayRecords.id(7), "c"), TodayRecords.id(7), "c", CollectionRole.Editor)
        val s = MemoryRecordStore()
        var active by mutableStateOf(editor)
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CareIntervalsScreen(
                        collection = CollectionView(editor.space), active = active, openStore = remember { { s } }, language = "en",
                        isCurrent = { true }, saved = {}, onBack = {}, clock = clock, zone = TimeZone.UTC,
                    )
                }
            }
        }
        waitFor("Add an interval")
        app.onNodeWithText("Add an interval").performClick()
        waitFor("What")
        app.onNode(hasText("Notes") and hasSetTextAction()).performScrollTo().performTextInput("Halfway through")

        active = editor.copy(role = CollectionRole.Viewer)
        app.settle()

        // Wherever the form is scrolled to
        val ended = "You can't change care intervals in this collection."
        app.onNodeWithText(ended).assertIsDisplayed()
        app.onNodeWithText("Add interval").performScrollTo()
        app.onNodeWithText(ended).assertIsDisplayed()
        app.onNodeWithText("Pick plants").performScrollTo()
        app.onNodeWithText(ended).assertIsDisplayed()

        app.onNodeWithText("Halfway through").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("Add interval").performScrollTo().assertIsNotEnabled()
    }
}
