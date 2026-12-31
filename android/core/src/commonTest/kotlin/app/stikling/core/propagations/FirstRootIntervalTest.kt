package app.stikling.core.propagations

import app.stikling.core.model.GrowingMedium
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

class FirstRootIntervalTest {
    private fun id(n: Int) = "dc000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val today = LocalDate(2026, 3, 10)
    private fun row(n: Int, fields: String): String =
        """{"id":"${id(n)}","startedOn":"2026-03-01"${if (fields.isEmpty()) "" else ",$fields"}}"""
    private fun waiting(extra: String = "") = row(1,
        """"genus":"  mONsteRa","species":"Deliciosa  "${if(extra.isEmpty()) "" else ",$extra"}""")
    private fun earlier(n: Int, days: Int, fields: String = "") = row(n,
        """"stage":"Done","rootedOn":"${LocalDate.fromEpochDays(LocalDate(2026,3,1).toEpochDays() + days)}",
           "firstRootOn":"2026-03-02"${if(fields.isEmpty()) "" else ",$fields"}""")
    private suspend fun read(vararg rows: String): PropagationList {
        val store = TodayStore(Json.parseToJsonElement("""{"propagations":[${rows.joinToString(",")}]}""").jsonObject)
        return PropagationLoader(store, store.space, TimeZone.UTC).load(today, "en")
    }
    private val a = FirstRootSource("Monstera", "deliciosa", GrowingMedium.Water, 14, 21, "A", "https://example.org/a")
    private val b = a.copy(earliest = 10, latest = 17, source = "B", url = "https://example.org/b")
    private val never: suspend () -> List<FirstRootSource> = { error("Source shouldn't be read") }

    @Test fun ownRootedDatesNotFirstRootsTakePrecedenceEvenForAnotherSpecies() = runTest {
        val list = read(waiting(), earlier(2, 2), earlier(3, 10),
            earlier(4, 12, """"genus":"Other","species":"synthetic""""), earlier(5, 11), earlier(6, 90))
        assertEquals(FirstRootInterval.Experience(10,12,3,5), list.firstRootInterval(id(1), never))
        assertFalse(list.slowerThanUsual(list.batch(id(1))!!)) // Original mean remains 25.
    }
    @Test fun threeIncludingSeedlingsUseStageDatesAndEqualBoundsRetainAllTies() = runTest {
        val seed = """"type":"Seed""""
        val row = waiting("""$seed,"stage":"Rooting","firstRootOn":"2026-03-03"""")
        val past = listOf(7, 9, 7, 7, 7).mapIndexed { i, days -> earlier(2+i, days, seed) }
        assertEquals(FirstRootInterval.Experience(7,9,3,3),
            read(row, *past.take(3).toTypedArray()).firstRootInterval(id(1), never))
        assertEquals(FirstRootInterval.Experience(7,7,4,5), read(row, *past.toTypedArray()).firstRootInterval(id(1), never))
    }
    @Test fun twoMatchingBatchesStillUseTheLocalSourceForThisSpeciesAndMedium() = runTest {
        val list = read(waiting(), earlier(2, 8), earlier(3, 20), earlier(4, 2, """"type":"Leaf""""),
            earlier(5, 3, """"medium":"Soil""""), earlier(6, 4, """"DeletedAt":"2026-03-30T00:00:00Z""""),
            row(7, """"firstRootOn":"2026-03-04""""))
        var reads = 0
        val published = assertIs<FirstRootInterval.Published>(list.firstRootInterval(id(1)) {
            reads++; listOf(a.copy(medium = GrowingMedium.Soil), a, a.copy(species = "adansonii"), b)
        })
        assertEquals(listOf(a,b), published.sources)
        assertEquals(10, published.first); assertEquals(21, published.last)
        assertTrue(published.differ); assertEquals(1, reads)
    }
    @Test fun aFutureTypeOrMediumDoesNotBecomeEvidenceForOther() = runTest {
        for (field in listOf("type","medium")) {
            val current = """"$field":"Other""""
            val unknown = """"$field":"FutureValue""""
            val list = read(waiting(current), earlier(2, 8, current), earlier(3, 10, current), earlier(4, 12, unknown))
            assertNull(list.firstRootInterval(id(1)) { emptyList() })
            val full = read(waiting(current), earlier(2, 8, current), earlier(3, 10, current), earlier(4, 12, current))
            assertEquals(FirstRootInterval.Experience(8,12,3,3), full.firstRootInterval(id(1), never))
            assertNull(read(waiting(unknown), earlier(2, 8, current), earlier(3, 10, current), earlier(4, 12, current))
                .firstRootInterval(id(1), never))
        }
    }
    @Test fun noHistoryAndIdenticalSourceBoundsAreNotReportedAsDisagreement() = runTest {
        val list = read(waiting())
        val result = assertIs<FirstRootInterval.Published>(list.firstRootInterval(id(1)) {
            listOf(a, a.copy(source = "another source"))
        })
        assertFalse(result.differ)
    }
    @Test fun inactiveOrUnidentifiedRowsCannotGetThePublishedPrediction() = runTest {
        for (fields in listOf(""""nameQualifier":"Cf"""", """"dormantSince":"2026-03-02"""",
            """"firstRootOn":"2026-03-05"""", """"rootedOn":"2026-03-06"""", """"stage":"Rooting"""",
            """"stage":"Done"""", """"stage":"Failed"""", """"type":"Leaf"""",
            """"deletedAt":"2026-03-06T00:00:00Z"""")) {
            assertNull(read(waiting(fields)).firstRootInterval(id(1), never), fields)
        }
        for (fields in listOf("", """"genus":"Monstera"""", """"genus":" ", "species":"deliciosa"""")) {
            assertNull(read(row(1, fields)).firstRootInterval(id(1), never))
        }
    }
    @Test fun anExistingPersonalBandIsNotShownAfterRootingOrDuringDormancy() = runTest {
        for (fields in listOf(""""stage":"Rooted"""", """"rootedOn":"2026-03-09"""",
            """"dormantSince":"2026-03-04"""", """"deletedAt":"2026-03-09T00:00:00Z"""")) {
            assertNull(read(waiting(fields), earlier(2, 8), earlier(3, 14), earlier(4, 17)).firstRootInterval(id(1), never))
        }
    }
    @Test fun missingEvidenceOrNoExactBotanicalMatchGivesNoLine() = runTest {
        val list = read(waiting())
        assertNull(list.firstRootInterval(id(1)) { emptyList() })
        assertNull(list.firstRootInterval(id(1)) { listOf(a.copy(genus = "other"), a.copy(medium = GrowingMedium.Soil), a.copy(species = "delicioſa")) })
        assertNull(list.firstRootInterval(id(99), never))
    }
    @Test fun theBundledSourceFormatPreservesBothBoundsTheNameAndLink() {
        val text = """[{"genus":"Monstera","species":"deliciosa","medium":"Water",
            "earliest":14,"latest":21,"source":"A","url":"https://example.org/a"}]"""
        assertEquals(listOf(a), readFirstRootSources(text))
    }
}
