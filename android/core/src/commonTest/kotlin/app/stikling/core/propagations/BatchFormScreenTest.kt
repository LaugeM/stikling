package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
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
}
