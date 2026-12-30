package app.stikling.core.feeds

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class FeedCatalogueRecoveryTest {
    private val id = "a1234567-0000-4000-abcd-00000000a12d"
    private val space = RecordSpace(RecordOwner.Collection, "invented")
    private val now = Instant.parse("2026-12-01T10:00:00Z")
    private val ctx = WriteContext(space, now, TimeZone.UTC, createdBy = null, newId = { id })
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun stored() = RawRecord.read(space, "products", """{"id":"$id","name":"Synthetic","nutrients":[{"nutrient":42,"Percent":"1.2345","futureNote":"keep"},{"nutrient":"Iron","percent":0.56,"futureNote":"also keep"}]}""")
    private val labels = FeedScreenLabels(emptyList(), "Unknown", "Unnamed")

    @Test fun changingOnlyTheNoteNeverReformatsNutrientsOrRemovesFutureFields() {
        val prior = stored()
        val action = FeedScreenActions(ctx, CollectionRole.Editor)
        val edit = action.saveProduct(obj("""{"notes":"new note"}"""), FeedScreenRules.productNutrients(prior.data), prior) as RecordWrite.Edit
        val after = prior.edit(edit.edits)
        assertEquals(prior.data["nutrients"], after.data["nutrients"])
        assertEquals(JsonPrimitive("new note"), after.data["notes"])
    }

    @Test fun changingOnePercentLeavesOtherRawRowsAndExtensionsUntouched() {
        val prior = stored()
        val before = FeedScreenRules.productNutrients(prior.data)
        val changed = before.copy(text = before.text + ("Iron" to "0,75"))
        val action = FeedScreenActions(ctx, CollectionRole.Editor)
        val edit = action.saveProduct(obj("{}"), changed, prior) as RecordWrite.Edit
        val rows = prior.edit(edit.edits).data.getValue("nutrients").jsonArray
        assertEquals(prior.data.getValue("nutrients").jsonArray[0], rows[0])
        assertEquals(obj("""{"nutrient":"Iron","percent":0.75,"futureNote":"also keep"}"""), rows[1])
    }

    @Test fun aNutrientOpensWithEveryDecimalAndTypingItAgainWithACommaKeepsIt() {
        val prior = stored()
        val before = FeedScreenRules.productNutrients(prior.data)
        assertEquals("1.2345", before.text.values.first())
        val typed = before.copy(text = before.text.mapValues { it.value.replace('.', ',') })
        val action = FeedScreenActions(ctx, CollectionRole.Editor)
        val edit = action.saveProduct(obj("{}"), typed, prior) as RecordWrite.Edit
        assertEquals(prior.data["nutrients"], prior.edit(edit.edits).data["nutrients"])
    }

    @Test fun aProductWithAnUnreadableDoseNeverReachesTheView() {
        val bad = obj("""{"id":"$id","name":"Synthetic","per":null}""")
        assertFailsWith<IllegalArgumentException> {
            FeedScreenLoader.read(mapOf("products" to listOf(bad)),TimeZone.UTC,"en",CollectionRole.Editor,labels)
        }
    }

    @Test fun legacyNullListsAndNullEntriesLeaveTheOtherCatalogueRowsReadable() {
        val p1 = obj("""{"id":"$id","name":"First"}""")
        val p2 = obj("""{"id":"b1234567-0000-4000-abcd-00000000a12d","name":"Second"}""")
        val mixed = """[{"productId":"$id","name":"First","amount":2},null,{"productId":"${p2.recordId()}","name":"Second","amount":3}]"""
        val nilFeed = obj("""{"id":"$id","name":"Empty","products":null}""")
        val doseFeed = obj("""{"id":"${p2.recordId()}","name":"Two doses","products":$mixed}""")
        val nilLog = obj("""{"id":"$id","occurredOn":"2026-09-19","products":null}""")
        val doseLog = obj("""{"id":"${p2.recordId()}","occurredOn":"2026-09-19","plantId":"$id","products":$mixed}""")
        val nilRecipe = obj("""{"id":"$id","name":"Empty recipe","ingredients":null}""")
        val recipe = obj("""{"id":"${p2.recordId()}","name":"Two ingredients","ingredients":[{"name":"Soap","amount":1},null,{"name":"Neem","amount":3}]}""")
        val input = mapOf("products" to listOf(p1,p2),"feeds" to listOf(nilFeed,doseFeed),
            "careLogs" to listOf(nilLog,doseLog),"treatmentRecipes" to listOf(nilRecipe,recipe))
        val before = input.toString()
        val out=FeedScreenLoader.read(input,TimeZone.UTC,"en",CollectionRole.Editor,labels)
        assertTrue(out.feeds.first { it.feed == nilFeed }.doses.isEmpty())
        assertEquals(2,out.feeds.first { it.feed == doseFeed }.doses.size)
        assertEquals(listOf(1,1),out.products.map { it.use.count })
        assertEquals(setOf("Soap","Neem"),out.ingredients.toSet())
        assertEquals(0,FeedScreenRules.initial(FeedCatalogue.TreatmentRecipe,nilRecipe).screenRows("ingredients").size)
        assertEquals(2,FeedScreenRules.initial(FeedCatalogue.TreatmentRecipe,recipe).screenRows("ingredients").size)
        assertEquals(2,FeedScreenRules.initial(FeedCatalogue.Feed,doseFeed).screenRows("products").size)
        assertEquals(before,input.toString(),"Reads must not rewrite the stored lists")
    }

    @Test fun wrongNonNullListTypeAndWrongElementStillFailLoudly() {
        for (invalid in listOf("7","\"data\"","[null,3]")) {
            val row=obj("""{"id":"$id","name":"Invalid list","products":$invalid}""")
            assertFailsWith<IllegalArgumentException>{FeedScreenLoader.read(mapOf("careLogs" to listOf(row)),TimeZone.UTC,"en",CollectionRole.Editor,labels)}
            assertFailsWith<IllegalArgumentException>{FeedScreenRules.initial(FeedCatalogue.Feed,row)}
            val recipe=obj("""{"id":"$id","name":"Invalid list","ingredients":$invalid}""")
            assertFailsWith<IllegalArgumentException>{FeedScreenLoader.read(mapOf("treatmentRecipes" to listOf(recipe)),TimeZone.UTC,"en",CollectionRole.Editor,labels)}
        }
    }

    @Test fun changingOnePercentInAnOldListWithNullRowsKeepsTheOtherRawRows() {
        val prior=RawRecord.read(space,"products",
            """{"id":"$id","name":"Synthetic","nutrients":[{"nutrient":42,"Percent":"1.2345","futureNote":"keep"},null,{"nutrient":"Iron","percent":0.56,"futureNote":"also keep"}]}""")
        val action=FeedScreenActions(ctx,CollectionRole.Editor)
        val before=FeedScreenRules.productNutrients(prior.data)
        val changed=before.copy(text=before.text+("Iron" to "0,75"))
        val write=action.saveProduct(obj("{}"),changed,prior) as RecordWrite.Edit
        val after=prior.edit(write.edits).data.screenRows("nutrients")
        assertEquals(2,after.size)
        assertEquals(prior.data.screenRows("nutrients").first(),after.first())
        assertEquals(JsonPrimitive("also keep"),after.last()["futureNote"])
        assertEquals(JsonPrimitive(0.75),after.last()["percent"])
    }

    @Test fun anUnreadableRecipeDoseStopsTheLoadButATombstoneIsNotRendered() {
        for (bad in listOf("""{"name":"A","amount":{}}""","""{"name":"A","amount":2,"perUnit":"no such unit"}""")) {
            val row = obj("""{"id":"$id","name":"Broken","ingredients":[$bad]}""")
            fun show(recipe: JsonObject) = FeedScreenLoader.read(mapOf("treatmentRecipes" to listOf(recipe)),
                TimeZone.UTC,"da",CollectionRole.Viewer,labels).recipes
            assertFailsWith<IllegalArgumentException>(bad) { show(row) }
            assertTrue(show(JsonObject(row + ("deletedAt" to JsonPrimitive("2026-12-01T10:00:00Z")))).isEmpty())
        }
    }

    @Test fun nullIngredientNameAndNoAmountAreTheSameEmptyRowAsAnOmittedName() {
        val fields = obj("""{"name":"Synthetic","ingredients":[{"name":null},null,{"name":"First","amount":2},{"name":"Second","newField":7}]}""")
        val write = FeedScreenActions(ctx,CollectionRole.Editor).saveRecipe(fields,null) as RecordWrite.New
        val rows = write.record.data.screenRows("ingredients")
        assertEquals(listOf("First","Second"),rows.map { it["name"]!!.jsonPrimitive.content })
        assertEquals(JsonPrimitive(7),rows.last()["newField"])
        val invalid = obj("""{"name":"Synthetic","ingredients":[{"name":null,"amount":2}]}""")
        assertTrue("IngredientNeedsName" in FeedScreenRules.errors(FeedCatalogue.TreatmentRecipe,invalid), "A real dose still needs a name")
    }
}
