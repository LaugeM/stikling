package app.stikling.story

import android.print.PrintAttributes
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.R
import app.stikling.Restart
import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.measurements.*
import app.stikling.core.settings.DateStyle
import app.stikling.core.sync.PhotoRules
import app.stikling.core.sync.PhotoSize
import app.stikling.core.plants.*
import app.stikling.plants.historyEntryOffset
import app.stikling.plants.historyItemsAfter
import kotlin.time.Instant
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StoryScreensTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private val app get()=ui.activity.application as StiklingApplication
    private val id="abcdef00-1234-4567-89ab-000000000001"
    private val space=MainSpaces.collection

    @After fun close()=runBlocking {app.records.close()}
    private fun plant(name:String="Fern") {
        val json="""{"id":"$id","nickname":"$name","notes":"Original note","status":"Active",
            "pricePaid":987654,"leftTo":"Private recipient","origin":"Unknown","createdAt":"2026-01-02T09:00:00Z"}"""
        runBlocking {app.records.open().saveLocal(listOf(RawRecord.read(space,"plants",json)))}
        app.collectionView.value=CollectionView(space,1)
    }
    private fun show(content:@Composable ()->Unit) {
        ui.activityRule.scenario.onActivity {activity->activity.setContent {StiklingTheme {content()}}}
    }
    private fun await(text:String) {
        ui.waitUntil(10_000){ui.onAllNodesWithText(text,substring=true).fetchSemanticsNodes().isNotEmpty()}
    }

    @Test fun paperUsesTheLastConjunctionAndOnePassedOnLineInBothLanguages() {
        val subject = StoryIdentity("one","Fern",null,null,null,"Active",false,false,null)
        val g = StoryGiven(listOf("Cutting" to 1, "Seed" to 2, "Leaf" to 3), 2, 1, 2, 0)
        val paper = StoryPaper(subject,null,null,null,emptyList(),emptyList(),g,emptyList())
        for ((language, taken, passed) in listOf(
            Triple("en","1 cutting, 2 seeds and 3 leaves taken, 2 rooted","1 given away and 2 sold"),
            Triple("da","1 stikling, 2 frø og 3 blade taget, 2 har slået rødder","1 givet væk og 2 solgt")
        )) {
            val config = android.content.res.Configuration(app.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag(language)) }
            val resources = app.createConfigurationContext(config).resources
            val lines = paper.lines(resources, StoryDates(language, DateStyle.DayFirst)).filterIsInstance<PaperLine.Words>().map { it.text }
            assertTrue(taken in lines)
            assertTrue(passed in lines)
            assertFalse(lines.any { it == "2 sold" || it == "2 solgt" })
        }
    }

    @Test fun seedFamilyCardsUseTheGerminationStagesWithoutRelabellingCuttings() {
        val stages = listOf("Started", "Rooting", "Rooted")
        assertEquals(listOf(R.string.today_stage_sown,R.string.today_stage_germinating,
            R.string.today_stage_sprouted), stages.map { familyStage(it, "Seed") })
        assertEquals(listOf(R.string.today_stage_started,R.string.today_stage_rooting,
            R.string.today_stage_rooted), stages.map { familyStage(it, "Cutting") })
    }

    @Test fun printDraftDoesNotWriteOriginalOrExposeRecipientOrPrice() {
        plant()
        show {PlantStoryPage(CollectionView(space),id){}}
        await("A few words from you")
        ui.onNode(hasSetTextAction()).performTextReplacement("For the windowsill")
        ui.onNode(hasText("About it") and hasClickAction()).performClick()
        val record=runBlocking {app.records.open().list(space,"plants").single().data.toString()}
        assertTrue(record.contains("Original note")); assertFalse(record.contains("For the windowsill"))
        checkPrivateStoryPaper(app,space,id)
        ui.onAllNodesWithText("Private recipient",substring=true).assertCountEquals(0)
        ui.onAllNodesWithText("987654",substring=true).assertCountEquals(0)
    }

    @Test fun printRejectsAMovedPhotoFromThePinnedPickerAndKeepsTheOwnersWordsForReview() {
        plant()
        val photo = "abcdef00-1234-4567-89ab-000000000022"
        val other = "abcdef00-1234-4567-89ab-000000000023"
        fun storePhoto(subject: String) = runBlocking {
            app.records.open().saveLocal(listOf(RawRecord.read(space, "photos",
                """{"id":"$photo","subjectId":"$subject","subjectType":"Plant","takenAt":"2026-01-03T10:00:00Z"}""")))
        }
        storePhoto(id)
        show { PlantStoryPage(CollectionView(space),id){} }
        await("A few words from you")
        ui.onNode(hasSetTextAction()).performTextReplacement("For the new home")
        storePhoto(other)
        val list = ui.onNode(hasScrollToIndexAction())
        val print = hasText("Print or save as PDF") and hasClickAction()
        list.performScrollToNode(print)
        ui.onNode(print).performClick()
        await("The story or your choices changed")
        list.performScrollToIndex(0)
        ui.onNode(hasSetTextAction()).assertTextContains("For the new home")
        ui.onAllNodes(hasText("Photos") and hasClickAction()).assertCountEquals(0)
    }

    @Test fun removingAndRestoringTheScreenKeepsTheUnprintedDraft() {
        plant()
        var visible by mutableStateOf(true)
        show {
            val holder=rememberSaveableStateHolder()
            if (visible) holder.SaveableStateProvider("history") {
                PlantStoryPage(CollectionView(space),id){}
            }
        }
        await("A few words from you")
        ui.onNode(hasSetTextAction()).performTextReplacement("Only in my draft")
        ui.runOnIdle { visible=false }; ui.waitForIdle()
        ui.runOnIdle { visible=true }; await("A few words from you")
        ui.onNode(hasSetTextAction()).assertTextContains("Only in my draft")
        val stored=runBlocking {app.records.open().list(space,"plants").single().data.toString()}
        assertFalse(stored.contains("Only in my draft"))
    }

    @Test fun aRestoredStoryDoesNotPrintTheUncheckedNoteThatMovedIntoAnotherNotesPosition() {
        plant()
        val hid = "abcdef00-1234-4567-89ab-000000000033"
        fun received(vararg words: String) {
            val items = words.joinToString(",") { """{"kind":"Note","day":"2026-01-03","text":"$it"}""" }
            val row = RawRecord.read(space, "receivedHistories",
                """{"id":"$hid","subjectId":"$id","items":[$items]}""")
            runBlocking { app.records.open().saveLocal(listOf(row)) }
        }
        val removed = "Originally selected"
        val excluded = "Explicitly left out"
        val kept = "Selected and still present"
        val words = "For the windowsill"
        received(removed, excluded, kept)
        val sent = java.util.concurrent.atomic.AtomicReference<List<PaperLine>>()
        val restart = Restart(ui)
        restart.show {
            // Use the real page, SQLite, chooser, and print preparation. Replace only
            // the handoff to Android's print service; inspect the actual adapter's paper.
            CompositionLocalProvider(LocalStoryPrint provides { _, _, adapter -> sent.set(adapter.lines) }) {
                PlantStoryPage(CollectionView(space), id) {}
            }
        }
        await("A few words from you")
        ui.onNode(hasSetTextAction()).performTextReplacement(words)
        val list = ui.onNode(hasScrollToIndexAction())
        fun toggle(label: String) = hasText(label, substring = true) and isToggleable()
        fun showToggle(label: String): SemanticsNodeInteraction {
            val matcher = toggle(label)
            list.performScrollToNode(matcher)
            return ui.onNode(matcher)
        }
        showToggle("About it").assertIsOn().performClick()
        showToggle(excluded).assertIsOn().performClick()
        showToggle(kept).assertIsOn()
        restart.stop()
        received(excluded, kept)
        restart.start()
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty()
        }
        list.performScrollToIndex(0)
        ui.onNode(hasSetTextAction()).assertTextContains(words)
        showToggle("About it").assertIsOff()
        showToggle(excluded).assertIsOff()
        showToggle(kept).assertIsOn()
        val button = hasText("Print or save as PDF") and hasClickAction()
        list.performScrollToNode(button)
        ui.onNode(button).performClick()
        ui.waitUntil(10_000) { sent.get() != null }
        val paper = sent.get().filterIsInstance<PaperLine.Words>().map { it.text }
        assertTrue(words in paper)
        assertTrue(kept in paper)
        assertFalse(excluded in paper)
        assertFalse(removed in paper)
        assertFalse("Original note" in paper)
    }

    @Test fun excludedFactsAndNotesAreNotPaintedOrPrinted() {
        val subject=StoryIdentity(id,"Fern",null,null,null,"Active",false,false,null)
        val data=PrintablePlantStory(subject,"Personal note",StoryOrigin("Unknown",null,null,null,null,null,null),
            StoryGiven(emptyList(),0,0,0,0),emptyList(),emptyList(),listOf(StoryNote("one",LocalDate(2026,1,1),"Secret note")),null)
        val page=data.paper(data.firstChoice().copy(showAbout=false,showNotes=false,words=" For you "))
        val lines=page.lines(app.resources,StoryDates("en", DateStyle.YearFirst)).mapNotNull{(it as? PaperLine.Words)?.text}
        assertTrue("For you" in lines);assertFalse(lines.any { "note" in it.lowercase() })
    }

    @Test fun familyEmptyLinksCarryItsActualPlantId() {
        plant()
        var opened=""
        val links=FamilyLinks({}, {}, {opened=it}, {}, {}, {opened="new:"+it}, {})
        show {PlantFamily(CollectionView(space),id,links)}
        await("Open plant")
        ui.onNodeWithText("Open plant").performClick()
        assertEquals(id,opened)
        ui.onNodeWithText("Start a propagation").performScrollTo().performClick()
        assertEquals("new:"+id,opened)
    }

    @Test fun helpersAndViewersCanReadFamilyButCannotOpenMutationForms() {
        val people=listOf(ActiveRecords(),ActiveRecords(login=Login("synthetic"),role=CollectionRole.Editor),
            ActiveRecords(login=Login("synthetic"),role=CollectionRole.Helper),
            ActiveRecords(login=Login("synthetic"),role=CollectionRole.Viewer))
        var viewer by mutableStateOf(0)
        show {FamilyEmptyActions("Fern",people[viewer].canEdit,{}, {})}
        for (i in people.indices) {
            ui.runOnIdle {viewer=i}
            ui.onNodeWithText("No family yet",substring=true).assertExists()
            if(i<=1) ui.onNodeWithText("Start a propagation").assertHasClickAction()
            else ui.onAllNodesWithText("Start a propagation").assertCountEquals(0)
        }
    }

    @Test fun savingAsPdfStillLeavesAMarginAroundTheStory() {
        fun asked(margins: PrintAttributes.Margins) = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.NA_LETTER).setMinMargins(margins).build()
        val pdf = withPaperMargins(asked(PrintAttributes.Margins.NO_MARGINS))
        assertEquals(PrintAttributes.Margins(472, 472, 472, 472), pdf.minMargins)
        assertEquals(PrintAttributes.MediaSize.NA_LETTER, pdf.mediaSize)
        assertEquals(PrintAttributes.Margins(472, 900, 472, 600),
            withPaperMargins(asked(PrintAttributes.Margins(100, 900, 200, 600))).minMargins)
        val label = PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize("label", "Label", 1000, 2000))
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS).build()
        assertEquals(PrintAttributes.Margins(100, 200, 100, 200), withPaperMargins(label).minMargins)
    }

    @Test fun absentPlantDoesNotTurnIntoAnEmptyDraft() {
        show {PlantStoryPage(CollectionView(space),id){}}
        await("was deleted")
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
    }

    @Test fun tappingTheVisibleDotOfTwoEqualReadingsOpensTheLatestButBothRowsRemainAvailable() {
        val chart = GrowthChart("Height", "7.5 cm", "Overlapping measurements", listOf(
            GrowthChartPoint(10.0,90.0,false,"First day","first"),
            GrowthChartPoint(290.0,10.0,false,"Same day, morning","morning"),
            GrowthChartPoint(290.0,10.0,true,"Same day, evening","evening"),
        ),emptyList(),emptyList(),emptyList())
        var opened = ""
        show { GrowthContent(GrowthCharts(listOf(chart),"Growth",null)) { opened = it } }
        ui.onNodeWithContentDescription("Overlapping measurements").performTouchInput {
            val inset = 12.dp.toPx()
            click(androidx.compose.ui.geometry.Offset(inset+(2f*center.x-2f*inset)*290f/300f, center.y*.2f))
        }
        ui.runOnIdle { assertEquals("evening", opened) }
        ui.onNodeWithText("Same day, morning").performClick()
        ui.runOnIdle { assertEquals("morning", opened) }
    }

    @Test fun pointAndCareMarkerOpenDistinctEntriesAndDecorativeMarkersAreNotLinks() {
        val chart=GrowthChart("Height","8 cm","Three measurements",
            listOf(GrowthChartPoint(0.0,90.0,false,"First point","entry-a"),GrowthChartPoint(290.0,10.0,false,"Earlier cutting",null),
                GrowthChartPoint(300.0,10.0,true,"Last point","entry-b")),
            listOf(GrowthChartMarker(60.0,"Repot","care-x"),GrowthChartMarker(90.0,"Grouped event",null)),emptyList(),emptyList())
        var opened=""
        show {GrowthContent(GrowthCharts(listOf(chart),"Growth","Care markers")){opened=it}}
        ui.onNodeWithText("Earlier cutting").assert(!hasClickAction())
        val canvas = ui.onNodeWithContentDescription("Three measurements")
        canvas.performTouchInput {
            val inset = 12.dp.toPx()
            click(androidx.compose.ui.geometry.Offset(inset+(2f*center.x-2f*inset)*290f/300f,center.y*.2f))
        }
        ui.runOnIdle { assertEquals("", opened) }
        canvas.performTouchInput {
            click(androidx.compose.ui.geometry.Offset(2f*center.x-12.dp.toPx(),center.y*.2f))
        }
        ui.runOnIdle { assertEquals("entry-b", opened) }
        ui.onNodeWithText("Last point").performClick(); assertEquals("entry-b",opened)
        ui.onNodeWithText("Repot").performClick(); assertEquals("care-x",opened)
        ui.onNodeWithText("Grouped event").assert(!hasClickAction())
        ui.onNodeWithContentDescription("Three measurements").assertExists()
    }

    @Test fun curveTargetsUseTheExactDayIncludingYearHeadingsAndUnreadableRows() {
        val today=LocalDate(2026,1,1)
        val marker=DiaryLine("repot",Instant.parse("2025-12-29T11:00:00Z"),null,null,emptyList())
        val days=listOf(DiaryDay(today,emptyList(),emptyList()),
            DiaryDay(LocalDate(2025,12,29),emptyList(),listOf(marker)))
        assertEquals(5,historyEntryOffset(days,true,today,"repot"))
        assertNull(historyEntryOffset(days,false,today,"missing"))
    }

    @Test fun theDiaryItemsAfterADayCountTheYearHeadingsBetweenItAndTheEnd() {
        val marker=DiaryLine("repot",Instant.parse("2026-12-29T11:00:00Z"),null,null,emptyList())
        val last=DiaryLine("last",Instant.parse("2025-12-28T11:00:00Z"),null,null,emptyList())
        val days=listOf(DiaryDay(LocalDate(2027,1,2),emptyList(),emptyList()),
            DiaryDay(LocalDate(2026,12,29),emptyList(),listOf(marker)),
            DiaryDay(LocalDate(2025,12,28),emptyList(),listOf(last)))
        // The year heading before 2025 and the day itself come after the day with the marker
        assertEquals(2,historyItemsAfter(days,"repot"))
        assertEquals(0,historyItemsAfter(days,"last"))
        assertNull(historyItemsAfter(days,"missing"))
    }

    @Test fun datePrecisionAndDanishEnglishNumberingMatchTheWeb() {
        assertEquals("19 Sep 2026",StoryDates("en",DateStyle.DayFirst).loose("2026-09-19"))
        assertEquals("September 2026",StoryDates("en",DateStyle.YearFirst).loose("2026-09"))
        assertEquals("2026",StoryDates("da",DateStyle.MonthFirst).loose("2026"))
        assertEquals("12th",ordinal(12,false)); assertEquals("21st",ordinal(21,false)); assertEquals("2.",ordinal(2,true))
    }

    @Test fun androidPrintDecoderRejectsTruncationAndUsesReadableThumbnail() = runBlocking {
        val bitmap=android.graphics.Bitmap.createBitmap(32,32,android.graphics.Bitmap.Config.ARGB_8888)
        val jpeg=try {
            java.io.ByteArrayOutputStream().use { out ->
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,90,out))
                out.toByteArray()
            }
        } finally { bitmap.recycle() }
        val truncated=jpeg.copyOf(jpeg.size/2)
        assertTrue(PhotoRules.reads(truncated))
        assertNull(decodeStoryBitmap(truncated))
        val fallback=printablePhoto("synthetic",{_, size ->
            if(size==PhotoSize.Full) truncated else jpeg
        },decode=::decodeStoryBitmap)
        assertNotNull(fallback)
        fallback?.recycle()
        Unit
    }

    @Test fun evidenceForHistoricalMinimumAndNothingYet() {
        val today=LocalDate(2026,12,29)
        val stay=PlantSpotStay(LocalDate(2026,12,8),false,null,SpotEnding.StillThere,listOf("East shelf"))
        val row=PlantSpotRow(id,"Fern",listOf(stay))
        val data=PlantSpotHistory("spot","Window",listOf(row))
        var opened=""
        show {SpotHistoryContent(data,today,StoryDates("en",DateStyle.YearFirst),{}){opened=it}}
        ui.onNodeWithText("Fern").performClick()
        assertEquals(id,opened)
        ui.onNodeWithText("at least 3 weeks",substring=true).assertExists()
        ui.onNodeWithText("East shelf",substring=true).assertExists()
        ui.onNodeWithText("2026-12-08",substring=true).assertExists()
    }

    @Test fun familyReturnReadsTheDestinationNameAndKeepsItsAction() {
        plant()
        var backs = 0
        val links = FamilyLinks({ backs++ }, {}, {}, {}, {}, {}, {})
        show { PlantFamily(CollectionView(space), id, links, backLabel = "Willow’s family") }
        await("Open plant")
        val back = ui.onNode(hasText("Willow’s family") and hasClickAction())
        back.assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, backs)
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-rDK-w320dp-h720dp", fontScale = 2f)
    fun longLocationAndPlantNamesWrapWithoutLosingTheirSeparateActions() {
        val placeName = "Vindueskarmen i den østvendte afdeling ved køkkendøren"
        val plantName = "Den storbladede bregne på den øverste hylde i vinterhaven"
        val today = LocalDate(2026, 12, 29)
        val stay = PlantSpotStay(today, true, null, SpotEnding.StillThere, emptyList())
        val spot = PlantSpotHistory("spot", placeName, listOf(PlantSpotRow(id, plantName, listOf(stay))))
        var backs = 0
        var opened = ""
        show { SpotHistoryContent(spot, today, StoryDates("da", DateStyle.DayFirst), { backs++ }) { opened = it } }
        for (name in listOf(placeName, plantName)) {
            val action = hasText(name) and hasClickAction()
            ui.onNode(hasScrollAction()).performScrollToNode(action)
            ui.onNode(action).assertHeightIsAtLeast(48.dp)
            val layout = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            assertTrue(name, layout.single().lineCount > 1)
            assertFalse(name, layout.single().hasVisualOverflow)
            ui.onNode(action).performClick()
        }
        assertEquals(1, backs)
        assertEquals(id, opened)
    }

}
