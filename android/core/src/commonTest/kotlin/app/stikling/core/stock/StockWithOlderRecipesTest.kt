package app.stikling.core.stock

import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class StockWithOlderRecipesTest {
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')

    private fun loader(ingredients: String): SupplyScreenLoader {
        val records = wireJson.parseToJsonElement("""{
            "treatmentRecipes": [{"id":"${id(9)}","name":"Trial","Ingredients":$ingredients}],
            "supplies": [
                {"id":"${id(1)}","name":"Drops","kind":"Water","unit":"Millilitres"},
                {"id":"${id(2)}","name":"Labels","kind":"Other","unit":"Packs"},
                {"id":"${id(3)}","name":"Tape","kind":"Other"}
            ],
            "supplyEntries": [
                {"id":"${id(4)}","supplyId":"${id(1)}","kind":"Counted","at":"2026-03-05T12:00:00Z","amount":7.5},
                {"id":"${id(5)}","supplyId":"${id(1)}","kind":"RunningLow","at":"2026-03-06T12:00:00Z"},
                {"id":"${id(6)}","supplyId":"${id(2)}","kind":"Out","at":"2026-03-06T12:00:00Z"}
            ]
        }""").jsonObject
        val store = TodayStore(records)
        return SupplyScreenLoader(store, store.space, LocalDate(2026, 3, 7), TimeZone.UTC, "en",
            StockWords(emptyList(), listOf("Traps")) { error("No pot in this collection") })
    }

    private suspend fun checkStock(ingredients: String, expectedSuggestions: List<String>) {
        for (role in CollectionRole.entries) {
            val hub = loader(ingredients).supplies(role)
            val page = loader(ingredients).stock(role)
            assertEquals(2, hub.stock.runningLow)
            assertEquals(2, page.shelf.runningLow)
            assertEquals(listOf("Drops", "Labels", "Tape"), page.shelf.supplies.map { it.name })
            val (drops, labels, tape) = page.shelf.supplies
            assertEquals(ShelfLevel.Low, drops.level)
            assertEquals("7.5", drops.amount)
            assertEquals(StockUnit.Millilitres, drops.form.unit)
            assertEquals(ShelfLevel.Out, labels.level)
            assertEquals(StockUnit.Packs, labels.form.unit)
            assertEquals(ShelfLevel.Have, tape.level)
            assertEquals(null, tape.form.unit)
            assertEquals(expectedSuggestions, page.suggestions(StockKind.Pests))
            assertEquals(role == CollectionRole.Editor, page.mayEdit)
        }
    }

    @Test fun anEmptyIngredientListDoesNotHideTheStock() = runTest {
        checkStock("null", listOf("Traps"))
    }

    @Test fun nullSlotsDoNotHideTheStockOrOtherIngredients() = runTest {
        checkStock("""[{"name":" Soap "},null,{"NAME":"Oil"},{"name":null},null]""",
            listOf("Traps", "Soap", "Oil"))
    }

    @Test fun aWrongListOrIngredientIsStillUnreadable() = runTest {
        for (wrong in listOf("{}", """[{"name":"Soap"},42]""", """[{"name":true}]""")) {
            assertFailsWith<IllegalArgumentException>(wrong) { loader(wrong).stock(CollectionRole.Viewer) }
        }
    }
}
