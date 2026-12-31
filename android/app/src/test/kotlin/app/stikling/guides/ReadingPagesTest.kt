package app.stikling.guides

import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.settle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingPagesTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val application get() = ui.activity.application as StiklingApplication
    private fun word(id: Int, vararg with: Any) = ui.activity.getString(id, *with)

    @After fun close() = runBlocking { application.records.close() }

    private fun visible(text: String) = ui.waitUntil(20_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun gone(text: String) = ui.waitUntil(20_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    private fun click(text: String) {
        visible(text)
        ui.onAllNodes(hasText(text) and hasClickAction()).onFirst().performScrollTo().performClick()
    }
    private fun open(row: Int) {
        ui.onNodeWithText(word(R.string.more)).performClick()
        click(word(row))
    }
    private fun systemBack() = ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    private fun help(language: String) = runBlocking { checkNotNull(application.texts.get(AppText.Help, language)) }
    private fun question(id: String) = checkNotNull(help(word(R.string.today_language)).entry(id)).question

    private fun isOpen(question: String) = ui.onAllNodes(hasText(question) and hasClickAction()).onFirst()
        .fetchSemanticsNode().config.getOrNull(SemanticsActions.Collapse) != null

    @Test fun aSearchLeadsToTheOpenAnswerAndIsStillThereOnTheWayBack() {
        open(R.string.guides_help_help)
        visible(word(R.string.guides_help_start_here))
        ui.onNode(hasSetTextAction()).performTextInput("wishlist")
        val question = question("wishlist")
        click(question)
        visible(checkNotNull(help("en").topicOf("wishlist")).title)
        assertTrue(isOpen(question))

        ui.activityRule.scenario.recreate()
        visible(question)
        assertTrue(isOpen(question))

        systemBack()
        visible(word(R.string.guides_help_search_clear))
        ui.onNodeWithText("wishlist").assertExists()
        systemBack()
        visible(word(R.string.people_title))

        // A page that was closed starts over
        click(word(R.string.guides_help_help))
        visible(word(R.string.guides_help_start_here))
        ui.onNodeWithText(word(R.string.guides_help_search_clear)).assertDoesNotExist()
    }

    @Test fun anAnswerOpensThePageItIsAboutAndComesBackOpen() {
        open(R.string.guides_help_help)
        visible(word(R.string.guides_help_start_here))
        ui.onNode(hasSetTextAction()).performTextInput("wishlist")
        val question = question("wishlist")
        click(question)
        visible(question)
        val label = word(R.string.guides_help_open_page, word(R.string.wishes_wishlist_title))
        click(label)
        visible(word(R.string.wishes_wishlist_add))
        systemBack()
        visible(question)
        assertTrue(isOpen(question))
        click(question)
        assertEquals(false, isOpen(question))
    }

    private fun ask(id: String) {
        val question = question(id)
        ui.onNode(hasSetTextAction()).performTextInput(question)
        // The search box holds the same words, so the tap has to be on the answer that was found
        val found = hasText(question) and hasClickAction() and !hasSetTextAction()
        ui.waitUntil(20_000) { ui.onAllNodes(found).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(found).onFirst().performScrollTo().performClick()
    }

    private val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    @Test fun helpExplainsThatLeavingClosesAccessRatherThanWipingThePhone() {
        open(R.string.guides_help_help)
        visible(word(R.string.guides_help_start_here))
        ask("leave-collection")
        val access = "you can’t open the collection here"
        ui.waitUntil(20_000) { ui.onAllNodesWithText(access, substring = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(access, substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("A copy may still be on this phone", substring = true).assertExists()
    }

    @Test fun thePestsLinkInWhatsNewOpensAndReturnsFromTheMagnifierAndFromMore() {
        val title = word(R.string.guides_help_whats_new)
        val news = word(R.string.guides_help_whats_new_intro)
        val link = word(R.string.guides_help_open_page, word(R.string.problems_pests_title))
        val pests = word(R.string.problems_pests_empty)
        for (fromSearch in listOf(true, false)) {
            if (fromSearch) {
                ui.onNodeWithContentDescription(word(R.string.search_open)).performClick()
                visible(word(R.string.search_placeholder))
                ui.onNode(hasSetTextAction()).performTextInput("changelog")
                click(title)
            } else open(R.string.guides_help_whats_new)
            visible(news)
            // The first real "pests" link in the bundled news is the treatment checklist.
            click(link)
            visible(pests)
            systemBack()
            visible(news)
            systemBack()
            if (fromSearch) {
                visible(word(R.string.search_placeholder))
                ui.onNode(hasSetTextAction() and hasText("changelog")).assertExists()
                ui.onNodeWithContentDescription(word(R.string.search_close)).performClick()
                ui.onNodeWithContentDescription(word(R.string.search_open)).assertExists()
                ui.onNodeWithText(pests).assertDoesNotExist()
            } else {
                visible(word(R.string.more_migrate))
                ui.onNodeWithText(pests).assertDoesNotExist()
            }
        }
    }

    @Test fun aButtonInAnAnswerNamesThePageAsTheAppDoes() {
        open(R.string.guides_help_help)
        visible(word(R.string.guides_help_start_here))
        ask(help("en").topics.flatMap { it.entries }.first { it.opens == listOf("backup") }.id)
        click(word(R.string.guides_help_open_page, word(R.string.backup_title)))
    }

    @Test fun aPageOpenedFromHelpSaysBackRatherThanMore() {
        val entries = help("en").topics.flatMap { it.entries }
        open(R.string.guides_help_help)
        for ((address, title) in listOf("orders" to R.string.orders_list_title, "pots" to R.string.pots_title)) {
            visible(word(R.string.guides_help_start_here))
            ask(entries.first { address in it.opens }.id)
            click(word(R.string.guides_help_open_page, word(title)))
            visible(word(R.string.back))
            systemBack()
            gone(word(R.string.back))
            systemBack()
            click(word(R.string.guides_help_search_clear))
            systemBack()
            click(word(R.string.guides_help_help))
        }
    }

    @Test fun theStocktakeOpenedFromWhatsNewSaysBack() {
        open(R.string.guides_help_whats_new)
        visible("December 2026")
        click(word(R.string.guides_help_open_page, word(R.string.today_stocktake)))
        visible(word(R.string.back))
        systemBack()
        visible("December 2026")
    }

    @Test fun aRelatedQuestionThePageWasOpenedAtOpensAgain() {
        val topic = help("en").topics.first { topic -> topic.entries.any { from -> topic.entries.any { it.id in from.related } } }
        val from = topic.entries.first { entry -> topic.entries.any { it.id in entry.related } }
        val to = topic.entries.first { it.id in from.related }
        open(R.string.guides_help_help)
        visible(word(R.string.guides_help_start_here))
        ask(to.id)
        visible(topic.title)
        click(to.question)
        assertEquals(false, isOpen(to.question))
        ui.onNode(hasText(from.question) and heading and hasClickAction()).performScrollTo().performClick()
        ui.onNode(hasText(to.question) and hasClickAction() and !heading).performScrollTo().performClick()
        ui.waitForIdle()
        // The link is still there with the same words, so the question itself is the one that is a heading
        val row = ui.onNode(hasText(to.question) and heading)
        assertTrue(row.fetchSemanticsNode().config.getOrNull(SemanticsActions.Collapse) != null)
        row.assertIsDisplayed()
    }

    @Test fun theGroupsOfPagesOnOtherSitesAreHeadings() {
        open(R.string.guides_help_guides)
        val group = runBlocking { checkNotNull(application.texts.get(AppText.Guides, "en")) }.outside.first().title
        visible(group)
        assertTrue(ui.onAllNodes(hasText(group) and heading).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun nothingFoundSaysSoAndCanBeCleared() {
        open(R.string.guides_help_help)
        visible(word(R.string.guides_help_start_here))
        ui.onNode(hasSetTextAction()).performTextInput("xyzzy")
        visible(word(R.string.guides_help_search_nothing, "xyzzy"))
        click(word(R.string.guides_help_search_clear))
        visible(word(R.string.guides_help_start_here))
    }

    @Test fun theCheckingGuideNamesThePestNextToItsSign() = readPestTable("en")

    @Test
    @Config(qualifiers = "da-rDK-w393dp-h852dp", fontScale = 2f)
    fun theCheckingGuideNamesThePestNextToItsSignInDanish() = readPestTable("da")

    private fun readPestTable(language: String) {
        val shelf = runBlocking { checkNotNull(application.texts.get(AppText.Guides, language)) }
        val guide = checkNotNull(shelf.guide("checking-for-pests"))
        val table = guide.blocks.filterIsInstance<GuideBlock.Section>().flatMap { it.blocks }
            .filterIsInstance<GuideBlock.Links>().first { it.rows.any { row -> row.text != null } }
        open(R.string.guides_help_guides)
        click(guide.title)
        for (row in table.rows) {
            val pest = checkNotNull(shelf.guide(row.guide))
            val sign = checkNotNull(row.text)
            ui.onNode(hasText(pest.title) and hasText(sign) and hasClickAction()).performScrollTo().assertHeightIsAtLeast(48.dp)
        }
        val first = table.rows.first()
        val pest = checkNotNull(shelf.guide(first.guide))
        ui.onNode(hasText(pest.title) and hasText(checkNotNull(first.text)) and hasClickAction()).performScrollTo().performClick()
        visible(pest.lead)
    }

    @Test fun aGuideKeepsTheMethodThatWasPickedAndOpensAnotherGuide() {
        open(R.string.guides_help_guides)
        click("Taking a cutting")
        visible("Root it in")
        click("Sphagnum moss")
        ui.activityRule.scenario.recreate()
        visible("Root it in")
        ui.onAllNodes(hasText("Sphagnum moss") and hasClickAction()).onFirst().assertIsSelected()
        click(word(R.string.guides_help_guides))
        visible(word(R.string.guides_help_other_sites))
        click("Thrips")
        visible(word(R.string.guides_help_written_from))
    }

    @Test fun followingGuideLinksInBothDirectionsKeepsTheOriginalVisit() = revisitCutting("en")

    @Test
    @Config(qualifiers = "da-rDK-w393dp-h852dp")
    fun followingGuideLinksInBothDirectionsKeepsTheOriginalVisitInDanish() = revisitCutting("da")

    private fun revisitCutting(language: String) {
        val shelf = runBlocking { checkNotNull(application.texts.get(AppText.Guides, language)) }
        val cutting = checkNotNull(shelf.guide("taking-a-cutting"))
        val hoyas = checkNotNull(shelf.guide("hoyas"))
        val methods = cutting.blocks.filterIsInstance<GuideBlock.Methods>().single().methods
        val moss = methods.single { it.id == "sphagnum" }.title
        val vertical = SemanticsProperties.VerticalScrollAxisRange
        val page = SemanticsMatcher.keyIsDefined(vertical) and hasAnyDescendant(hasText(cutting.lead))
        fun position() = ui.onNode(page).fetchSemanticsNode().config[vertical].value()
        fun chip(title: String) = ui.onNode(hasText(title) and hasClickAction())

        open(R.string.guides_help_guides)
        click(cutting.title)
        visible(cutting.lead)
        click(moss)
        chip(moss).assertIsSelected()
        val link = ui.onNode(hasText(hoyas.title) and hasClickAction())
        link.performScrollTo().assertIsDisplayed()
        ui.settle()
        val original = position()
        assertTrue(original > 0f)
        link.performClick()

        // Both guides have the same rooting choices, so wait for each guide's own introduction.
        visible(hoyas.lead)
        click(cutting.title)
        visible(cutting.lead)
        chip(methods.first().title).assertIsSelected()

        systemBack()
        visible(hoyas.lead)
        systemBack()
        visible(cutting.lead)
        ui.settle()
        assertEquals(original, position(), 1f)
        link.assertIsDisplayed()
        chip(moss).assertIsSelected()
    }

    @Test fun aSourceOpensInTheBrowser() {
        open(R.string.guides_help_guides)
        click("Taking a cutting")
        visible(word(R.string.guides_help_written_from))
        val source = runBlocking { checkNotNull(application.texts.get(AppText.Guides, "en")) }.guide("taking-a-cutting")!!.sources.first()
        click(source.title)
        val sent = shadowOf(ui.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, sent.action)
        assertEquals(source.url, sent.dataString)
    }

    @Test fun whatsNewOpensThePagesItNames() {
        open(R.string.guides_help_whats_new)
        visible("December 2026")
        click(word(R.string.guides_help_open_page, word(R.string.breeding_nav_book)))
        visible(word(R.string.r7_cross_log_title))
        systemBack()
        visible("December 2026")
    }

    @Test fun problemsOpensOverWhatsNewAndGoesBackToIt() {
        open(R.string.guides_help_whats_new)
        visible("December 2026")
        click(word(R.string.guides_help_open_page, word(R.string.problems_pests_title)))
        visible(word(R.string.problems_open_acase))
        visible(word(R.string.back))
        systemBack()
        visible("December 2026")
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h640dp-night", fontScale = 2f)
    fun largeDanishTextCanBeReadAndTapped() {
        open(R.string.guides_help_help)
        visible("Start her")
        val essential = help("da").topics.flatMap { it.entries }.first { it.essential }
        ui.onNode(hasText(essential.question) and hasClickAction()).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(isOpen(essential.question))
        systemBack()
        click("Guider")
        click("Trips")
        visible("Skrevet ud fra")
        ui.onNodeWithText("Skrevet ud fra").performScrollTo().assertIsDisplayed()
    }

    @Test fun aQuestionIsAHeadingThatSaysWhatItDoes() {
        open(R.string.guides_help_help)
        visible(word(R.string.guides_help_start_here))
        val essential = help("en").topics.flatMap { it.entries }.first { it.essential }
        val row = ui.onNode(hasText(essential.question) and heading and hasClickAction())
        assertTrue(row.fetchSemanticsNode().config.getOrNull(SemanticsActions.Expand) != null)
        row.performScrollTo().performClick()
        assertTrue(isOpen(essential.question))
    }
}
