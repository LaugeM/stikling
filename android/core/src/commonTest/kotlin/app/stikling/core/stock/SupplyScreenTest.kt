package app.stikling.core.stock

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import kotlinx.coroutines.test.runTest
import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class SupplyScreenTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private val zone = TimeZone.UTC
    private val day = LocalDate(2026,12,21)
    private fun JsonObject.s(k: String) = get(k)?.jsonPrimitive?.contentOrNull
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')

    @Test fun shelfAndShoppingMatchCore() {
        val cases = wireJson.parseToJsonElement(goldenVectors("stock-screen")).jsonObject.getValue("cases").jsonArray
        assertEquals(12,cases.size)
        for (c in cases.map { it.jsonObject }) {
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            fun rows(key: String, kind: String = key) = input.getValue(key).jsonArray.map { RawRecord.read(space,kind,it.toString()) }
            val shelf = ShelfReader.build(rows("supplies"),rows("entries","supplyEntries"),rows("items","shoppingItems"),
                rows("products"),emptyList(),input.getValue("gone").jsonArray.map { it.jsonPrimitive.content }.toSet(),day,zone,"en") { error("no pot") }
            val ref = expected.getValue("rows").jsonArray
            assertEquals(ref.size,shelf.supplies.size)
            for ((a,b) in ref.map { it.jsonObject }.zip(shelf.supplies)) {
                assertEquals(a.s("name"),b.name)
                assertEquals(a.s("level"),b.level.name)
                assertEquals(storedDecimal(a["amount"]),b.amount)
                assertEquals(a.s("countedOn"),b.countedOn?.toString())
            }
            assertEquals(expected.getValue("toBuy").jsonArray.map { it.jsonPrimitive.content },shelf.toBuy.map { it.name })
            assertEquals(expected.getValue("boughtToday").jsonArray.map { it.jsonPrimitive.content },shelf.boughtToday.map { it.name })
            val due = dueStock(shelf,emptyList(),emptyList(),emptyList(),day,"en")
            assertEquals(expected.getValue("due").jsonArray.map { it.jsonObject.let { o -> Triple(o.s("name"),o.s("day"),o.s("isPast")) } },
                due.map { Triple(it.name,it.day.toString(),it.isPast.toString()) })
        }
    }

    @Test fun aLooseItemNeverTicksTheSupplyWithTheSameId() {
        val supply = RawRecord.read(space, "supplies", """{"id":"${id(1)}","name":"Bark"}""")
        val low = RawRecord.read(space, "supplyEntries", """{"id":"${id(2)}","supplyId":"${id(1)}","kind":"RunningLow"}""")
        val item = RawRecord.read(space, "shoppingItems", """{"id":"${id(1)}","text":"Labels"}""")
        val ctx = WriteContext(space, Instant.parse("2026-12-21T11:00:00Z"), zone, null) { id(9) }
        val actions = SupplyScreenActions(StockWrites(ctx, CollectionRole.Editor), ctx)
        for (language in listOf("en", "da")) {
            fun shelf(items: List<RawRecord>) = ShelfReader.build(listOf(supply), listOf(low), items,
                emptyList(), emptyList(), emptySet(), day, zone, language) { error("No pots") }
            val list = shelf(listOf(item))
            val chosen = list.toBuy.single { it.item != null }
            val target = assertNotNull(list.pending(chosen))
            assertEquals(item.key, target.item?.key)
            assertEquals(item.key, (actions.tick(target) as RecordWrite.Edit).key)
            assertNull(shelf(emptyList()).pending(chosen), "A stale tap must leave the supply alone")
        }
    }

    @Test fun formSwitchesOnlyWhatThePageSwitches() {
        val f = SupplyScreenRules.newForm
        assertEquals(StockUnit.Litres,f.unit)
        val water = SupplyScreenRules.pickKind(f,StockKind.Water)
        assertTrue(SupplyScreenRules.offersProducts(water,false)); assertFalse(SupplyScreenRules.offersProducts(water,true))
        val product = RawRecord.read(space,"products", """{"id":"${id(4)}","name":"Rain"}""")
        val linked = SupplyScreenRules.pickProduct(water,product,false)
        assertSame(linked,SupplyScreenRules.pickKind(linked,StockKind.Water))
        assertEquals(SupplyForm(null,StockKind.Pests,StockUnit.Pieces),SupplyScreenRules.pickKind(linked,StockKind.Pests))
        assertNull(SupplyScreenRules.toggleUnit(f,StockUnit.Litres).unit)
        assertEquals(listOf(SupplyError.NeedsName,SupplyError.KeepsMonthsRange,SupplyError.OpenedInFuture),
            SupplyScreenRules.errors(f.copy(name="  ",keepsMonths=121,openedOn=LocalDate(2026,12,22)),day))
        assertTrue(SupplyScreenRules.errors(linked.copy(keepsMonths=120,openedOn=day),day).isEmpty())
    }

    @Test fun writingStartsWithTheSupplyAndOptionalLevel() {
        var n = 100
        val ctx = WriteContext(space,Instant.parse("2026-12-21T11:00:00Z"),zone,null) { id(n++) }
        val rules = SupplyScreenActions(StockWrites(ctx,CollectionRole.Editor),ctx)
        val rows = rules.save(SupplyScreenRules.newForm.copy(name=" Mix "),null,null,false,ShelfLevel.Low)
        assertEquals(2,rows.size)
        val s = (rows.first() as RecordWrite.New).record; val e = (rows.last() as RecordWrite.New).record
        assertEquals("Mix",s.data.s("name")); assertEquals(s.key.id,e.data.s("supplyId")); assertEquals("RunningLow",e.data.s("kind"))
        assertFailsWith<IllegalArgumentException> { StockWrites(ctx,CollectionRole.Helper) }
        assertFalse(SupplyScreenRules.canAdd(true,false," "))
        assertFalse(SupplyScreenRules.canAdd(false,false,"Bag"))
        assertTrue(SupplyScreenRules.canCount(JsonPrimitive(0)))
        assertFalse(SupplyScreenRules.raisePot(true,true,JsonPrimitive(0)))
        assertTrue(SupplyScreenRules.raisePot(true,true,JsonPrimitive(1)))
    }
    @Test fun onlyWhatWasChangedOnTheFormGoesOnTopOfWhatIsStored() {
        val opened = SupplyForm("LECA",StockKind.Mixing,StockUnit.Litres,notes="Old")
        val now = opened.copy(name="LECA 8-16 mm",notes="From another device",keepsMonths=6)
        assertEquals(now.copy(unit=StockUnit.Packs),opened.copy(unit=StockUnit.Packs).onto(opened,now,EditAnswers(),day))
        assertEquals(now,opened.onto(opened,now,EditAnswers(),day))
    }

    @Test fun aNoteThatWasChangedOnBothSidesIsAskedAbout() {
        val opened = SupplyForm("LECA",StockKind.Mixing,StockUnit.Litres,notes="Old")
        val now = opened.copy(notes="From another device",keepsMonths=6)
        val typed = opened.copy(notes=null)
        val asked = assertFailsWith<AskFirst> { typed.onto(opened,now,EditAnswers(),day) }.question as EditQuestion.Newer
        val conflict = asked.conflicts.single()
        assertEquals("notes",conflict.unit.name)
        assertEquals(now.copy(notes=null),typed.onto(opened,now,EditAnswers().pick(conflict,EditChoice.Mine),day))
        assertEquals(now,typed.onto(opened,now,EditAnswers().pick(conflict,EditChoice.Newer),day))
    }

    @Test fun aPurchaseThatWasTakenBackStaysSo() {
        val opened = BoughtStart(StockUnit.Litres,day,"2.5",null,null,false)
        val now = opened.copy(day=day,isBought=false)
        val typed = PurchaseDetails(day,stockNumber("2.5"),stockNumber("12"),null)
        assertEquals(PurchaseDetails(null,stockNumber("2.5"),stockNumber("12"),null),typed.onto(opened,now,EditAnswers()))
    }

    @Test fun onlyWhatWasChangedOnAPurchaseGoesOnTopOfWhatIsStored() {
        val opened = BoughtStart(StockUnit.Litres,day,"2.5",null,id(1),false)
        val now = opened.copy(amount="4",price="30",sellerId=id(2))
        val same = PurchaseDetails(day,stockNumber("2.5"),null,id(1),false)
        assertEquals(PurchaseDetails(day,stockNumber("4"),stockNumber("30"),id(2),false),same.onto(opened,now,EditAnswers()))
        val typed = same.copy(day=LocalDate(2026,12,20),price=stockNumber("12"))
        val asked = assertFailsWith<AskFirst> { typed.onto(opened,now,EditAnswers()) }.question as EditQuestion.Newer
        assertEquals(PurchaseDetails(LocalDate(2026,12,20),stockNumber("4"),stockNumber("12"),id(2),false),
            typed.onto(opened,now,EditAnswers().pick(asked.conflicts.single(),EditChoice.Mine)))
    }

    @Test fun aCategoryOfANewerVersionDoesNotStopTheStock() = runTest {
        val store = TodayStore(buildJsonObject {
            putJsonArray("supplies") {
                add(buildJsonObject { put("id",id(1)); put("name","Grow light"); put("kind","Lights"); put("unit","Metres") })
                add(buildJsonObject { put("id",id(2)); put("name","LECA"); put("kind","Mixing"); put("unit","Litres") })
            }
        })
        val shelf = SupplyScreenLoader(store,store.space,day,zone,"en",StockWords(emptyList(),emptyList()) { "Pot" }).stock(CollectionRole.Editor).shelf
        assertEquals(setOf("Grow light","LECA"),shelf.supplies.map { it.name }.toSet())
    }

    @Test fun aLineIsTheRecordItStandsFor() {
        fun row(kind: String, n: Int, more: String = "") = RawRecord.read(space,kind,"""{"id":"${id(n)}"$more}""")
        val supply = ShelfRow(row("supplies",1),"LECA",SupplyScreenRules.newForm,ShelfLevel.Out,null,null,null,null)
        // The three records can even have the same id: the kind and collection are part of the key.
        val item = row("shoppingItems",1,""","potId":"${id(9)}"""")
        val entry = row("supplyEntries",1)
        assertEquals(supply.raw.key,ShoppingLine("LECA",supply,null,null).recordKey)
        assertEquals(entry.key,ShoppingLine("LECA",supply,null,entry).recordKey)
        assertEquals(item.key,ShoppingLine("Pot",null,item,null).recordKey)
        assertEquals(id(9),ShoppingLine("Pot",null,item,null).potId)
    }

    @Test fun englishAndDanishNamesAndWhitespaceMatchCore() = runTest {
        val cases = wireJson.parseToJsonElement(goldenVectors("stock-screen-review")).jsonObject.getValue("cases").jsonArray
        assertEquals(2,cases.size)
        fun strings(o: JsonObject, key: String) = o.getValue(key).jsonArray.map { it.jsonPrimitive.content }
        for (c in cases.map { it.jsonObject }) {
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            val lang = input.s("language")!!
            val names = strings(input,"words")
            val common = strings(input,"commonPests")
            fun collection(namesOnShelf: List<String>) = buildJsonObject {
                putJsonArray("supplies") {
                    namesOnShelf.forEachIndexed { i,name -> add(buildJsonObject { put("id",id(i+1)); put("name",name) }) }
                }
                putJsonArray("treatmentRecipes") {
                    add(buildJsonObject {
                        put("id",id(101))
                        putJsonArray("ingredients") { for (name in names) add(buildJsonObject { put("name",name) }) }
                    })
                }
            }
            suspend fun load(namesOnShelf: List<String>): StockPageData {
                val store = TodayStore(collection(namesOnShelf))
                return SupplyScreenLoader(store,store.space,day,zone,lang,StockWords(emptyList(),common) { "Pot" }).stock(CollectionRole.Editor)
            }
            val expectedIds = strings(expected,"sorted")
            val nameById = names.mapIndexed { i,name -> id(i + 1) to name }.toMap()
            val shelf = load(names).shelf.supplies
            assertEquals(expectedIds.map(nameById::getValue),shelf.map { it.name },lang)
            assertEquals(expectedIds,shelf.map { it.raw.key.id },lang)
            assertEquals(strings(expected,"suggestions"),load(strings(input,"stocked")).suggestions(StockKind.Pests),lang)
            for (record in expected.getValue("spaceResults").jsonArray) {
                val r = record.jsonObject
                val name = r.getValue("name").jsonPrimitive.content
                val form = SupplyScreenRules.newForm.copy(name=name)
                val ctx = WriteContext(space,Instant.parse("2026-12-21T11:00:00Z"),zone,null) { id(97) }
                val actions = SupplyScreenActions(StockWrites(ctx,CollectionRole.Editor),ctx)
                val valid = r.getValue("valid").jsonPrimitive.boolean
                assertEquals(valid,SupplyScreenRules.errors(form,day).isEmpty())
                assertEquals(r.getValue("canAdd").jsonPrimitive.boolean,SupplyScreenRules.canAdd(true,false,name))
                if (valid) {
                    val saved = actions.save(form,null,null,false,ShelfLevel.Have).single() as RecordWrite.New
                    assertEquals(r.s("savedName"),saved.record.data.s("name"))
                } else assertFailsWith<IllegalArgumentException> { actions.save(form,null,null,false,ShelfLevel.Have) }
                fun row(kind: String, data: JsonObject) = RawRecord.read(space,kind,data.toString())
                val product = row("products",buildJsonObject { put("id",id(30)); put("name",name) })
                val supply = row("supplies",buildJsonObject { put("id",id(31)); put("productId",id(30)); put("name","fallback") })
                val shelf = ShelfReader.build(listOf(supply),emptyList(),emptyList(),listOf(product),emptyList(),emptySet(),day,zone,lang) { "Pot" }
                assertEquals(r.s("label"),shelf.supplies.single().name)
            }
        }
    }
}
