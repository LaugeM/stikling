package app.stikling.core.fields

import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class StoredFieldListTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val field = "ab000000-0000-0000-0000-000000000001"
    private val other = "ab000000-0000-0000-0000-000000000002"
    private val plant = "ab000000-0000-0000-0000-000000000003"
    private val second = "ab000000-0000-0000-0000-000000000004"
    private val ctx = WriteContext(space, Instant.parse("2026-03-01T10:00:00Z"), TimeZone.UTC, null) { error("no new id expected") }
    private fun def(choices: JsonElement) = RawRecord.read(space, "ownFields", buildJsonObject {
        put("id", field); put("name", "Spot"); put("kind", "Choice"); put("choices", choices)
    }.toString())
    private fun specimen(id: String, values: JsonElement) = RawRecord.read(space, "plants", buildJsonObject {
        put("id", id); put("nickname", "Synthetic"); put("futureValue", 19); put("ownFields", values)
    }.toString())

    @Test fun anOldEmptyValueMapDoesNotHideOtherPlantsOrBlockChoiceRename() {
        val f = def(buildJsonArray { add("East"); add(JsonNull); add("West") })
        val absent = specimen(second, JsonNull)
        val hasValue = specimen(plant, buildJsonObject { put(field, "East"); put(other, "7,5") })
        val plants = listOf(absent, hasValue)
        val r = OwnFieldsPageLoader.rows(space, listOf(f), plants, TimeZone.UTC, true).single()
        assertEquals(listOf("East","West"), r.choices)
        assertEquals(1, r.uses)
        val action = OwnFieldsPageActions(listOf(f), plants, ctx, CollectionRole.Editor, true)
        val change = action.renameChoice(field, "East", "South")
        assertEquals(1, change.count)
        assertEquals(setOf(f.key,hasValue.key), change.writes.map { (it as RecordWrite.Edit).key }.toSet())
        val saved = hasValue.edit(change.writes.filterIsInstance<RecordWrite.Edit>().single { it.key == hasValue.key }.edits)
        val values = saved.data.getValue("ownFields").jsonObject
        assertEquals("South", values[field]?.jsonPrimitive?.content)
        assertEquals("7,5", values[other]?.jsonPrimitive?.content)
        assertEquals(19, saved.data["futureValue"]?.jsonPrimitive?.int)
    }

    @Test fun nullChoiceListAndLastNullValueReadAsAbsentAndNeverBecomeTheWordNull() {
        val f = def(JsonNull)
        val hasNoValue = specimen(plant, buildJsonObject {
            put(field.uppercase(), "previous"); put(field, JsonNull); put(other, "6")
        })
        val r = OwnFieldsPageLoader.rows(space, listOf(f), listOf(hasNoValue), TimeZone.UTC, true).single()
        assertEquals(0, r.uses); assertTrue(r.choices.isEmpty())
        val a = OwnFieldsPageActions(listOf(f), listOf(hasNoValue), ctx, CollectionRole.Editor, true)
        assertEquals(0,a.renameChoice(field,"previous","new").count)
        assertEquals(listOf(f.key), a.remove(field).map { (it as RecordWrite.Edit).key })
        assertEquals(listOf(f.key), a.addChoice(field,"new").map { (it as RecordWrite.Edit).key })
    }

    @Test fun commaAmountsAreNotSilentlyClearedWhenAnExistingNumberIsChanged() {
        val f = RawRecord.read(space, "ownFields", buildJsonObject { put("id",field); put("name","Weight"); put("kind","Number") }.toString())
        val p = specimen(plant,buildJsonObject { put(field,"5"); put(other,"leave alone") })
        val edits = OwnFieldWrites(listOf(f),listOf(p),ctx,CollectionRole.Editor,true)
        val changed = edits.setValue(field,listOf(plant),"7,5")
        val saved = p.edit((changed.writes.single() as RecordWrite.Edit).edits).data.getValue("ownFields").jsonObject
        assertEquals("7.5", saved[field]?.jsonPrimitive?.content)
        assertEquals("leave alone",saved[other]?.jsonPrimitive?.content)
        assertFailsWith<IllegalArgumentException> { edits.setValue(field,listOf(plant),"7,,5") }
        assertEquals("5",p.data.getValue("ownFields").jsonObject[field]?.jsonPrimitive?.content)
    }
}
