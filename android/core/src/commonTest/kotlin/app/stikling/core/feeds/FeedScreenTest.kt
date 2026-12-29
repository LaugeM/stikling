package app.stikling.core.feeds

import app.stikling.core.goldenVectors
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class FeedScreenTest {
    private val labels=FeedScreenLabels(listOf("Soap"),"Unknown","Unnamed")
    private fun row(json: String)=wireJson.parseToJsonElement(json).jsonObject
    private fun id(n: Int)="abcdef00-1234-4567-89ab-"+n.toString().padStart(12,'0')

    @Test
    fun pageCountsAndHistoryMatchTheReferenceEvenWhenThePlantIsNoLongerInTheCollection() {
        val cases=row(goldenVectors("feed-screen"))["cases"]!!.jsonArray
        assertEquals(1,cases.size)
        val c=cases.single().jsonObject;val expected=c["expected"]!!.jsonObject
        val input=c["input"]!!.jsonObject.mapValues { (_,v)->v.jsonArray.map { it.jsonObject } }
        val s=FeedScreenLoader.read(input,TimeZone.UTC,"en",CollectionRole.Helper,labels)
        assertFalse(s.canEdit);assertFalse(FeedScreenRules.productPageAllowed(CollectionRole.Helper))
        val f=s.feeds.single();val p=s.products.single();val r=s.recipes.single();val h=f.plants.single()
        assertFalse(h.inCollection)
        for((actual,k) in listOf(f.use.count to "feedPlants",p.use.count to "productPlants",r.use.count to "times",h.more to "more"))
            assertEquals(expected[k]!!.jsonPrimitive.int,actual)
        for((actual,k) in listOf(f.use.lastUsed to "feedLast",p.use.lastUsed to "productLast",r.use.lastUsed to "recipeLast"))
            assertEquals(expected[k]!!.jsonPrimitive.content,actual.toString())
        assertEquals(expected["dates"]!!.jsonArray.map { it.jsonPrimitive.content },h.dates.map { it.toString() })
        assertEquals(expected["plantId"]!!.jsonPrimitive.content,h.plant.recordId())
        assertEquals(expected["nutrientText"]!!.jsonPrimitive.content,FeedScreenRules.nutrientLabel(p.product))
        assertEquals(expected["measure"]!!.jsonPrimitive.content,FeedScreenRules.measure(f.doses.single(),JsonPrimitive(1)))
        assertEquals(expected["amount"]!!.jsonPrimitive.content,FeedScreenRules.takeoff(f.doses,JsonPrimitive(1),s.supplies).single().amount)
        assertEquals(expected["stockLevel"]!!.jsonPrimitive.content,p.level.name)
        assertEquals(expected["monthEnd"]!!.jsonPrimitive.content,FeedScreenRules.useBy(LocalDate(2028,1,31),1).toString())
        val order=buildJsonObject { put("products",JsonArray(listOf(row("""{"name":"Loose"}"""),f.doses.single()))) }
        assertEquals(expected["showsSilicaWarning"]!!.jsonPrimitive.boolean, FeedScreenRules.orderNote(order,listOf(p.product))==FeedOrderNote.SilicaFirst)

    }

    @Test
    fun nutrientBoxesFollowTheProductKindAndKeepTheOrderInWhichRowsWereEntered() {
        val u=FeedNutrients(emptyList(),emptyMap()).setNpk("Nitrogen"," 5,2 ").add("Iron")
        assertEquals(listOf("Iron"),FeedScreenRules.nutrientRows("Fertiliser",u.listed))
        assertEquals(listOf("Nitrogen","Iron"),FeedScreenRules.nutrientRows("Other",u.listed))
        val product=row("""{"name":"Ficta"}""")
        assertTrue(FeedScreenRules.errors(FeedCatalogue.Product,product,u).isEmpty())
        assertEquals(listOf("ProductNumberError:Nitrogen"),FeedScreenRules.errors(FeedCatalogue.Product,product,u.setNpk("Nitrogen","fail")))
        assertEquals(listOf("NutrientRange"),FeedScreenRules.errors(FeedCatalogue.Product,product,u.setNpk("Nitrogen","100.01")))
        assertEquals(listOf("Iron"),u.setNpk("Nitrogen"," ").listed)
    }

    @Test
    fun waterCanBeMeasuredWithoutEditorAccessButOnlyAnEditorCanSaveIt() {
        val dose=row("""{"amount":"0.251","unit":"Grams","per":500,"perUnit":"Millilitres","productId":"${id(4)}"}""")
        val supply=row("""{"id":"${id(2)}","productId":"${id(4)}","unit":"Kilograms"}""")
        assertEquals("0.5",FeedScreenRules.measure(dose,JsonPrimitive(1)))
        assertEquals("0.001",FeedScreenRules.takeoff(listOf(dose),JsonPrimitive(1),listOf(supply)).single().amount)
        assertFalse(FeedScreenRules.canSaveMix(CollectionRole.Helper,JsonPrimitive(1),false))
        assertFalse(FeedScreenRules.canSaveMix(CollectionRole.Editor,JsonPrimitive(0),false))
        assertTrue(FeedScreenRules.canSaveMix(CollectionRole.Editor,JsonPrimitive(1),false))
        assertEquals(LocalDate(2028,2,29),FeedScreenRules.useBy(LocalDate(2028,1,31),1))
        assertNull(FeedScreenRules.useBy(LocalDate(2028,1,31),121))
    }

    @Test
    fun draftChoicesSkipExistingRowsAndAnUnusedBlankIngredientIsDropped() {
        val form=row("""{"name":"Ficta","ingredients":[{"name":" SOAP "},{"name":" "}]}""")
        assertEquals(listOf("Custom"),FeedScreenRules.ingredientChoices(listOf("Soap","Custom"),form))
        assertTrue(FeedScreenRules.errors(FeedCatalogue.TreatmentRecipe,form).isEmpty())
        val bad=row("""{"ingredients":[{"name":" ","amount":-1,"per":0}],"daysBeforeEating":366}""")
        assertEquals(listOf("RecipeNeedsName","IngredientNeedsName","IngredientAmountBelowZero","IngredientPerAboveZero","DaysBeforeEatingRange"),
            FeedScreenRules.errors(FeedCatalogue.TreatmentRecipe,bad))
    }

    @Test
    fun aStoredNullInADoseMeansTheUsualValue() {
        fun form(dose: String)=FeedScreenRules.initial(FeedCatalogue.TreatmentRecipe,row("""{"name":"Ficta","ingredients":[$dose]}"""))
        val usual=form("""{"name":"Soap","amount":2}""")
        for(key in listOf("unit","perUnit","per")) assertEquals(usual,form("""{"name":"Soap","amount":2,"$key":null}"""),key)
    }

    @Test
    fun stockUsesTheLatestStatementButAnExhaustedCountOverridesIt() {
        fun entry(n:Int, kind:String, amount:String)=row("""{"id":"${id(n)}","kind":"$kind","at":"2026-03-01T00:00:00Z","createdAt":"2026-03-01T00:00:00Z","amount":$amount}""")
        val entries=listOf(entry(1,"Counted","9007199254740993"),entry(2,"Used","9007199254740992.99"))
        assertEquals(FeedSupplyLevel.Have,FeedScreenRules.stockLevel(entries,TimeZone.UTC))
        assertEquals(FeedSupplyLevel.Out,FeedScreenRules.stockLevel(entries+entry(3,"Used","0.01"),TimeZone.UTC))
        assertEquals(FeedSupplyLevel.Low,FeedScreenRules.stockLevel(listOf(entry(1,"RunningLow","0")),TimeZone.UTC))
    }

    @Test
    fun nutrientSummariesUseMissingNpkZerosAndNonNpkSymbolOrder() {
        val product=row("""{"nutrients":[{"nutrient":"Zinc","percent":0.123},{"nutrient":"Calcium","percent":2},{"nutrient":"Phosphorus","percent":3}]}""")
        assertEquals("NPK 0-3-0 · Ca 2 · Zn 0.12",FeedScreenRules.nutrientLabel(product))
        assertEquals(FeedRate("1","Drops",true,"500","Millilitres",false),
            FeedScreenRules.rate(row("""{"amount":1,"unit":"Drops","per":500,"perUnit":"Millilitres"}""")))
        assertNull(FeedScreenRules.rate(row("""{"amount":null}""")))
        assertFalse(FeedScreenRules.canSaveMix(CollectionRole.Editor,JsonPrimitive(-1),false))
    }

    @Test
    fun aHelperCanReadRecipesWithoutOpeningStockOrTheEditorOnlyProductPage() = kotlinx.coroutines.test.runTest {
        val store=app.stikling.core.today.TodayStore(row("""{"treatmentRecipes":[{"id":"${id(4)}","name":"Earlier","NAME":"Current"}]}"""))
        val loader=FeedScreenLoader(store,store.space,TimeZone.UTC)
        assertFailsWith<IllegalArgumentException>{ loader.products("da",CollectionRole.Helper,labels) }
        assertTrue(store.reads.isEmpty())
        val page=loader.recipes("da",CollectionRole.Helper,labels)
        assertFalse(page.canEdit)
        assertEquals(setOf("treatmentRecipes","pestTreatments","feedMixings"),store.reads)
        assertEquals(JsonPrimitive("Current"),FeedScreenRules.initial(FeedCatalogue.TreatmentRecipe,page.recipes.single().recipe)["name"])
    }
}
