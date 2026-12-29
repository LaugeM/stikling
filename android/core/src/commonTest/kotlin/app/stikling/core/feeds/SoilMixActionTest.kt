package app.stikling.core.feeds

import app.stikling.core.measurements.text
import app.stikling.core.edits.EditAnswers
import app.stikling.core.storage.webField
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class SoilMixActionTest {
    private val id = "abcdef00-1234-4567-89ab-000000000001"
    private val other = "abcdef00-1234-4567-89ab-000000000002"
    private val space = RecordSpace(RecordOwner.Collection,"soil-actions")
    private val day = LocalDate(2026,12,23)
    private val ctx = WriteContext(space,Instant.parse("2026-12-23T12:00:00Z"),TimeZone.UTC,null) { other }
    private val actions = SoilMixPageActions(ctx,CollectionRole.Editor)
    private fun mix(extra: String = "") = RawRecord.read(space,"soilMixes",
        """{"id":"$id","Name":"  Bark  ","Unit":"None","Ingredients":[{"name":" Bark ","Amount":"2.00","suPplyId":null,"later":true}],"future":"keep"$extra}""")

    @Test
    fun linkingChangesOnlyTheChosenLinksAndKeepsTheRawIngredientShape() {
        val before = mix()
        val after = before.edit(actions.saveLinks(before,listOf(other)).edits).data
        assertEquals("keep",after.text("future"))
        assertTrue("Ingredients" in after)
        val ingredient = after.webField("ingredients")!!.jsonArray.single().jsonObject
        assertEquals("2.00",ingredient.getValue("Amount").jsonPrimitive.content)
        assertTrue(ingredient.getValue("later").jsonPrimitive.boolean)
        assertEquals(other,ingredient.getValue("suPplyId").jsonPrimitive.content)
        assertEquals(" Bark ",ingredient.text("name"))
    }
    @Test
    fun retirementDoesNotApplyTheTidyingOfTheEditorAndACopyIsLiveWithANewId() {
        val before = mix()
        val retired = before.edit(actions.toggleRetired(before,day).edits)
        assertEquals("2026-12-23",retired.data.text("retiredOn"))
        assertEquals(before.data.webField("ingredients"),retired.data.webField("ingredients"))
        val live = retired.edit(actions.toggleRetired(retired,day).edits)
        assertNull(live.data.text("retiredOn"))
        val copy = assertIs<RecordWrite.New>(actions.saveAsNew(retired.data,"dec. 2026")).record
        assertEquals(other,copy.key.id)
        assertEquals("Bark (dec. 2026)",copy.data.text("name"))
        assertNull(copy.data.text("retiredOn"))
        assertEquals("keep",copy.data.text("future"))
        val only = copy.data.webField("ingredients")!!.jsonArray.single().jsonObject
        assertEquals("Bark",only.text("name"))
        assertEquals(JsonNull,only.webField("amount"))
        assertTrue(only.getValue("later").jsonPrimitive.boolean)
    }
    @Test
    fun blankStockLinesDoNotDeductAnythingAndReadOnlyRolesCannotMakeActions() {
        assertTrue(actions.confirmStock(id,day,listOf(other to null,other to "0"), emptyList()).isEmpty())
        assertFailsWith<IllegalArgumentException> { SoilMixPageActions(ctx,CollectionRole.Helper) }
        assertFailsWith<IllegalArgumentException> { SoilMixPageActions(ctx,CollectionRole.Viewer) }
    }

    @Test
    fun legacyNullIngredientRowDoesNotShiftStockLinksOrChangeUntouchedValues() {
        val third = "abcdef00-1234-4567-89ab-000000000003"
        val before = RawRecord.read(space,"soilMixes",
            """{"id":"$id","Name":"Synthetic","Unit":"Parts","Ingredients":[{"name":" Bark ","Amount":"2.00","suPplyId":null,"later":true},null,{"Name":"Perlite","amount":3.125,"supplyId":null,"later":{"x":7}}],"future":"keep","notes":"Opened"}""")
        val two = SoilMixDraft(before.data)
        assertEquals(listOf(" Bark ","Perlite"),two.ingredients.map { it.name })
        val raw = before.data.webField("ingredients")!!.jsonArray
        val expected = JsonArray(listOf(JsonObject(raw[0].jsonObject+("suPplyId" to JsonPrimitive(other))),
            JsonObject(raw[2].jsonObject+("supplyId" to JsonPrimitive(third)))))
        val direct = before.editToSave(actions.saveLinks(before,listOf(other,third)).edits).data
        assertEquals(expected,direct.webField("ingredients")!!.jsonArray)
        assertEquals("keep",direct.text("future"))
        // The actual app also runs the write through the conflict-aware edit adaptor. A remote
        // note may be accepted, but no other ingredient fields may be replaced by display values.
        val latest = RawRecord.read(space,"soilMixes",JsonObject(before.data+
            ("notes" to JsonPrimitive("Newer note"))).toString())
        val writes = CatalogueFormEdits.save(FeedCatalogue.SoilMix,before,latest,EditAnswers(),ctx,
            CollectionRole.Editor,tidy=false) { opened -> actions.saveLinks(opened,listOf(other,third)) }
        val result = latest.editToSave(assertIs<RecordWrite.Edit>(writes.single()).edits).data
        assertEquals(expected,result.webField("ingredients")!!.jsonArray)
        assertEquals("Newer note",result.text("notes"))
        assertEquals("keep",result.text("future"))
        assertEquals(listOf(other,third),SoilMixDraft(result).ingredients.map { it.supplyId })
        assertEquals(two.ingredients.map { it.amount },SoilMixDraft(result).ingredients.map { it.amount })
        assertEquals(JsonNull,raw[1],"Reading and projecting an old record must not rewrite it")
    }

    @Test
    fun linkingDoesNotTreatAnInvalidNonNullIngredientAsMissing() {
        for (invalid in listOf("7","[null,7]","\"data\"")) {
            val row=RawRecord.read(space,"soilMixes",
                """{"id":"$id","name":"Synthetic","unit":"Parts","ingredients":$invalid}""")
            assertFailsWith<IllegalArgumentException>{actions.saveLinks(row,listOf(other))}
        }
    }
}
