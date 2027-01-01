package app.stikling.core.feeds

import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class SoilMeasureRefreshTest {
    private val id = "ebe832b4-7f6d-4969-8869-000000000001"
    private val other = "ebe832b4-7f6d-4969-8869-000000000002"

    private fun row(key: String, rows: String, deleted: Boolean = false) = buildJsonObject {
        put("id", key.uppercase())
        put("name", "Synthetic mix")
        put("unit", "Parts")
        put("ingredients", Json.parseToJsonElement(rows))
        if (deleted) put("deletedAt", "2026-03-16T12:00:00Z")
    }

    private suspend fun catalogue(vararg recipes: JsonObject): SoilMixPage {
        val store = TodayStore(buildJsonObject { put("soilMixes", JsonArray(recipes.toList())) })
        return SoilMixPageLoader.load(store, store.space, CollectionRole.Editor, "da", TimeZone.UTC, emptyList())
    }

    @Test
    fun theSameVolumeFollowsTheRecipeIdAcrossReloadsWithoutFallingBackToItsNamesake() = runTest {
        val twin = row(other, """[{"name":"Sand","amount":2}]""")
        val original = row(id, """[{"name":"Bark","amount":1}]""")
        val newer = row(id, """[{"name":"\u0085","amount":99},{"name":" Bark ","amount":1},{"name":"Pumice","amount":2}]""")
        val volume = "1.5"
        val first = catalogue(original, twin).measureRecipe(id.uppercase())
        assertEquals(listOf(SoilShare("Bark", "1.5")), first?.measuredBatch(volume))

        val current = assertNotNull(catalogue(twin, newer).measureRecipe(id))
        assertEquals("1 × Bark, 2 × Pumice", current.recipe("da"))
        assertEquals(listOf(SoilShare("Bark", "0.5"), SoilShare("Pumice", "1")), current.measuredBatch(volume))
        val gone = catalogue(row(id, "[]", deleted = true), twin)
        assertNull(gone.measureRecipe(id))
        assertEquals(listOf(SoilShare("Sand", volume)), gone.measureRecipe(other)?.measuredBatch(volume))
    }

    @Test
    fun anUnmeasuredIngredientInANewerRecipeDoesNotReuseEarlierAmounts() = runTest {
        val first = row(id, """[{"name":"Bark","amount":1}]""")
        val newer = row(id, """[{"name":"Bark","amount":1},{"name":"Sand"}]""")
        assertNotNull(catalogue(first).measureRecipe(id)?.measuredBatch("2"))
        val live = assertNotNull(catalogue(newer).measureRecipe(id))
        assertNull(live.measuredBatch("2"))
    }
}
