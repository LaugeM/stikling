package app.stikling.core.crosses

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class BreedingReviewTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private val today = LocalDate(2026,12,12)
    private fun cases(type: String) = wireJson.parseToJsonElement(goldenVectors("breeding-review")).jsonObject.getValue("cases").jsonArray
        .map { it.jsonObject }.filter { it.getValue("input").jsonObject.getValue("type").jsonPrimitive.content == type }
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')
    private fun raw(kind: String, data: JsonObject) = RawRecord.read(space,kind,data.toString())
    private fun pages(records: List<RawRecord>, lang: String="en") = BreedingPages(space,records,TimeZone.UTC,lang,CollectionRole.Editor)

    @Test
    fun detailAndFormChecksApplyDecimalRoundingBeforeDeciding() {
        for (c in cases("amount")) {
            val value = c.getValue("input").jsonObject.getValue("value")
            val cross = raw("crosses",buildJsonObject { put("id",id(1)); put("podParentName","A"); put("pollenParentName","B"); put("seedAmount",value) })
            val lot = raw("seedLots",buildJsonObject { put("id",id(2)); put("genus","A"); put("amount",value) })
            val p = pages(listOf(cross,lot))
            val empty = buildJsonObject {}
            assertEquals(c["expected"],buildJsonObject {
                put("hasSeed",p.detail(p.crosses.single()).showFirstLot)
                put("crossValid",BreedingForms.errors(SeedRecordKind.Cross,cross,empty,today).isEmpty())
                put("lotValid",BreedingForms.errors(SeedRecordKind.Lot,lot,empty,today).isEmpty())
            },c["name"].toString())
        }
    }

    @Test
    fun unknownMethodsDoNotOpenTheExtraFields() {
        for(c in cases("method")) {
            val method = c.getValue("input").jsonObject.getValue("method")
            assertEquals(c.getValue("expected").jsonPrimitive.boolean,BreedingForms.more(SeedRecordKind.Cross,buildJsonObject { put("method",method) }),method.toString())
        }
    }

    @Test
    fun twoCrossesOnOneDayKeepRepositoryOrderOnlyOnTheLotForm() {
        val c = cases("crossOptions").single()
        val p = pages(c.getValue("input").jsonObject.getValue("rows").jsonArray.map { raw("crosses",it.jsonObject) })
        assertEquals(c["expected"],buildJsonObject {
            put("form",JsonArray(p.lotCrossOptions.map { JsonPrimitive(it.raw.key.id) }))
            put("log",JsonArray(p.crosses.map { JsonPrimitive(it.raw.key.id) }))
        })
    }

    @Test
    fun plantAndLotAndSellerChoicesUseTheWholeNameIncludingPunctuation() {
        for(c in cases("names")) {
            val input = c.getValue("input").jsonObject
            val records = input.getValue("names").jsonArray.flatMapIndexed { i,name -> listOf(
                raw("plants",buildJsonObject { put("id",id(i+10)); put("nickname",name) }),
                raw("seedLots",buildJsonObject { put("id",id(i+10)); put("source",name) }),
                raw("sellers",buildJsonObject { put("id",id(i+10)); put("name",name) })) }
            val p = pages(records,input.getValue("lang").jsonPrimitive.content)
            val want = c.getValue("expected").jsonArray.map { it.jsonPrimitive.content }
            assertEquals(want,p.plantOptions.map { p.plantName(it) },c["name"].toString())
            assertEquals(want,p.have.map { it.title }); assertEquals(want,p.sellerNames)
        }
    }
}
