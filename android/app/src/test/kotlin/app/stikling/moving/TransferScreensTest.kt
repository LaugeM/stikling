package app.stikling.moving

import app.stikling.catalogue.dayText
import app.stikling.core.settings.DateStyle
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.compare.*
import app.stikling.core.compare.CompareName
import app.stikling.core.compare.TheirPlant
import app.stikling.core.compare.TheirList
import java.util.concurrent.atomic.AtomicInteger
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.imports.*
import app.stikling.core.imports.ImportKind
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransferScreensTest {
    @get:Rule val app=createAndroidComposeRule<MainActivity>()
    private val application get()=app.activity.application as StiklingApplication
    @After fun close()=runBlocking{application.records.close()}
    private val words get()=Words(application.resources)
    private fun show(content:@Composable (CollectionView)->Unit){
        val view=CollectionView(MainSpaces.collection,revision=1)
        application.collectionView.value=view
        app.activityRule.scenario.onActivity{a->a.setContent{StiklingTheme{content(view)}}}
    }
    private fun waitFor(label:String){
        app.waitUntil(15000){app.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()}
    }
    private fun click(label:String){
        // A button is off while the rows are worked out again, and a press on it then does nothing
        app.waitUntil(15000){app.onAllNodes(hasText(label) and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        app.onNodeWithText(label).performScrollTo().performClick()
    }
    private fun assertLabelFits(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        app.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        Assert.assertTrue("No text layout for $label", layouts.isNotEmpty())
        // hasVisualOverflow is also true for a short text in a wider place, since the measured text is as wide as the place
        Assert.assertTrue(
            "Clipped label: $label",
            layouts.all { l ->
                !l.didOverflowHeight &&
                    (0 until l.lineCount).all { !l.isLineEllipsized(it) && l.getLineRight(it) - l.getLineLeft(it) <= l.size.width + 1 }
            },
        )
    }

    private fun checkParent(
        title: String, label: String,
        screen: @Composable (CollectionView, () -> Unit) -> Unit,
    ) {
        val back = AtomicInteger()
        show { view -> screen(view) { back.incrementAndGet() } }
        waitFor(words.get(title))
        app.onNode(hasText(words.get(title)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertExists()
        val navigation = hasText(label) and hasClickAction()
        app.onAllNodes(navigation).assertCountEquals(1)
        app.onNode(navigation).performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertLabelFits(label)
        app.onNode(navigation).performClick()
        app.runOnIdle { Assert.assertEquals(1, back.get()) }
    }

    @Test @Config(sdk=[34],qualifiers="en-rGB-w320dp-h640dp",fontScale=2f)
    fun eachEntryShowsAndAnnouncesItsParentAtDoubleSize() {
        checkParent("Moving.Title", words.get("Layout.Rooms")) { v, back -> MovingHouseScreen(v,back,{},{}) }
        checkParent("Moving.PlaceTitle", words.get("Layout.Rooms")) { v, back -> PlaceAfterMoveScreen(v,back) }
        checkParent("Account.ImportTitle", application.getString(R.string.plants)) { v, back -> ImportPlantsScreen(v,back) }
        checkParent("Tidy.ImportPropsTitle", application.getString(R.string.propagate)) { v, back -> ImportPropagationsScreen(v,back) }
        checkParent("Compare.Heading", application.getString(R.string.more)) { v, back -> CompareScreen(v,back,{}) }
    }

    @Test @Config(sdk=[34],qualifiers="da-rDK-w640dp-h360dp-land",fontScale=2f)
    fun nestedDestinationAndFullImportInstructionsInDanishAtDoubleSize() {
        val returnTo = words.get("Moving.Title")
        checkParent("Moving.PlaceTitle", returnTo) { v, back ->
            CompositionLocalProvider(LocalTransferParentLabel provides returnTo) { PlaceAfterMoveScreen(v,back) }
        }
        val wishlist = words.get("Shared.WishlistTitle")
        checkParent("Compare.Heading", wishlist) { v, back ->
            CompositionLocalProvider(LocalTransferParentLabel provides wishlist) { CompareScreen(v,back,{}) }
        }
        show { ImportPropagationsScreen(it,{}) }
        val intro = words.get("Tidy.ImportPropsIntro")
        waitFor(intro)
        app.onAllNodesWithText(intro).assertCountEquals(1)
        val choose = words.get("Account.ImportChooseFile")
        app.onNode(hasText(choose) and hasClickAction()).performScrollTo()
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        assertLabelFits(choose)
    }

    @Test fun theCatalogueLinkStaysWhenThereAreNoRoomsToMove(){
        val opened=AtomicInteger()
        show{MovingHouseScreen(it,{},{},{opened.incrementAndGet()})}
        waitFor(words.get("Moving.NoRooms"))
        val link=words.get("Moving.LinkFromMoving")
        app.onNode(hasText(link) and hasClickAction()).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        app.runOnIdle{Assert.assertEquals(1,opened.get())}
    }

    @Test fun theCatalogueLinkStaysAfterTheMoveIsDone(){
        val opened=AtomicInteger()
        runBlocking{application.records.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection,"places",
            """{"id":"10000000-0000-4000-8000-000000000001","name":"Synthetic Shelf"}""")))}
        show{MovingHouseScreen(it,{},{},{opened.incrementAndGet()})}
        waitFor(words.get("Moving.DayLabel"))
        click(words.get("Moving.Next"));waitFor(words.get("Moving.RoomsHeading"))
        click(words.get("Moving.Next"));waitFor(words.get("Moving.SummaryHeading"))
        click(words.get("Moving.Save"))
        waitFor(words.get("Moving.DoneHeading"))
        val link=words.get("Moving.LinkFromMoving")
        app.onNode(hasText(link) and hasClickAction()).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        app.runOnIdle{Assert.assertEquals(1,opened.get())}
    }

    @Test fun movingShowsDateAndRoomOptions(){
        runBlocking{application.records.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection,"places",
            """{"id":"10000000-0000-4000-8000-000000000001","name":"Synthetic Shelf"}""")))}
        show{MovingHouseScreen(it,{},{},{})}
        waitFor(words.get("Moving.DayLabel"))
        app.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        click(words.get("Moving.Next"));waitFor("Synthetic Shelf");click(words.get("Moving.Next"));waitFor(words.get("Moving.SummaryHeading"))
        val today=java.time.LocalDate.now().toString()
        waitFor(words.get("Moving.SummaryDay",dayText(today,"en",DateStyle.DayFirst)))
        app.onAllNodes(hasText(today,substring=true)).assertCountEquals(0)
    }
    @Test @Config(sdk=[34],qualifiers="da-rDK-w640dp-h360dp-land",fontScale=2f)
    fun placeAfterMoveAnnouncesEmptyStateAtDoubleSize(){show{PlaceAfterMoveScreen(it,{})};waitFor(words.get("Moving.PlaceEmpty"))}
    @Test fun aBrokenQuotedCellCanBeCorrectedBeforeAnyPlantIsAdded() {
        show { ImportPlantsScreen(it,{}) }
        val use = words.get("Account.ImportUseCells")
        val broken = "Nickname;Notes\nMint;\"missing end\nBasil;intact"
        waitFor(use)
        app.onNode(hasSetTextAction()).performTextInput(broken)
        click(use)
        waitFor(words.get("Import.UnclosedQuote"))
        // The way back is called the same, and can be pressed
        app.onNode(hasText(words.get("Account.ImportPlantsLabel")) and hasClickAction().not()).assertDoesNotExist()
        Assert.assertTrue(runBlocking { application.records.open().list(MainSpaces.collection, "plants").isEmpty() })
        click(words.get("Common.Back"))
        app.onNode(hasSetTextAction()).assertTextContains(broken)
            .performTextReplacement(broken.replace("missing end", "now closed\""))
        click(use)
        val two = words.count("Common.Plant", 2)
        click(words.get("Account.ImportNextCheck", two))
        click(words.get("Account.ImportAddPlants", two))
        waitFor(words.count("Account.ImportAdded", 2))
    }
    @Test fun plantImportCanReviewAPastedFile(){
        show{ImportPlantsScreen(it,{})};waitFor(words.get("Account.ImportUseCells"))
        app.onNode(hasSetTextAction()).performTextInput("Name\nSynthetic Ficus")
        click(words.get("Account.ImportUseCells"));click(words.get("Account.ImportNextCheck",words.count("Common.Plant",1)));waitFor(words.get("Account.ImportPlantsLabel"))
    }
    @Test @Config(sdk=[34],qualifiers="en-rUS-w412dp-h907dp")
    fun aPastedSpreadsheetTimestampUsesTheRegionAndAcceptsAnotherOrder() {
        show { ImportPlantsScreen(it,{}) }
        waitFor(words.get("Account.ImportUseCells"))
        app.onNode(hasSetTextAction()).performTextInput("Nickname;Acquired\nMint;03/04/2024 00:00")
        click(words.get("Account.ImportUseCells"))
        val dates = words.get("Account.ImportDatesInFile") + ": "
        click(dates + words.get("Account.ImportMonthFirst"))
        click(words.get("Account.ImportDayFirst"))
        waitFor(dates + words.get("Account.ImportDayFirst"))
        val one = words.count("Common.Plant", 1)
        click(words.get("Account.ImportNextCheck", one))
        waitFor(words.get("Account.ImportGot", dayText("2024-04-03", "en", DateStyle.DayFirst)))
        click(words.get("Account.ImportAddPlants", one))
        waitFor(words.count("Account.ImportAdded", 1))
        val saved = runBlocking { application.records.open().list(MainSpaces.collection, "plants").single() }
        Assert.assertEquals("2024-04-03", saved.data["acquiredOn"]?.toString()?.trim('"'))
    }

    @Test @Config(sdk=[34],qualifiers="da-rDK-w412dp-h907dp")
    fun wholeKronerAreStoredWhileTheNegativePriceStaysInTheNote() {
        show { ImportPlantsScreen(it,{}) }
        waitFor(words.get("Account.ImportUseCells"))
        app.onNode(hasSetTextAction()).performTextInput("Kaldenavn;Pris\nMynte;250,-\nBasilikum;kr. 1.250,-\nTimian;-€7,50")
        click(words.get("Account.ImportUseCells"))
        val three = words.count("Common.Plant", 3)
        click(words.get("Account.ImportNextCheck", three))
        waitFor(words.get("Account.ImportAboutIt", "Pris: -€7,50"))
        click(words.get("Account.ImportAddPlants", three))
        waitFor(words.count("Account.ImportAdded", 3))
        val saved = runBlocking { application.records.open().list(MainSpaces.collection, "plants") }
        fun plant(name: String) = saved.single { it.data["nickname"] == JsonPrimitive(name) }.data
        Assert.assertEquals(250.0, plant("Mynte")["pricePaid"]?.toString()?.toDoubleOrNull())
        Assert.assertEquals(1250.0, plant("Basilikum")["pricePaid"]?.toString()?.toDoubleOrNull())
        Assert.assertEquals(JsonPrimitive("Pris: -€7,50"), plant("Timian")["notes"])
    }

    @Test @Config(sdk=[34],qualifiers="da-rDK-w412dp-h907dp")
    fun anImpossibleDateLeavesTheDanishDateChoiceAvailable() {
        show { ImportPlantsScreen(it,{}) }
        waitFor(words.get("Account.ImportUseCells"))
        app.onNode(hasSetTextAction()).performTextInput("Kaldenavn;Købt\nA;03/04/2024 00:00\nB;02/31/2024")
        click(words.get("Account.ImportUseCells"))
        waitFor(words.get("Account.ImportDatesInFile") + ": " + words.get("Account.ImportDayFirst"))
        val two = words.count("Common.Plant", 2)
        click(words.get("Account.ImportNextCheck", two))
        waitFor(words.get("Account.ImportGot", dayText("2024-04-03", "da", DateStyle.DayFirst)))
        click(words.get("Account.ImportAddPlants", two))
        waitFor(words.count("Account.ImportAdded", 2))
        val saved = runBlocking { application.records.open().list(MainSpaces.collection, "plants") }
        Assert.assertEquals(JsonPrimitive("2024-04-03"), saved.single { it.data["nickname"] == JsonPrimitive("A") }.data["acquiredOn"])
        Assert.assertEquals(JsonPrimitive("Købt: 02/31/2024"), saved.single { it.data["nickname"] == JsonPrimitive("B") }.data["notes"])
    }

    @Test fun startAgainResetsHeadingsAndDateOrder() {
        show { ImportPlantsScreen(it,{}) }
        val dates=words.get("Account.ImportDatesInFile")+": "
        val headings="✓ "+words.get("Account.ImportFirstRowHeadings")
        fun paste() {
            waitFor(words.get("Account.ImportUseCells"))
            app.onNode(hasSetTextAction()).performTextInput("Name;Acquired\nMint;03/04/2025")
            click(words.get("Account.ImportUseCells"))
        }
        paste()
        click(dates+words.get("Account.ImportDayFirst"))
        click(words.get("Account.ImportMonthFirst"))
        waitFor(dates+words.get("Account.ImportMonthFirst"))
        click(headings)
        waitFor(words.get("Account.ImportFirstRowHeadings"))
        click(words.get("Account.ImportStartAgain"))
        paste()
        waitFor(headings)
        waitFor(dates+words.get("Account.ImportDayFirst"))
    }
    @Test fun refreshPreservesScrolledContentButBlocksNextAndAdd() {
        val revision = androidx.compose.runtime.mutableLongStateOf(1L)
        val worker = kotlinx.coroutines.test.StandardTestDispatcher()
        show {
            ImportScreen(it.copy(revision=revision.longValue),ImportKind.Plants,{},worker)
        }
        fun finish(label: String) {
            app.waitUntil(15000) {
                worker.scheduler.runCurrent()
                app.onAllNodes(hasText(label) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
        }
        fun refresh(label: String) {
            app.onNodeWithText(label).performScrollTo()
            app.runOnIdle { revision.longValue++ }
            app.onNodeWithText(label).assertIsDisplayed().assertIsNotEnabled()
            finish(label)
            app.onNodeWithText(label).assertIsDisplayed().assertIsEnabled()
        }
        waitFor(words.get("Account.ImportUseCells"))
        val source = "Name;Room;Acquired;Price;Origin;Notes" + (1..15).joinToString("") { "\nMint $it;Hall;03/04/2025;;;" }
        app.onNode(hasSetTextAction()).performTextInput(source)
        click(words.get("Account.ImportUseCells"))
        val count = words.count("Common.Plant",15)
        val next = words.get("Account.ImportNextCheck",count)
        finish(next)
        refresh(next)
        click(next)
        val add = words.get("Account.ImportAddPlants",count)
        finish(add)
        refresh(add)
    }

    @Test fun refreshedParentStopsConfirmationUntilTheRowsAreReviewedAgain() {
        val revision = androidx.compose.runtime.mutableLongStateOf(1L)
        fun plant(last: Int, name: String) = RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"10000000-0000-4000-8000-00000000000$last","nickname":"$name"}""")
        runBlocking { application.records.open().saveLocal(listOf(plant(1,"Mint"))) }
        show { ImportPropagationsScreen(it.copy(revision=revision.longValue),{}) }
        waitFor(words.get("Account.ImportUseCells"))
        app.onNode(hasSetTextAction()).performTextInput("Name;Parent\nCutting;Mint")
        click(words.get("Account.ImportUseCells"))
        val next = words.get("Tidy.ImportNextCheck",words.count("Tidy.ImportPropagation",1))
        click(next)
        val add = words.count("Tidy.ImportAdd",1)
        waitFor(add)
        runBlocking { application.records.open().saveLocal(listOf(plant(1,"Old mint"),plant(2,"Mint"))) }
        app.runOnIdle { revision.longValue++ }
        waitFor(words.get("Import.ReviewChanged"))
        app.onNodeWithText(add).assertDoesNotExist()
        click(words.get("Account.ImportBackToColumns"))
        click(next)
        waitFor(words.get("Account.ImportTickToAdd"))
    }

    @Test fun propagationImportHasItsOwnEntry(){show{ImportPropagationsScreen(it,{})};waitFor(words.get("Tidy.ImportPropsIntro"))}
    @Test fun compareHasAnOfflinePublicPageFallbackWithoutNetwork(){
        show { CompareScreen(it,{},{},lookup={PublicLookup(offline=true)}) }
        waitFor(words.get("Compare.Go"));app.awaitNode(hasSetTextAction());app.onNode(hasSetTextAction()).performTextInput("@aloe")
        click(words.get("Compare.Go"));waitFor(words.get("Compare.Offline"));click(words.get("Compare.PasteInstead"));waitFor(words.get("Compare.InputHint"))
    }

    @Test fun eitherCopyOfAFriendsRepeatedWishMarksOnlyTheOfferedPlant() {
        val id = "10000000-0000-4000-8000-000000000057"
        val name = "Loftbud-42"
        val plant = RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"$id","nickname":"$name","savedDetail":"kept"}""")
        runBlocking { application.records.open().saveLocal(listOf(plant)) }
        show { CompareScreen(it, {}, {}) }
        waitFor(words.get("Compare.Go"))
        app.awaitNode(hasSetTextAction()) // closed until the draft is read
        app.onNode(hasSetTextAction()).performTextInput("Plants I'm looking for\n- $name\n- $name")
        click(words.get("Compare.Go"))
        val label = words.get("Compare.MarkLabel", name)
        app.waitUntil(15000) { app.onAllNodesWithText(label).fetchSemanticsNodes().size == 2 }
        app.onAllNodesWithText(label)[1].performScrollTo().performClick()
        waitFor(words.get("Compare.MarkedUpForSwap", name))
        app.waitUntil(15000) { app.onAllNodesWithText(label).fetchSemanticsNodes().isEmpty() }
        val saved = runBlocking { application.records.open().find(plant.key) }
        Assert.assertEquals(JsonPrimitive("UpForSwap"), saved?.data?.get("spare"))
        Assert.assertEquals(plant.data["savedDetail"], saved?.data?.get("savedDetail"))
    }

    @Test fun addingAnOwnWishKeepsTheOpenedFriendListWhenOffline(){
        val lookups=AtomicInteger()
        val friend=TheirList(title="Synthetic friend",plants=listOf(TheirPlant(CompareName("Synthetic Ficus","Ficus"))))
        show{CompareScreen(it,{},{},lookup={
            if(lookups.incrementAndGet()==1)PublicLookup(list=friend) else PublicLookup(offline=true)
        })}
        waitFor(words.get("Compare.Go"))
        app.awaitNode(hasSetTextAction()) // closed until the draft is read
        app.onNode(hasSetTextAction()).performTextInput("@aloe")
        click(words.get("Compare.Go"))
        click(words.get("Compare.AddLabel","Synthetic Ficus"))
        waitFor(words.get("Compare.AddedToWishlist","Synthetic Ficus"))
        app.waitUntil(15000){app.onAllNodesWithText(words.get("Compare.ForYouCount_One",1),substring=true).fetchSemanticsNodes().isNotEmpty()}
        app.onNodeWithText("Synthetic friend").assertExists()
        app.onNodeWithText(words.get("Compare.Offline")).assertDoesNotExist()
        Assert.assertEquals(1,lookups.get())
        Assert.assertEquals(1,runBlocking{application.records.open().list(MainSpaces.collection,"wishes").size})
    }
}
