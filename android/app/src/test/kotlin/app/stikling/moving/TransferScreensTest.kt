package app.stikling.moving

import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.compare.*
import app.stikling.core.compare.CompareName
import app.stikling.core.compare.TheirPlant
import app.stikling.core.compare.TheirList
import java.util.concurrent.atomic.AtomicInteger
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.imports.*
import kotlinx.coroutines.runBlocking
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
    private fun click(label:String){waitFor(label);app.onNodeWithText(label).performScrollTo().performClick()}
    @Test fun movingShowsDateAndRoomOptions(){
        runBlocking{application.records.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection,"places",
            """{"id":"10000000-0000-4000-8000-000000000001","name":"Synthetic Shelf"}""")))}
        show{MovingHouseScreen(it,{},{},{})}
        click(words.get("Moving.Next"));waitFor("Synthetic Shelf");click(words.get("Moving.Next"));waitFor(words.get("Moving.SummaryHeading"))
    }
    @Test @Config(sdk=[34],qualifiers="da-land-w640dp-h360dp",fontScale=2f)
    fun placeAfterMoveAnnouncesEmptyStateAtDoubleSize(){show{PlaceAfterMoveScreen(it,{})};waitFor(words.get("Moving.PlaceEmpty"))}
    @Test fun plantImportCanReviewAPastedFile(){
        show{ImportPlantsScreen(it,{})};waitFor(words.get("Account.ImportUseCells"))
        app.onNode(hasSetTextAction()).performTextInput("Name\nSynthetic Ficus")
        click(words.get("Account.ImportUseCells"));click(words.get("Account.ImportNextCheck",words.count("Common.Plant",1)));waitFor(words.get("Account.ImportPlantsLabel"))
    }
    @Test fun propagationImportHasItsOwnEntry(){show{ImportPropagationsScreen(it,{})};waitFor(words.get("Tidy.ImportPropsIntro"))}
    @Test fun compareHasAnOfflinePublicPageFallbackWithoutNetwork(){
        show { CompareScreen(it,{},{},lookup={PublicLookup(offline=true)}) }
        waitFor(words.get("Compare.Go"));app.onNode(hasSetTextAction()).performTextInput("@aloe")
        click(words.get("Compare.Go"));waitFor(words.get("Compare.Offline"));click(words.get("Compare.PasteInstead"));waitFor(words.get("Compare.InputHint"))
    }

    @Test fun addingAnOwnWishKeepsTheOpenedFriendListWhenOffline(){
        val lookups=AtomicInteger()
        val friend=TheirList(title="Synthetic friend",plants=listOf(TheirPlant(CompareName("Synthetic Ficus","Ficus"))))
        show{CompareScreen(it,{},{},lookup={
            if(lookups.incrementAndGet()==1)PublicLookup(list=friend) else PublicLookup(offline=true)
        })}
        waitFor(words.get("Compare.Go"))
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
