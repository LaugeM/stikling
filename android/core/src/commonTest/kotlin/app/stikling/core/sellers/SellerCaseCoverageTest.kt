package app.stikling.core.sellers

import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class SellerCaseCoverageTest {
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')

    private fun store(firstPlantIds: String) = TodayStore(Json.parseToJsonElement("""
        {
          "sellers": [
            {"id":"${id(1)}","name":"North"},
            {"id":"${id(2)}","name":"South"}
          ],
          "plants": [
            {"id":"${id(10)}","sellerId":"${id(1)}","acquiredOn":"2026-03"},
            {"id":"${id(11)}","sellerId":"${id(1)}","acquiredOn":"2026-03-01"},
            {"id":"${id(20)}","sellerId":"${id(2)}","acquiredOn":"2026-03-01"}
          ],
          "pestCases": [
            {"id":"${id(41)}","scope":"PickedPlants","startedOn":"2026-03-31","plantIds":["${id(20)}"],"PlantIds":$firstPlantIds},
            {"id":"${id(42)}","scope":"PickedPlants","startedOn":"2026-03-01","plantIds":["${id(10)}"]},
            {"id":"${id(43)}","scope":"PickedPlants","startedOn":"2026-04-01","plantIds":["${id(20)}"]},
            {"id":"${id(44)}","scope":"PickedPlants","startedOn":"2026-03-12","plantIds":null}
          ]
        }
    """).jsonObject)

    @Test
    fun openingSellersFromTheirListCountsRealPlantIdsAroundNullSlots() = runTest {
        for (role in CollectionRole.entries) for (language in listOf("da", "en")) {
            val db = store("""[null,"${id(10).uppercase()}",null,"${id(11)}","${id(10)}",null]""")
            val list = SellerPageLoader.load(db, db.space, TimeZone.UTC, language, role).list
            assertEquals(listOf("North" to 2, "South" to 1), list.map { it.seller.name to it.plantCount })
            suspend fun open(entry: SellerEntry): SellerDetailData {
                db.reads.clear()
                return assertNotNull(SellerPageLoader.load(db, db.space, TimeZone.UTC, language, role, entry.seller.id).detail)
            }
            val north = open(list.first())
            assertEquals(2 to 2, north.pestCases to north.plantsWithPests)
            assertEquals(listOf(id(10), id(11)), north.plants.map { it.id })
            val south = open(list.last())
            assertEquals(0 to 0, south.pestCases to south.plantsWithPests)
            assertEquals(id(20), south.plants.single().id)
        }
    }

    @Test
    fun invalidNonNullIdsAndNonListsAreNotReportedAsNoPests() = runTest {
        for (bad in listOf("""[null,"not-a-guid"]""", "[7]", """"not a list"""")) {
            val db = store(bad)
            assertFailsWith<IllegalArgumentException>(bad) {
                SellerPageLoader.load(db, db.space, TimeZone.UTC, "en", CollectionRole.Viewer, id(1))
            }
        }
    }
}
