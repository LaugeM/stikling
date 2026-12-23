package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.measurements.webField
import app.stikling.core.model.LooseDate
import app.stikling.core.model.PropagationStage
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class OutcomeReviewTest {
    @Test fun reviewedActionsMatchTheWebWithoutChangingUnrelatedJson() {
        val space = RecordSpace(RecordOwner.Collection,"synthetic")
        val clock = Instant.parse("2026-12-18T07:15:42.1234567Z")
        val vectors = wireJson.parseToJsonElement(goldenVectors("propagation-outcome-review")).jsonObject.getValue("cases").jsonArray
        for (case in vectors.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val i = case.getValue("input").jsonObject
            val e = case.getValue("expected").jsonObject
            var next = 151
            val ctx = WriteContext(space,clock,UtcOffset(hours=1).asTimeZone(),null) {
                "abcdef00-1234-4567-89ab-" + (next++).toString().padStart(12,'0')
            }
            val api = PropagationOutcomes(ctx,CollectionRole.Editor)
            val action = i.getValue("action").jsonPrimitive.content
            val row = RawRecord.read(space,if(action=="delete") "timeline" else "propagations",i.getValue("record").toString())
            when (action) {
                "delete" -> {
                    if (!e.getValue("readable").jsonPrimitive.boolean) {
                        assertFailsWith<IllegalArgumentException>(name) { api.deleteEntry(null,row,emptyList()) }
                        assertFalse(e.getValue("deleted").jsonPrimitive.boolean)
                    } else {
                        val write = api.deleteEntry(null,row,emptyList()).writes.single() as RecordWrite.Edit
                        assertEquals(e.getValue("deleted").jsonPrimitive.boolean,row.edit(write.edits).data["deletedAt"] != null,name)
                    }
                }
                "split" -> {
                    val results = api.splitOff(row,1,PropagationStage.Started,null,"abcdef00-1234-4567-89ab-000000000150",
                        i.getValue("language").jsonPrimitive.content)
                    val history = (results.last() as RecordWrite.New).record.data
                    assertEquals(e["text"],history["text"],name)
                    assertEquals(e["argument"],history.getValue("lines").jsonArray.single().jsonObject
                        .getValue("args").jsonArray.single().jsonObject["text"],name)
                }
                "reminder" -> {
                    val write = api.setAttention(row,"Fresh",i["next"]?.jsonPrimitive?.contentOrNull?.let(::LooseDate)).single() as RecordWrite.Edit
                    val result = row.edit(write.edits).data
                    assertEquals(e["reason"],result.getValue("attention").jsonObject.webField("reason"),name)
                    val actual = result.getValue("attentionLater")
                    if (e.getValue("from") == JsonNull) assertEquals(JsonNull,actual,name)
                    else {
                        assertEquals(e["from"],actual.jsonObject.webField("from"),name)
                        assertEquals(e["flagSince"],actual.jsonObject.webField("flagSince"),name)
                        assertEquals(row.data.getValue("attentionLater").jsonObject["future"],actual.jsonObject["future"],name)
                        if (e.getValue("preserveRaw").jsonPrimitive.boolean) assertEquals(row.data["attentionLater"],actual,name)
                    }
                }
                else -> fail("Unknown review example: $name")
            }
        }
    }
}
