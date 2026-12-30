package app.stikling.growing

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isDeleted
import app.stikling.core.sync.CollectionRole
import app.stikling.plants.OpenPages
import app.stikling.testStatus
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Flowerings and leaves on the pages of the real app, with its own database and no account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GrowingPagesTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val page = listOf("plant:${id(1)}")

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun save(vararg records: RawRecord) = runBlocking { app.records.open().saveLocal(records.toList()) }
    private fun live(kind: String) = runBlocking { app.records.open().list(MainSpaces.collection, kind) }.filterNot { it.isDeleted() }.map { it.data }
    private fun plant() = record("plants", """{"id":"${id(1)}","nickname":"Fern","status":"Active"}""")
    private fun mark(n: Int, stage: String, on: String) =
        record("floweringMarks", """{"id":"${id(n)}","plantId":"${id(1)}","stage":"$stage","on":"$on"}""")
    private fun leaf(n: Int, rating: String, on: String, type: String = "Plant", of: Int = 1) =
        record("leaves", """{"id":"${id(n)}","subjectType":"$type","subjectId":"${id(of)}","on":"$on","rating":"$rating"}""")

    private fun text(res: Int) = ui.activity.getString(res)
    private fun await(what: SemanticsMatcher) = ui.waitUntil(15_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }
    private fun gone(what: SemanticsMatcher) = ui.waitUntil(15_000) { ui.onAllNodes(what).fetchSemanticsNodes().isEmpty() }
    private fun button(text: String) = hasText(text) and hasClickAction() and isEnabled()

    /** A sheet is above the page, so its button is the last with the text. */
    private fun tap(text: String) {
        await(button(text))
        val last = ui.onAllNodes(button(text)).onLast()
        // The buttons at the bottom of a form stay in place, so there is nothing to scroll
        try { last.performScrollTo() } catch (_: AssertionError) {}
        last.performClick()
        ui.waitForIdle()
    }
    private fun menu(name: Int = R.string.plant_form_actions) {
        await(hasContentDescription(text(name)))
        ui.onNode(hasContentDescription(text(name))).performClick()
    }
    /** Brings a part of the page's list on the screen. */
    private fun find(what: SemanticsMatcher) {
        await(hasScrollToIndexAction())
        ui.waitUntil(15_000) {
            runCatching { ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(what) }.isSuccess
        }
    }

    @Test
    fun buddingIsMarkedInTheMenuAndTakenBackOnTheCard() {
        save(plant())
        Restart(ui).show(app, page)
        menu()
        tap("Flowering")
        tap("Spike or buds")
        await(hasText("Marked as spike or buds."))
        assertEquals("Buds", live("floweringMarks").single()["stage"]!!.jsonPrimitive.content)
        tap("Close")
        await(hasText("In bud"))

        val row = hasText("In bud since", substring = true) and hasClickAction()
        find(row)
        ui.onNode(row).performClick()
        val remove = hasContentDescription("Remove Spike or buds", substring = true)
        await(remove)
        ui.onNode(remove).performClick()

        gone(hasText("This flowering"))
        gone(hasText("In bud"))
        assertTrue(live("floweringMarks").isEmpty())
        assertTrue(live("timeline").isEmpty())
    }

    @Test
    @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun bothRemoveButtonsLineUpAndNameTheirOwnMarkInDanishAfterRestart() =
        removeSecondOfTwo("Blomsterstilk eller knopper · september 2024", "I blomst · oktober 2024", "oktober 2024")

    @Test
    fun bothRemoveButtonsNameTheirOwnStageAndDateInEnglish() =
        removeSecondOfTwo("Spike or buds · September 2024", "In flower · October 2024", "October 2024")

    private fun removeSecondOfTwo(buds: String, flower: String, month: String) {
        save(plant(), mark(20, "Buds", "2024-09"), mark(21, "InFlower", "2024-10"))
        val restart = Restart(ui)
        restart.show(app, page)
        val period = hasText("2024") and hasText(month, substring = true) and hasClickAction()
        find(period)
        ui.onNode(period).performClick()
        fun remove(line: String) = hasContentDescription(ui.activity.getString(R.string.growing_mark_remove, line)) and hasClickAction()
        await(remove(flower))
        restart.turn()
        restart.now()
        await(remove(flower))
        fun right(line: String): Float {
            val words = ui.onNodeWithText(line, useUnmergedTree = true)
            words.performScrollTo()
            val results = mutableListOf<TextLayoutResult>()
            words.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
            val layout = results.single()
            assertTrue(!layout.didOverflowHeight && layout.lineCount > 0)
            for (i in 0 until layout.lineCount) {
                assertTrue(!layout.isLineEllipsized(i) && layout.getLineRight(i) - layout.getLineLeft(i) <= layout.size.width + 1)
            }
            val textRight = words.fetchSemanticsNode().boundsInRoot.right
            val button = ui.onNode(remove(line)).performScrollTo().fetchSemanticsNode().boundsInRoot
            assertTrue("The mark should wrap beside Remove, not push it onto another line", textRight <= button.left + 1f)
            return button.right
        }
        assertEquals(right(buds), right(flower), 1f)
        ui.onNode(remove(flower)).performClick()
        gone(remove(flower))
        ui.onNode(remove(buds)).assertIsEnabled()
        assertEquals(id(20), live("floweringMarks").single()["id"]!!.jsonPrimitive.content)
    }

    @Test
    fun theSheetOffersWhatComesNext() {
        save(plant(), mark(20, "InFlower", LocalDate.now().minusDays(2).toString()))
        Restart(ui).show(app, page)
        await(hasText("In flower"))
        menu()
        tap("Flowering")
        await(button("Done"))
        ui.onAllNodes(button("Spike or buds")).assertCountEquals(0)
        tap("Done")
        await(hasText("Marked done flowering."))
        tap("Close")
        gone(hasText("In flower"))
        assertEquals(2, live("floweringMarks").size)
    }

    @Test
    fun aPastMonthHasNoInventedDayOnThePlantCard() {
        val month = YearMonth.now().minusMonths(7)
        save(plant(), mark(20, "InFlower", month.toString()))
        Restart(ui).show(app, page)
        val name = month.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.ENGLISH)
        await(hasText("Still in flower? Last marked in $name."))
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aMonthOnlyBudMarkReadsNaturallyInDanish() {
        val month = YearMonth.now().minusMonths(7)
        save(plant(), mark(20, "Buds", month.toString()))
        Restart(ui).show(app, page)
        val name = month.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.forLanguageTag("da"))
        await(hasText("Har den stadig knopper? Sidst markeret i $name."))
    }

    @Test
    fun anOldFloweringIsAskedAbout() {
        save(plant(), mark(20, "Buds", LocalDate.now().minusDays(200).toString()))
        Restart(ui).show(app, page)
        await(hasText("Does it still have buds?", substring = true))
        tap("Yes")
        gone(hasText("Does it still have buds?", substring = true))
        await(hasText("In bud"))
        assertEquals(2, live("floweringMarks").size)
    }

    @Test
    fun aPastFloweringStaysThroughARestartAndIsSaved() {
        save(plant())
        val restart = Restart(ui)
        restart.show(app, page)
        menu()
        tap("Flowering")
        tap("Add a past flowering")
        await(hasText("In flower from"))
        ui.onAllNodes(hasText("Add") and hasClickAction()).onLast().assertIsNotEnabled()
        ui.onAllNodes(button("Year only"))[0].performScrollTo().performClick()
        val year = hasContentDescription("Year: ", substring = true) and hasClickAction()
        await(year)
        ui.onNode(year).performScrollTo().performClick()
        val last = (LocalDate.now().year - 1).toString()
        await(hasText(last) and isSelectable())
        ui.onNode(hasText(last) and isSelectable()).performClick()
        await(button("Add"))

        restart.now()

        await(hasContentDescription("Year: $last"))
        tap("Add")
        gone(hasText("In flower from"))
        assertEquals(last, live("floweringMarks").single()["on"]!!.jsonPrimitive.contentOrNull)
        assertTrue(live("timeline").isEmpty())
        find(hasText("See the flowering calendar"))
        tap("See the flowering calendar")
        // A year alone has no month to be shown in
        await(hasText(text(R.string.week_flowering_flowering_empty_title)))
        tap(text(R.string.week_flowering_flowering_help_link))
        await(hasText("How do I keep track of when a plant flowers?", substring = true))
    }

    @Test
    fun aPastFloweringWithOnlyOneYearKnownStaysOneFinishedRow() {
        save(plant())
        val restart = Restart(ui)
        restart.show(app, page)
        menu()
        tap("Flowering")
        tap("Add a past flowering")
        val year = (LocalDate.now().year - 1).toString()
        repeat(2) { field ->
            await(button("Year only"))
            ui.onAllNodes(button("Year only"))[field].performScrollTo().performClick()
            val empty = hasContentDescription("Year: " + text(R.string.plant_form_not_set)) and hasClickAction()
            await(empty)
            ui.onNode(empty).performScrollTo().performClick()
            await(hasText(year) and isSelectable())
            ui.onNode(hasText(year) and isSelectable()).performClick()
        }
        restart.now()
        tap("Add")
        gone(hasText("In flower from"))
        find(hasText("In flower $year to $year"))
        assertEquals(2, live("floweringMarks").size)
    }

    @Test
    fun aMonthIsSavedOnlyWhenBothItsPartsArePicked() {
        save(plant())
        Restart(ui).show(app, page)
        menu()
        tap("Flowering")
        tap("Add a past flowering")
        await(button("Month"))
        ui.onAllNodes(button("Month"))[0].performScrollTo().performClick()
        val last = (LocalDate.now().year - 1).toString()
        val year = hasContentDescription("Year: ", substring = true) and hasClickAction()
        await(year)
        ui.onNode(year).performScrollTo().performClick()
        await(hasText(last) and isSelectable())
        ui.onNode(hasText(last) and isSelectable()).performClick()
        await(hasContentDescription("Year: $last"))
        ui.onAllNodes(hasText("Add") and hasClickAction()).onLast().assertIsNotEnabled()

        ui.onNode(hasContentDescription("Month: Not set") and hasClickAction()).performScrollTo().performClick()
        await(hasText("May"))
        ui.onNodeWithText("May").performScrollTo().performClick()
        tap("Add")
        gone(hasText("In flower from"))
        assertEquals("$last-05", live("floweringMarks").single()["on"]!!.jsonPrimitive.content)
        find(hasText("See the flowering calendar"))
        tap("See the flowering calendar")
        await(hasText(text(R.string.week_flowering_flowering_through_year)))
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aLeafIsLoggedCorrectedAndRemovedInDanish() {
        save(plant())
        Restart(ui).show(app, page)
        menu()
        tap("Nyt blad")
        await(hasText("Hvor broget er det?"))
        ui.onAllNodes(hasText("Gem") and hasClickAction()).onLast().assertIsNotEnabled()
        tap("Høj")
        tap("Gem")
        gone(hasText("Hvor broget er det?"))
        assertEquals("High", live("leaves").single()["rating"]!!.jsonPrimitive.content)

        val row = hasText("Høj") and hasClickAction()
        find(row)
        ui.onNode(row).performClick()
        await(hasText("Dette blad"))
        tap(text(R.string.history_variegation_reverted))
        tap("Gem")
        find(hasText("Det nyeste blad er grønt igen."))

        val changed = hasText(text(R.string.history_variegation_reverted)) and hasClickAction()
        find(changed)
        ui.onNode(changed).performClick()
        tap("Fjern")
        await(hasText("Fjern dette blad? Billederne bliver i historikken."))
        tap("Fjern")
        gone(hasText("Dette blad"))
        assertTrue(live("leaves").isEmpty())
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp", fontScale = 2f)
    fun anImportedLeafWithAnEmptyPhotoListCanBeCorrectedFromThePlant() {
        save(plant(),
            record("leaves", """{"id":"${id(30)}","subjectId":"${id(1)}","on":"2020-03-02","rating":"High","timelineEntryId":"${id(31)}"}"""),
            record("timeline", """{"id":"${id(31)}","subjectId":"${id(1)}","kind":"Change","event":"NewLeaf","photoIds":null}"""))
        Restart(ui).show(app, page)
        val leaf = hasText("Høj") and hasClickAction()
        find(leaf)
        ui.onNode(leaf).performClick()
        tap(text(R.string.history_variegation_reverted))
        tap("Gem")
        gone(hasText("Dette blad"))
        find(hasText("Det nyeste blad er grønt igen."))
        assertEquals("Reverted", live("leaves").single()["rating"]!!.jsonPrimitive.content)
    }

    @Test
    fun aLeafIsLoggedOnAPropagation() {
        save(record("propagations", """{"id":"${id(2)}","nickname":"Cuttings","type":"Cutting","stage":"Rooted","initialCount":2,"remainingCount":2,"startedOn":"2026-03-01"}"""),
            leaf(30, "High", "2026-03-02", "Propagation", 2))
        Restart(ui).show(app, listOf("propagation:${id(2)}"))
        menu(R.string.batch_end_propagations_det_more_label)
        tap("New leaf")
        tap("Low")
        tap("Save")
        gone(hasText("How variegated is it?"))
        assertEquals(2, live("leaves").size)
        find(hasText("High"))
        ui.onNode(hasText("Low") and hasClickAction()).assertExists()
    }

    @Test
    fun aHelperReadsButChangesNothing() {
        val application = app
        val helper = ActiveRecords(Login(id(7)), id(7), id(8), CollectionRole.Helper)
        val status = application.testStatus()
        status.value = status.value.copy(active = helper)
        val today = LocalDate.now()
        save(*listOf(plant(), mark(20, "Buds", today.minusDays(200).toString()), leaf(30, "High", today.minusDays(3).toString()))
            .map { RawRecord.read(helper.space, it.key.kind, it.json) }.toTypedArray())
        ui.runOnUiThread { application.collectionView.value = CollectionView(helper.space, System.nanoTime()) }
        Restart(ui).show { OpenPages(application, CollectionView(helper.space), page, R.string.back) {} }

        find(hasText("High"))
        ui.onAllNodes(hasText("High") and hasClickAction()).assertCountEquals(0)
        ui.onAllNodes(hasText("Add a past flowering")).assertCountEquals(0)
        ui.onAllNodes(hasText("Does it still have buds?", substring = true)).assertCountEquals(0)
    }
}
