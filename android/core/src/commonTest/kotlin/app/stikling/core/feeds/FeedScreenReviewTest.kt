package app.stikling.core.feeds

import app.stikling.core.goldenVectors
import app.stikling.core.measurements.text
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class FeedScreenReviewTest {
    private val cases=wireJson.parseToJsonElement(goldenVectors("feed-screen-review")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    private val labels=FeedScreenLabels(emptyList(),"Unknown","Unnamed")
    private val space=RecordSpace(RecordOwner.Collection,"feed-tests")
    private fun id(n: Int)="abcdef00-1234-4567-89ab-"+n.toString().padStart(12,'0')

    @Test
    fun aMixedRecipeReadsTheWaterUnitAsTheWebDoes() {
        for(c in cases.filter { it.text("name")!!.startsWith("measure ") }) {
            val ing=c.getValue("input").jsonObject.getValue("ingredient")
            val recipe=buildJsonObject { put("id",id(1)); put("ingredients",JsonArray(listOf(ing))) }
            val s=FeedScreenLoader.read(mapOf("treatmentRecipes" to listOf(recipe)),TimeZone.UTC,"en",CollectionRole.Helper,labels)
            val actual=s.recipes.single().recipe.screenRows("ingredients").single()
            val expected=c.getValue("expected").jsonObject
            assertEquals(expected["amount"]!!.jsonPrimitive.content,FeedScreenRules.measure(actual,JsonPrimitive(1)),ing.toString())
            assertEquals(expected.text("unit"),FeedScreenRules.rate(actual)!!.perUnit)
        }
    }

    @Test
    fun allThreeListsAndPlantsFedOnTheSameDayFollowTheWholeName() {
        for(c in cases.filter { it.text("name")!!.startsWith("sort ") }) {
            val input=c.getValue("input").jsonObject;val lang=input.text("language")!!
            val names=input.getValue("names").jsonArray.map { it.jsonPrimitive.content }
            val wanted=c.getValue("expected").jsonObject.getValue("ordered").jsonArray.map { it.jsonPrimitive.content }
            val cards=names.mapIndexed { i,n -> buildJsonObject {put("id",id(i+1));put("name",n);put("nickname",n)} }
            val logs=names.indices.map { i->buildJsonObject {put("id",id(i+40));put("feedId",id(1));put("plantId",id(i+1));put("occurredOn","2026-01-01")} }
            val rows=mapOf("feeds" to cards,"products" to cards,"treatmentRecipes" to cards,"plants" to cards,"careLogs" to logs)
            val s=FeedScreenLoader.read(rows,TimeZone.UTC,lang,CollectionRole.Editor,labels)
            for(actual in listOf(s.products.map {it.product.text("name")},s.feeds.map {it.feed.text("name")},
                s.recipes.map {it.recipe.text("name")},s.feeds.single {it.feed.recordId()==id(1)}.plants.map {it.displayName}))
                assertEquals(wanted,actual,c.text("name"))
        }
    }

    @Test
    fun aPurchaseWithoutAnAmountLeavesTheLevelToWhatWasSaidLast() {
        val stock=cases.filter { it.text("name")!!.startsWith("stock ") }
        assertEquals(2,stock.size)
        for(c in stock) {
            val rows=c.getValue("input").jsonObject.mapValues { (_,v)->v.jsonArray.map { it.jsonObject } }
            val s=FeedScreenLoader.read(rows,TimeZone.UTC,"en",CollectionRole.Editor,labels)
            assertEquals(c.getValue("expected").jsonObject.text("stockLevel"),s.products.single().level.name,c.text("name"))
        }
    }

    @Test
    fun renamingAProductKeepsItsUnrecognisedNutrientNumber() {
        val c=cases.single {it.text("name")=="rename"};val expected=c.getValue("expected").jsonObject
        val raw=c.getValue("input").jsonObject.getValue("original").jsonObject
        val prior=RawRecord.read(space,"products",raw.toString())
        val changes=JsonObject(raw+("name" to expected.getValue("name")))
        val nutrients=FeedScreenRules.productNutrients(raw)
        assertFalse("99" in FeedScreenRules.addableNutrients("Other", emptyList()))
        assertEquals(expected.getValue("errors").jsonPrimitive.int,FeedScreenRules.errors(FeedCatalogue.Product,changes,nutrients).size)
        val ctx=WriteContext(space,Instant.parse("2026-12-01T10:00:00Z"),TimeZone.UTC,null){id(50)}
        val writes=FeedScreenActions(ctx,CollectionRole.Editor)
        val edit=writes.saveProduct(changes,nutrients,prior) as RecordWrite.Edit
        val after=prior.edit(edit.edits).data
        assertEquals(expected.text("name"),after.text("name"))
        assertEquals(expected.getValue("id"),after.screenRows("nutrients").single()["nutrient"])
        assertEquals(expected.getValue("percent"),after.screenRows("nutrients").single()["percent"])
        assertFailsWith<IllegalArgumentException>{ writes.saveProduct(changes,nutrients,null) }
    }
}
