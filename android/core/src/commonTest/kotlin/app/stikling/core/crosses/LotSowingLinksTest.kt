package app.stikling.core.crosses

import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.PropagationType
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LotSowingLinksTest {
    private val space = MainSpaces.collection
    private fun id(n: Int) = "abcd0000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun seedLot(n: Int) = RawRecord.read(space, "seedLots", """{"id":"${id(n)}","source":"Lot $n"}""")
    private fun batch(n: Int, lot: Int, day: String, fields: String) = RawRecord.read(space, "propagations",
        """{"id":"${id(n)}","seedLotId":"${id(lot).uppercase()}","type":"Seed","startedOn":"$day",$fields}""")

    @Test fun theSowingsForThisLotKeepTheirOwnIdentityStageAndCountsInDateOrder() {
        val rows = listOf(seedLot(1), seedLot(2),
            batch(4, 1, "2024-06-02", """"nickname":"Twin","genus":"HOYA","species":"BELLA","cultivar":"Evening","stage":"Rooted","collectionNumber":" #32B """"),
            batch(3, 1, "2024-06-01", """"nickname":"Twin","genus":"HOYA","species":"BELLA","cultivar":"Dawn","stage":"Started","collectionNumber":"32a","initialCount":9,"splitOffCount":2,"pottedUpCount":3"""),
            batch(5, 2, "2024-06-01", """"nickname":"Other lot""""),
            batch(6, 1, "2024-05-01", """"nickname":"Gone","DeletedAt":"2024-06-04T00:00:00Z""""),
        )
        for (role in CollectionRole.entries) {
            val pages = BreedingPages(space, rows, TimeZone.UTC, "da", role)
            val lot = pages.have.first { it.raw.key.id == id(1) }
            val links = pages.sowingLinks(lot)
            assertEquals(listOf("propagations/" + id(3), "propagations/" + id(4)), links.map { it.child.href })
            assertEquals(listOf("Twin", "Twin"), links.map { it.child.name })
            assertEquals(listOf("32a", "32b"), links.map { it.number })
            assertEquals(listOf("Hoya bella 'Dawn'", "Hoya bella 'Evening'"), links.map { it.botanical })
            assertEquals(listOf("StageSown", "StageSprouted"), links.map { it.child.status })
            assertEquals(7, links.first().child.count)
            assertEquals(4, links.first().child.left)
        }
    }

    @Test fun trialsThatOnlyDifferByMediumAreDistinguishableWithoutCollectionNumbers() {
        val fields = """"nickname":"Twin","genus":"Hoya","stage":"Started""""
        val rows = listOf(seedLot(1),
            batch(3, 1, "2024-06-01", fields + ""","medium":"Soil""""),
            batch(4, 1, "2024-06-01", fields + ""","MEDIUM":"perlite""""),
            batch(5, 1, "2024-06-01", fields + ""","medium":"Future blend""""),
            batch(6, 1, "2024-06-01", fields),
        )
        val p = BreedingPages(space, rows, TimeZone.UTC, "en", CollectionRole.Helper)
        val links = p.sowingLinks(p.lots.single())
        assertEquals(List(4) { PropagationType.Seed }, links.map { it.type })
        assertEquals(listOf(GrowingMedium.Soil, GrowingMedium.Perlite, GrowingMedium.Other, GrowingMedium.Water),
            links.map { it.medium })
    }

    @Test fun aSowingWithoutANicknameUsesItsQualifiedNameOnlyOnceAndANamelessOneKeepsItsStage() {
        val rows = listOf(seedLot(1),
            batch(3, 1, "2024-05-01", """"genus":"Hoya","species":"old","nameQualifier":"Sp","cultivar":"Pearl","nameNote":"S-3""""),
            batch(4, 1, "2024-05-01", """"nameQualifier":"Unknown","stage":"Rooting""""),
            batch(5, 1, "2024-05-01", """"nickname":"No species","species":"not used","nameQualifier":"Unknown""""),
        )
        for (language in listOf("da", "en")) {
            val p = BreedingPages(space, rows, TimeZone.UTC, language, CollectionRole.Viewer)
            val links = p.sowingLinks(p.have.single()).associateBy { it.child.id }
            val first = links.getValue(id(3))
            assertEquals("Hoya sp. 'Pearl' S-3", first.child.name)
            assertNull(first.botanical)
            assertNull(first.number)
            assertEquals("StageGerminating", links.getValue(id(4)).child.status)
            assertNull(links.getValue(id(5)).botanical)
        }
    }
}
