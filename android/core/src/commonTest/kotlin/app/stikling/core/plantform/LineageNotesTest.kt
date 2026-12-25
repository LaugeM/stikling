package app.stikling.core.plantform

import app.stikling.core.respelled
import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.wireJson
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Runs tests/golden-vectors/lineage-notes.json, which the real C# rule wrote. */
open class LineageNotesTest {
    protected open fun spell(rows: JsonObject) = rows

    private val space = RecordSpace(RecordOwner.Collection, "synthetic")

    @Test
    fun theNoteFromTheParentsIsTheWebs() {
        val cases = wireJson.parseToJsonElement(goldenVectors("lineage-notes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size > 10)
        for (case in cases.map { it.jsonObject }) {
            val input = case.getValue("input").jsonObject
            fun rows(kind: String) = input.getValue(kind).jsonArray.map { RawRecord.read(space, kind, spell(it.jsonObject).toString()) }
            val plants = rows("plants")
            val note = LineageNotes(plants, rows("propagations"), rows("seedLots"), rows("crosses")).carried(plants.first().key.id)
            assertEquals(case.getValue("expected").jsonObject.getValue("note").jsonPrimitive.contentOrNull, note, case.getValue("name").jsonPrimitive.content)
        }
    }
}

/** The same vectors with every field name spelled another way, so a read by an exact name shows. */
class RespelledLineageNotesTest : LineageNotesTest() {
    override fun spell(rows: JsonObject) = rows.respelled() as JsonObject
}
