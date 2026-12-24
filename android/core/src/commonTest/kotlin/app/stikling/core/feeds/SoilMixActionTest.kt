package app.stikling.core.feeds

import app.stikling.core.measurements.text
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
}
