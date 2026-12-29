package app.stikling.crosses

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import androidx.test.core.app.ApplicationProvider
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.crosses.*
import app.stikling.core.edits.*
import app.stikling.core.storage.RawRecord
import app.stikling.edits.FormQuestion
import app.stikling.R
import kotlinx.serialization.json.*
import java.util.Locale
import app.stikling.core.storage.MainSpaces
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Render the actual page bodies without installing routes in the app's shared menu. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BreedingScreenTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private fun render(body:@Composable ()->Unit){ui.activityRule.scenario.onActivity { it.setContent(content=body) }}
    private val app get()=ApplicationProvider.getApplicationContext<StiklingApplication>()
    private fun fixture(route:String,role:CollectionRole=CollectionRole.Editor,open:(String)->Unit={}):BreedingUi{
        val pages=BreedingPages(MainSpaces.collection,emptyList(),TimeZone.UTC,"en",role)
        return BreedingUi(app,BreedingSession(MemoryRecordStore(),ActiveRecords(),"en",{true},{}),
            BreedingRoute(route),pages,null,BreedingWords(app,"en"),open,{},BreedingJob(),{_,_->})
    }
    @Test fun crossLogOpensTheLocalNewRouteAndHasAnEmptyState(){
        var target="";val page=fixture("crosses"){target=it}
        render {MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { BreedingLists(page) } }}
        ui.onNodeWithText(page.t("LogEmpty")).assertExists()
        ui.onNodeWithText(page.t("RecordCross")).performScrollTo().performClick()
        assertEquals("crosses/new",target)
    }
    @Test fun viewerCanReadLotsButHasNoAddAction(){
        val page=fixture("lots",CollectionRole.Viewer)
        render { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { BreedingLists(page) } } }
        ui.onNodeWithText(page.t("LotsEmpty")).assertExists()
        ui.onNodeWithText(page.t("AddLot")).assertDoesNotExist()
    }
    @Test fun savedBreedingDraftAndExpandedFoldSurviveInstanceRestoration(){
        val page=fixture("crossEdit")
        var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        render { key(registry) {
            CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { BreedingEdit(page) } }
            }
        } }
        ui.onNodeWithText(page.t("WorkingName")).performScrollTo().performTextInput("North × South")
        ui.onNodeWithText(page.t("EditMore")).performScrollTo().performClick()
        ui.runOnIdle { registry=SaveableStateRegistry(registry.performSave()) { true } }
        ui.onNodeWithText("North × South").assertExists()
        ui.onNodeWithText(page.t("FlowersPollinated")).assertExists()
    }
    private fun id(n:Int)="a7110000-0000-4000-8000-"+n.toString().padStart(12,'0')
    private fun record(kind:String,n:Int,vararg fields:Pair<String,JsonElement>)=
        RawRecord.read(MainSpaces.collection,kind,JsonObject(fields.toMap()+("id" to JsonPrimitive(id(n)))).toString())
    private fun page(route:BreedingRoute,rows:List<RawRecord>,language:String="en",back:()->Unit={},job:BreedingJob=BreedingJob()):BreedingUi {
        val config=android.content.res.Configuration(app.resources.configuration).apply{setLocale(Locale.forLanguageTag(language))}
        val words=BreedingWords(app.createConfigurationContext(config),language)
        val active=ActiveRecords()
        return BreedingUi(app,BreedingSession(MemoryRecordStore(),active,language,{true},{}),
            route,BreedingPages(MainSpaces.collection,rows,TimeZone.UTC,language,CollectionRole.Editor),
            null,words,{},back,job,{_,_->})
    }
    private fun syntheticRows()=listOf(
        record("crosses",1,"podParentName" to JsonPrimitive("Alfa"),"pollenParentName" to JsonPrimitive("Beta"),"pollinatedOn" to JsonPrimitive("2026-12-10")),
        record("seedLots",2,"crossId" to JsonPrimitive(id(1)),"amount" to JsonPrimitive(30),"sowBy" to JsonPrimitive("2027-01-01")),
        record("propagations",3,"seedLotId" to JsonPrimitive(id(2)),"initialCount" to JsonPrimitive(12),"seedsGerminated" to JsonPrimitive(9)),
        record("germinationTests",4,"seedLotId" to JsonPrimitive(id(2)),"testedOn" to JsonPrimitive("2026-12-12"),"sown" to JsonPrimitive(10),"cameUp" to JsonPrimitive(8)),
        record("germinationTests",5,"seedLotId" to JsonPrimitive(id(2)),"testedOn" to JsonPrimitive("2026-12-11"),"sown" to JsonPrimitive(4),"cameUp" to JsonPrimitive(2)),
    )
    @Test fun listCardsDescribeSowingsTestsAndCrossCountsInBothLanguages(){
        for(lang in listOf("da","en")){
            val rows=syntheticRows()
            val lot=page(BreedingRoute("lots"),rows,lang)
            render {MaterialTheme {Column(Modifier.verticalScroll(rememberScrollState())){BreedingLists(lot)}}}
            ui.onNodeWithText(lot.w.get("SownCount",1,listOf("1")),substring=true).assertExists()
            ui.onNodeWithText(lot.t("TestedPercent",80),substring=true).assertExists()
            ui.onNodeWithText(lot.w.get("SownCount",12,listOf("12")),substring=true).assertDoesNotExist()
            val usedRows=rows.map{ if(it.key.kind=="seedLots") record("seedLots",2,
                "crossId" to JsonPrimitive(id(1)),"amount" to JsonPrimitive(30),"sowBy" to JsonPrimitive("2027-01-01"),
                "usedUpOn" to JsonPrimitive("2026-12-12")) else it }
            val used=page(BreedingRoute("lots"),usedRows,lang)
            render {MaterialTheme {Column(Modifier.verticalScroll(rememberScrollState())){BreedingLists(used)}}}
            ui.onNodeWithText(used.t("TestedPercent",80),substring=true).assertExists()
            ui.onNodeWithText(used.t("SowByDate",used.w.day("2027-01-01")),substring=true).assertDoesNotExist()
            ui.onNodeWithText(requireNotNull(used.amount(used.p.usedUp.single().raw,"amount")),substring=true).assertDoesNotExist()
            val detail=page(BreedingRoute("lot",id=id(2)),rows,lang)
            render {MaterialTheme {Column(Modifier.verticalScroll(rememberScrollState())){LotDetails(detail)}}}
            val summary=detail.t("GerminationResult",80,detail.w.day("2026-12-12"))+", "+detail.t("GerminationResult",50,detail.w.day("2026-12-11"))
            ui.onNodeWithText(summary,substring=true).assertExists()
            val crosses=page(BreedingRoute("crosses"),rows,lang)
            render {MaterialTheme {Column(Modifier.verticalScroll(rememberScrollState())){BreedingLists(crosses)}}}
            ui.onNodeWithText(crosses.t("CountSown",12),substring=true).assertExists()
            ui.onNodeWithText(crosses.t("CountAlive",9),substring=true).assertExists()
            val days=requireNotNull(crosses.p.logRow(crosses.p.crosses.single(),crosses.now).daysWaiting)
            val age=if(days==0)crosses.t("Today") else crosses.w.get("DaysAgo",days,listOf(days.toString()))
            ui.onNodeWithText(age,substring=true).assertExists()
        }
    }
    @Test fun restoredTestDraftHasOneGuardForScreenAndSystemBack(){
        var left=0
        val page=page(BreedingRoute("lot",id=id(2)),syntheticRows(),back={left++})
        val draftBack = page.p.lots.single().title
        var registry by mutableStateOf(SaveableStateRegistry(null){true})
        render { key(registry) { CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
            MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { LotDetails(page) } }
        } }}
        ui.onNodeWithText(page.t("TestAdd")).performScrollTo().performClick()
        ui.onNode(hasSetTextAction() and hasText(page.t("TestSown"))).performScrollTo().performTextInput("12")
        ui.runOnIdle { registry=SaveableStateRegistry(registry.performSave()){true} }
        ui.onNode(hasSetTextAction() and hasText("12")).assertExists()
        ui.onNode(hasClickAction() and hasText(draftBack)).performScrollTo().performClick()
        ui.onNodeWithText(page.t("DiscardChanges")).assertExists()
        ui.onAllNodes(hasText(page.t("Cancel")) and hasClickAction()).onLast().performClick()
        ui.onNode(hasSetTextAction() and hasText("12")).assertExists()
        ui.runOnIdle{page.job.busy=true}
        ui.onNode(hasClickAction() and hasText(draftBack)).assertIsNotEnabled()
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        ui.onNodeWithText(page.t("DiscardChanges")).assertDoesNotExist()
        assertEquals(0,left)
        ui.runOnIdle{page.job.busy=false}
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        ui.onNodeWithText(page.t("DiscardChanges")).assertExists()
        ui.onNodeWithText(page.t("Discard")).performClick()
        ui.onNodeWithText(page.t("TestFormHeading")).assertDoesNotExist()
        assertEquals(0,left)
        ui.onNode(hasClickAction() and hasText(page.t("LotsTitle"))).performScrollTo().performClick()
        assertEquals(1,left)
    }
    @Test fun partiallyAnsweredVersionQuestionSurvivesActualActivityRecreation(){
        val active=ActiveRecords()
        val route=BreedingRoute("crossEdit")
        var saved=SaveableStateRegistry(null){true}
        var question:FormQuestion?=null
        val c1=EditConflict(EditUnit(listOf("name")),listOf("name"),buildJsonObject{put("name","Mine")},buildJsonObject{put("name","Newer")})
        val c2=EditConflict(EditUnit(listOf("note")),listOf("note"),buildJsonObject{put("note","A")},buildJsonObject{put("note","B")})
        fun draw(){
            render {CompositionLocalProvider(LocalSaveableStateRegistry provides saved){
                val job=breedingJob(active,route)
                SideEffect{question=job.question}
                val page=page(route,emptyList(),job=job)
                MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { BreedingEdit(page) } }
            }}
        }
        draw()
        ui.waitForIdle()
        ui.runOnIdle {
            question!!.ask(EditQuestion.Newer(listOf(c1,c2)))
            question!!.pick(c1,EditChoice.Newer)
        }
        val title=app.getString(R.string.newer_title)
        ui.onNodeWithText(title).assertExists()
        val values=ui.runOnIdle { saved.performSave() }
        ui.activityRule.scenario.recreate()
        saved=SaveableStateRegistry(values){true}
        question=null
        draw()
        ui.onNodeWithText(title).assertExists()
        ui.runOnIdle {
            assertNotNull(question!!.question)
            assertEquals(EditChoice.Newer,question!!.choice(c1))
            assertNull(question!!.choice(c2))
        }
    }
}
