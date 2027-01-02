package app.stikling.problems

import android.os.Looper
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.photos.TestPhotos
import app.stikling.today.TodayRecords.day
import app.stikling.problems.ProblemRecords.collection
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CaseObservationScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @Before fun seed() {
        runBlocking {
            val store = app.records.open()
            store.collection()
            store.put("treatmentRecipes", """{"id":"${id(950)}","name":"Sample A","method":"Method A","daysBeforeEating":7,
                "ingredients":[{"name":"Sample","amount":2,"unit":1,"per":500,"perUnit":1,"future":[7]},
                    {"name":"Other","amount":2,"unit":"gRaMs","per":500,"perUnit":"millilitres"}]}""")
            store.put("plants", """{"id":"${id(980)}","nickname":"Blåbær","tags":["Rød"],"placeId":"${ProblemRecords.room}"}""")
            for (n in 9801..9807) store.put("plants", """{"id":"${id(n)}","nickname":"Z $n"}""")
        }
        ui.activityRule.scenario.recreate()
    }

    @After fun close() = runBlocking { app.records.close() }
    private fun await(what: SemanticsMatcher) = ui.waitUntil("Shows ${what.description}", 20_000) {
        shadowOf(Looper.getMainLooper()).idle()
        ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()
    }
    private fun button(text: String) = hasText(text) and hasClickAction()
    private fun tap(text: String) = ui.onNode(button(text)).performScrollTo().performClick()
    private fun openList() {
        ui.onNode(hasText("More") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        await(button("Pests and problems")); tap("Pests and problems")
        await(button("Thrips"))
    }
    private fun openCase() {
        openList(); tap("Thrips")
        await(button("Delete case"))
    }

    @Test fun chosenRecipeSurvivesCatalogueDeletionAndRecreationWithTheSameDoseAndMethod() = shownDose(removed = true)
    @Test fun changedRecipeStillShowsTheActualUnitsUsedInBothFormAndHistory() = shownDose(removed = false)

    private fun shownDose(removed: Boolean) {
        val label = "Sample, 2 g per 500 ml · Other, 2 g per 500 ml"
        openCase(); tap("Log treatment")
        await(button("Sample A")); tap("Sample A")
        await(hasText("Method A")); await(hasText(label))
        runBlocking {
            val replacement = if (removed) """{"id":"${id(950)}","deletedAt":"2026-12-17T10:00:00Z"}"""
                else """{"id":"${id(950)}","name":"Edited","method":"Different","ingredients":[{"name":"Sample","amount":42,"unit":0}]}"""
            app.records.open().put("treatmentRecipes", replacement,
                """{"id":"${id(951)}","name":"Next sample"}""")
        }
        ui.runOnIdle { app.collectionView.value = app.collectionView.value.let { it.copy(revision = it.revision + 1) } }
        await(button("Next sample"))
        ui.onNode(button("Sample A")).assertIsSelected()
        ui.activityRule.scenario.recreate()
        await(button("Next sample"))
        ui.onNode(button("Sample A")).assertIsSelected()
        ui.onNodeWithText("Method A").assertExists(); ui.onNodeWithText(label).assertExists()
        tap("Log treatment")
        await(hasText("Treatment logged."))
        await(button("Delete case"))
        val row = runBlocking { app.records.open().list(MainSpaces.collection, "pestTreatments").single().data }
        assertEquals(JsonPrimitive("Sample A"), row["what"])
        assertEquals(JsonPrimitive(7), row["daysBeforeEating"])
        assertEquals(JsonPrimitive("Method A"), row["method"])
        await(hasText(label)) // The journal itself, not just the form.
        val entries = row.getValue("ingredients").jsonArray
        assertEquals(JsonPrimitive(1), entries[0].jsonObject["unit"])
        assertEquals(JsonPrimitive(1), entries[0].jsonObject["perUnit"])
        assertEquals(JsonArray(listOf(JsonPrimitive(7))), entries[0].jsonObject["future"])
        assertEquals(JsonPrimitive("gRaMs"), entries[1].jsonObject["unit"])
        assertEquals(JsonPrimitive("millilitres"), entries[1].jsonObject["perUnit"])
    }

    @Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", fontScale = 2f)
    @Test fun typedRoomAndSpotSurviveRotationAndFitAtDoubleTextSize() {
        openCase(); tap("Edit"); await(button("One room")); tap("One room"); tap("+ New room")
        ui.onNode(hasSetTextAction() and hasText("New room")).performScrollTo().performTextInput("Test room")
        tap("+ New spot")
        val spot = hasSetTextAction() and hasText("New spot in Test room")
        ui.onNode(spot).performScrollTo().performTextInput("Test shelf")
        ui.activityRule.scenario.recreate()
        await(spot); ui.onNode(spot).assertTextContains("Test shelf")
        val action = "+ New spot"
        ui.onNode(button(action)).performScrollTo()
        val layout = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(action, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
        val text = layout.single()
        assertTrue(text.lineCount > 0)
        assertFalse(text.didOverflowHeight)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
        tap("Save"); await(button("Delete case"))
        runBlocking {
            val store = app.records.open()
            val places = store.list(MainSpaces.collection, "places")
            val room = places.single { it.data["name"] == JsonPrimitive("Test room") }
            val shelf = places.single { it.data["name"] == JsonPrimitive("Test shelf") }
            assertEquals(JsonPrimitive(room.key.id), shelf.data["roomId"])
            val case = store.list(MainSpaces.collection, "pestCases").single { it.key.id == ProblemRecords.thrips }
            assertEquals(JsonPrimitive(shelf.key.id), case.data["placeId"])
        }
    }

    @Test fun losingTheSelectedRoomJustBeforeSaveKeepsTheEditedCaseAndItsNotesOpen() {
        openCase(); tap("Edit"); await(button("One room")); tap("One room"); tap("Living room")
        val note = hasSetTextAction() and hasText("Notes")
        ui.onNode(note).performScrollTo().performTextReplacement("Keep these words")
        // No revision: force Save, rather than a prior UI refresh, to discover the removal.
        runBlocking { app.records.open().put("places", """{"id":"${ProblemRecords.room}","deletedAt":"2026-12-17T10:00:00Z"}""") }
        tap("Save"); await(hasText("Pick the room the case covers."))
        ui.onNode(note).assertTextContains("Keep these words")
        ui.activityRule.scenario.recreate(); await(note)
        ui.onNode(note).assertTextContains("Keep these words")
        val row = runBlocking { app.records.open().list(MainSpaces.collection, "pestCases").single { it.key.id == ProblemRecords.thrips } }
        assertEquals(JsonPrimitive("PickedPlants"), row.data.getValue("scope"))
    }

    @Test fun theProblemOpensItsWholeJournalWithOwnCaptionsAndReadOnlyMarksStartingFromEitherLine() {
        val first = id(955); val second = id(956)
        val invalid = listOf("Reference leaf", "Deleted leaf", "Different plant", "Different kind")
        runBlocking {
            val store = app.records.open()
            val captions = listOf("First leaf", "Second leaf") + invalid
            val bytes = TestPhotos.jpeg()
            for ((n, caption) in captions.withIndex()) {
                val key = id(955 + n)
                val plant = if (n == 4) ProblemRecords.fig else ProblemRecords.fern
                val type = if (n == 5) "Propagation" else "Plant"
                val extra = when(n) { 2 -> ""","isReference":true"""; 3 -> ""","deletedAt":"2026-12-17T10:00:00Z""""; else -> "" }
                store.put("photos", """{"id":"$key","subjectId":"$plant","subjectType":"$type","description":"$caption"$extra}""")
                app.media.putPhoto(MainSpaces.collection, key, bytes, bytes, queue = false)
            }
            // The newer line has the lower id. Duplicate, deleted, reference and foreign photos do not add pages.
            for ((n, pictures) in listOf(962 to listOf(first, id(957), id(958), id(959), id(960)),
                    961 to listOf(second, second)).withIndex()) {
                val (line, ids) = pictures
                val photos = JsonArray(ids.map { JsonPrimitive(it) })
                store.put("timeline", """{"id":"${id(line)}","subjectType":"Plant","subjectId":"${ProblemRecords.fern}",
                    "occurredAt":"${day(-3 + n)}T12:00:00Z","kind":"Event","event":"Problem","photoIds":$photos}""")
                store.put("problemUpdates", """{"id":"${id(line + 20)}","problemId":"${ProblemRecords.yellow}",
                    "occurredOn":"${day(-3 + n)}","timelineEntryId":"${id(line)}","note":"Journal row $n"}""")
            }
            store.put("photoMarkups",
                """{"id":"${id(990)}","photoId":"$second","shape":"Circle","x1":0.1,"x2":0.3,"y1":0.1,"y2":0.3}""",
                """{"id":"${id(991)}","photoId":"$first","shape":"Circle","deletedAt":"2026-12-17T10:00:00Z"}""")
        }
        openList()
        val problem = hasText("Yellow leaves", substring = true) and hasClickAction()
        await(problem); ui.onNode(problem).performScrollTo().performClick(); await(hasText("What happened"))
        val secondTile = hasContentDescription("Second leaf") and hasClickAction()
        await(secondTile); invalid.forEach { ui.onNodeWithContentDescription(it).assertDoesNotExist() }
        ui.onNode(secondTile).performScrollTo().performClick()
        await(hasText("2 of 2")); ui.onNodeWithText("Second leaf").assertExists()
        await(button("Hide marks")); ui.onNode(button("Hide marks")).performClick(); await(button("Show marks"))
        ui.onNodeWithText("Describe photo").assertDoesNotExist(); ui.onNodeWithText("Delete").assertDoesNotExist()
        ui.onNodeWithContentDescription("Previous photo").performClick()
        await(hasText("1 of 2")); ui.onNodeWithText("First leaf").assertExists()
        ui.onNodeWithText("Hide marks").assertDoesNotExist(); ui.onNodeWithText("Show marks").assertDoesNotExist()
        ui.onNodeWithContentDescription("Next photo").performClick(); await(hasText("2 of 2"))
        ui.onNodeWithContentDescription("Close photo").performClick()
        val firstTile = hasContentDescription("First leaf") and hasClickAction()
        await(firstTile); ui.onAllNodes(firstTile).onFirst().performScrollTo().performClick()
        await(hasText("1 of 2"))
    }

    @Test fun closedProblemShowsOnlyItsPlantsPlainChangesOnTheirOwnDaysInJournalOrder() {
        val subject = ProblemRecords.fern
        val pid = id(1201)
        fun date(d: Int) = kotlinx.datetime.LocalDate(2001, 6, d)
        fun at(d: Int, h: Int = 12) = java.time.LocalDateTime.of(2001, 6, d, h, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toString()
        fun entry(n: Int, d: Int, text: String, who: String = subject, kind: String = "Change",
                  type: String = "Plant", h: Int = 12, extra: String = "") = """{"id":"${id(n)}","subjectId":"$who",
                "subjectType":"$type","kind":"$kind","occurredAt":"${at(d, h)}","text":"$text"$extra}"""
        runBlocking {
            val store = app.records.open()
            store.put("problems", """{"id":"$pid","subjectId":"$subject","startedOn":"${date(11)}",
                "closedOn":"${date(16)}","outcome":"GotBetter","signs":["YellowLeaves"]}""")
            store.put("problemUpdates", """{"id":"${id(1202)}","problemId":"$pid","occurredOn":"${date(14)}",
                "createdAt":"${at(14)}","note":"Actual observation"}""")
            store.put("photos", """{"id":"${id(1233)}","subjectId":"$subject","description":"Not a journal photo"}""")
            // Deliberately stored out of chronology. The change with a photo remains a text-only journal row.
            store.put("timeline",
                entry(1210, 14, "Later that day", h = 16),
                entry(1211, 12, "Repotted", extra = ""","photoIds":["${id(1233)}"]"""),
                entry(1212, 14, "Earlier that day", h = 9),
                entry(1213, 11, "Change on opening day"), entry(1214, 16, "Change on closing day"),
                entry(1215, 10, "Before the problem"), entry(1216, 17, "After the problem"),
                entry(1217, 12, "Another plant", who = ProblemRecords.fig),
                entry(1218, 12, "Deleted change", extra = ""","deletedAt":"${at(15)}" """),
                entry(1219, 12, "Semantic entry", extra = ""","event":"NewLeaf" """),
                entry(1220, 12, "Plain note", kind = "Note"), entry(1221, 12, "Same id but propagation", type = "Propagation"))
        }
        // Open the existing problem, then the closed one with shared signs, through the real page.
        openList()
        val open = hasClickAction() and hasText("Yellow leaves", substring = true)
        await(open); ui.onNode(open).performScrollTo().performClick()
        val words = ProblemWords(ui.activity.resources)
        val earlier = hasClickAction() and hasText(words.monthYear(date(16)), substring = true)
        await(earlier); ui.onNode(earlier).performScrollTo().performClick()
        val dated = hasText(words.joined(words.date(date(12)), "Updated")) and hasText("Repotted")
        await(dated); ui.onNode(dated).assertExists()
        val markers = listOf(words.joined(words.date(date(11)), words.text(R.string.problems_problem_log_started)),
            "Change on opening day", "Repotted", "Earlier that day", "Actual observation", "Later that day",
            "Change on closing day", words.joined(words.date(date(16)), words.text(R.string.problems_problem_log_over)))
        val nodes = ui.onAllNodes(markers.map { hasText(it) }.reduce { a, b -> a or b }).fetchSemanticsNodes()
        assertEquals(markers, nodes.map { node ->
            markers.single { marker -> node.config[SemanticsProperties.Text].any { it.text == marker } }
        })
        for (absent in listOf("Before the problem", "After the problem", "Another plant", "Deleted change",
                "Semantic entry", "Plain note", "Same id but propagation")) ui.onNodeWithText(absent).assertDoesNotExist()
        ui.onNodeWithContentDescription("Not a journal photo").assertDoesNotExist()
    }

    @Test fun searchAcrossNicknameTagAndRoomNeverDropsExistingSelections() {
        openCase(); tap("Edit")
        val box = hasSetTextAction() and hasText("Search plants")
        await(box)
        ui.onNode(box).performScrollTo().performTextReplacement("ROD blabaer living")
        val berry = hasText("Blåbær") and isToggleable()
        await(berry)
        // By its action, since the search field still has focus and scrolls itself back into view before a tap lands
        ui.onNode(berry).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        ui.onNode(berry).assertIsOn()
        ui.onNode(box).performScrollTo().performTextReplacement("absent")
        await(hasText("No plants match.")); tap("Clear search")
        val fern = hasText("Fern") and isToggleable()
        await(fern); ui.onNode(fern).assertIsOn(); ui.onNode(berry).assertIsOn()
        tap("Save"); await(button("Delete case"))
        val row = runBlocking { app.records.open().list(MainSpaces.collection, "pestCases").single { it.key.id == ProblemRecords.thrips } }
        assertEquals(setOf(ProblemRecords.fern, id(980)), row.data.getValue("plantIds").jsonArray.map { it.jsonPrimitive.content }.toSet())
    }
}
