package app.stikling.core.fields

import app.stikling.core.respelled
import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

open class OwnFieldsPageTest {
    protected open fun spell(rows: JsonObject) = rows

    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val field = "abcdef00-1234-4567-89ab-000000000101"
    private val plant = "abcdef00-1234-4567-89ab-000000000201"
    private val ctx = WriteContext(space, Instant.parse("2026-03-01T10:00:00Z"), TimeZone.UTC, null) { field }
    private fun row(kind: String, data: JsonObject) = RawRecord.read(space, kind, data.toString())
    private fun rows(defs: List<RawRecord>, plants: List<RawRecord>) =
        OwnFieldsPageLoader.rows(space, defs, plants, TimeZone.UTC, true)

    @Test
    fun liveFieldsAndPlantCountsMatchBothCulturesInTheReference() {
        val cases = wireJson.parseToJsonElement(goldenVectors("own-fields-page")).jsonObject.getValue("cases").jsonArray
        assertEquals(2, cases.size)
        for (case in cases) {
            val input = case.jsonObject.getValue("input").jsonObject
            val da = input.getValue("culture").jsonPrimitive.content == "da-DK"
            fun read(k: String, kind: String) = input.getValue(k).jsonArray.map { row(kind, spell(it.jsonObject)) }
            val actual = OwnFieldsPageLoader.rows(space, read("fields","ownFields"), read("plants","plants"), TimeZone.UTC, da)
            val expected = case.jsonObject.getValue("expected").jsonArray
            // Compare the entire sequence, including ids: two display names may collate equally.
            val expectedOrder = expected.map {
                it.jsonObject.getValue("name").jsonPrimitive.content to it.jsonObject.getValue("id").jsonPrimitive.content
            }
            assertEquals(expectedOrder, actual.map { it.name to it.id }, "field order for ${input.getValue("culture")}")
            for ((entry, got) in expected.zip(actual)) {
                val e = entry.jsonObject
                fun s(key: String) = e.getValue(key).jsonPrimitive.content
                assertEquals(s("id"), got.id)
                assertEquals(s("name"), got.name)
                assertEquals(s("kind"), got.kind.name)
                assertEquals(s("holdsLink").toBoolean(), got.kind == FieldKind.Text && got.isLink)
                assertEquals(s("takesSeveral").toBoolean(), got.kind == FieldKind.Choice && got.severalPicks)
                assertEquals(e.getValue("choices").jsonArray.map { it.jsonPrimitive.content }, got.choices)
                assertEquals(s("uses").toInt(), got.uses)
                assertEquals(s("multiple").toInt(), got.multiple)
                assertEquals(s("notNumber").toInt(), got.notNumber)
                assertEquals(s("notDate").toInt(), got.notDate)
            }
        }
    }

    @Test
    fun aStoredSpellingWinsAndOnlyItsValueChanges() {
        val raw = row("ownFields",buildJsonObject {
            put("id",field); put("name","Shadow"); put("NAME","Known"); put("KIND","Choice")
            put("CHOICES",buildJsonArray { add("A"); add("B") }); put("future",3)
        })
        val p = row("plants",buildJsonObject {
            put("id",plant); put("OWNFIELDS",buildJsonObject { put(field.uppercase(),"A\nB") })
        })
        val start = rows(listOf(raw),listOf(p)).single()
        assertEquals("Known",start.name)
        assertEquals(FieldDescription.ChoiceList,start.description)
        assertTrue(start.confirmsTurningOffSeveral(false))
        val action = OwnFieldsPageActions(listOf(raw),listOf(p),ctx,CollectionRole.Editor,true)
        val edit = action.rename(field,"Renamed").single() as RecordWrite.Edit
        val changed = raw.edit(edit.edits).data
        assertEquals("Renamed", changed["NAME"]?.jsonPrimitive?.content)
        assertEquals(raw.data["name"],changed["name"])
        assertEquals(raw.data["future"],changed["future"])
    }

    @Test
    fun newFieldsOnlySaveTheOptionsThatAreVisibleForTheirKind() {
        val add = OwnFieldsPageActions(emptyList(),emptyList(),ctx,CollectionRole.Editor,false)
        fun saved(kind: FieldKind) = (add.add("Choice",kind," \u0085A\nB\nA",true,true).writes.single() as RecordWrite.New).record.data
        val choices = saved(FieldKind.Choice)
        assertEquals(listOf("A","B"),choices["choices"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(false,choices["isLink"]!!.jsonPrimitive.boolean)
        assertEquals(true,choices["severalPicks"]!!.jsonPrimitive.boolean)
        val number = saved(FieldKind.Number)
        assertEquals(0,number["choices"]!!.jsonArray.size)
        assertEquals(false,number["isLink"]!!.jsonPrimitive.boolean)
        assertEquals(false,number["severalPicks"]!!.jsonPrimitive.boolean)
        assertEquals(true,saved(FieldKind.Text)["isLink"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun theEditorSeesOnlyTheControlsThatApplyToThisChange() {
        val def = OwnFieldsPageRow(field,"Known",FieldKind.Text,emptyList(),true,false,2,1,1,2)
        assertEquals(FieldDescription.Link,def.description)
        assertEquals(listOf(FieldKind.Text,FieldKind.Number,FieldKind.Date,FieldKind.Choice),OwnFieldsPageRules.kinds)
        assertFalse(def.mayRename(" \u0085Known",false))
        assertTrue(def.mayRename("known",false))
        assertFalse(def.mayRename("new",true))
        assertEquals(1,def.notFitting(FieldKind.Number))
        assertEquals(2,def.notFitting(FieldKind.Date))
        assertTrue(def.explainsNewChoices(FieldKind.Choice))
        assertFalse(def.copy(choices = listOf("A")).explainsNewChoices(FieldKind.Choice))
        assertFalse(def.confirmsTurningOffSeveral(true))
        assertFalse(def.copy(multiple = 0).confirmsTurningOffSeveral(false))
        assertFalse(OwnFieldsPageRules.submitsOnEnter("Enter","\u0085",false))
        assertFalse(OwnFieldsPageRules.submitsOnEnter("Tab","Name",false))
        assertTrue(OwnFieldsPageRules.submitsOnEnter("Enter","Name",false))
        for (role in listOf(CollectionRole.Helper,CollectionRole.Viewer)) {
            assertFalse(OwnFieldsPageRules.mayOpen(role))
            assertFailsWith<IllegalArgumentException> { OwnFieldsPageActions(emptyList(),emptyList(),ctx,role,false) }
        }
    }

    @Test
    fun aMalformedRelevantValueCannotSilentlyRemoveAWarning() {
        val f = row("ownFields",buildJsonObject { put("id",field); put("name","Signs") })
        val bad = row("plants",buildJsonObject { put("id",plant); put("ownFields",buildJsonObject { put(field,true) }) })
        assertFailsWith<IllegalArgumentException> { rows(listOf(f),listOf(bad)) }
        val removed = row("plants",JsonObject(bad.data + ("DELETEDAT" to JsonPrimitive("2026-01-01T00:00:00Z"))))
        assertEquals(0,rows(listOf(f),listOf(removed)).single().uses)
    }
}

/** The same vectors with every field name spelled another way, so a read by an exact name shows. */
class RespelledOwnFieldsPageTest : OwnFieldsPageTest() {
    override fun spell(rows: JsonObject) = rows.respelled() as JsonObject
}
