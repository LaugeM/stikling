package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.model.LooseDate
import app.stikling.core.model.PropagationStage
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PropagationOutcomeVectorsTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic-collection")
    private val cases get() = wireJson.parseToJsonElement(goldenVectors("propagation-outcomes")).jsonObject.getValue("cases").jsonArray

    @Test fun allServiceExamplesMatchTheSameWritesInOrder() {
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val i = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            fun str(key:String) = i[key]?.jsonPrimitive?.contentOrNull
            val ids = i.getValue("nextIds").jsonArray.iterator()
            val ctx = WriteContext(space,Instant.parse(str("now")!!),UtcOffset(hours=1).asTimeZone(),str("person")) { ids.next().jsonPrimitive.content }
            val row = RawRecord.read(space,"propagations",i.getValue("record").toString())
            val entry = RawRecord.read(space,"timeline",i.getValue("entry").toString())
            val api = PropagationOutcomes(ctx,enumValueOf<CollectionRole>(str("role")!!))
            val n = str("count")?.toInt(); val on = str("on")?.let(LocalDate::parse)
            val value = str("value"); val text = str("text")
            var undone = emptyList<String>()
            val writes = try {
                when(str("action")) {
                    "fail" -> api.markFailed(row,n!!,value?.let { enumValueOf<OutcomeFailure>(it) },text,on)
                    "give" -> api.giveAway(row,n!!,text,on,str("price"))
                    "split" -> api.splitOff(row,n!!,enumValueOf<PropagationStage>(value!!),on,str("splitId")!!)
                    "dormant" -> api.setDormant(row,on)
                    "verdict" -> api.setVerdict(row,value?.let { enumValueOf<BatchVerdict>(it) },text,n)
                    "attention" -> api.setAttention(row,text,value?.let(::LooseDate))
                    "spare" -> api.setSpare(row,n)
                    "hidden" -> api.setHiddenFromPublicPage(row,value=="yes")
                    "delete" -> api.delete(row)
                    "deleteEntry" -> api.deleteEntry(row,entry,emptyList()).let { result -> undone = result.cleared.map { it.name }; result.writes }
                    else -> fail(name)
                }
            } catch(e:IllegalArgumentException) {
                assertTrue(expected.getValue("refused").jsonPrimitive.boolean,name + ": " + e.message)
                assertTrue(listOf("propagations","timeline").all { expected.getValue(it).jsonArray.isEmpty() },name); continue
            }
            assertFalse(expected.getValue("refused").jsonPrimitive.boolean,name)
            assertEquals(expected.getValue("undone").jsonArray.map { it.jsonPrimitive.content },undone,name)
            val outputs = writes.map { when(it) {
                is RecordWrite.New -> it.record
                is RecordWrite.Edit -> listOf(row,entry).single { r -> r.key == it.key }.edit(it.edits)
            } }
            for (kind in listOf("propagations","timeline")) {
                val targets = expected.getValue(kind).jsonArray.map { it.jsonObject }
                val rows = outputs.filter { it.key.kind == kind }.map { it.data }
                assertEquals(targets,rows,"$name / $kind")
                rows.zip(targets).forEach { (r,t) -> assertEquals(t.keys.toList(),r.keys.toList(),"$name / field order") }
            }
        }
    }

    private val ctx = WriteContext(space,Instant.parse("2026-12-18T07:15:42.123456799Z"),UtcOffset(hours=1).asTimeZone(),null) {
        "abcdef00-1234-4567-89ab-000000000151"
    }
    private fun sample(fields:String) = RawRecord.read(space,"propagations","""{"id":"abcdef00-1234-4567-89ab-000000000101","nickname":"Cut","initialCount":3,"startedOn":"2026-01-01","unknown":{"keep":true},$fields}""")

    @Test fun lastWebFieldWinsAndUnchangedNumericStringsKeepTheirSpelling() {
        val batch = sample(""""initialCOUNT":"8","pottedUPcount":"2","spareCount":4,"SPARECOUNT":"5"""")
        val api = PropagationOutcomes(ctx,CollectionRole.Editor)
        assertTrue(api.setSpare(batch,5).isEmpty())
        val changed = batch.edit((api.setSpare(batch,12).single() as RecordWrite.Edit).edits).data
        assertEquals(JsonPrimitive(6),changed["SPARECOUNT"]); assertEquals(changed["SPARECOUNT"],changed["spareCount"])
        assertEquals(JsonPrimitive("8"),changed["initialCOUNT"]); assertEquals(JsonPrimitive("2"),changed["pottedUPcount"])
        assertEquals(batch.data["unknown"],changed["unknown"])
    }
    @Test fun anUnreadableCountOrOverLimitExactSizeCannotCauseAnIncompleteWrite() {
        val api = PropagationOutcomes(ctx,CollectionRole.Editor)
        for (row in listOf(sample(""""givenAwayCount":"not a number""""),sample(""""cormSizeMm":"200.00000000000000000000000001""""))) {
            assertFailsWith<IllegalArgumentException> { api.markFailed(row,1) }
        }
    }
}
