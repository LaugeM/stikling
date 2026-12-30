package app.stikling.core.feeds

import app.stikling.core.goldenVectors
import app.stikling.core.model.displayNameOrder
import app.stikling.core.storage.webField
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class SoilMixPageTest {
    private val space = RecordSpace(RecordOwner.Collection,"soil-page")
    private fun JsonElement.strings() = jsonArray.map { it.jsonPrimitive.contentOrNull }
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun obj(s: String) = wireJson.parseToJsonElement(s).jsonObject

    @Test
    fun theDisplayedChoicesAndVolumesMatchTheReferencePageInBothLanguages() {
        val cases = obj(goldenVectors("soil-mix-page")).getValue("cases").jsonArray
        assertEquals(12,cases.size)
        for (c in cases) {
            val input = c.jsonObject.getValue("input").jsonObject
            val expected = c.jsonObject.getValue("expected").jsonObject
            val kinds = mapOf("mixes" to "soilMixes","plants" to "plants","propagations" to "propagations","supplies" to "supplies",
                "batches" to "soilBatches","mixings" to "batchMixings")
            val rows = kinds.entries.associate { (source,kind) -> kind to input.getValue(source).jsonArray.map { RawRecord.read(space,kind,it.toString()) } }
            val page = SoilMixPageLoader.read(rows,CollectionRole.Editor,input.s("language"),TimeZone.UTC,
                input.getValue("common").strings().filterNotNull())
            val m = page.mixes.single { it.record.key.id == input.s("mixId") }
            val v = input.s("volume")
            assertEquals(expected.getValue("order").strings(),page.mixes.map { it.record.key.id }, c.jsonObject.s("name"))
            assertEquals(expected.s("count").toInt(),m.plantCount)
            assertEquals(expected.getValue("plants").strings(),m.plants.map { it.id })
            assertEquals(expected.s("cuttings").toInt(),m.cuttings)
            assertEquals(expected.getValue("suggestions").strings(),page.suggestions)
            assertEquals(expected.s("recipe"),m.mix.recipe(input.s("language")))
            assertEquals(expected.s("total"),m.mix.total)
            assertEquals(expected.s("percentAddsUp").toBooleanStrict(),m.mix.percentAddsUp)
            assertEquals(expected.s("canMeasureOut").toBooleanStrict(),m.mix.canMeasure)
            assertEquals(expected["shares"]?.takeUnless { it == JsonNull }?.strings(),m.mix.shares(v))
            assertEquals(expected.s("volumeText"),SoilMixPageRules.volumeLabel(v,input.s("language")))
            assertEquals(expected.getValue("links").strings(),page.links(m.mix))
            assertEquals(expected.s("suggested"),page.suggested("bark"))
            val stock = page.stockCheck(m.mix,v)
            assertEquals(expected.getValue("takeoff").strings(),stock.map { it.amount })
            assertEquals(expected.getValue("takeoffNames").strings(),stock.map { it.supply.name })
            assertEquals(expected.s("batchTotal"),m.batches.single().litres)
        }
    }

    @Test
    fun useCountsRefuseUnreadableFieldsButAcceptMissingAndFutureValues() {
        val cases = obj(goldenVectors("soil-mix-page-wire")).getValue("cases").jsonArray
        assertEquals(18,cases.size)
        for (c in cases) {
            val input = c.jsonObject.getValue("input").jsonObject
            val expected = c.jsonObject.getValue("expected").jsonObject
            val rows = mapOf("mixes" to "soilMixes", "plants" to "plants", "propagations" to "propagations")
                .entries.associate { (source,kind) -> kind to input.getValue(source).jsonArray.map { RawRecord.read(space,kind,it.toString()) } }
            val label = c.jsonObject.s("name")
            fun load() = SoilMixPageLoader.read(rows,CollectionRole.Editor,"en-US",TimeZone.UTC,emptyList()).mixes.single()
            if (expected.s("refused").toBooleanStrict()) {
                assertFailsWith<IllegalArgumentException>(label) { load() }
            } else {
                val mix = load()
                assertEquals(expected.s("count").toInt(),mix.plantCount,label)
                assertEquals(expected.getValue("plants").strings(),mix.plants.map { it.id },label)
                assertEquals(expected.s("cuttings").toInt(),mix.cuttings,label)
            }
        }
    }

    @Test
    fun incompleteOrUnrepresentableVolumeDisablesSavingWithoutAnException() {
        val today = LocalDate(2026,12,23)
        for (text in listOf(null,"","-",".","1e","1e100","79228162514264337593543950336")) {
            assertNull(SoilMixPageRules.litres(text,false), text)
            assertNull(SoilMixPageRules.litres(text,true), text)
            assertFalse(SoilMixPageRules.canSaveBatch(false,text,today,today), text)
        }
        assertEquals("0.125",SoilMixPageRules.litres(".125",false))
        assertEquals("0.000125",SoilMixPageRules.litres(".125",true))
        assertTrue(SoilMixPageRules.canSaveBatch(false,".125",today,today))
        assertFailsWith<IllegalArgumentException> { SoilMixPageRules.volumeLabel("1e100","en") }
    }

    @Test
    fun stockCheckUsesANameForDisplayButKeepsTheOriginalChoice() {
        val named = SoilSupply("named"," Bark ",null,null)
        val unnamed = SoilSupply("unnamed",null,null,null)
        val draft = SoilMixDraft(obj("""{"name":"Bark","ingredients":[
            {"name":"Bark","supplyId":"abcdef00-1234-4567-89ab-000000000001"},
            {"name":"Sand","supplyId":"abcdef00-1234-4567-89ab-000000000002"}]}"""))
        val page = SoilMixPage(emptyList(),emptyList(),listOf(
            named.copy(id="abcdef00-1234-4567-89ab-000000000001"),
            unnamed.copy(id="abcdef00-1234-4567-89ab-000000000002")),displayNameOrder(false))
        assertEquals(listOf(" Bark "),page.supplies.map { it.name })
        val check = page.stockCheck(draft,"1")
        assertEquals(listOf("Bark",""),check.map { it.supply.name })
        assertEquals(listOf(false,true),check.map { it.showWhat })
    }

    @Test
    fun blankRowsAreDroppedBeforeSavingButTheirAmountsCountInTheLivePercentHint() {
        val m = SoilMixDraft(obj("""{"unit":" 2 ","ingredients":[{"name":"Bark","amount":"90.00"},{"name":" ","amount":10}]}"""))
        assertTrue(m.percentAddsUp)
        assertEquals(listOf(SoilFormProblem.NeedsName),SoilMixPageRules.problems(m))
        assertEquals(listOf("2"),m.shares("2"))
        val bad = SoilMixDraft(obj("""{"Name":" ","Unit":"Parts","Ingredients":[{"name":" ","amount":-1}]}"""))
        assertEquals(listOf(SoilFormProblem.NeedsName,SoilFormProblem.NeedsIngredient),SoilMixPageRules.problems(bad))
        assertTrue(SoilFormProblem.NegativeAmount in SoilMixPageRules.problems(bad,false))
    }

    @Test
    fun movementKeepsTheWholeIngredientAndStopsAtTheEnds() {
        val before = obj("""{"Ingredients":[{"Name":"Bark","future":12},{"name":"Sand"}]}""")
        assertSame(before,SoilMixPageRules.move(before,0,-1))
        val moved = SoilMixPageRules.move(before,1,-1)
        assertEquals("12",moved.webField("ingredients")!!.jsonArray.last().jsonObject.s("future"))
        assertEquals("Sand",SoilMixDraft(moved).ingredients.first().name)
        val edited = SoilMixPageRules.add(SoilMixPageRules.remove(moved,0),null)
        assertEquals(listOf("Bark",""),SoilMixDraft(edited).ingredients.map { it.name })
        assertEquals("fallback",SoilMixPageRules.ingredientName(" \u0085 ","fallback"))
    }

    @Test
    fun aBatchRequiresAPositiveAmountAndADayThatIsNotInTheFuture() {
        val today = LocalDate(2026,12,23)
        assertFalse(SoilMixPageRules.canSaveBatch(false,"0",today,today))
        assertFalse(SoilMixPageRules.canSaveBatch(false,"1",LocalDate(2026,12,24),today))
        assertFalse(SoilMixPageRules.canSaveBatch(true,"1",today,today))
        assertTrue(SoilMixPageRules.canSaveBatch(false,"0.01",today,today))
        assertEquals("0.001",SoilMixPageRules.litres("1",true))
        assertEquals("Bark (dec. 2026)",SoilMixPageRules.copyName(" Bark ", "dec. 2026"))
        assertEquals(SoilWarning.PlantsAndCuttings,SoilMixPageRules.warning(0,1))
        assertEquals(SoilWarning.Plants,SoilMixPageRules.warning(1,0))
    }

    @Test
    fun theLoaderReadsEachCollectionKindOnceAndReadsNothingForAHelper() = kotlinx.coroutines.test.runTest {
        val store = app.stikling.core.today.TodayStore(obj("{}"))
        assertFailsWith<IllegalArgumentException> {
            SoilMixPageLoader.load(store,store.space,CollectionRole.Helper,"da",TimeZone.UTC,emptyList())
        }
        assertTrue(store.reads.isEmpty())
        val page = SoilMixPageLoader.load(store,store.space,CollectionRole.Editor,"da",TimeZone.UTC,listOf("Bark"))
        assertTrue(page.mixes.isEmpty())
        assertEquals(listOf("Bark"),page.suggestions)
        assertEquals(setOf("soilMixes","plants","propagations","soilBatches","batchMixings","supplies"),store.reads)
    }

    @Test
    fun aHelperOrViewerCannotOpenTheEditor() {
        for (role in listOf(CollectionRole.Helper,CollectionRole.Viewer)) assertFailsWith<IllegalArgumentException> {
            SoilMixPageLoader.read(emptyMap(),role,"da",TimeZone.UTC,emptyList())
        }
    }
}
