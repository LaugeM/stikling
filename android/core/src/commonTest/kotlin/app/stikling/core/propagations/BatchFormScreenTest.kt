package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import kotlin.test.*

class BatchFormScreenTest {
    @Test
    fun suggestionsAndDryingMatchTheRealWebRules() {
        val cases = Json.parseToJsonElement(goldenVectors("batch-form-screen")).jsonObject.getValue("cases").jsonArray
        assertEquals(21,cases.size)
        for (c in cases.map { it.jsonObject }) {
            val input = c.getValue("input").jsonObject
            val expected = c["expected"] ?: JsonNull
            val actual = when(input["action"].string) {
                "next" -> JsonPrimitive(BatchFormRules.nextNumber(input["number"].string,input.getValue("used").jsonArray.map { it.string }))
                "store" -> JsonPrimitive(BatchFormRules.dryingHours(input.batchCount("amount"),input.getValue("days").jsonPrimitive.boolean))
                "split" -> {
                    val (amount, days) = BatchFormRules.drying(input.getValue("hours").jsonPrimitive.int)
                    buildJsonObject { put("amount",amount); put("days",days) }
                }
                else -> error("Unknown case.")
            }
            assertEquals(expected,actual,c["name"].string)
        }
    }

    @Test
    fun theDateFollowsRemovedPhotosButNotAManualDate() {
        val today = LocalDate(2026,1,6)
        val old = LocalDate(2026,1,1)
        val later = LocalDate(2026,1,4)
        assertEquals(old,BatchFormRules.photoDate(today,today,null,false,listOf(later,old)))
        assertEquals(later,BatchFormRules.photoDate(today,old,old,false,listOf(later)))
        assertEquals(today,BatchFormRules.photoDate(today,later,later,false,emptyList()))
        assertEquals(later,BatchFormRules.photoDate(today,later,null,false,listOf(old)))
        assertEquals(today,BatchFormRules.photoDate(today,today,old,true,listOf(old)))
    }

    @Test
    fun onlyExistingCountsCanBeCorrectedAndOnlyEditorsCanOpenTheForm() {
        val old = buildJsonObject { put("stage","Done"); put("givenAwayCount",1); put("splitOffCount",2) }
        val fields = buildJsonObject { put("type","Seed"); put("stage","Done"); put("medium","Soil"); put("parentPlantId","x") }
        val view = BatchFormRules.visibility(fields,old,"Source")
        assertTrue(view.seeds && view.mix && view.counts && view.givenAway && view.firstRootAndLeaf)
        assertFalse(view.stageEnabled || view.arrival || view.seller || view.photos || view.waterChange)
        assertEquals(listOf("Started","Rooting","Rooted","Done"),view.stages)
        assertEquals(3,BatchFormRules.minCount(old))
        assertTrue(BatchFormRules.canEdit(CollectionRole.Editor))
        assertFalse(BatchFormRules.canEdit(CollectionRole.Helper))
        assertFalse(BatchFormRules.canEdit(CollectionRole.Viewer))
    }

    @Test
    fun deepLinksOpenOnlyTheSectionThatContainsTheField() {
        val row = JsonObject(emptyMap())
        assertNull(BatchFormRules.initialSections(row,true,false,null,null,"first-leaf").focus)
        assertTrue(BatchFormRules.initialSections(row,false,false,null,null,"first-leaf").progressOpen)
        assertTrue(BatchFormRules.initialSections(row,true,false,null,null,"water-change-days").setupOpen)
    }

    @Test
    fun hiddenValuesAreClearedBeforeTheExistingWriterIsCalled() {
        val row = buildJsonObject {
            put("type","Cutting"); put("parentPlantId","parent"); put("source","Old"); put("sellerId","old")
            put("seedsGerminated",1); put("cormSizeMm",8); put("collectionNumber"," #24A "); put("medium","Water")
        }
        val result = BatchFormRules.cleanup(row,false,null,false,0,false)
        for (field in listOf("source","sellerId","seedsGerminated","cormSizeMm","soilMixId","soilBatchId"))
            assertEquals(JsonNull,result[field])
        assertEquals("24a",result["collectionNumber"].string)
        assertFailsWith<IllegalArgumentException> { BatchFormRules.cleanup(row,true,1000,true,0,false) }
        assertFailsWith<IllegalArgumentException> { BatchFormRules.cleanup(row,false,null,false,1,true) }
    }
}
