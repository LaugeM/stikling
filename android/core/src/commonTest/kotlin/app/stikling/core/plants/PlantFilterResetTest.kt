package app.stikling.core.plants

import app.stikling.core.model.LightLevel
import app.stikling.core.model.PlantStatus
import app.stikling.core.names.ViewLikes
import app.stikling.core.names.ViewPick
import app.stikling.core.today.GoodMonthKind
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PlantFilterResetTest {
    private val sold = PlantQuery(status = PlantGroup.Gone, goneAs = PlantStatus.Sold)
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')

    @Test
    fun eachExtraFilterCanBeClearedWithoutChangingTheTwoStatusChoices() {
        for (extra in listOf(sold.copy(search = "fern"), sold.copy(room = id(7)), sold.copy(spot = id(8)),
            sold.copy(genus = "Hoya"), sold.copy(noGenus = true), sold.copy(likes = ViewLikes.StaysMoist),
            sold.copy(tags = listOf("small", "green")), sold.copy(picks = listOf(ViewPick(id(9), null))),
            sold.copy(quarantine = true), sold.copy(dormant = true), sold.copy(problem = true),
            sold.copy(underGrowLight = true), sold.copy(lightAt = LightLevel.Low), sold.copy(goodFor = GoodMonthKind.Cuttings))) {
            assertEquals(sold, extra.clearFiltersTarget(), extra.toString())
        }
        for (group in PlantGroup.entries) {
            val status = PlantQuery(status = group)
            assertNull(status.clearFiltersTarget())
            assertEquals(status, status.clearFiltersTarget(hasCollectorCode = true))
            assertEquals(status, status.copy(search = "one word").clearFiltersTarget())
        }
        assertNull(sold.clearFiltersTarget())
        assertNull(sold.copy(search = " \t\u0085\u00a0").clearFiltersTarget())
    }

    @Test
    fun clearingMatchingOrEmptyCombinationsShowsOnlyTheOriginalStatusGroup() = runTest {
        val store = TodayStore(Json.parseToJsonElement("""
            {"plants":[{"id":"${id(1)}","nickname":"Blue fern","status":"Sold","tags":["small"]},
                       {"id":"${id(2)}","nickname":"Green fern","status":"Sold"},
                       {"id":"${id(3)}","nickname":"Blue fern","status":"Died","tags":["small"]},
                       {"id":"${id(4)}","nickname":"Blue fern","tags":["small"]}]}
        """).jsonObject)
        val list = PlantReader(store, store.space, TimeZone.UTC).load("en")
        assertEquals(list.filter(sold), list.filter(sold.copy(search = " \u0085\u00a0")))
        val matching = sold.copy(search = "fern", tags = listOf("small"))
        val empty = matching.copy(search = "mint")
        assertEquals(listOf(id(1)), list.filter(matching).map { it.plant.id })
        assertEquals(emptyList(), list.filter(empty))
        for (query in listOf(matching, empty)) {
            val cleared = assertNotNull(query.clearFiltersTarget())
            assertEquals(listOf(id(1), id(2)), list.filter(cleared).map { it.plant.id })
            assertNull(cleared.clearFiltersTarget())
        }
    }
}
