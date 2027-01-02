package app.stikling.dictionary

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.sync.CollectionRole
import app.stikling.pots.PotRoleApplication
import app.stikling.testStatus
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.moving.Words
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Same in-memory fake auth server and synthetic offline directory as the other role-entry tests. */
class CompareEditorApplication : PotRoleApplication(CollectionRole.Editor)

/** Start in the real menu or tab, not a row with an unconnected navigation callback. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
class CollectionEntryActionsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val words get() = Words(app.resources)
    @After fun close() = runBlocking { app.records.close() }

    private fun row(kind: String, i: Int, name: String, genus: String) = RawRecord.read(MainSpaces.collection, kind,
        """{"id":"10000000-0000-4000-8000-${i.toString().padStart(12, '0')}","nickname":"$name","name":"$name","genus":"$genus","createdAt":"2025-01-03T00:00:00Z","updatedAt":"2025-01-03T00:00:00Z"}""")
    private fun put(vararg rows: RawRecord) {
        runBlocking { app.records.open().saveLocal(rows.toList()) }
        app.collectionView.value = CollectionView(MainSpaces.collection, 7L)
    }

    private fun reach(label: String, click: Boolean = false) {
        val target = if (click) hasText(label) and hasClickAction() else hasText(label)
        ui.waitUntil("Reach '$label' (click=$click)", 30000) {
            if (ui.onAllNodes(target).fetchSemanticsNodes().isEmpty()) {
                val lists = ui.onAllNodes(hasScrollToNodeAction())
                for (i in lists.fetchSemanticsNodes().indices) runCatching { lists[i].performScrollToNode(target) }
            }
            ui.onAllNodes(target).fetchSemanticsNodes().isNotEmpty()
        }
        val node = ui.onAllNodes(target).onFirst()
        if (click) { runCatching { node.performScrollTo() }; node.performClick() }
    }

    private fun fits(label: String) {
        reach(label)
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        ui.onAllNodesWithText(label, useUnmergedTree = true).onFirst().fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val text = layouts.single()
        assertTrue("No measured lines: $label", text.lineCount > 0)
        assertFalse("Clipped height: $label", text.didOverflowHeight)
        for (i in 0 until text.lineCount) {
            assertFalse("Ellipsis: $label", text.isLineEllipsized(i))
            assertTrue("Line width: $label", text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
    }

    @Test fun fromPlantsTheGenusBarOpensAnEditableFilterNotADeadEndList() {
        put(row("plants", 1, "Synthetic shelf", "Hoya"), row("plants", 2, "Synthetic sill", "Mentha"))
        reach("Plants", true)
        reach(app.getString(R.string.collection_open), true)
        reach(app.getString(R.string.collection_title))
        // The oldest plant's clickable card also says Hoya. The count row (Hoya + 1) is the
        // web-equivalent filter entry, not the older card's botanical subtitle.
        val bar = hasText("Hoya") and hasText("1") and hasClickAction()
        ui.waitUntil("Hoya genus count row in Collection", 30000) {
            runCatching { ui.onNodeWithTag("collection-page").performScrollToNode(bar) }.isSuccess
        }
        ui.onNode(bar).performClick()
        // The live result count is on the plant list, never on the similarly named plant profile.
        fun count(n: Int) = app.resources.getQuantityString(R.plurals.today_plants, n, n.toString())
        reach(count(1))
        reach("Synthetic shelf")
        ui.onNodeWithText("Synthetic sill").assertDoesNotExist()
        reach(app.getString(R.string.plants_clear), true)
        reach(count(2))
        reach("Synthetic sill")
    }

    @Test @Config(sdk=[34], qualifiers="da-rDK-w412dp-h907dp", fontScale=2f)
    fun settingsAboutOpensTheLocalNameSourcesInDanish() {
        reach(app.getString(R.string.more), true)
        reach(app.getString(R.string.settings), true)
        fits(app.getString(R.string.collection_dictionary_detail))
        reach(app.getString(R.string.collection_dictionary_detail), true)
        fits(app.getString(R.string.dictionary_intro))
        reach(app.getString(R.string.settings), true)
        fits(app.getString(R.string.collection_plant_names_detail))
        reach(app.getString(R.string.collection_plant_names_detail), true)
        fits(app.getString(R.string.plant_names_hint))
        val click = androidx.compose.ui.semantics.SemanticsActions.OnClick
        val opensBrowser = SemanticsMatcher("source link announces browser") {
            it.config.contains(click) && it.config[click].label == app.getString(R.string.outside_open_in_browser)
        }
        ui.onNodeWithTag("plant-names").performScrollToNode(opensBrowser)
        ui.onNodeWithTag("plant-names").performScrollToNode(hasText(app.getString(R.string.settings)))
    }

    private fun deviceBack() = ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
    private fun openCompare() {
        reach(app.getString(R.string.more), true)
        reach(words.get("Compare.EntryLink"), true)
        ui.waitUntil(30000) { ui.onAllNodes(hasSetTextAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun coveringComparisonAndRecreatingTheActivityKeepTheSamePasteUntilBack() {
        openCompare()
        val pasted = "Synthetic window list"
        ui.onNode(hasSetTextAction()).performTextReplacement(pasted)
        ui.onNodeWithContentDescription(app.getString(R.string.search_open)).performClick()
        ui.onNodeWithContentDescription(app.getString(R.string.search_close)).performClick()
        reach(pasted)
        ui.activityRule.scenario.recreate()
        reach(pasted)
        deviceBack()
        ui.waitUntil(30000) { app.noBackupFilesDir.resolve("compare-drafts").listFiles().orEmpty().isEmpty() }
        reach(words.get("Compare.EntryLink"), true)
        ui.waitUntil(30000) { ui.onAllNodes(hasSetTextAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(pasted).assertDoesNotExist()
    }

    @Test fun reselectingTheActivePropagateTabKeepsItsVisibleSwapComparisonUntilRealBack() {
        val tab = hasText(app.getString(R.string.propagate)) and SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)
        ui.onNode(tab).performClick()
        reach(app.getString(R.string.offer_swaptitle), true)
        reach(words.get("Compare.EntryLink"), true)
        val box = hasSetTextAction() and isEnabled()
        ui.waitUntil("Compare editor in the Propagate stack", 30000) { ui.onAllNodes(box).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(box).performTextReplacement("Synthetic first version")
        ui.onNode(tab and isSelected()).performClick()
        reach("Synthetic first version")
        val last = "Synthetic latest version after reselect"
        ui.onNode(box).performTextReplacement(last)
        ui.onNodeWithContentDescription(app.getString(R.string.search_open)).performClick()
        ui.onNodeWithContentDescription(app.getString(R.string.search_close)).performClick()
        reach(last)
        ui.activityRule.scenario.recreate()
        reach(last)
        deviceBack()
        reach(words.get("Compare.EntryLink"))
        assertNoComparison()
    }

    @Test @Config(application = CompareEditorApplication::class)
    fun changingRoleOnTheOpenComparisonDoesNotLeaveAnUnreachablePrivateCopy() {
        val status = app.testStatus()
        ui.waitUntil("Synthetic editor ready", 30000) { status.value.active?.role == CollectionRole.Editor }
        openCompare()
        val editor = checkNotNull(status.value.active)
        val field = hasSetTextAction() and isEnabled()
        val old = "Only in the editor's synthetic draft"
        ui.onNode(field).performTextReplacement(old)
        fun visits() = checkNotNull(ui.activity.compareSession!!.saved().getBundle("visits")).size()
        assertEquals(1, visits())
        // Only role changes. The account, collection and page stay exactly the same.
        ui.runOnIdle { status.value = status.value.copy(active = editor.copy(role = CollectionRole.Viewer)) }
        ui.waitUntil("Viewer's empty input has replaced the editor's text", 30000) {
            ui.onAllNodes(field).fetchSemanticsNodes().isNotEmpty() && ui.onAllNodesWithText(old).fetchSemanticsNodes().isEmpty()
        }
        val current = "Viewer's separate synthetic list"
        ui.onNode(field).performTextReplacement(current)
        assertEquals(1, visits())
        val files = app.noBackupFilesDir.resolve("compare-drafts")
        assertTrue(files.walk().filter { it.isFile }.none { old in it.readText() })
        deviceBack()
        reach(words.get("Compare.EntryLink"))
        assertNoComparison()
    }

    private fun assertNoComparison() {
        ui.waitUntil("No private compare visit or file after real Back", 30000) {
            val routes = ui.activity.compareSession?.saved()?.getBundle("visits")
            routes != null && routes.size() == 0 && app.noBackupFilesDir.resolve("compare-drafts").walk().none { it.isFile }
        }
    }

    @Test fun fromCollectionAnOpenCuttingEditorCannotBeClosedByTheListBackButton() {
        val original = "Fixture tray"
        put(row("plants", 1, "Fixture mother", "Hoya"), RawRecord.read(MainSpaces.collection, "propagations",
            """{"id":"10000000-0000-4000-8000-000000000006","nickname":"$original","genus":"Hoya","method":"StemCutting","startedOn":"2025-01-03","stage":"Started","initialCount":2,"createdAt":"2025-01-03T00:00:00Z","updatedAt":"2025-01-03T00:00:00Z"}"""))
        reach(app.getString(R.string.plants), true)
        reach(app.getString(R.string.collection_open), true)
        reach(app.getString(R.string.collection_rooting_now), true)
        reach(original, true)
        ui.onNodeWithContentDescription(app.getString(R.string.batch_form_edit)).performClick()
        val name = hasSetTextAction() and hasText(app.getString(R.string.plant_form_nickname))
        ui.waitUntil(30000) { ui.onAllNodes(name).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(name).performTextReplacement("Unsaved synthetic name")
        ui.onAllNodes(hasText(app.getString(R.string.collection_title)) and hasClickAction()).assertCountEquals(0)
        deviceBack()
        reach(app.getString(R.string.plant_form_leave_no), true)
        ui.onNode(name).assertTextContains("Unsaved synthetic name")
        deviceBack()
        reach(app.getString(R.string.plant_form_leave_yes), true)
        reach(original)
        ui.onNodeWithText("Unsaved synthetic name").assertDoesNotExist()

        // A back tap as Save is accepted must not cancel the write.
        ui.onNodeWithContentDescription(app.getString(R.string.batch_form_edit)).performClick()
        ui.waitUntil(30000) { ui.onAllNodes(name).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(name).performTextReplacement("Saved synthetic name")
        reach(app.getString(R.string.away_save), true)
        deviceBack()
        ui.waitUntil(30000) {
            runBlocking { app.records.open().list(MainSpaces.collection, "propagations") }
                .singleOrNull()?.data?.get("nickname")?.toString() == "\"Saved synthetic name\""
        }
    }

    @Test fun bothCardsTellTheWholeStoryInEnglish() = cards("Swiss cheese plant")
    @Test @Config(sdk=[34], qualifiers="da-rDK-w360dp-h800dp", fontScale=2f)
    fun bothCardsTellTheWholeStoryInDanishAndLongCuttingsWrap() = cards("Fingerfilodendron")

    /** The same facts are reached from a real Collection root and from a species page. */
    private fun cards(everyday: String) {
        fun plant(i: Int, fields: String) = RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"10000000-0000-4000-8000-${i.toString().padStart(12,'0')}","genus":"Monstera","species":"deliciosa","createdAt":"2025-01-03T00:00:00Z","updatedAt":"2025-01-03T00:00:00Z",$fields}""")
        val longName = ("Synthetic long cutting ").repeat(8).trimEnd()
        put(plant(1, """"status":"Active","acquiredOn":"2020-03-04","tags":["Fixture longest tag"]"""),
            plant(2, """"status":"GivenAway","nickname":"Fixture past","leftTo":"Fixture recipient","leftFor":"Fixture moss","tags":["Fixture former tag"]"""),
            plant(3, """"status":"Sold","nickname":"Fixture sale","leftTo":"Fixture buyer","leftFor":"Fixture price","tags":["Fixture sold tag"]"""),
            RawRecord.read(MainSpaces.collection, "propagations",
                """{"id":"10000000-0000-4000-8000-000000000007","genus":"Monstera","species":"deliciosa","nickname":"$longName","method":"StemCutting","stage":"Started","startedOn":"2025-02-03","createdAt":"2025-01-03T00:00:00Z","updatedAt":"2025-01-03T00:00:00Z"}"""))
        reach(app.getString(R.string.plants), true)
        reach(app.getString(R.string.collection_open), true)
        reach(everyday)
        reach("Fixture longest tag")
        reach(app.getString(R.string.dictionary_browse_link), true)
        ui.waitUntil(30000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextReplacement("Monstera del")
        reach("Monstera deliciosa", true)
        reach(app.getString(R.string.history_departure_given_to_swapped, "Fixture recipient", "Fixture moss"))
        reach("Fixture former tag")
        reach(app.getString(R.string.history_departure_sold_to_for, "Fixture buyer", "Fixture price"))
        reach("Fixture sold tag")
        if (app.resources.configuration.fontScale >= 2f) fits(longName)
    }

    @Test fun longRemainderIsPagedAndEachDisclosureAnnouncesItsOwnState() {
        openCompare()
        val list = (1..45).map { "Fixture plant " + it.toString().padStart(2, '0') }
        ui.onNode(hasSetTextAction()).performTextReplacement((list + "123456").joinToString("\n"))
        reach(words.get("Compare.Go"), true)
        reach(words.get("Compare.PlainHave"), true)
        val rest = words.get("Compare.More", 45)
        val unread = words.count("Compare.Unread", 1)
        fun openState(label: String, open: Boolean) {
            reach(label)
            ui.onNode(hasText(label) and hasClickAction()).assert(SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
                app.getString(if (open) R.string.week_screen_expanded else R.string.week_screen_collapsed)))
        }
        openState(rest, true)
        ui.onNodeWithText(list[20]).assertDoesNotExist()
        reach(app.getString(R.string.collection_compare_next), true)
        reach(list[20])
        ui.onNodeWithText(list.first()).assertDoesNotExist()
        reach(rest, true); openState(rest, false)
        openState(unread, false); reach(unread, true); openState(unread, true)
        reach("123456")
    }

    @Test fun aMatchedListCanFoldTheRestAndCopyTheEditedReplyWithoutStoringTheVisitor() {
        put(row("wishes", 7, "Synthetic mint", ""))
        reach(app.getString(R.string.more), true)
        reach(words.get("Compare.EntryLink"), true)
        ui.waitUntil(30000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextReplacement("Synthetic mint\nSynthetic fern")
        reach(words.get("Compare.Go"), true)
        reach(words.get("Compare.PlainHave"), true)
        reach(words.get("Compare.TheyHaveIt"))
        ui.onNodeWithText("Synthetic fern").assertDoesNotExist()
        val more = words.get("Compare.More", 1)
        reach(more, true)
        reach("Synthetic fern")
        reach(more, true)
        ui.onNodeWithText("Synthetic fern").assertDoesNotExist()
        reach(words.get("Compare.SendReply"), true)
        ui.waitUntil(30000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).assertTextContains(app.getString(R.string.offer_text_keptinstikling), substring = true)
        ui.onNode(hasSetTextAction()).performTextReplacement("My synthetic reply")
        reach(words.get("Compare.Copy"), true)
        val clip = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("My synthetic reply", clip.primaryClip?.getItemAt(0)?.text?.toString())
        reach(app.getString(R.string.act_close), true)
        reach(words.get("Compare.Change"), true)
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntil(30000) { app.noBackupFilesDir.resolve("compare-drafts").listFiles().orEmpty().isEmpty() }
    }
}
