package app.stikling.search

import app.stikling.Restart
import app.stikling.scrollFar
import app.stikling.assertKept
import app.stikling.settle
import kotlinx.coroutines.CompletableDeferred
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasNoClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.StiklingApp
import app.stikling.SyncStatus
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import app.stikling.today.TodayUi
import app.stikling.MainActivity
import app.stikling.reachItem
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.plants.OpenPages
import app.stikling.problems.LocalOpenProblem
import app.stikling.storage.contract.MemoryRecordStore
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun await(text: String, substring: Boolean = false, timeoutMillis: Long = 10_000) {
        try {
            ui.waitUntil("Shows $text", timeoutMillis) {
                ui.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("No '$text' on the screen:\n" + ui.onRoot().printToString(), timeout)
        }
    }

    private fun awaitDescription(text: String) {
        ui.waitUntil("Shows $text", 10_000) {
            ui.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun seedCollection(space: RecordSpace = MainSpaces.collection) = runBlocking {
        app.records.open().saveLocal(listOf(
            record("places", """{"id":"${id(1)}","name":"Aroid room","createdAt":"2026-10-01T12:00:00Z"}""", space),
            record("places", """{"id":"${id(2)}","name":"Aroid shelf","roomId":"${id(1)}","createdAt":"2026-10-02T12:00:00Z"}""", space),
            record("plants", """{"id":"${id(10)}","nickname":"Monstera Thai","genus":"Monstera","species":"deliciosa","placeId":"${id(1)}","notes":"Bought at market","tags":["Rare"]}""", space),
            record("plants", """{"id":"${id(11)}","nickname":"Dead monstera","status":"Died"}""", space),
            record("plants", """{"id":"${id(12)}","nickname":"Grandma's fern","livesElsewhere":true,"livesWith":"Grandma"}""", space),
            record("plants", """{"id":"${id(13)}","nickname":"Blåbær"}""", space),
            record("propagations", """{"id":"${id(20)}","nickname":"Pothos new","medium":"Leca","startedOn":"2026-10-01"}""", space),
            record("propagations", """{"id":"${id(21)}","nickname":"Pothos cutting","stage":"Done","startedOn":"2026-09-01"}""", space),
            record("timeline", """{"id":"${id(30)}","subjectType":"Plant","subjectId":"${id(10)}","kind":"Note","occurredAt":"2026-10-10T12:00:00Z","text":"Saw mealybugs on the stem"}""", space),
            record("careLogs", """{"id":"${id(31)}","plantId":"${id(10)}","kind":"Watered","occurredOn":"2026-10-12","notes":"Root rot check clear"}""", space),
            record("propagationCareLogs", """{"id":"${id(32)}","propagationId":"${id(20)}","kind":"ChangedWater","occurredOn":"2026-10-11","notes":"Fresh water change"}""", space),
        ))
    }

    @Test
    fun reachedFromTopBarAndOpensPlantsPropagationsPlacesAndNotes() {
        seedCollection()
        // Reached from the top of Plants as well as any other tab.
        ui.onNodeWithText("Plants").performClick()
        await("Monstera Thai")
        ui.onNodeWithContentDescription("Search")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()

        await("Search everything")
        ui.onNodeWithText("Search").assert(heading)
        ui.onNode(hasSetTextAction()).assertIsFocused()
        ui.onNodeWithText("Names, notes, pots, mixes, feeds, products and more.").assertIsDisplayed()

        // Search plants and open one, then go back and keep the query.
        ui.onNode(hasSetTextAction()).performTextInput("monstera")
        await("PLANTS · 2")
        ui.onNodeWithText("PLANTS · 2").assert(heading)
        ui.onNodeWithText("Monstera Thai").assertIsDisplayed()
        ui.onNodeWithText("Dead monstera").assertIsDisplayed()
        ui.onNodeWithText("Gone").assertIsDisplayed()

        ui.onNodeWithText("Monstera Thai").performClick()
        awaitDescription("Back to search")
        await("Monstera Thai")
        // The page leads on to the plant's room, and back to the plant and then the results.
        ui.onNodeWithContentDescription("Aroid room. Open the room").performClick()
        await("Aroid shelf")
        ui.onNodeWithText("Back").performClick()
        awaitDescription("Back to search")
        ui.onNodeWithContentDescription("Back to search").performClick()
        await("PLANTS · 2")
        ui.onNodeWithText("monstera").assertExists()
        // The keyboard stays away, so the results are in view
        ui.onNode(hasSetTextAction()).assertIsNotFocused()

        // Danish letter folding finds Blåbær from blabaer.
        ui.onNode(hasSetTextAction()).performTextReplacement("blabaer")
        await("Blåbær")

        // Search propagations and open one.
        ui.onNode(hasSetTextAction()).performTextReplacement("pothos")
        await("PROPAGATIONS · 2")
        ui.onNodeWithText("Done").assertIsDisplayed()
        ui.onNodeWithText("Pothos new").performClick()
        await("Back to search")
        await("Pothos new")
        ui.onNodeWithText("Back to search").performClick()
        await("PROPAGATIONS · 2")

        // Search places and open a room page.
        ui.onNode(hasSetTextAction()).performTextReplacement("aroid")
        await("ROOMS AND SPOTS · 2")
        ui.onNodeWithText("Aroid room").performClick()
        await("Aroid shelf")
        ui.onNodeWithText("Back to search").performClick()
        await("ROOMS AND SPOTS · 2")

        // Search a note and open its plant.
        ui.onNode(hasSetTextAction()).performTextReplacement("mealybugs")
        await("NOTES · 1")
        ui.onNodeWithText("Saw mealybugs on the stem").performClick()
        awaitDescription("Back to search")
        ui.onNodeWithContentDescription("Back to search").performClick()
        await("NOTES · 1")

        // Lives elsewhere plant can also be opened.
        ui.onNode(hasSetTextAction()).performTextReplacement("grandma")
        await("Grandma's fern")
        ui.onNodeWithText("lives with Grandma").assertIsDisplayed()
        ui.onNodeWithText("Grandma's fern").performClick()
        await("Lives with Grandma. Not in your collection.")
        ui.onNodeWithText("Potted with other", substring = true).assertDoesNotExist()
    }

    @Test
    fun aPageFromTheMagnifierReturnsToTheSameResultsThenToTheCoveredTab() {
        seedCollection()
        ui.onNodeWithText("Plants").performClick()
        await("Monstera Thai")
        ui.onNodeWithContentDescription("Search").performClick()
        await("Everything in the app")
        ui.onNode(hasSetTextAction()).performTextInput("sprog")
        await("PAGES · 1")
        ui.onNodeWithText("Settings").performClick()
        await(app.getString(R.string.appearance))
        ui.activityRule.scenario.recreate()
        await(app.getString(R.string.appearance))
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        await("PAGES · 1")
        ui.onNode(hasSetTextAction() and hasText("sprog")).assertIsNotFocused()
        ui.onNodeWithContentDescription("Close search").performClick()
        await("Monstera Thai")
        // A fresh visit is empty and offers the last search, not its results.
        ui.onNodeWithContentDescription("Search").performClick()
        await("RECENT SEARCHES")
        ui.onNodeWithText("sprog").assertIsDisplayed()
        ui.onNodeWithText("PAGES · 1").assertDoesNotExist()
    }

    @Test
    fun thePanelShowsOnlyTheCurrentPersonsRecordsRecentsAndPermittedPages() {
        fun account(person: String, collection: String, role: CollectionRole) =
            ActiveRecords(Login(person), person, collection, role)
        val a = account("person-a", "garden", CollectionRole.Editor)
        val b = account("person-b", "garden", CollectionRole.Helper)
        val c = account("person-b", "house", CollectionRole.Viewer)
        val prefs = RecentSearchPreferences(app)
        prefs.write(a.person.id, listOf("private-a"))
        prefs.write(b.person.id, listOf("private-b"))
        val application = app
        runBlocking {
            val store = application.records.open()
            for ((owner, name) in listOf(a to "Garden alpha", b to "Garden beta", c to "Garden gamma")) {
                store.saveLocal(listOf(RawRecord.read(owner.space, "plants", """{"id":"${id(2)}","nickname":"$name"}""")))
            }
        }
        var active by mutableStateOf(a)
        var view by mutableStateOf(CollectionView(a.space))
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    StiklingApp(application.account, TodayUi.Loading,
                        SyncStatus(signedIn = true, localLoaded = true, active = active), {}, view,
                        plants = { _, _ -> }, onStartRound = {}, systemColours = false,
                        systemColoursAvailable = false, onSystemColoursChanged = {})
                }
            }
        }
        ui.onNodeWithContentDescription("Search").performClick()
        await("private-a")
        ui.onNode(hasSetTextAction()).performTextReplacement("mærker")
        await("Tags")
        ui.runOnIdle { active = a.copy(role = CollectionRole.Viewer) }
        await("Nothing has 'mærker' in it.")
        ui.onNodeWithText("Tags").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("Garden")
        await("Garden alpha")

        // While the new account is known but its collection view is not yet there, the old index
        // is not available even for a frame. Neither person gets a new recent search from switching.
        ui.runOnIdle { active = b }
        awaitDescription(app.getString(R.string.loading))
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithText("Garden alpha").assertDoesNotExist()
        ui.runOnIdle { view = CollectionView(b.space) }
        await("private-b")
        ui.onNodeWithText("private-a").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("Garden")
        await("Garden beta")
        ui.onNodeWithText("Garden alpha").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("ugeplan")
        await("The week ahead")
        ui.onNode(hasSetTextAction()).performImeAction()

        ui.runOnIdle { active = c; view = CollectionView(c.space) }
        await("RECENT SEARCHES")
        ui.onNodeWithText("ugeplan").performClick()
        await("Nothing has 'ugeplan' in it.")
        ui.onNodeWithText("The week ahead").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("Garden")
        await("Garden gamma")
        ui.onNodeWithText("Garden beta").assertDoesNotExist()
        assertEquals(listOf("private-a"), prefs.read(a.person.id))
        assertEquals(listOf("ugeplan", "private-b"), prefs.read(b.person.id))
    }

    @Test
    fun keepsTypedTextAndResultsWhenPhoneIsTurned() {
        seedCollection()
        ui.onNodeWithContentDescription("Search").performClick()
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("monstera")
        await("Monstera Thai")

        ui.activityRule.scenario.recreate()
        await("Monstera Thai")
        ui.onNodeWithText("monstera").assertExists()
        ui.onNodeWithText("PLANTS · 2").assertExists()
    }

    @Test
    fun groupsShowFiveItemsUntilShowAllIsTapped() {
        runBlocking {
            val records = (1..7).map { n ->
                record("plants", """{"id":"${id(50 + n)}","nickname":"Fern $n"}""")
            }
            app.records.open().saveLocal(records)
        }
        ui.onNodeWithContentDescription("Search").performClick()
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("fern")
        await("PLANTS · 7")
        ui.onNodeWithText("Fern 1").assertExists()
        ui.onNodeWithText("Fern 5").assertExists()
        ui.onNodeWithText("Fern 6").assertDoesNotExist()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Show all 7"))
        ui.onNodeWithText("Show all 7").performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Fern 7"))
        ui.onNodeWithText("Fern 7").assertIsDisplayed()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Show fewer"))
        ui.onNodeWithText("Show fewer").performClick()
        ui.onNodeWithText("Fern 7").assertDoesNotExist()
    }

    @Test
    fun databaseErrorKeepsTypedTextAndRecoversOnRetry() {
        val space = RecordSpace(RecordOwner.Collection, "error-space")
        val backing = MemoryRecordStore()
        runBlocking {
            backing.saveLocal(listOf(RawRecord.read(space, "plants", """{"id":"${id(1)}","nickname":"Aloe"}""")))
        }
        var shouldFail = true
        val openStore: suspend () -> RecordStore = {
            if (shouldFail) throw IllegalStateException("storage failed") else backing
        }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    SearchScreen(
                        collection = CollectionView(space),
                        openStore = openStore,
                        media = app.media,
                        onClose = {},
                    ) { _, _ -> }
                }
            }
        }
        await("Search couldn't be read.", substring = true)
        ui.onNode(hasSetTextAction()).performTextInput("aloe")
        ui.onNodeWithText("aloe").assertExists()
        shouldFail = false
        ui.onNodeWithText("Try again").performClick()
        await("Aloe")
        ui.onNodeWithText("PLANTS · 1").assertExists()
    }

    @Test
    fun switchingCollectionsClearsThePreviousQueryAndHits() {
        val spaceA = RecordSpace(RecordOwner.Collection, "space-a")
        val spaceB = RecordSpace(RecordOwner.Collection, "space-b")
        val store = MemoryRecordStore()
        runBlocking {
            store.saveLocal(listOf(RawRecord.read(spaceA, "plants", """{"id":"${id(1)}","nickname":"Aloe"}""")))
            store.saveLocal(listOf(RawRecord.read(spaceB, "plants", """{"id":"${id(2)}","nickname":"Basil"}""")))
        }
        var current by mutableStateOf(CollectionView(spaceA, 1))
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    SearchScreen(
                        collection = current,
                        openStore = { store },
                        media = app.media,
                        onClose = {},
                    ) { _, _ -> }
                }
            }
        }
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("aloe")
        await("Aloe")

        current = CollectionView(spaceB, 2)
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Aloe").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Names, notes, pots, mixes, feeds, products and more.").assertExists()
        ui.onNode(hasSetTextAction()).performTextInput("basil")
        await("Basil")
    }

    @Test
    @Config(qualifiers = "da-rDK-w840dp-h900dp-night")
    fun danishDarkWideAtDoubleTextSizeShowsAllGroupsAndEmptyState() {
        RuntimeEnvironment.setFontScale(2f)
        ui.activityRule.scenario.recreate()
        seedCollection()
        ui.onNodeWithContentDescription("Søg").performClick()
        await("Søg i det hele")
        ui.onNodeWithText("Søg").assert(heading)

        ui.onNode(hasSetTextAction()).performTextInput("aroid")
        await("RUM OG PLADSER · 2")
        ui.onNodeWithText("Aroid room").assertIsDisplayed()

        ui.onNode(hasSetTextAction()).performTextReplacement("ukendt")
        await("Ingen resultater for 'ukendt'.")
        ui.onNodeWithText("Tjek stavningen, eller prøv med færre ord.").assertIsDisplayed()
        // Punctuation is text here, not part of a URL or a route.
        val typed = "  qzævx & 17/%  "
        ui.onNode(hasSetTextAction()).performTextReplacement(typed)
        ui.reachItem("empty", 15_000)
        await("Ingen resultater for '${typed.trim()}'.")
        ui.onNodeWithText("Søg i Hjælp").performScrollTo().assertIsDisplayed().performClick()
        await(app.getString(R.string.guides_help_search_nothing, typed.trim()))
        ui.onNode(hasSetTextAction() and hasText(typed.trim())).assertExists()
        ui.onNodeWithText(app.getString(R.string.search_back)).performScrollTo().performClick()
        await("Ingen resultater for '${typed.trim()}'.")
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasSetTextAction())
        ui.onNode(hasSetTextAction() and hasText(typed)).assertExists()
        assertTrue(ui.activity.resources.configuration.fontScale == 2f)
    }

    private fun seedWishAndProblemNotes(
        store: RecordStore = runBlocking { app.records.open() },
        space: RecordSpace = MainSpaces.collection,
    ) = runBlocking {
        fun record(kind: String, json: String) = RawRecord.read(space, kind, json)
        store.saveLocal(listOf(
            record("plants", """{"id":"${id(10)}","nickname":"Fern"}"""),
            record("wishes", """{"id":"${id(40)}","name":"Holey one","notes":"Peru form","createdAt":"2026-10-01T12:00:00Z"}"""),
            record("wishes", """{"id":"${id(41)}","name":"Found one","gotOn":"2026-10-02","createdAt":"2026-10-01T12:00:00Z"}"""),
            record("problems", """{"id":"${id(50)}","subjectType":"Plant","subjectId":"${id(10)}","startedOn":"2026-10-01","signs":["Spots"],"note":"crispy edges"}"""),
            record("problemUpdates", """{"id":"${id(51)}","problemId":"${id(50)}","occurredOn":"2026-10-03","note":"less crispy"}"""),
            record("pestCases", """{"id":"${id(60)}","pest":"Thrips","startedOn":"2026-10-04","plantIds":[],"notes":"silver streaks"}"""),
            record("pestTreatments", """{"id":"${id(61)}","caseId":"${id(60)}","occurredOn":"2026-10-05","what":"Soap spray"}"""),
        ))
    }

    @Test
    fun findsWishesAndTheNotesOfProblemsAndPestsAndOpensTheirPages() {
        val space = RecordSpace(RecordOwner.Collection, "wish-space")
        val store = MemoryRecordStore()
        seedWishAndProblemNotes(store, space)
        val pages = mutableListOf<String>()
        val problemPages = mutableListOf<String>()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalOpenProblem provides { page -> problemPages.add(page) }) {
                        SearchScreen(
                            collection = CollectionView(space),
                            openStore = { store },
                            media = app.media,
                            onClose = {},
                        ) { opened, close ->
                            if (opened.isNotEmpty()) {
                                pages.addAll(opened)
                                LaunchedEffect(opened) { close(emptyList()) }
                            }
                        }
                    }
                }
            }
        }
        await("Search everything")

        ui.onNode(hasSetTextAction()).performTextInput("one")
        await("WISHES · 2")
        ui.onNodeWithText("WISHES · 2").assert(heading)
        ui.onNodeWithText("Got").assertExists()
        ui.onNodeWithText("Holey one").performClick()
        ui.waitUntil(5_000) { pages.isNotEmpty() }
        assertTrue(pages.first().startsWith("wish-edit:${id(40)}|"))

        fun open(query: String, snippet: String, page: String) {
            ui.onNode(hasSetTextAction()).performTextReplacement(query)
            await(snippet)
            problemPages.clear()
            ui.onNodeWithText(snippet).performClick()
            ui.waitUntil(5_000) { problemPages.isNotEmpty() }
            assertEquals(listOf(page), problemPages.toList())
        }
        open("edges", "crispy edges", "problem:${id(50)}")
        open("less", "less crispy", "problem:${id(50)}")
        open("streaks", "silver streaks", "case:${id(60)}")
        open("soap", "Soap spray", "case:${id(60)}")
    }

    @Test
    fun someoneWhoCantEditGetsTheWishlistForAWish() {
        val space = RecordSpace(RecordOwner.Collection, "viewer-space")
        val store = MemoryRecordStore()
        seedWishAndProblemNotes(store, space)
        val pages = mutableListOf<String>()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    SearchScreen(
                        collection = CollectionView(space),
                        openStore = { store },
                        media = app.media,
                        onClose = {},
                        canEdit = false,
                    ) { opened, close ->
                        if (opened.isNotEmpty()) {
                            pages.addAll(opened)
                            LaunchedEffect(opened) { close(emptyList()) }
                        }
                    }
                }
            }
        }
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("peru")
        await("WISHES · 1")
        ui.onNodeWithText("Holey one").performClick()
        ui.waitUntil(5_000) { pages.isNotEmpty() }
        assertEquals(listOf("wishlist:"), pages.toList())
    }

    @Test
    fun aPotHitOpensThePotsPageWithThatPotShown() {
        runBlocking {
            fun pot(n: Int, json: String) =
                RawRecord.read(MainSpaces.collection, "pots", """{"id":"${id(n)}",$json}""")
            // Enough pots ahead of it on the outer tab that the list has to scroll
            val others = (0..11).map { pot(70 + it, """"group":"Outer","name":"Bowl ${it + 10}","topCm":20""") }
            app.records.open().saveLocal(others + pot(90, """"group":"Outer","name":"Zinc bucket","topCm":12.5"""))
        }
        ui.onNodeWithContentDescription("Search").performClick()
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("zinc")
        await("POTS · 1")
        ui.onNodeWithText("Zinc bucket, 12.5 cm").performClick()

        val shown = isSelected() and hasText("12.5 cm", substring = true)
        ui.waitUntil(5_000) { ui.onAllNodes(shown).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(shown).assertIsDisplayed()

        ui.activityRule.scenario.recreate()
        ui.waitUntil(5_000) { ui.onAllNodes(shown).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(shown).assertIsDisplayed()

        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        await("POTS · 1")
    }

    @Test
    fun aPotFoundByItsNotesSaysSo() {
        runBlocking {
            app.records.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection, "pots",
                """{"id":"${id(90)}","group":"Outer","name":"Zinc bucket","topCm":12.5,"notes":"Chip on the rim"}""")))
        }
        ui.onNodeWithContentDescription("Search").performClick()
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("chip")
        await("POTS · 1")
        ui.onNodeWithText("Zinc bucket, 12.5 cm").assertExists()
        ui.onNodeWithText("in the notes").assertExists()
    }

    @Test
    fun someoneWhoCantEditSeesAPotButCantOpenIt() {
        val space = RecordSpace(RecordOwner.Collection, "pot-viewer-space")
        val store = MemoryRecordStore()
        runBlocking {
            store.saveLocal(listOf(RawRecord.read(space, "pots",
                """{"id":"${id(70)}","group":"Outer","material":"Ceramic","colour":"Green","topCm":19}""")))
        }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    SearchScreen(
                        collection = CollectionView(space),
                        openStore = { store },
                        media = app.media,
                        onClose = {},
                        canEdit = false,
                    ) { _, _ -> }
                }
            }
        }
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("green")
        await("POTS · 1")
        ui.onNodeWithText("Green ceramic outer pot, 19 cm").assert(hasNoClickAction())
    }

    @Test
    fun aTagOpensThePlantsThatHaveItGoneOnesToo() {
        runBlocking {
            fun plant(n: Int, json: String) =
                RawRecord.read(MainSpaces.collection, "plants", """{"id":"${id(n)}",$json}""")
            app.records.open().saveLocal(listOf(
                plant(1, """"nickname":"Aloe","tags":["Gift | mum"]"""),
                plant(2, """"nickname":"Basil","tags":["gift | mum"],"status":"Died""""),
                plant(3, """"nickname":"Cactus""""),
                plant(4, """"nickname":"Dill","tags":["Gift | mum"],"livesElsewhere":true,"livesWith":"Grandma""""),
            ))
        }
        ui.onNodeWithContentDescription("Search").performClick()
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("gift")
        await("TAGS · 1")
        ui.onNodeWithText("3 plants").performClick()

        await("Basil")
        ui.onNodeWithText("Gift | mum").assert(heading)
        ui.onNodeWithText("Aloe").assertExists()
        ui.onNodeWithText("Cactus").assertDoesNotExist()
        ui.onNodeWithText("Dill").assertExists()
        ui.onNodeWithText("Lives with Grandma. Not in your collection.").assertExists()
        ui.onNodeWithText("Potted with other", substring = true).assertDoesNotExist()

        ui.onNodeWithText("Aloe").performClick()
        awaitDescription("Back")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        await("3 plants")
        ui.onNodeWithText("Gift | mum").assert(heading)
        ui.onNodeWithText("Back to search").performClick()
        await("TAGS · 1")
    }

    @Test
    fun aTagNoPlantHasAnyMoreSaysSo() {
        val application = app
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme { OpenPages(application, CollectionView(), listOf("tag:Gift"), R.string.search_back) {} }
            }
        }
        await("No plants match.")
        ui.onNodeWithText("Gift").assert(heading)
        ui.onNodeWithText("0 plants").assertDoesNotExist()
    }

    @Test
    fun anEverydayNameFindsThePlant() {
        runBlocking {
            app.records.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection, "plants",
                """{"id":"${id(1)}","genus":"Dracaena","species":"trifasciata"}""")))
        }
        ui.onNodeWithContentDescription("Search").performClick()
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("snake plant")
        await("PLANTS · 1")
    }

    @Test
    fun theWishlistCanBeOpenedAsAPage() {
        seedWishAndProblemNotes()
        val application = app
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme { OpenPages(application, CollectionView(), listOf("wishlist:"), R.string.search_back) {} }
            }
        }
        await("Holey one")
    }

    @Test
    fun aProblemTappedAgainInTheSearchLeadsToItNotToTheLastPageFromIt() {
        seedWishAndProblemNotes()
        val application = app
        fun string(id: Int) = application.getString(id)
        fun searchAndOpen() {
            ui.onNodeWithContentDescription("Search").performClick()
            await("Search everything")
            ui.onNode(hasSetTextAction()).performTextInput("edges")
            await("NOTES · 1")
            ui.onNodeWithText("crispy edges").performClick()
        }
        searchAndOpen()
        await(string(R.string.problems_problem_how_does_it_look))
        ui.onNode(hasText("Fern") and hasClickAction()).performScrollTo().performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText(string(R.string.problems_problem_how_does_it_look)).fetchSemanticsNodes().isEmpty()
        }
        searchAndOpen()
        await(string(R.string.problems_problem_how_does_it_look))

        // Something typed in an update is asked about before the tap drops it
        ui.onNodeWithText(string(R.string.problems_problem_how_does_it_look)).performScrollTo().performClick()
        await(string(R.string.problems_sheet_note))
        ui.onNode(hasSetTextAction()).performScrollTo().performTextInput("Better today")
        searchAndOpen()
        await(string(R.string.plant_form_leave_title))
        ui.onNodeWithText(string(R.string.plant_form_leave_no)).performClick()
    }

    @Test
    fun aWishOpensItsPageAndBackLeadsToTheResults() {
        seedWishAndProblemNotes()
        ui.onNodeWithContentDescription("Search").performClick()
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("peru")
        await("WISHES · 1")
        ui.onNodeWithText("Holey one").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("WISHES · 1").fetchSemanticsNodes().isEmpty() }
        await("Holey one")
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun whatTheAppWroteInTheHistoryIsFoundAndShownInTheReadersLanguage() {
        fun split(entry: Int, type: String, subject: Int, from: String) = record("timeline",
            """{"id":"${id(entry)}","subjectType":"$type","subjectId":"${id(subject)}","kind":"Change","occurredAt":"2026-10-10T12:00:00Z",
                "text":"Split off from $from","lines":[{"key":"SplitOffFrom","args":[{"text":"$from"}]}]}""")
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("plants", """{"id":"${id(10)}","nickname":"Bregne"}"""),
                record("propagations", """{"id":"${id(20)}","nickname":"Mynte","startedOn":"2026-10-01"}"""),
                split(30, "Plant", 10, "Moderplanten"),
                split(31, "Propagation", 20, "Basilikum"),
                // From before the app saved the lines beside the text
                record("timeline", """{"id":"${id(32)}","subjectType":"Plant","subjectId":"${id(10)}","kind":"Change","occurredAt":"2026-10-09T12:00:00Z","text":"Split off from Timian"}"""),
            ))
        }
        ui.onNodeWithContentDescription("Søg").performClick()
        await("Søg i det hele")
        ui.onNode(hasSetTextAction()).performTextInput("delt fra")
        await("NOTER · 3")
        ui.onNodeWithText("Delt fra Timian").assertExists()
        ui.onNodeWithText("Delt fra Moderplanten").assertExists()
        ui.onNodeWithText("Delt fra Basilikum").assertExists()
    }

    @Test
    fun theResultsStayWhereTheyWereWhenThePageStartsOver() {
        runBlocking {
            app.records.open().saveLocal((10..49).map { record("plants", """{"id":"${id(it)}","nickname":"Fern $it"}""") })
        }
        var gate = CompletableDeferred(Unit)
        // Taken here, since the search reads on a thread that can't ask the rule for the activity
        val records = app.records
        val media = app.media
        val openStore: suspend () -> RecordStore = { gate.await(); records.open() }
        val view = CollectionView(MainSpaces.collection)
        val restart = Restart(ui)
        restart.show { SearchScreen(view, openStore, media, onClose = {}) { _, _ -> } }
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("fern")
        await("PLANTS · 40")
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Show all 40"))
        ui.onNodeWithText("Show all 40").performClick()
        ui.settle()
        val far = ui.scrollFar(hasText("Fern 49"), hasText("Fern 10"))

        // The records are held back, so the page is drawn without them first
        gate = CompletableDeferred()
        restart.stop()
        restart.start()
        ui.settle()
        gate.complete(Unit)

        ui.assertKept(far)
    }

    @Test
    fun anOpenDictionaryStaysWhereItWasWhenThePageStartsOver() {
        runBlocking {
            app.records.open().saveLocal((10..49).map { record("plants", """{"id":"${id(it)}","nickname":"Fern $it"}""") })
        }
        val records = app.records
        val media = app.media
        val view = CollectionView(MainSpaces.collection)
        val restart = Restart(ui)
        restart.show { SearchScreen(view, { records.open() }, media, onClose = {}) { _, _ -> } }
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("fern")
        await("PLANTS · 40")
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Show all 40"))
        ui.onNodeWithText("Show all 40").performClick()
        ui.waitUntil("Finds the dictionary", 30_000) {
            runCatching { ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Show") and hasClickAction()) }.isSuccess
        }
        ui.onNode(hasText("Show") and hasClickAction()).performClick()
        ui.settle()
        val far = hasText("See all in the plant dictionary")
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(far)
        ui.onNode(far).assertIsDisplayed()

        restart.stop()
        restart.start()
        ui.settle()

        ui.assertKept(far)
    }

    @Test
    fun aGuideHitOpensTheGuide() {
        ui.onNodeWithContentDescription("Search").performClick()
        await("Search everything")

        // The word is in the line under the guide's name, and the app has it in no record
        ui.onNode(hasSetTextAction()).performTextInput("peduncles")
        // The guides come with the app and are read off the main thread
        await("GUIDES · 1", timeoutMillis = 30_000)
        ui.onNodeWithText("GUIDES · 1").assert(heading)
        ui.onNodeWithText("Nothing has 'peduncles' in it.").assertDoesNotExist()
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Hoyas"))
        ui.onNodeWithText("Watering by the leaves, peduncles and rooting a cutting").assertExists()
        ui.onNodeWithText("Hoyas").assertHeightIsAtLeast(48.dp).performClick()
        await("Hoyas, or wax plants", substring = true)
        ui.onNodeWithText("Back to search").performClick()
        await("GUIDES · 1")
    }

    @Test
    fun aDictionaryHitIsFoldedBehindShowAndOpensItsPage() {
        ui.onNodeWithContentDescription("Search").performClick()
        await("Search everything")

        // The everyday name is in the dictionary, which names the plant with it
        ui.onNode(hasSetTextAction()).performTextInput("porcelain")
        // The names are the app's own files, read off the main thread, so the first search waits for them
        await("IN THE DICTIONARY", timeoutMillis = 30_000)
        await("1 name in the plant dictionary", timeoutMillis = 30_000)
        ui.onNodeWithText("Hoya carnosa").assertDoesNotExist()
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("1 name in the plant dictionary"))
        ui.onNode(hasText("Show") and hasClickAction()).assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Show, 1 name in the plant dictionary")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
            .performClick()
        await("Show fewer")
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Hoya carnosa"))
        ui.onNodeWithText("Hoya carnosa").assertHeightIsAtLeast(48.dp).performClick()
        // The page of the species the everyday name belongs to, which says its family
        await("Apocynaceae", timeoutMillis = 30_000)
        ui.onNodeWithText("Back to search").assertExists()
    }
}
