package app.stikling.core.names

import app.stikling.core.goldenVectors
import app.stikling.core.model.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class NameWritesTest {
    private val space=RecordSpace(RecordOwner.Collection,"synthetic")
    private val editor=CollectionRole.Editor
    private val pid="abcdef00-1234-4567-89ab-000000000001"
    private val fid="abcdef00-1234-4567-89ab-000000000002"
    private val context=WriteContext(space,Instant.parse("2026-11-01T12:00:00Z"),TimeZone.UTC,null){fid}
    private fun JsonObject.s(k:String)=this[k]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.flag(k:String)=this[k]?.jsonPrimitive?.boolean?:false
    private fun JsonObject.a(k:String)=this[k]?.jsonArray.orEmpty()
    private fun filters(a:JsonObject)=ViewFilters(
        search=a.s("search"),status=a.s("status")?.let{enumValueOf<ViewStatus>(it)}?:ViewStatus.Active,
        goneAs=a.s("goneAs")?.let{enumValueOf<PlantStatus>(it)},room=a.s("room"),spot=a.s("spot"),
        genus=a.s("genus"),noGenus=a.flag("noGenus"),likes=a.s("likes")?.let{enumValueOf<ViewLikes>(it)},
        tags=a.a("tags").map{it.jsonPrimitive.contentOrNull},picks=a.a("picks").map { v ->
            v.jsonObject.let{ViewPick(it.s("fieldId"),it.s("value"))} },quarantine=a.flag("quarantine"),dormant=a.flag("dormant"),
        problem=a.flag("problem"),underGrowLight=a.flag("underGrowLight"),lightAt=a.s("lightAt")?.let{enumValueOf<LightLevel>(it)},
        goodFor=a.s("goodFor")?.let{enumValueOf<GoodMonthKind>(it)})

    @Test fun theServicesWriteTheSameRecordsOnBothPlatforms() {
        val cases=wireJson.parseToJsonElement(goldenVectors("name-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size>=63)
        for(case in cases.map{it.jsonObject}){
            val title=case.s("name")!!; val i=case.getValue("input").jsonObject
            val args=i.getValue("args").jsonObject;val expected=case.getValue("expected").jsonObject
            val all=i.a("rows").map{it.jsonObject.let{r -> RawRecord.read(space,r.s("kind")!!,r.getValue("record").toString()) }}
            fun rows(k:String)=all.filter{it.key.kind==k}
            val pid=i.s("target")!!;val fresh=i.s("fresh")!!
            val c=context.copy(now=Instant.parse(i.s("now")!!),newId={fresh})
            val dictionary=CurrentNames(listOf(CurrentNames.Entry("Sansevieria","Dracaena",mapOf("snake" to "Dracaena trifasciata"))))
            var result: Boolean?=null
            fun TidyResult.output()=writes.also{result=removed}
            fun action():List<RecordWrite> = when(i.s("op")) {
                "saveView" -> listOf(SavedViewWrites.save(rows("savedViews"),args.s("name")!!,filters(args.getValue("filters").jsonObject),args.s("sort"),args.s("layout"),args.s("columns"),args.s("tableSort"),args.s("lang")=="da-DK",c,editor))
                "deleteView" -> SavedViewWrites.delete(rows("savedViews"),pid,c,editor)
                "note" -> NameWrites.saveNote(rows("nameNotes"),dictionary,enumValueOf<NoteLevel>(args.s("level")!!),args.s("genus"),args.s("species"),args.s("cultivar"),args.s("text"),c,editor)
                "check" -> listOf(NameWrites.appendCheck(rows("plants"),rows("photos"),pid,LocalDate.parse(args.s("day")!!),args.s("how"),args.s("photo"),c,editor))
                "notSame" -> listOf(TidyWrites.notTheSame(rows("putOffs"),fresh,pid,c,editor))
                "removeTag" -> TidyWrites.removeTag(rows("plants"),rows("savedViews"),rows("careIntervals"),args.s("tag"),c,editor).output()
                "removeProduct" -> TidyWrites.removeProduct(rows("products"),rows("careLogs"),rows("propagationCareLogs"),rows("feeds"),rows("supplies"),rows("feedMixings"),pid,c,editor).output()
                "removeMix" -> TidyWrites.removeMix(rows("soilMixes"),rows("plants"),rows("propagations"),rows("soilBatches"),pid,c,editor).output()
                else -> error(title)
            }
            if(expected.flag("refused")){assertFailsWith<IllegalArgumentException>(title){action()};continue}
            val writes=action()
            assertEquals(expected["result"]?.jsonPrimitive?.booleanOrNull,result,title)
            val want=expected.a("writes")
            assertEquals(want.size,writes.size,title)
            for((idx,w) in writes.withIndex()){
                val raw=when(w){is RecordWrite.New -> w.record; is RecordWrite.Edit -> all.single{it.key==w.key}.edit(w.edits)}
                val ref=want[idx].jsonObject
                assertEquals(ref.s("kind"),raw.key.kind,title);assertEquals(space,raw.key.space,title)
                assertEquals(ref["record"],raw.data,title)
                if(w is RecordWrite.New) assertEquals(ref.getValue("record").jsonObject.keys.toList(),raw.data.keys.toList(),title)
            }
        }
    }

    private fun row(kind:String, data:String, s:RecordSpace=space)=RawRecord.read(s,kind,"{\"id\":\""+pid+"\","+data+"}")

    @Test fun aReadOnlyRoleCannotEditOrRemoveRecords(){
        for(r in listOf(CollectionRole.Helper,CollectionRole.Viewer)){
            assertFailsWith<IllegalArgumentException>{SavedViewWrites.delete(emptyList(),pid,context,r)}
            assertFailsWith<IllegalArgumentException>{NameWrites.saveNote(emptyList(),CurrentNames(),NoteLevel.Genus,"Hoya",null,null,"Hi",context,r)}
            assertFailsWith<IllegalArgumentException>{TidyWrites.removeProduct(emptyList(),emptyList(),emptyList(),emptyList(),emptyList(),emptyList(),pid,context,r)}
        }
    }

    @Test fun foreignRowsAndUnreadableReferencesAreRefusedBeforeAChange(){
        val foreign=RecordSpace(RecordOwner.Collection,"another")
        assertFailsWith<IllegalArgumentException>{SavedViewWrites.delete(listOf(row("savedViews","\"name\":\"Me\"",foreign)),pid,context,editor)}
        assertFailsWith<IllegalArgumentException>{TidyWrites.removeMix(listOf(row("soilMixes","\"name\":\"A\"")),listOf(row("plants","\"soilMixId\":123")),emptyList(),emptyList(),pid,context,editor)}
        assertFailsWith<IllegalArgumentException>{TidyWrites.removeProduct(listOf(row("products","\"name\":\"A\"")),listOf(row("careLogs","\"products\":[{\"productId\":{}}]")),emptyList(),emptyList(),emptyList(),emptyList(),pid,context,editor)}
        assertFailsWith<IllegalArgumentException>{TidyWrites.removeTag(listOf(row("plants","\"tags\":{}")),emptyList(),emptyList(),"red",context,editor)}
    }
}
