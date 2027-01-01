package app.stikling.core.propagations

import app.stikling.core.model.GrowingMedium
import app.stikling.core.storage.*
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class FailedBatchComparisonTest {
    private fun id(n: Int) = "00000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun batch(n: Int, stage: String = "Rooted", extra: String = "") =
        """{"id":"${id(n)}","stage":"$stage"$extra}"""
    private fun care(n: Int, peer: Int, date: String, kind: String = "ChangedWater", extra: String = "") =
        """{"id":"${id(n)}","propagationId":"${id(peer)}","occurredOn":"$date","kind":"$kind"$extra}"""
    // Use the real collection list and profile history, not the algorithm in isolation. No writes or network.
    private suspend fun open(batches: List<String>, changes: List<String> = emptyList()): FailedBatchComparison? {
        val backing = TodayStore(JsonObject(emptyMap()))
        val reads = mutableSetOf<String>()
        val store = object : RecordStore by backing {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                assertEquals(backing.space, space)
                if (kind in setOf("propagations", "propagationCareLogs")) assertTrue(reads.add(kind), "Repeated $kind read")
                return (when (kind) { "propagations" -> batches; "propagationCareLogs" -> changes; else -> emptyList() })
                    .map { RawRecord.read(space, kind, it) }
            }
        }
        val loader = PropagationLoader(store, backing.space, TimeZone.UTC)
        val list = loader.load(LocalDate(2026, 12, 31), "da")
        val failed = list.batch(id(1)) ?: return null
        return loader.history(failed).failedComparison
    }

    @Test fun twoOfTheSameTypeCannotBePaddedWithOtherTypesFailedDeletedOrMerelyFinishedBatches() = runTest {
        val failed = batch(1, "Failed")
        val peers = listOf(batch(2), batch(3), batch(4, extra = """, "type":"Seed""""),
            batch(5, "Failed", """, "rootedOn":"2026-03-01""""), batch(6, "Done"),
            batch(7, extra = """, "deletedAt":"2026-03-01T10:00:00Z""""))
        assertEquals(FailedBatchComparison(id(1), 2, emptyList()), open(listOf(failed) + peers))
        assertNull(open(listOf(batch(1), failed.replace(id(1), id(8))) + peers))
        assertNull(open(listOf(batch(1, "Failed", """, "deletedAt":"2026-04-04T00:00:00Z"""")) + peers))
    }

    @Test fun thirdRootedOfSameTypeCountsWithoutStageOrRootDateIfPottedAndUsesWebDifferencesInOrder() = runTest {
        val failed = batch(1, "Failed", """, "medium":"Perlite","startedOn":"2026-01-03","rootingAids":["HeatMat"]""")
        val setup = """, "medium":0,"startedOn":"2025-07-12","rootingAids":[null,"4"]"""
        val peers = listOf(batch(2, "Rooted", setup), batch(3, "Done", "$setup,\"pottedUpCount\":2"),
            batch(4, "Rooting", "$setup,\"rootedOn\":\"2025-07-20\""), batch(5, extra = """, "type":"Seed""""))
        assertEquals(FailedBatchComparison(id(1), 3, listOf(
            FailedBatchFact.Medium(GrowingMedium.Perlite, 0, GrowingMedium.Soil, 3),
            FailedBatchFact.Aid("HumidityDome", false, 3), FailedBatchFact.Aid("HeatMat", true, 0),
            FailedBatchFact.Month(1, 0, 7, 3))), open(listOf(failed) + peers))
    }

    @Test fun missingDatesAidsAndCareAreNotInventedAndRootsAloneSufficeForTheCount() = runTest {
        val peers = listOf(batch(2), batch(3, extra = """, "rootingAids":null,"startedOn":"2026-06-01""""), batch(4))
        assertEquals(FailedBatchComparison(id(1), 3, emptyList()), open(listOf(batch(1, "Failed")) + peers))
        assertEquals(FailedBatchComparison(id(1), 0, emptyList()), open(listOf(batch(1, "Failed"))))
    }

    @Test fun monthsWrapAndThresholdsAreInclusiveWithWebTieBreaks() = runTest {
        val failed = batch(1, "Failed", """, "startedOn":"2026-01-10", "medium":"Pon", "rootingAids":["HeatMat"]""")
        val peers = listOf("Soil", "OrchidBark", "Water", "Pon").mapIndexed { i, med ->
            val month = if (i == 3) "12" else listOf("07", "04", "09")[i]
            batch(i + 2, extra = ",\"startedOn\":\"2025-$month-05\",\"medium\":\"$med\",\"rootingAids\":" +
                if (i == 0) "[\"HeatMat\"]" else "[\"Cinnamon\"]")
        }
        assertEquals(listOf(FailedBatchFact.Medium(GrowingMedium.Pon, 1, GrowingMedium.Soil, 1),
            FailedBatchFact.Aid("Cinnamon", false, 3), FailedBatchFact.Aid("HeatMat", true, 1),
            FailedBatchFact.Month(1, 1, 4, 1)), open(listOf(failed) + peers)?.facts)
        val twoNeighbours = peers.toMutableList().also { it[1] = it[1].replace("-04-", "-02-") }
        assertTrue(open(listOf(failed) + twoNeighbours)!!.facts.none { it is FailedBatchFact.Month })
    }

    @Test fun waterNeedsThreeEligibleLoggedBatchesAndCountsDistinctDaysNotWateringsOrTombstones() = runTest {
        val start = """, "startedOn":"2026-03-01""""
        val failed = batch(1, "Failed", "$start,\"finishedOn\":\"2026-03-31\"")
        val peers = (2..4).map { batch(it, extra = "$start,\"rootedOn\":\"2026-03-21\"") }
        val logs = (2..4).flatMap { peer -> listOf(5, 9, 13, 17, 21).map { day ->
            care(100 * peer + day, peer, "2026-03-${day.toString().padStart(2, '0')}") } }
        val noisy = logs + listOf(care(500, 2, "2026-03-05"), care(501, 2, "2026-03-07", "Watered"),
            care(502, 2, "2026-03-08", extra = """, "deletedAt":"2026-04-04T00:00:00Z""""), care(503, 70, "2026-03-08"))
        val noOwn = open(listOf(failed) + peers, noisy)!!
        assertEquals(listOf(FailedBatchFact.Water(null, 4, 3)), noOwn.facts)
        val own = listOf(care(601, 1, "2026-03-11"), care(602, 1, "2026-03-21"), care(603, 1, "2026-03-31"))
        assertEquals(listOf(FailedBatchFact.Water(10, 4, 3)), open(listOf(failed) + peers, noisy + own)?.facts)
        assertTrue(open(listOf(failed) + peers, logs.take(10))!!.facts.isEmpty())
        assertTrue(open(listOf(batch(1, "Failed", start)) + peers, logs)!!.facts.isEmpty())
    }

    @Test fun waterUsesTheUnroundedMedianAndAFullTwoDayDifferenceOnTheDisplayedValues() = runTest {
        val setup = """, "startedOn":"2026-03-01", "medium":"CormRiser""""
        val peers = listOf(2, 3, 6, 9).mapIndexed { i, days ->
            // With no rooted/finish date, use the last actual change, as WaterChangeLog.DaysBetween does.
            batch(i + 2, extra = setup) to care(i + 20, i + 2, "2026-03-${(days + 1).toString().padStart(2, '0')}")
        }
        val logs = peers.map { it.second } + care(30, 1, "2026-03-02")
        suspend fun waterAt(days: Int) = open(listOf(batch(1, "Failed", "$setup,\"finishedOn\":\"2026-03-0${days + 1}\"")) +
            peers.map { it.first }, logs)!!.facts.filterIsInstance<FailedBatchFact.Water>()
        assertEquals(listOf(FailedBatchFact.Water(7, 5, 4)), waterAt(7)) // median 4.5; 7 > 1.5 × 4.5.
        assertTrue(waterAt(6).isEmpty())
    }

}
