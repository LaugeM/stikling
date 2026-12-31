package app.stikling.search

import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.printToString
import app.stikling.HelpPage
import app.stikling.ActiveRecords
import app.stikling.core.search.matchPages
import app.stikling.core.search.RecentSearches
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.MoreDestination
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
class SearchPagesTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    private fun await(text: String, substring: Boolean = false) {
        try {
            ui.waitUntil("Shows $text", 10_000) {
                ui.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("No '$text' on the screen:\n" + ui.onRoot().printToString(), timeout)
        }
    }

    private fun awaitGone(text: String) {
        ui.waitUntil("Hides $text", 5_000) {
            ui.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun account(personId: String, role: CollectionRole = CollectionRole.Editor, collectionId: String? = null) =
        ActiveRecords(login = Login(personId), personId = personId, collectionId = collectionId, role = role)

    private fun showSearch(
        active: ActiveRecords?,
        onPage: ((MoreDestination) -> Unit)? = null,
        store: MemoryRecordStore = MemoryRecordStore(),
    ) {
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    SearchScreen(
                        collection = CollectionView(),
                        openStore = { store },
                        media = app.media,
                        onClose = {},
                        active = active,
                        onPage = onPage,
                    ) { opened, close ->
                        if (opened.isNotEmpty()) LaunchedEffect(opened) { close(emptyList()) }
                    }
                }
            }
        }
    }

    @Test
    fun aPageNameIsMatchedWordByWordFromTheStart() {
        assertEquals(listOf(0), matchPages("kort", listOf("Kort over hjemmet", "Andet")))
        // A word has to start the whole word
        assertEquals(emptyList<Int>(), matchPages("ort", listOf("Kort over hjemmet")))
        // Every word of the query has to be found
        assertEquals(emptyList<Int>(), matchPages("kort mangler", listOf("Kort over hjemmet")))
        assertEquals(listOf(0), matchPages("kort hjem", listOf("Kort over hjemmet")))
        // Capitals and accents fold like in the record search
        assertEquals(listOf(0), matchPages("KORT", listOf("kort over hjemmet")))
        assertEquals(listOf(0), matchPages("rod", listOf("Rød")))
        assertEquals(listOf(0), matchPages("blabaer", listOf("Blåbær")))
        // A blank query finds nothing, and matches keep the order of the pages
        assertEquals(emptyList<Int>(), matchPages(" ", listOf("Kort")))
        assertEquals(emptyList<Int>(), matchPages(null, listOf("Kort")))
        assertEquals(listOf(0, 2), matchPages("a", listOf("Aloe", "Basil", "Ageratum")))
    }

    @Test
    fun aDanishSearchWordOpensTheEnglishSettingsPageOffline() {
        val opened = mutableListOf<MoreDestination>()
        showSearch(active = account("p1", CollectionRole.Viewer), onPage = { opened += it })
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("sprog")
        await("Settings")
        ui.onNodeWithText("Settings").performClick()
        assertEquals(listOf(MoreDestination.Settings), opened)
    }

    @Test
    fun theEmptyDirectoryOpensItsPagesAndBroadMatchesStartWithSix() {
        val viewer = account("viewer", CollectionRole.Viewer)
        val opened = mutableListOf<MoreDestination>()
        showSearch(viewer, onPage = { opened += it })
        await("Everything in the app")
        val list = ui.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasText("Help") and hasClickAction())
        ui.onNode(hasText("Help") and hasClickAction()).performClick()
        assertEquals(listOf(HelpPage), opened)
        assertEquals(emptyList<String>(), RecentSearchPreferences(app).read("viewer"))

        list.performScrollToNode(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput("s")
        val pages = searchPages(viewer, {})
        val matches = matchPages("s", pages.map { app.getString(it.title) }) { index ->
            pages[index].words().takeUnless { it == 0 }?.let { app.getString(it) }.orEmpty()
        }
        assertTrue(matches.size > 6)
        await("PAGES · ${matches.size}")
        val sixth = hasClickAction() and hasText(app.getString(pages[matches[5]].title))
        val seventh = hasClickAction() and hasText(app.getString(pages[matches[6]].title))
        list.performScrollToNode(sixth)
        val all = "Show all ${matches.size}"
        list.performScrollToNode(hasText(all))
        ui.onNode(seventh).assertDoesNotExist()
        ui.onNodeWithText(all).performClick()
        list.performScrollToNode(seventh)
        ui.onNode(seventh).assertIsDisplayed()
        list.performScrollToNode(hasText("Show fewer"))
        ui.onNodeWithText("Show fewer").performClick()
        list.performScrollToNode(hasText(all))
        ui.onNodeWithText(all).assertIsDisplayed()
    }

    @Test
    fun thePagesFollowWhatTheAccountMayOpen() {
        val editor = account("p1")
        val viewer = account("p1", CollectionRole.Viewer)
        val helper = account("p1", CollectionRole.Helper)

        val editorTitles = searchPages(editor, {}).map { it.title }
        // The owner has the Editor role, and the signed-out local collection has the same full search.
        assertEquals(editorTitles, searchPages(ActiveRecords(), {}).map { it.title })
        assertEquals(editorTitles.size, editorTitles.distinct().size)
        val overlayTitles = searchPages(editor, {}, onPhotos = {}, onProblems = {}).map { it.title }
        assertTrue(R.string.photos_title in overlayTitles)
        assertTrue(R.string.problems_pests_title in overlayTitles)
        // Without their navigation actions, these rows cannot open.
        assertFalse(R.string.photos_title in editorTitles)
        assertFalse(R.string.problems_pests_title in editorTitles)
        // Editor-only and log-only pages are there for an editor
        assertTrue(R.string.plant_form_tags in editorTitles)
        assertTrue(R.string.week_flowering_week_title in editorTitles)

        val viewerTitles = searchPages(viewer, {}).map { it.title }
        assertFalse(R.string.plant_form_tags in viewerTitles)
        assertFalse(R.string.week_flowering_week_title in viewerTitles)
        assertTrue(R.string.wishes_wishlist_title in viewerTitles)

        val helperTitles = searchPages(helper, {}).map { it.title }
        assertFalse(R.string.plant_form_tags in helperTitles)
        assertTrue(R.string.week_flowering_week_title in helperTitles)

        // Settings and the reading pages stay findable for everyone, even with no account
        for (active in listOf(editor, viewer, helper, null)) {
            val titles = searchPages(active, {}).map { it.title }
            assertTrue(R.string.settings in titles)
            assertTrue(R.string.guides_help_guides in titles)
            assertTrue(R.string.guides_help_help in titles)
            assertTrue(R.string.guides_help_whats_new in titles)
            // The two direct pages and the original overview are readable, but only with a collection.
            for (page in listOf(R.string.more_all_supplies, R.string.supplies_stock_shopping_page_title,
                R.string.supplies_stock_shopping_stock_link)) {
                assertEquals(active != null, page in titles)
            }
        }
    }

    @Test
    fun recentSearchesKeepTheNewestDistinctFoldedOnes() {
        var recent = emptyList<String>()
        recent = RecentSearches.add(recent, "Monstera")
        recent = RecentSearches.add(recent, "pothos")
        assertEquals(listOf("pothos", "Monstera"), recent)

        // The same search in other capitals moves up instead of repeating
        recent = RecentSearches.add(recent, "MONSTERA")
        assertEquals(listOf("MONSTERA", "pothos"), recent)

        // Accents fold too, and runs of whitespace collapse to single spaces
        recent = RecentSearches.add(recent, "Blåbær")
        recent = RecentSearches.add(recent, "blabaer")
        assertEquals(listOf("blabaer", "MONSTERA", "pothos"), recent)
        recent = RecentSearches.add(recent, "  snake   plant ")
        assertEquals("snake plant", recent.first())

        // A blank search adds nothing
        assertEquals(recent, RecentSearches.add(recent, "  "))

        // Five at most, newest first
        for (n in 1..7) recent = RecentSearches.add(recent, "q$n")
        assertEquals(listOf("q7", "q6", "q5", "q4", "q3"), recent)
    }

    @Test
    fun storedRecentsRoundTripAndUnreadableOnesComeBackEmpty() {
        assertEquals(listOf("a", "b"), RecentSearches.parse(RecentSearches.toJson(listOf("a", "b"))))
        assertEquals(emptyList<String>(), RecentSearches.parse(null))
        assertEquals(emptyList<String>(), RecentSearches.parse(""))
        assertEquals(emptyList<String>(), RecentSearches.parse("not json"))
        assertEquals(emptyList<String>(), RecentSearches.parse("[\"ok\", 4]"))
        // Blank entries are dropped and only five are read
        assertEquals(listOf("a"), RecentSearches.parse("[\"a\", \" \"]"))
        assertEquals(5, RecentSearches.parse(RecentSearches.toJson((1..7).map { "q$it" })).size)
    }

    @Test
    fun recentsAreKeptPerPersonAndClearedPerPerson() {
        val store = RecentSearchPreferences(app)
        store.write("person-a", listOf("monstera"))
        store.write("person-b", listOf("pothos"))
        assertEquals(listOf("monstera"), store.read("person-a"))
        assertEquals(listOf("pothos"), store.read("person-b"))
        store.clear("person-a")
        assertEquals(emptyList<String>(), store.read("person-a"))
        assertEquals(listOf("pothos"), store.read("person-b"))
    }

    @Test
    fun aPageIsFoundByNameEvenWhenNoRecordMatchesAndOpenedThroughOnPage() {
        val opened = mutableListOf<MoreDestination>()
        showSearch(active = account("p1"), onPage = { opened += it })
        await("Search everything")

        ui.onNode(hasSetTextAction()).performTextInput("settings")
        await("PAGES · 1")
        ui.onNodeWithText("Settings").performClick()
        assertEquals(listOf(MoreDestination.Settings), opened)

        // The opened search is kept, and an empty box offers it again
        ui.onNode(hasSetTextAction()).performTextReplacement("")
        await("RECENT SEARCHES")
        ui.onNodeWithText("settings").assertIsDisplayed()

        // Tapping a past search puts it back in the box
        ui.onNodeWithText("settings").performClick()
        await("PAGES · 1")

        // Clear empties the list, on the screen and on the device
        ui.onNode(hasSetTextAction()).performTextReplacement("")
        await("RECENT SEARCHES")
        ui.onNodeWithText("Clear").performClick()
        awaitGone("RECENT SEARCHES")
        assertEquals(emptyList<String>(), RecentSearchPreferences(app).read("p1"))
    }

    @Test
    fun pageSearchAndRecentQueriesSurviveAnUnreadableCollection() {
        val opened = mutableListOf<MoreDestination>()
        RecentSearchPreferences(app).write("p1", listOf("settings"))
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    SearchScreen(CollectionView(), { error("Unavailable") }, app.media, {},
                        active = account("p1"), onPage = { opened += it }) { _, _ -> }
                }
            }
        }
        await("Search couldn't be read.", substring = true)
        ui.onNodeWithText("settings").performClick()
        await("PAGES · 1")
        ui.onNodeWithText("Settings").performClick()
        assertEquals(listOf(MoreDestination.Settings), opened)
    }

    @Test
    fun submittingWithTheKeyboardKeepsTheSearch() {
        showSearch(active = account("p1"))
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("monstera")
        ui.onNode(hasSetTextAction()).performImeAction()
        ui.onNode(hasSetTextAction()).performTextReplacement("")
        await("RECENT SEARCHES")
        ui.onNodeWithText("monstera").assertIsDisplayed()
        assertEquals(listOf("monstera"), RecentSearchPreferences(app).read("p1"))
    }

    @Test
    fun openingAHitKeepsTheSearch() {
        val store = MemoryRecordStore()
        runBlocking {
            store.saveLocal(listOf(
                RawRecord.read(MainSpaces.collection, "plants", """{"id":"${id(1)}","nickname":"Monstera"}"""),
            ))
        }
        showSearch(active = account("p1"), store = store)
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("monstera")
        await("PLANTS · 1")
        ui.onNodeWithText("Monstera").performClick()
        await("PLANTS · 1")
        ui.onNode(hasSetTextAction()).performTextReplacement("")
        await("RECENT SEARCHES")
        ui.onNodeWithText("monstera").assertIsDisplayed()
    }

    @Test
    fun recentsFollowThePersonAndOnlyWhileTheirCollectionIsOpen() {
        val preferences = RecentSearchPreferences(app)
        preferences.write("p1", listOf("monstera"))

        var active by mutableStateOf<ActiveRecords?>(account("p1"))
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    SearchScreen(
                        collection = CollectionView(),
                        openStore = { MemoryRecordStore() },
                        media = app.media,
                        onClose = {},
                        active = active,
                    ) { _, _ -> }
                }
            }
        }
        await("Search everything")
        await("RECENT SEARCHES")
        ui.onNodeWithText("monstera").assertIsDisplayed()

        // Another person with the same collection open sees none of them
        active = account("p2")
        awaitGone("RECENT SEARCHES")

        // Nor does the same person while some other collection is the open one, and
        // what is typed then is not written to their list either
        active = account("p1", collectionId = "c9")
        await("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("aloe")
        ui.onNode(hasSetTextAction()).performImeAction()
        ui.onNode(hasSetTextAction()).performTextReplacement("")
        awaitGone("RECENT SEARCHES")
        assertEquals(listOf("monstera"), preferences.read("p1"))
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aPageIsFoundByItsDanishName() {
        val opened = mutableListOf<MoreDestination>()
        showSearch(active = account("p1"), onPage = { opened += it })
        await("Søg i det hele")
        ui.onNode(hasSetTextAction()).performTextInput("indstillinger")
        await("SIDER · 1")
        ui.onNodeWithText("Indstillinger").performClick()
        assertEquals(listOf(MoreDestination.Settings), opened)
    }
}
