package app.stikling.core.stock

import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class SupplyScreenLoaderTest {
    private val today = LocalDate(2026,12,21)
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')
    // TodayStore refuses duplicate reads and unexpected find/write calls.
    private val data = wireJson.parseToJsonElement("""{
      "pots":[{"id":"${id(1)}","owned":"5","name":"Small"},{"id":"${id(2)}","forPropagation":true,"owned":3}],
      "plants":[{"id":"${id(3)}","innerPotId":"${id(1)}"},{"id":"${id(4)}","status":2,"potsTaken":"1","innerPotId":"${id(1)}"},{"id":"${id(5)}","livesElsewhere":true,"innerPotId":"${id(1)}"}],
      "orders":[{"id":"${id(6)}"}],"orderItems":[{"id":"${id(7)}","orderID":"${id(6).uppercase()}"}],
      "sellers":[{"id":"${id(8)}","name":"Before","mergedIntoId":"${id(9)}","deletedAt":"2026-02-01T04:00:00Z"},{"id":"${id(9)}","name":"After"}],
      "products":[{"id":"${id(10)}","name":"Drops"}],"feeds":[{"id":"${id(11)}","name":"Can","keepsMonths":1}],
      "feedMixings":[{"id":"${id(12)}","feedId":"${id(11)}","mixedOn":"2026-11-20"}],
      "soilMixes":[{"id":"${id(13)}","retiredOn":"2026-10-10","ingredients":[{"name":" Peat "},{"name":"PEAT"},{"name":"Lava"}]}],
      "supplies":[{"id":"${id(14)}","name":"Lava","kind":"Mixing","keepsMonths":"1","openedOn":"2026-12-04"}],
      "shoppingItems":[{"id":"${id(15)}","potId":"${id(1)}","text":"old label"}]
    }""").jsonObject
    private fun loader(rows: JsonObject = data): SupplyScreenLoader {
        val store = TodayStore(rows)
        return SupplyScreenLoader(store,store.space,today,TimeZone.UTC,"en",StockWords(listOf("Peat"),listOf("Neem")) { "Small" })
    }
    @Test fun hubHidesOnlyTheThreeEditLinks() = runTest {
        val hub = loader().supplies(CollectionRole.Helper)
        assertEquals(listOf("shopping-list?from=supplies","stock","orders","sellers","money","feeds","treatment-recipes?from=supplies"),hub.links)
        assertEquals(1,hub.plainTypes); assertEquals(4,hub.potsHere); assertEquals(3,hub.potsFree); assertEquals(3,hub.containers)
        assertEquals(1,hub.ordersOnWay); assertEquals(1,hub.retired)
        assertEquals(listOf("Can","Lava"),hub.due.map { it.name }); assertEquals(listOf(true,false),hub.due.map { it.isPast })
        assertEquals("feeds?show="+id(11),hub.due.first().href)
        assertEquals(10,loader().supplies(CollectionRole.Editor).links.size)
    }
    @Test fun choicesAvoidDuplicatesAndExcludeOnlyOtherSupplies() = runTest {
        val stock = loader().stock(CollectionRole.Viewer)
        assertFalse(stock.mayEdit)
        assertEquals(listOf("Peat"),stock.suggestions(StockKind.Mixing))
        assertEquals(listOf("Peat","Lava"),stock.suggestions(StockKind.Mixing,id(14)))
        assertEquals(listOf("After"),stock.sellers.choices); assertEquals("After",stock.sellers.name(id(8)))
        assertEquals(listOf(id(10)),stock.products.map { it.key.id })
        val shopping = loader().shopping(CollectionRole.Editor)
        assertTrue(shopping.mayEdit)
        assertEquals("Small",shopping.shelf.toBuy.single().name)
    }

    @Test fun cachedSupplyPagesLoseTheirEditControlsEvenWhenTheNewReadFails() = runTest {
        val stock = loader().stock(CollectionRole.Editor)
        val shopping = loader().shopping(CollectionRole.Editor)
        assertTrue(stock.forCurrentAccess(true).mayEdit)
        assertTrue(shopping.forCurrentAccess(true).mayEdit)

        val invalid = buildJsonObject { put("id", id(99)); put("name", "Invalid"); put("keepsMonths", "unreadable") }
        val unreadable = JsonObject(data + ("supplies" to JsonArray(data.getValue("supplies").jsonArray + invalid)))
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertFailsWith<IllegalArgumentException> { loader(unreadable).stock(role) }
            assertFailsWith<IllegalArgumentException> { loader(unreadable).shopping(role) }
            val canEdit = role == CollectionRole.Editor
            val shownStock = stock.forCurrentAccess(canEdit)
            val shownShopping = shopping.forCurrentAccess(canEdit)
            assertEquals(listOf(false, false), listOf(shownStock.mayEdit, shownShopping.mayEdit), role.name)
            assertEquals("Lava", shownStock.shelf.supplies.single().name)
            assertEquals("Small", shownShopping.shelf.toBuy.single().name)
        }
        // Do not grant editing to a reader's cached result before the editor's new read succeeds.
        assertFalse(loader().stock(CollectionRole.Viewer).forCurrentAccess(true).mayEdit)
        assertFalse(loader().shopping(CollectionRole.Helper).forCurrentAccess(true).mayEdit)
    }

    @Test fun suppliesCountsSamePotInnerAndOuterOnceAndLatestMixingPerFeed() = runTest {
        val edge = wireJson.parseToJsonElement("""{
          "pots":[{"id":"${id(1)}","owned":5,"name":"Clay"},{"id":"${id(2)}","forPropagation":true,"owned":2}],
          "plants":[
            {"id":"${id(3)}","innerPotId":"${id(1)}","outerPotId":"${id(1)}"},
            {"id":"${id(4)}","status":"Sold","potsTaken":"All","innerPotId":"${id(1)}","outerPotId":"${id(1)}"},
            {"id":"${id(5)}","status":"GivenAway","potsTaken":"Inner","outerPotId":"${id(1)}"}
          ],
          "feeds":[{"id":"${id(11)}","name":"Bloom","keepsMonths":1}],
          "feedMixings":[
            {"id":"${id(12)}","feedId":"${id(11)}","mixedOn":"2026-10-01"},
            {"id":"${id(13)}","feedId":"${id(11)}","mixedOn":"2026-12-01"},
            {"id":"${id(14)}","feedId":"${id(15)}","mixedOn":"not a date"},
            {"id":"${id(16)}","recipeId":"${id(17)}","mixedOn":"2026-13-40"}
          ]
        }""").jsonObject
        val store = TodayStore(edge)
        val hub = SupplyScreenLoader(store, store.space, today, TimeZone.UTC, "en", StockWords(emptyList(), emptyList()) { "Clay" })
            .supplies(CollectionRole.Editor)
        assertEquals(1, hub.plainTypes)
        assertEquals(4, hub.potsHere)
        assertEquals(3, hub.potsFree)
        assertEquals(2, hub.containers)
        // Latest mixing is 2026-12-01 + 1 month = 2027-01-01 (within 14 days of 2026-12-21, not past)
        assertEquals(listOf("Bloom"), hub.due.map { it.name })
        assertEquals(listOf(false), hub.due.map { it.isPast })
    }
}
