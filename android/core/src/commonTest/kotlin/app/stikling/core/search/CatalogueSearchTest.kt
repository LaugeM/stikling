package app.stikling.core.search

import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CatalogueSearchTest {
    @Test
    fun opensTheOriginalIdAndUsesWebRecipeMethodsSoilIngredientsAndNotes() = runTest {
        val store = TodayStore(Json.parseToJsonElement("""{
            "soilMixes":[{"id":"00000000-0000-0000-0000-000000000001","Name":"Winter soil","Unit":"Parts",
                "Ingredients":[{"Name":"Bark","Amount":2}]}],
            "feeds":[{"id":"00000000-0000-0000-0000-000000000002","Name":"Fern feed","Notes":"greenhouse shelf"},
                {"id":"00000000-0000-0000-0000-000000000003","Name":"Gone feed","DeletedAt":"2026-01-03T00:00:00Z"}],
            "products":[{"id":"00000000-0000-0000-0000-000000000004","Name":"","Notes":"greenhouse shelf"}],
            "treatmentRecipes":[{"id":"00000000-0000-0000-0000-000000000005","Name":"Winter recipe","Method":"stir slowly"}]
        }""").jsonObject)
        val index = SearchLoader(store, store.space, TimeZone.UTC).load("da").index
        val soil = index.find("bark").of(SearchKind.Mix).single()
        assertEquals("00000000-0000-0000-0000-000000000001", soil.id)
        assertEquals("2 × Bark", soil.meta)
        val notes = index.find("greenhouse")
        assertEquals("Fern feed", notes.of(SearchKind.Feed).single().title)
        assertEquals("Produkt uden navn", notes.of(SearchKind.Product).single().title)
        assertEquals("Winter recipe", index.find("stir").of(SearchKind.TreatmentRecipe).single().title)
        assertTrue(index.find("Gone").of(SearchKind.Feed).isEmpty())
    }

    @Test
    fun aMixShowsItsAmountsInTheLanguageAndIsFoundByThePointInBoth() = runTest {
        // The fake store may only be read once
        fun store() = TodayStore(Json.parseToJsonElement("""{"soilMixes":[{"id":"00000000-0000-0000-0000-000000000001",
            "name":"Winter soil","unit":"Parts","ingredients":[{"name":"Bark","amount":2.5}]}]}""").jsonObject)
        val danish = store().let { SearchLoader(it, it.space, TimeZone.UTC) }.load("da").index
        val english = store().let { SearchLoader(it, it.space, TimeZone.UTC) }.load("en").index
        assertEquals("2,5 × Bark", danish.find("2,5").of(SearchKind.Mix).single().meta)
        assertEquals("2,5 × Bark", danish.find("2.5").of(SearchKind.Mix).single().meta)
        assertEquals("2.5 × Bark", english.find("2.5").of(SearchKind.Mix).single().meta)
        assertTrue(english.find("2,5").of(SearchKind.Mix).isEmpty())
    }
}
