package app.stikling.core.crosses

import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** C# RecordGroups.Cross/Lot/Pollen and the original breeding C# fixtures are the reference, not JSON property order. */
class BreedingEditRulesTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private val day=LocalDate(2026,12,29)
    private fun id(n:Int)="a0000000-0000-4000-8000-"+n.toString().padStart(12,'0')
    private val ctx=WriteContext(space,Instant.parse("2026-12-29T11:00:00Z"),TimeZone.UTC,null){id(99)}
    private val editor=CollectionRole.Editor
    private fun raw(kind:SeedRecordKind, fields:JsonObject)=RawRecord.read(space,kind.wire,JsonObject(buildJsonObject{
        put("id",id(1));put("createdAt","2026-12-01T10:00:00Z");put("updatedAt","2026-12-01T10:00:00Z")
    } + fields).toString())
    private fun save(k:SeedRecordKind,before:RawRecord?,latest:RawRecord?,fields:JsonObject,
                     answers:EditAnswers=EditAnswers(),asRole:CollectionRole=editor): List<RecordWrite> =
        BreedingEditRules.save(k,before,latest,before?.key?.id ?: id(7),fields,
            BreedingPages(space,listOfNotNull(latest),ctx.zone,"da",asRole),null,ctx,day,asRole,answers)
    private val cross=SeedRecordKind.Cross
    private val parents=buildJsonObject{put("podParentName","North");put("pollenParentName","South");put("pollinatedOn","2026-12-26")}

    @Test fun changingAWorkingNamePreservesANewerNoteCaseAliasesAndFutureData(){
        val old=raw(cross,JsonObject(parents+mapOf("Name" to JsonPrimitive("opening"),"note" to JsonPrimitive("old"))))
        val now=raw(cross,JsonObject(old.data+mapOf("note" to JsonPrimitive("newer"),"future" to buildJsonObject{put("nested",42)})))
        val mine=JsonObject(breedingFields(cross,old.data)+("name" to JsonPrimitive("chosen")))
        val result=now.editToSave((save(cross,old,now,mine).single() as RecordWrite.Edit).edits)
        assertEquals(JsonPrimitive("chosen"),result.data["Name"])
        assertFalse("name" in result.data);assertEquals(now.data["note"],result.data["note"]);assertEquals(now.data["future"],result.data["future"])
    }
    @Test fun oneChoiceIsRequiredForThePollenSampleAndDonorTogether(){
        val old=raw(cross,parents);val latest=raw(cross,JsonObject(parents+("pollenParentName" to JsonPrimitive("Other plant"))))
        val mine=JsonObject(breedingFields(cross,old.data)+mapOf("pollenIsStored" to JsonPrimitive(true),"pollenId" to JsonPrimitive(id(3))))
        val q=assertFailsWith<AskFirst>{save(cross,old,latest,mine)}.question as EditQuestion.Newer
        val conflict=q.conflicts.single();assertTrue("pollenParentName" in conflict.unit.fields)
        assertTrue("pollenId" in conflict.unit.fields)
        val chosen=latest.editToSave((save(cross,old,latest,mine,EditAnswers().pick(conflict,EditChoice.Mine)).single() as RecordWrite.Edit).edits)
        assertEquals(JsonPrimitive("South"),chosen.data["pollenParentName"]);assertEquals(JsonPrimitive(id(3)),chosen.data["pollenId"])
        val again=raw(cross,JsonObject(latest.data+("pollenParentName" to JsonPrimitive("Third"))))
        assertFailsWith<AskFirst>{save(cross,old,again,mine,EditAnswers().pick(conflict,EditChoice.Mine))}
    }
    @Test fun aRemovedLotRequiresExplicitBringBack(){
        val kind=SeedRecordKind.Lot
        val opened=raw(kind,buildJsonObject{put("genus","Hoya");put("future",7)})
        val gone=raw(kind,buildJsonObject{put("deletedAt","2026-12-28T10:00:00Z");put("updatedAt","2026-12-28T10:00:00Z")})
        val mine=JsonObject(breedingFields(kind,opened.data)+("note" to JsonPrimitive("saved")))
        assertEquals(EditQuestion.Deleted,assertFailsWith<AskFirst>{save(kind,opened,gone,mine)}.question)
        val back=(save(kind,opened,gone,mine,EditAnswers(bringBack=true)).single() as RecordWrite.New).record
        assertEquals(JsonPrimitive(7),back.data["future"]);assertEquals(JsonNull,back.data["deletedAt"])
    }
    @Test fun validNewPollenHasTheFormIdAndAnInvalidFormNeverWrites(){
        val k=SeedRecordKind.Pollen
        assertFailsWith<InvalidBreedingFields>{save(k,null,null,buildJsonObject{put("collectedOn",day.toString())})}
        val made=save(k,null,null,buildJsonObject{put("collectedOn",day.toString());put("fromName","Test plant")}).single() as RecordWrite.New
        assertEquals(id(7),made.record.key.id)
    }
    @Test fun lotAndNewSellerHaveDistinctStableIdentities(){
        val k=SeedRecordKind.Lot
        val writes=save(k,null,null,buildJsonObject{put("genus","Hoya");put("source","Synthetic shop")})
        val made=writes.filterIsInstance<RecordWrite.New>().map{it.record}
        val lot=made.single{it.key.kind==k.wire};val seller=made.single{it.key.kind=="sellers"}
        assertEquals(id(7),lot.key.id);assertNotEquals(lot.key.id,seller.key.id);assertEquals(JsonPrimitive(seller.key.id),lot.data["sellerId"])
    }
    @Test fun viewersAndHelpersCannotWriteEvenIfTheFormWasPreviouslyAnEditor(){
        for(role in listOf(CollectionRole.Helper,CollectionRole.Viewer)){assertFailsWith<IllegalArgumentException>{save(cross,null,null,parents,asRole=role)}}
    }
    @Test fun leavingAnUnchangedExistingFormDoesNotBumpTheStamp(){
        val raw=raw(cross,parents)
        assertTrue(save(cross,raw,raw,breedingFields(cross,raw.data)).isEmpty())
    }
    @Test fun aPreFilledQuantityClearedByItsOwnerStaysEmptyOnTheFirstLot(){
        val crossRow=raw(cross,JsonObject(parents+("seedAmount" to JsonPrimitive(9))))
        val pages=BreedingPages(space,listOf(crossRow),ctx.zone,"en",editor)
        val start=BreedingForms.newLot(pages,day,crossRow.key.id,false)
        val fields=JsonObject(start.fields+("amount" to JsonNull))
        val created=BreedingEditRules.save(SeedRecordKind.Lot,null,null,start.derived!!.id,fields,pages,start,ctx,day,editor,EditAnswers()).single() as RecordWrite.New
        assertEquals(JsonNull,created.record.data["amount"])
    }
}
