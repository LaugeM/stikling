package app.stikling.core.labels

import app.stikling.core.goldenVectors
import app.stikling.core.settings.DateStyle
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')

private data class Words(override val language: String = "en-GB", override val dateStyle: DateStyle = DateStyle.DayFirst) : LabelWords {
    private val danish get() = language.startsWith("da")
    override fun shortMonth(month: Int) = (if (danish)
        "jan. feb. mar. apr. maj jun. jul. aug. sep. okt. nov. dec." else
        "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec").split(' ')[month-1]
    override fun dateLine(plant: Boolean, date: String) = when {
        danish && plant -> "Fået $date"
        danish -> "Startet $date"
        plant -> "Got $date"
        else -> "Started $date"
    }
}

private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.contentOrNull
private fun JsonObject.b(k: String) = getValue(k).jsonPrimitive.boolean
private fun JsonObject.i(k: String) = getValue(k).jsonPrimitive.int
private fun JsonObject.d(k: String) = getValue(k).jsonPrimitive.double
private val reference get() = Json.parseToJsonElement(goldenVectors("labels-page")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
private fun checks(action: String, count: Int, block: (JsonObject,JsonObject,String)->Unit) {
    val cases = reference.filter { it.getValue("input").jsonObject.s("action") == action }
    assertEquals(count,cases.size)
    cases.forEach { block(it.getValue("input").jsonObject,it.getValue("expected").jsonObject,it.s("name")!!) }
}

class LabelPagesTest {
    @Test fun labelTextMatchesCSharpForBothLanguagesAndAllDateStyles() = checks("content",48) { input, expect, case ->
        val row = input.getValue("row").jsonObject
        val w = Words(input.s("language")!!, DateStyle.valueOf(input.s("style")!!))
        val t = LabelPageLoader.content(row.s("id")!!,input.b("plant"),row,w)
        assertEquals(listOf(expect.s("number"),expect.s("name"),expect.s("botanical"),expect.s("dateLine")),
            listOf(t.number,t.name,t.botanical,t.dateLine),case)
    }

    @Test fun localSettingsAndShapesMatchCSharp() = checks("size",39) { input,e,case ->
        val s = LabelChoices.fromDeviceJson(input.s("raw"))
        assertEquals(e.s("tab"),s.tab.name,case); assertEquals(e.s("appSize"),s.appSize,case)
        assertEquals(e.i("customWidthMm"),s.customWidthMm,case); assertEquals(e.i("customLengthMm"),s.customLengthMm,case)
        assertEquals(e.i("tapeMm"),s.tapeMm,case); assertEquals(e.i("tapeLengthMm"),s.tapeLengthMm,case)
        assertEquals(e.s("paper"),s.paper.name,case); assertEquals(e.s("layout"),s.layout.name,case)
        val p=e.getValue("parts").jsonObject
        assertEquals(LabelParts(p.b("number"),p.b("name"),p.b("botanical"),p.b("date"),p.b("qr")),s.parts,case)
        assertEquals(s,LabelChoices.fromDeviceJson(s.toDeviceJson()),case)
        val shape=s.shape()
        assertEquals(e.d("widthMm"),shape.widthMm,case); assertEquals(e.d("heightMm"),shape.heightMm,case)
        assertEquals(e.s("cut"),shape.cut,case); assertEquals(e.b("oneLine"),shape.oneLine,case)
        assertEquals(e.b("stake"),shape.stake,case); assertEquals(e.b("qrFits"),shape.qrFits,case)
        for (c in e.getValue("cells").jsonArray.map { it.jsonObject }) {
            assertEquals(c.i("row") to c.i("column"),s.stickerCell(c.i("start")),case)
            assertEquals(c.i("sheets"),s.sheetCount(c.i("start"),22),case)
        }
    }

    @Test fun labelPayloadAndScannedRoutesMatchCSharp() = checks("links",3) { input,e,case ->
        val base = input.s("baseUri")!!
        assertEquals(e.s("built"),LabelRoutes.forId(input.s("id")!!,base),case)
        val scans = input.getValue("scans").jsonArray.map { LabelRoutes.appPath(it.jsonPrimitive.content,base) }
        assertEquals(e.getValue("paths").jsonArray.map { it.jsonPrimitive.contentOrNull },scans,case)
    }

    @Test fun labelsOnlyFollowTheQueryInTheCurrentCollection() = runTest {
        val a=id(1); val b=id(2); val c=id(3); val d=id(4)
        val rows=buildJsonObject {
            putJsonArray("plants"){
                addJsonObject { put("id",a); put("nickname","old"); put("NICKNAME","new"); put("stage",101); put("pricePaid","2.50") }
                addJsonObject { put("id",b); put("nickname","marked gone"); put("status","Gone") }
                addJsonObject { put("id",c); put("deletedAt","2026-02-01T00:00:00Z") }
            }
            putJsonArray("propagations"){addJsonObject{ put("id",a);put("nickname","Cutting") }}
        }
        val store=TodayStore(rows)
        val page=LabelPageLoader(store,store.space,TimeZone.UTC).load(
            " $b,{" + a.uppercase() + "},$b,bad,$c,$d",a.replace("-",""),Words())
        assertEquals(setOf("plants","propagations"),store.reads)
        assertEquals(listOf("marked gone","new","Cutting"),page.items.map { it.name })
        assertEquals(LabelSelection(listOf(b,a),listOf(a)),page.selection())
        val cuttings=page.without(page.items[1]).without(page.items[0])
        assertEquals(LabelSelection(emptyList(),listOf(a)),cuttings.selection())
        assertTrue(cuttings.backToCuttings)
        assertFalse(cuttings.without(cuttings.items.single()).backToCuttings)
        assertEquals(3,page.items.size)
    }

    @Test fun emptyOrMissingLinksDoNotForceUnneededReads() = runTest {
        val store=TodayStore(buildJsonObject {})
        val page=LabelPageLoader(store,store.space,TimeZone.UTC).load(" ","bad-code",Words())
        assertTrue(page.items.isEmpty());assertTrue(page.backToCuttings);assertTrue(store.reads.isEmpty())
        val empty=LabelPageLoader(store,store.space,TimeZone.UTC).load(null,null,Words())
        assertFalse(empty.backToCuttings);assertTrue(store.reads.isEmpty())
        val main=LabelPageLoader(store,store.space,TimeZone.UTC).load(id(4),null,Words())
        assertTrue(main.items.isEmpty());assertEquals(setOf("plants"),store.reads)
    }

    @Test fun leavingOneOutFreezesTheVisibleLabelSetEvenIfAnotherPickedRecordIsRestored() {
        val a = id(1); val b = id(2); val c = id(3)
        val old = LabelSelection(listOf(a, b), listOf(a, c))
        fun row(id: String, plant: Boolean) = LabelItem(id, plant, null, "Label", null, null, id)
        val plantA = row(a, true); val plantB = row(b, true)
        val cuttingA = row(a, false); val cuttingC = row(c, false)
        // B is temporarily absent, so the owner sees A, cutting A and cutting C.
        val seen = LabelPage(listOf(plantA, cuttingA, cuttingC), false, LabelChoices())
        val new = old.without(plantA, seen)
        val restored = listOf(plantB, plantA, cuttingA, cuttingC)
        assertEquals(listOf(cuttingA, cuttingC), restored.filter(new::includes))
        assertEquals(LabelSelection(emptyList(), listOf(a)), new.without(cuttingC,
            LabelPage(restored, false, LabelChoices())))
        assertEquals(listOf(a, b), old.plants) // navigation has not rewritten the plant list
    }

    @Test fun hiddenOptionsRemainChosenWhenTheSizeChanges() {
        val item=LabelItem(id(1),true,"14x","Shelf","Hoya carnosa","Got May 2024","link")
        val flat=LabelChoices(tab=LabelTab.Tape,tapeMm=9,parts=LabelParts(date=true,qr=true))
        assertEquals(LabelInk("14x","Shelf",null,null,null),item.shown(flat))
        val larger=flat.copy(tab=LabelTab.Sheet,layout=LabelLayout.Stakes)
        assertEquals(LabelInk("14x","Shelf","Hoya carnosa","Got May 2024","link"),item.shown(larger))
        val none=larger.copy(parts=LabelParts(false,false,false,false,false))
        assertEquals(LabelInk(null,null,null,null,null),item.shown(none))
        assertFalse(larger.showsStickerStart)
        assertTrue(larger.copy(layout=LabelLayout.Stickers).showsStickerStart)
        assertEquals(0,larger.sheetCount(20,0)); assertEquals(1,larger.stickerStart(-10))
    }

    @Test fun tolerantAliasesAndMissingFieldValuesKeepTheirWebMeaning() {
        val x=Json.parseToJsonElement("""{"ID":"irrelevant","genus":"Hoya","species":"CARNOSA","ſpecies":"QUERCUS","NICKNAME":"Shelf","nickname":null,"collectionNumber":" # 7İ ","pricePaid":"2.00"}""").jsonObject
        val item=LabelPageLoader.content(id(7),true,x,Words())
        assertEquals("Hoya carnosa",item.name); assertNull(item.botanical); assertEquals("7İ",item.number)
        assertFailsWith<IllegalArgumentException>{
            LabelPageLoader.content(id(3),false,buildJsonObject{put("startedOn","2025-11")},Words())
        }
    }

    @Test fun localLabelOpensBeforeConsultingTheAccountOrSync() = runTest {
        val a=id(14)
        val empty=TodayStore(buildJsonObject {})
        val checks=mutableListOf<String>()
        suspend fun lookup(plant: String?,propagation: String?,expected: LabelDestination): List<String> {
            checks.clear()
            val tracing=object: RecordStore by empty {
                override suspend fun find(key: RecordKey): RawRecord? {
                    assertEquals(empty.space,key.space); assertEquals(a,key.id); checks.add(key.kind)
                    val flag=if(key.kind=="plants") plant else propagation
                    return flag?.let { RawRecord.read(key.space,key.kind,buildJsonObject{
                        put("id",a); if (it=="gone") put("deletedAt","2026-03-01T00:00:00Z")
                    }.toString()) }
                }
            }
            val loader=LabelPageLoader(tracing,empty.space,TimeZone.UTC)
            assertEquals(LabelDestination.Bad,loader.open("not-a-guid",LabelAccess(false,false,false,false,false,0)))
            assertTrue(checks.isEmpty())
            assertEquals(expected,loader.open(a,LabelAccess(false,false,false,false,false,0)))
            return checks.toList()
        }
        assertEquals(listOf("plants"),lookup("live","live",LabelDestination.Open("plants/$a")))
        assertEquals(listOf("plants","propagations"),lookup("gone","live",LabelDestination.Open("propagations/$a")))
        assertEquals(listOf("plants","propagations"),lookup(null,"gone",LabelDestination.Deleted))
        assertEquals(listOf("plants","propagations"),lookup(null,null,LabelDestination.SignedOut(null)))
    }

    @Test fun notFoundDistinguishesSignInFirstSyncTimerAndFailure() {
        val a=id(2); val s=LabelAccess(true,true,false,false,false,19_999)
        assertEquals(LabelDestination.Waiting,s.missing(a,false))
        assertEquals(LabelDestination.NotMine,s.copy(elapsedMs=20_000).missing(a,false))
        assertEquals(LabelDestination.NotMine,s.copy(hasSynced=true).missing(a,false))
        assertEquals(LabelDestination.SyncFailed,s.copy(syncFailed=true).missing(a,false))
        assertEquals(LabelDestination.Waiting,s.copy(syncing=true,syncFailed=true,elapsedMs=45_000).missing(a,false))
        assertEquals(LabelDestination.SignedOut("sign-in?return=l%2F"+a.replace("-","")),s.copy(wasSignedIn=false).missing(a,false))
        assertEquals(LabelDestination.Deleted,s.copy(wasSignedIn=false).missing(a,true))
    }

    @Test fun labelChoicesExplainWhyBoxesAreDisabledAndNameTheNextAction() {
        val app = LabelChoices()
        assertEquals(listOf("12 × 40","14 × 30","40 × 30","50 × 30"),LabelChoices.appSizes.map { it.caption })
        assertEquals(listOf(LabelHint.TooLow),app.fitHints())
        val narrow=app.copy(tab=LabelTab.Tape, tapeMm=9)
        assertEquals(listOf(LabelHint.NoRoomOnTape,LabelHint.NoQrOnTape),narrow.fitHints())
        assertEquals(listOf(LabelHint.TooSmallForQr),app.copy(appSize="custom",customWidthMm=13,customLengthMm=14).fitHints())
        assertEquals(emptyList(),app.copy(tab=LabelTab.Sheet,layout=LabelLayout.Stakes).fitHints())
        assertEquals(LabelAction.SavePictures,app.action(false));assertEquals(LabelAction.SharePictures,app.action(true))
        assertEquals(LabelAction.Print,narrow.action(true))
    }

    @Test fun scanningOnlyReplacesThePageForALabelAndDoesNotRestartTheSameNotice() {
        val a=id(5); val base="https://example.test/Collection//"
        val payload=LabelRoutes.forId(a,base)
        assertEquals("HTTPS://EXAMPLE.TEST/Collection//L/"+a.replace("-","").uppercase(),payload)
        assertEquals(ScanDecision.Replace("l/"+a.replace("-","")),LabelRoutes.scan(payload,null,base))
        assertEquals(ScanDecision.ShowNotice,LabelRoutes.scan("not a label",null))
        assertEquals(ScanDecision.KeepNotice,LabelRoutes.scan("not a label","not a label"))
        assertEquals(ScanDecision.ShowNotice,LabelRoutes.scan("other","not a label"))
        assertEquals(ScanDecision.ShowNotice,LabelRoutes.scan("https:///l/"+a,null,"https://localhost/"))
        assertEquals(3_000,ScanDecision.noticeMillis)
    }
    @Test fun percentEscapedLettersAndDashesResolveLikeTheOriginalPlantAddress() {
        val a=id(22)
        val expected="plants/$a"
        assertEquals(expected,LabelRoutes.appPath("https://stikling.app/plants/$a"))
        assertEquals(expected,LabelRoutes.appPath("https://stikling.app/plants/"+a.replace("-","%2D")), "Escaped dashes")
        assertEquals(expected,LabelRoutes.appPath("https://stikling.app/%70lants/$a"), "Escaped letter")
        assertEquals(ScanDecision.Replace(expected),LabelRoutes.scan("https://stikling.app/%70lants/$a",null))
    }

    @Test fun percentEscapesDoNotChangeTheHostOrMakeAnExtraPathValid() {
        val a=id(22)
        assertNull(LabelRoutes.appPath("https://unrelated.test/%70lants/$a"))
        assertNull(LabelRoutes.appPath("https://stikling.app/other/%70lants/$a"))
        assertNull(LabelRoutes.appPath("https://stikling.app/plants%2F$a"))
        assertNull(LabelRoutes.appPath("https://stikling.app/plants/"+a.replace("-","%252D")))
    }

}
