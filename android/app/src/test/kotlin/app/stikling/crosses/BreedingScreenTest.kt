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
import app.stikling.account.Login
import app.stikling.account.SignIn
import app.stikling.MoreDestination
import app.stikling.MorePage
import app.stikling.SyncStatus
import app.stikling.CrossBookPage
import app.stikling.MainActivity
import app.stikling.Restart
import androidx.test.core.app.ApplicationProvider
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.compare.CrossComparison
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
    @Test fun viewerAndHelperSeeTheCollectionMenuEntryButCannotOpenAWriteRouteDirectly() {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val reader = ActiveRecords(login = Login("synthetic"), role = role)
            var seen: MoreDestination? = null
            render { MaterialTheme {
                MorePage(app.account, SignIn(false, false) {}, SyncStatus(
                    active = reader, signedIn = true, localLoaded = true), {}, { seen = it })
            } }
            ui.onNodeWithText("Crosses and seeds").performScrollTo().performClick()
            assertEquals(CrossBookPage, seen)
            render { MaterialTheme { BreedingPage(app, reader, 0, BreedingRoute("pollenEdit", pod = "00000000-0000-0000-0000-000000000001"), {}, {}) } }
            ui.onNodeWithText(app.getString(R.string.r7_cross_read_only)).assertExists()
            ui.onNodeWithText(app.getString(R.string.r7_cross_save)).assertDoesNotExist()
        }
    }

    @Test fun bothReadOnlyRolesCanOpenEveryTabButNotItsWriteActions() {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            var current by mutableStateOf("crosses")
            render { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
                BreedingLists(fixture(current, role) { current = checkNotNull(breedingPagePath(it)).name })
            } } }
            ui.onNodeWithText(app.getString(R.string.r7_cross_log_empty)).assertExists()
            ui.onNodeWithText(app.getString(R.string.r7_cross_record_cross)).assertDoesNotExist()
            ui.onNodeWithText("Seed lots (0)").performScrollTo().performClick()
            ui.onNodeWithText(app.getString(R.string.r7_cross_lots_empty)).assertExists()
            ui.onNodeWithText(app.getString(R.string.r7_cross_add_lot)).assertDoesNotExist()
            ui.onNodeWithText("Pollen (0)").performScrollTo().performClick()
            ui.onNodeWithText(app.getString(R.string.r7_cross_pollen_empty)).assertExists()
            ui.onNodeWithText(app.getString(R.string.r7_cross_add_pollen)).assertDoesNotExist()
        }
    }

    @Test fun savedBreedingDraftAndExpandedFoldSurviveInstanceRestoration(){
        val page=fixture("crossEdit")
        val restart=Restart(ui)
        restart.show { Column(Modifier.verticalScroll(rememberScrollState())) { BreedingEdit(page) } }
        ui.onNodeWithText(page.t("WorkingName")).performScrollTo().performTextInput("North × South")
        ui.onNodeWithText(page.t("EditMore")).performScrollTo().performClick()
        restart.now()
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
    @Test fun theStaleCompareButtonFollowsTheReturnRouteWithoutLeavingAnotherComparisonOnTheStack() {
        val crossId = id(1)
        val route = "crosses/$crossId/compare?ids=${id(3)},${id(8)}"
        val rows = syntheticRows().filter { it.key.kind in CrossComparison.base }
        val model = CrossComparison(MainSpaces.collection, rows, TimeZone.UTC,
            "en", CollectionRole.Editor)
        val page = page(checkNotNull(breedingPagePath(route)), rows)
        val crossPage = "breeding:crosses/$crossId"
        val pages = mutableListOf("breeding:crosses", crossPage, "breeding:$route")
        val stale = BreedingUi(page.app, page.session, page.route, page.p, model, page.w,
            { href -> followBreedingLink(route, href, { error("not a form") }, { pages.add(it) },
                { replacement -> pages.removeAt(pages.lastIndex); if (replacement != null) pages.add(replacement) },
                pages.getOrNull(pages.lastIndex - 1)) },
            {}, page.job, page.run)
        render { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { Comparisons(stale) } } }
        ui.onNodeWithText(stale.t("CompareNeedTwo")).assertExists()
        ui.onNodeWithText(stale.t("CompareBack")).performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(listOf("breeding:crosses", crossPage), pages)
            pages.removeAt(pages.lastIndex)
            assertEquals(listOf("breeding:crosses"), pages)
        }
    }

    @Test fun aCrossOpenedByAReaderFromAFamilyShowsThatFamilyAsItsReturnDestination() {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val rows = listOf(record("plants", 31, "nickname" to JsonPrimitive("North window")))
            val book = BreedingPages(MainSpaces.collection, rows, TimeZone.UTC, "en", role)
            val words = BreedingWords(app, "en")
            val family = "family:${id(31)}?Earlier%20Plant"
            val pages = mutableListOf(family, "breeding:crosses/${id(1)}")
            render { MaterialTheme {
                CompositionLocalProvider(LocalBreedingParentRecord provides pages.first()) {
                    BreedingBack(BreedingRoute("cross", id(1)), words, book, true) { pages.removeAt(pages.lastIndex) }
                }
            } }
            val label = app.getString(R.string.plant_story_family_title_of, "North window")
            ui.onNode(hasText(label) and hasClickAction()).performClick()
            ui.runOnIdle { assertEquals(listOf(family), pages) }
        }
    }

    @Test fun theSeedQuantityBoxesShowStoredDecimalsInTheReadersLanguageAndKeepUnfinishedInput() {
        for (lang in listOf("da", "en")) for ((route, field, label) in listOf(
                Triple("lotEdit", "amount", "LotAmount"), Triple("crossEdit", "seedAmount", "SeedAmount"))) {
            val kind = if (route == "lotEdit") "seedLots" else "crosses"
            val old = record(kind, 1, field to JsonPrimitive(7.5),
                "genus" to JsonPrimitive("Hoya"), "podParentName" to JsonPrimitive("North"),
                "pollenParentName" to JsonPrimitive("South"), "pollinatedOn" to JsonPrimitive("2026-01-03"))
            val edit = page(BreedingRoute(route, id(1)), listOf(old), lang)
            render { key(route, lang) { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { BreedingEdit(edit) } } } }
            val box = ui.onNode(hasSetTextAction() and hasText(edit.t(label)))
            box.performScrollTo().assert(hasText(if (lang == "da") "7,5" else "7.5"))
            box.performTextReplacement("7,5,,")
            box.assert(hasText("7,5,,"))
        }
    }

    @Test fun thePollenPickerDistinguishesThreePlantsWithTheSameName() {
        val rows = listOf(
            record("plants", 31, "nickname" to JsonPrimitive("Alfa")),
            record("plants", 32, "nickname" to JsonPrimitive("Alfa"), "livesElsewhere" to JsonPrimitive(true),
                "livesWith" to JsonPrimitive("  Jo  ")),
            record("plants", 33, "nickname" to JsonPrimitive("Alfa"), "livesElsewhere" to JsonPrimitive(true)),
        )
        val edit = page(BreedingRoute("pollenEdit"), rows)
        render { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { BreedingEdit(edit) } } }
        val from = edit.t("PollenFrom")
        ui.onNodeWithText(from + ": " + edit.t("NotInApp")).performScrollTo().performClick()
        ui.onNodeWithText("Alfa").assertExists()
        ui.onNodeWithText("Alfa · not yours").assertExists()
        ui.onNodeWithText("Alfa · lives with Jo").performClick()
        ui.onNodeWithText(from + ": Alfa · lives with Jo").assertExists()
    }

    @Test fun pickingDoesNotLoseTheFactsThatDistinguishTwoSeedlingsWithTheSameName() {
        val batch = { n: Int, date: String, stage: String, count: Int ->
            record("propagations", n, "nickname" to JsonPrimitive("Twins"), "type" to JsonPrimitive("Seed"),
                "seedLotId" to JsonPrimitive(id(2)), "startedOn" to JsonPrimitive(date),
                "stage" to JsonPrimitive(stage), "initialCount" to JsonPrimitive(count),
                "coverPhotoId" to JsonPrimitive(id(20 + n)))
        }
        val rows = syntheticRows().filterNot { it.key.kind == "propagations" } + listOf(
            batch(3, "2026-02-01", "Rooting", 9), batch(4, "2026-03-03", "Rooted", 4))
        val screen = page(BreedingRoute("cross", id(1)), rows)
        render { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { CrossDetails(screen) } } }
        fun twin(day: String, stage: String, count: Int) = hasText("Twins") and
            hasText(requireNotNull(screen.w.day(day)), substring = true) and hasText(screen.t(stage), substring = true) and
            hasText(app.getString(R.string.prop_det_count_started, count), substring = true)
        val early = twin("2026-02-01", "StageGerminating", 9)
        val late = twin("2026-03-03", "StageSprouted", 4)
        ui.onNode(early and hasClickAction()).assertExists()
        ui.onNode(late and hasClickAction()).assertExists()
        ui.onNodeWithText(screen.t("CompareStart")).performScrollTo().performClick()
        ui.onNode(early and isToggleable()).performScrollTo().performClick()
        ui.onNode(late and isToggleable()).assertIsOff()
        ui.onNode(early and isToggleable()).assertIsOn()
        ui.onNodeWithText(screen.t("CompareGo", 1)).assertIsNotEnabled()
    }

    @Test fun theLastSeedlingOpensAgainWhenTheOtherIsRemovedWhilePicking() {
        val batch = { n: Int, name: String ->
            record("propagations", n, "nickname" to JsonPrimitive(name), "type" to JsonPrimitive("Seed"),
                "seedLotId" to JsonPrimitive(id(2)), "startedOn" to JsonPrimitive("2026-02-01"), "initialCount" to JsonPrimitive(4))
        }
        val others = syntheticRows().filterNot { it.key.kind == "propagations" }
        var screen by mutableStateOf(page(BreedingRoute("cross", id(1)), others + batch(3, "First") + batch(4, "Second")))
        render { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { CrossDetails(screen) } } }
        ui.onNodeWithText(screen.t("CompareStart")).performScrollTo().performClick()
        ui.onNode(hasText("Second") and isToggleable()).assertExists()
        ui.runOnIdle { screen = page(BreedingRoute("cross", id(1)), others + batch(4, "Second")) }
        ui.onNodeWithText(screen.t("CompareDone")).assertDoesNotExist()
        ui.onNode(hasText("Second") and isToggleable()).assertDoesNotExist()
        ui.onNode(hasText("Second") and hasClickAction()).assertExists()
    }

    @Test fun ripeSeedHasAnEditorsHintAndReadOnlyRolesNeverGetTheEmptyLotInvitation() {
        val cross = record("crosses", 1, "pollinatedOn" to JsonPrimitive("2026-01-03"),
            "podParentName" to JsonPrimitive("Alfa"), "pollenParentName" to JsonPrimitive("Beta"),
            "seedRipeOn" to JsonPrimitive("2026-01-20"))
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper, CollectionRole.Editor)) {
            val p = page(BreedingRoute("cross", id(1)), listOf(cross))
            val screen = BreedingUi(p.app, p.session, p.route,
                BreedingPages(MainSpaces.collection, listOf(cross), TimeZone.UTC, "en", role),
                null, p.w, {}, {}, p.job, p.run)
            render { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { CrossDetails(screen) } } }
            ui.onNodeWithText(screen.t("NoLotYet")).assertDoesNotExist()
            if (role == CollectionRole.Editor) {
                ui.onNodeWithText(screen.t("MakeLotHint")).assertExists()
                ui.onNodeWithText(screen.t("MakeLot")).assertExists()
            } else {
                ui.onNodeWithText(screen.t("MakeLotHint")).assertDoesNotExist()
                ui.onNodeWithText(screen.t("MakeLot")).assertDoesNotExist()
            }
        }
    }

    @Test fun conflictChoicesUseTheReadersFormLabelsInsteadOfWireValues() {
        for (language in listOf("en", "da")) {
            val rows = syntheticRows() + listOf(record("plants", 22, "nickname" to JsonPrimitive("Window fern")),
                record("plants", 25, "nickname" to JsonPrimitive("Window fern"), "livesElsewhere" to JsonPrimitive(true), "livesWith" to JsonPrimitive("Jo")),
                record("sellers", 23, "name" to JsonPrimitive("Green swap")),
                record("pollen", 24, "fromName" to JsonPrimitive("North window")))
            val screen = page(BreedingRoute("crossEdit", id(1)), rows, language)
            val words = screen.editWords(SeedRecordKind.Cross)
            fun pretty(field: String, value: JsonElement) = words.value(EditUnit(listOf(field)), buildJsonObject { put(field, value) })
            assertEquals(screen.t("OutcomeTook"), pretty("outcome", JsonPrimitive("Took")))
            assertEquals(screen.t("UnitGrams"), pretty("seedAmountUnit", JsonPrimitive(1)))
            assertEquals(screen.t("MethodBrush"), pretty("method", JsonPrimitive(0)))
            assertEquals(screen.t("Yes"), pretty("bagged", JsonPrimitive(true)))
            assertEquals(screen.t("PollenStored"), pretty("pollenIsStored", JsonPrimitive(true)))
            assertEquals(screen.w.day("2026-03-01"), pretty("pollinatedOn", JsonPrimitive("2026-03-01")))
            assertEquals(if (language == "da") "1,5" else "1.5", pretty("seedAmount", JsonPrimitive(1.5)))
            assertEquals("Window fern", pretty("podParentPlantId", JsonPrimitive(id(22))))
            assertEquals(screen.w.parentElsewhere("Window fern", "Jo"), pretty("podParentPlantId", JsonPrimitive(id(25))))
            assertEquals("Green swap", pretty("sellerId", JsonPrimitive(id(23))))
            assertEquals("North window", pretty("pollenId", JsonPrimitive(id(24))))
            assertEquals(screen.p.crosses.single().fullName, pretty("crossId", JsonPrimitive(id(1))))
            assertEquals(screen.p.crosses.single().fullName, pretty("crossId", JsonPrimitive(id(1).uppercase())))
            assertEquals("North window", pretty("pollenId", JsonPrimitive(id(24).uppercase())))
            assertEquals(screen.p.lots.single().title, pretty("seedLotId", JsonPrimitive(id(2).uppercase())))
            assertEquals(screen.t("ParentGone"), pretty("fromPlantId", JsonPrimitive(id(91))))
            assertEquals(screen.t("PollenNotFound"), pretty("pollenId", JsonPrimitive(id(92))))
            assertEquals(screen.t("NotFound"), pretty("crossId", JsonPrimitive(id(93))))
            val grouped = buildJsonObject { put("podParentPlantId", id(91)); put("podParentName", "Saved parent") }
            assertEquals("Saved parent", words.value(EditUnit(listOf("podParentPlantId", "podParentName")), grouped))
        }
    }

    @Test fun anUppercaseReferenceInAnExistingCrossShowsTheSelectedPollenWithoutChangingTheDraft() {
        val sampleId = "abcdef21-0000-4000-8000-000000000021"
        val sample = RawRecord.read(MainSpaces.collection, "pollen",
            """{"id":"$sampleId","fromName":"South window","amount":"one tube"}""")
        val cross = record("crosses", 1, "podParentName" to JsonPrimitive("Alpha"),
            "pollenParentName" to JsonPrimitive("Beta"), "pollinatedOn" to JsonPrimitive("2026-01-03"),
            "pollenIsStored" to JsonPrimitive(true), "PollenId" to JsonPrimitive(sampleId.uppercase()))
        val screen = page(BreedingRoute("crossEdit", id(1)), listOf(cross, sample))
        render { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { BreedingEdit(screen) } } }
        val label = screen.t("WhichPollen") + ": South window · one tube"
        ui.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(screen.t("WhichPollen") + ": " + screen.t("NotFromStore")).assertDoesNotExist()
        assertEquals(JsonPrimitive(sampleId.uppercase()), cross.data["PollenId"])
    }

    @Test fun formIntroductionsHelpAndSwitchesRemainInTheSpokenTree() {
        val p = page(BreedingRoute("lotEdit"), syntheticRows())
        render { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { BreedingEdit(p) } } }
        ui.onNodeWithText(app.getString(R.string.r7_cross_intro_lots)).assertExists()
        ui.onNodeWithText(p.t("LotNameHint")).assertExists()
        ui.onNodeWithText(p.t("LotCrossHint")).assertExists()
        ui.onAllNodes(hasText(p.t("AmountIsAbout")) and isToggleable()).assertCountEquals(1)
        ui.onNodeWithContentDescription(p.t("AmountIsAbout")).assertDoesNotExist()
    }

    @Test fun quantitiesAndCountsRequestTheRightImeButPollenAmountRemainsText() {
        val x = id(1)
        val rows = syntheticRows()
        fun show(route: BreedingRoute): BreedingUi {
            val p = page(route, rows)
            render { key(route) { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
                if (route.name == "lot") LotDetails(p) else BreedingEdit(p)
            } } } }
            return p
        }
        fun wants(label: String, numeric: Boolean, decimal: Boolean = false) {
            ui.onNode(hasSetTextAction() and hasText(label)).performScrollTo().performClick()
            var type: Int? = null
            ui.waitUntil(5_000) {
                ui.runOnIdle {
                    val info = android.view.inputmethod.EditorInfo()
                    if (ui.activity.window.decorView.findFocus()?.onCreateInputConnection(info) != null) type = info.inputType
                    type != null
                }
            }
            val flags = requireNotNull(type)
            assertEquals(if (numeric) android.text.InputType.TYPE_CLASS_NUMBER else android.text.InputType.TYPE_CLASS_TEXT,
                flags and android.text.InputType.TYPE_MASK_CLASS)
            if (numeric) assertEquals(decimal, (flags and android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL) != 0)
        }
        val c = show(BreedingRoute("crossEdit", x))
        ui.onNodeWithText(c.t("EditMore")).performScrollTo().performClick()
        wants(c.t("FlowersPollinated"), true); wants(c.t("PodsSet"), true); wants(c.t("SeedAmount"), true, true)
        val lot = show(BreedingRoute("lotEdit", id(2))); wants(lot.t("LotAmount"), true, true)
        val detail = show(BreedingRoute("lot", id(2)))
        ui.onNodeWithText(detail.t("TestAdd")).performScrollTo().performClick()
        wants(detail.t("TestSown"), true); wants(detail.t("TestCameUp"), true)
        val pollen = show(BreedingRoute("pollenEdit"))
        ui.onNodeWithText(pollen.t("PollenMore")).performScrollTo().performClick()
        wants(pollen.t("PollenAmount"), false)
    }

    @Test fun aSameDaySeedlingAndItsLatestLeafActuallyUseTheirComparisonText() {
        for (lang in listOf("da", "en")) {
            val p = page(BreedingRoute("compare", id(1)), syntheticRows(), lang)
            val day = p.now
            val rows = syntheticRows().filter { it.key.kind in CrossComparison.base && it.key.kind != "propagations" } +
                (3..4).map { record("propagations", it, "startedOn" to JsonPrimitive(day.toString()), "type" to JsonPrimitive("Seed"),
                    "seedLotId" to JsonPrimitive(id(2))) } +
                record("leaves", 8, "subjectId" to JsonPrimitive(id(3)), "on" to JsonPrimitive(day.toString()), "rating" to JsonPrimitive("High"))
            val compare = CrossComparison(MainSpaces.collection, rows, TimeZone.UTC, lang, CollectionRole.Viewer)
            val screen = BreedingUi(p.app, p.session, p.route.copy(ids = id(3) + "," + id(4)),
                p.p, compare, p.w, {}, {}, p.job, p.run)
            render { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { Comparisons(screen) } } }
            ui.onAllNodesWithText(p.t("CompareAge") + ": " + p.t("AgeStartedToday")).assertCountEquals(2)
            ui.onNodeWithText(p.t("CompareLeaf") + ": " + p.w.day(day.toString()) + " · " + p.t("VariegationHigh")).assertExists()
        }
    }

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
        val restart=Restart(ui)
        restart.show { Column(Modifier.verticalScroll(rememberScrollState())) { LotDetails(page) } }
        ui.onNodeWithText(page.t("TestAdd")).performScrollTo().performClick()
        ui.onNode(hasSetTextAction() and hasText(page.t("TestSown"))).performScrollTo().performTextInput("12")
        restart.now()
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
