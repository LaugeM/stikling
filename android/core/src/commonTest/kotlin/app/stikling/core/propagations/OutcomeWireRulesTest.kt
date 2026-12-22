package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class OutcomeWireRulesTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private val person = "abcdef00-1234-4567-89ab-000000000007"
    private val id = "abcdef00-1234-4567-89ab-000000000101"
    private val ctx = WriteContext(space,Instant.parse("2026-12-18T07:15:42.1234567Z"),UtcOffset(hours=1).asTimeZone(),person) {
        "abcdef00-1234-4567-89ab-000000000151"
    }
    private fun batch(extra:String) = RawRecord.read(space,"propagations","""{"id":"$id","nickname":"Cut","initialCount":3,"startedOn":"2026-12-06",$extra}""")
    private fun entry(kind:String, creator:String, text:String) = RawRecord.read(space,"timeline",buildJsonObject {
        put("id","abcdef00-1234-4567-89ab-000000000129");put("kind",kind);put("subjectType","Propagation");put("subjectId",id.uppercase())
        put("text",text);put("createdBy",creator)
    }.toString())

    @Test fun webServiceWireEdgesMatchWithoutRewritingUntouchedFields() {
        val examples = wireJson.parseToJsonElement(goldenVectors("propagation-outcome-wire")).jsonObject.getValue("cases").jsonArray
        for (case in examples.map { it.jsonObject }) {
            val i = case.getValue("input").jsonObject
            val e = case.getValue("expected").jsonObject
            val editor = PropagationOutcomes(ctx,CollectionRole.Editor)
            when {
                "requested" in i -> {
                    val r = RawRecord.read(space,"propagations",i.getValue("record").toString())
                    val w = editor.setSpare(r,i.getValue("requested").jsonPrimitive.int)
                    val after = if(w.isEmpty()) r else r.edit((w.single() as RecordWrite.Edit).edits)
                    assertEquals(e.getValue("spares").jsonPrimitive.int, after.data.getValue("SPARECOUNT").jsonPrimitive.int)
                    assertEquals(r.data["INITIALCOUNT"],after.data["INITIALCOUNT"])
                }
                "creator" in i -> {
                    val r = entry("Note",i.getValue("creator").jsonPrimitive.content,"water")
                    val got = runCatching { PropagationOutcomes(ctx,CollectionRole.Helper).deleteEntry(null,r) }
                    assertEquals(e.getValue("allowed").jsonPrimitive.boolean,got.isSuccess)
                    val deleted = got.getOrNull()?.writes?.singleOrNull() as? RecordWrite.Edit
                    assertEquals(e.getValue("removed").jsonPrimitive.boolean,deleted?.let { r.edit(it.edits).data["deletedAt"] != null } ?: false)
                }
                "text" in i -> {
                    val got = editor.deleteEntry(batch(""""firstRootOn":"2026-12-08""""),entry("Change",person,i.getValue("text").jsonPrimitive.content))
                    assertEquals(e.getValue("count").jsonPrimitive.int,got.cleared.size)
                }
                "size" in i -> {
                    val got = runCatching { editor.markFailed(batch(""""cormSizeMm":""" + i.getValue("size")),1) }
                    assertEquals(e.getValue("valid").jsonPrimitive.boolean,got.isSuccess)
                }
                else -> fail("Unknown edge case.")
            }
        }
    }

    @Test fun newlySoldCuttingsKeepTheScaleOfTheTypedPrice() {
        val sale = PropagationOutcomes(ctx,CollectionRole.Editor).giveAway(batch(""""spareCount":1"""),1,soldFor="2.50")
        val row = (sale.last() as RecordWrite.New).record.data
        assertEquals("2.50",row.getValue("price").jsonPrimitive.content)
        assertEquals("Sold 1 for 2.5",row.getValue("text").jsonPrimitive.content)
    }
}
