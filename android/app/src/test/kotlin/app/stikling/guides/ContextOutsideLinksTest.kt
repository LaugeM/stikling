package app.stikling.guides

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.guides.OutsideSource
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.problems.ProblemsScreen
import app.stikling.problems.ProblemsSession
import app.stikling.problems.ProblemsViewModel
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Enter from the normal collection tabs. Robolectric records ACTION_VIEW; no page is visited. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContextOutsideLinksTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun word(id: Int) = ui.activity.getString(id)

    @After fun close() = runBlocking { app.records.close() }

    private fun visible(text: String) = ui.waitUntil(30_000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun tap(text: String) {
        visible(text)
        ui.onAllNodes(hasText(text) and hasClickAction()).onFirst().performScrollTo().performClick()
    }

    private fun fromMore(row: Int) {
        ui.onNodeWithText(word(R.string.more)).performClick()
        tap(word(row))
    }

    private fun lazyRow(tag: String, text: String) {
        ui.waitUntil(30_000) {
            runCatching { ui.onNodeWithTag(tag).performScrollToNode(hasText(text) and hasClickAction()) }.isSuccess
        }
        ui.onNode(hasText(text) and hasClickAction()).performClick()
    }

    private fun openPlant(label: String) {
        ui.waitUntil(30_000) {
            runCatching { ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText(label) and hasClickAction()) }.isSuccess
        }
        ui.onNode(hasText(label) and hasClickAction()).performClick()
        ui.waitUntil(30_000) {
            runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToKey("about") }.isSuccess
        }
    }

    private fun seed(kind: String, vararg rows: String) {
        runBlocking { app.records.open().put(kind, *rows) }
        app.collectionView.value = CollectionView(MainSpaces.collection, System.nanoTime())
    }

    private fun noIntent() { assertNull("Only tapping a source may leave the app", shadowOf(ui.activity).nextStartedActivity) }

    private fun guideBeforeSource(guide: Int, source: String) {
        visible(source)
        val local = ui.onNode(hasText(word(guide)) and hasClickAction()).fetchSemanticsNode()
        val outside = ui.onNode(hasText(source) and hasClickAction()).fetchSemanticsNode()
        assertTrue(local.positionInRoot.y < outside.positionInRoot.y)
    }

    private fun tapSource(text: String, url: String) {
        visible(text)
        val row = ui.onNode(hasText(text) and hasClickAction()).performScrollTo().assertHeightIsAtLeast(48.dp)
        assertEquals(word(R.string.outside_open_in_browser), row.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        noIntent()
        row.performClick()
        val sent = shadowOf(ui.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, sent.action)
        assertEquals(url, sent.dataString)
        assertTrue(sent.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertNull(sent.extras)
        assertNull(sent.clipData)
        noIntent()
    }

    @Test
    @Config(qualifiers = "da-rDK-w393dp-h852dp")
    fun aPestCaseKeepsItsLocalGuideAndOnlyOpensTheDanishSourceOnTap() {
        seed("pestCases", """{"id":"${id(701)}","pest":"Scale","scope":"Everywhere","startedOn":"2026-03-04",
            "status":"Active","notes":"Private fixture, never part of a URL"}""")
        fromMore(R.string.problems_pests_title)
        tap(word(R.string.today_pest_scale))
        guideBeforeSource(R.string.problems_guide_scale, "Skjoldlus · Bolius")
        ui.onNodeWithText("Skjoldlus · RHS, på engelsk").assertDoesNotExist()
        tapSource("Skjoldlus · Bolius", "https://www.bolius.dk/slip-af-med-skjoldlus-41666")
    }

    @Test fun anAcceptedDictionaryGenusShowsItsSpecificAndGeneralPagesButASpeciesDoesNot() {
        fromMore(R.string.dictionary_title)
        lazyRow("dictionary", "Bromeliaceae")
        lazyRow("dictionary-genera", "Tillandsia")
        val specific = "Air plants · RHS"
        val general = "Bromeliads · RHS"
        ui.waitUntil(30_000) {
            runCatching { ui.onNodeWithTag("dictionary-name").performScrollToNode(hasText(general)) }.isSuccess
        }
        guideBeforeSource(R.string.group_guide_bromeliads, specific)
        val first = ui.onNodeWithText(specific).fetchSemanticsNode().boundsInRoot
        assertTrue(first.top < ui.onNodeWithText(general).fetchSemanticsNode().boundsInRoot.top)
        tapSource(specific, "https://www.rhs.org.uk/plants/types/houseplants/air-plants")
        val species = runBlocking { app.names.browser("en").genus("Tillandsia")!!.species.first().name }
        lazyRow("dictionary-name", "Tillandsia $species")
        val speciesPage = ui.onNodeWithTag("dictionary-name")
        ui.waitUntil("Shows species facts", 30_000) {
            runCatching { speciesPage.performScrollToKey("facts") }.isSuccess
        }
        ui.onNodeWithText(word(R.string.dictionary_fact_group)).assertExists()
        ui.onNodeWithText(specific).assertDoesNotExist()
        ui.onNodeWithText(general).assertDoesNotExist()
        noIntent()
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp-night", fontScale = 2f)
    fun thePlantHasLinksInAboutTheSpeciesAndAnUnknownNameNeverInheritsThem() {
        val known = "Fixture B"
        val unknown = "Fixture X"
        seed("plants", """{"id":"${id(91)}","nickname":"$known","genus":"Monstera","notes":"only for me"}""",
            """{"id":"${id(92)}","nickname":"$unknown","genus":"Fictagenus","species":"Dionaea"}""")
        ui.onNodeWithText(word(R.string.plants)).performClick()
        openPlant(known)
        val heading = word(R.string.group_guide_species)
        tap(heading)
        visible(word(R.string.group_guide_read_more))
        val label = "Aroider · Iowa State University Extension, på engelsk"
        guideBeforeSource(R.string.group_guide_aroids, label)
        ui.onNodeWithText(label).performScrollTo()
        val results = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        val lines = results.single()
        assertTrue(lines.lineCount > 0)
        assertFalse(lines.didOverflowHeight)
        for (i in 0 until lines.lineCount) {
            assertFalse(lines.isLineEllipsized(i))
            assertTrue(lines.getLineRight(i) - lines.getLineLeft(i) <= lines.size.width + 1)
        }
        tapSource(label, "https://yardandgarden.extension.iastate.edu/article/2021/01/aroids")

        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        openPlant(unknown)
        // The section is there to say that nothing is known, and has no guide or link of another plant.
        tap(heading)
        visible(word(R.string.species_care_pets_unknown))
        ui.onNodeWithText(word(R.string.group_guide_read_more)).assertDoesNotExist()
        ui.onNodeWithText(label).assertDoesNotExist()
        noIntent()
    }

    @Test fun theGeneralSourceForOtherDoesNotRequireEditOrLoggingRights() {
        // Four independent in-memory sessions, not account changes. Opening the case never writes to the store.
        val clock = object : Clock { override fun now() = TodayRecords.now }
        val readers = listOf(ActiveRecords()) + CollectionRole.entries.map { ActiveRecords(Login(null), id(98), id(97), it) }
        for ((i, reader) in readers.withIndex()) {
            val store = MemoryRecordStore()
            val caseId = id(800 + i)
            val note = "Local case $i"
            val row = RawRecord.read(reader.space, "pestCases", """{"id":"$caseId","pest":"Other",
                "scope":"Everywhere","startedOn":"2026-03-04","notes":"$note"}""")
            runBlocking { store.saveLocal(listOf(row)) }
            val model = ProblemsViewModel(app) { ProblemsSession(store, reader, clock, TimeZone.UTC, "en") }
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent { StiklingTheme { ProblemsScreen("case:$caseId", model, {}) } }
            }
            model.load()
            visible(note)
            visible("Houseplant pests in general · UC IPM")
            ui.onNodeWithText("Houseplant pests in general · UC IPM").assertHasClickAction()
            noIntent()
            assertEquals(row, runBlocking { store.list(reader.space, "pestCases").single() })
        }
    }

    @Test fun anUnapprovedDuplicateOrWrongLanguagePageIsNotSubstituted() {
        val title = "Synthetic"
        val correct = OutsidePage(title, "", "Fixture", OutsideSource.Scale.address("en"))
        val danish = correct.copy(url = OutsideSource.Scale.address("da"))
        val different = correct.copy(url = "https://example.invalid/unapproved")
        fun shelf(vararg pages: OutsidePage) = GuideShelf(emptyList(), listOf(OutsideGroup("", pages.toList())))
        val scale = listOf(OutsideSource.Scale)
        assertEquals(listOf(correct), shelf(different, danish, correct).outsidePages(scale, "en"))
        assertEquals(listOf(danish), shelf(different, danish, correct).outsidePages(scale, "da"))
        assertTrue(shelf(different, correct).outsidePages(scale, "da").isEmpty())
        assertTrue(shelf(correct, different, correct).outsidePages(scale, "en").isEmpty())
    }
}
