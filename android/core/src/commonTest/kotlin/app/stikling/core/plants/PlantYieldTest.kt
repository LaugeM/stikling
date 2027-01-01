package app.stikling.core.plants

import app.stikling.core.money.showMoney
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordChanges
import app.stikling.core.storage.SelectiveStore
import app.stikling.core.storage.subjectId
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storedRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlantYieldTest {
    private fun id(n: Int) = "aa000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private val rows = mutableMapOf<String, MutableList<String>>()
    private fun put(kind: String, n: Int, fields: String) {
        rows.getOrPut(kind) { mutableListOf() } += """{"id":"${id(n)}",$fields}"""
    }
    private fun plant(n: Int, more: String = "") = put("plants", n, """"nickname":"Plant $n"$more""")
    private fun child(n: Int, parent: Int, status: String = """"Sold"""", amount: String = "88", more: String = "") =
        plant(n, ""","parentPlantId":"${id(parent).uppercase()}","status":$status,"soldPrice":$amount$more""")
    private fun batch(n: Int, parent: Int, more: String = "") = put("propagations", n,
        """"parentPlantId":"${id(parent).uppercase()}","startedOn":"2020-03-01"$more""")
    private fun hand(n: Int, subject: Int, amount: String, event: String = """"GaveAway"""", type: String = """"Propagation"""", more: String = "") =
        put("timeline", n, """"subjectId":"${id(subject).uppercase()}","subjectType":$type,"event":$event,"price":$amount$more""")
    private var timelineReads = 0
    private suspend fun page(n: Int = 1, role: CollectionRole = CollectionRole.Editor, alternate: Boolean = false, indexed: Boolean = false): PlantPage? {
        val empty = TodayStore(JsonObject(emptyMap()))
        fun records(space: RecordSpace, kind: String) = rows[kind].orEmpty().map { storedRecord(space, kind, it, alternate) }
        val simple = object : RecordStore by empty {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                if (kind == "timeline") timelineReads++
                return records(space, kind)
            }
            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
                list(space, kind).filter { it.key.id in ids }
        }
        val store = if (!indexed) simple else object : RecordStore by simple, SelectiveStore {
            override suspend fun forSubject(space: RecordSpace, kind: String, id: String): List<RawRecord> {
                if (kind == "timeline") timelineReads++
                return records(space, kind).filter { it.data.subjectId() == id }
            }
            override suspend fun <T : Any> select(space: RecordSpace, kind: String, mentioning: String?, read: (RawRecord) -> T?): List<T> {
                if (kind == "timeline") timelineReads++
                return records(space, kind).mapNotNull(read)
            }
            override suspend fun <T : Any> changes(space: RecordSpace, kind: String, since: Long?, read: (RawRecord) -> T): RecordChanges<T> =
                error("Not used by a read-only plant profile")
            override suspend fun countPending(space: RecordSpace, kinds: Set<String>) = error("No pending writes")
        }
        return PlantReader(store, empty.space, TimeZone.UTC).page(id(n), "en", null, role, LocalDate(2026, 12, 31))
    }

    @Test
    fun onlyLiveDirectSoldOffspringAndHandoversOfOwnLiveBatchesCount() = runTest {
        val deleted = ""","deletedAt":"2020-06-01T10:00:00Z""""
        plant(1, ""","pricePaid":22.50,"status":"Sold","soldPrice":700,"parentPlantId":"${id(1)}"""")
        child(2, 1, amount = "0.995"); child(3, 1, status = "3", amount = "1.005")
        child(4, 2); child(5, 99); child(6, 1, status = """"GivenAway""""); child(7, 1, more = deleted)
        batch(11, 1); batch(12, 2); batch(13, 1, deleted); batch(14, 1, ""","stage":"Done"""")
        hand(20, 11, "3.25", more = ""","count":42"""); hand(21, 14, "1.50", event = """"3"""", type = "1")
        hand(22, 12, "99"); hand(23, 13, "99"); hand(24, 11, "99", more = deleted)
        hand(25, 11, "99", type = """"Plant""""); hand(26, 11, "99", event = """"Failed"""")
        hand(27, 11, "99", event = "3"); hand(28, 11, "99", event = "null", more = ""","text":"Gave away"""")
        val asRead = rows.mapValues { it.value.toList() }
        for (alternate in listOf(false, true)) for (role in CollectionRole.entries) {
            assertEquals(PlantYield("22.5", "6.75"), page(role = role, alternate = alternate)!!.yieldMoney)
        }
        assertEquals(asRead, rows)
    }

    @Test
    fun noIncomeIsAbsentAndPurchaseAloneShowsOnlyCost() = runTest {
        plant(1); child(2, 1, amount = "null"); batch(11, 1); hand(20, 11, "0")
        assertNull(page()!!.yieldMoney)
        plant(3, ""","pricePaid":8.05"""); assertEquals(PlantYield("8.05", null), page(3)!!.yieldMoney)
        plant(4, ""","pricePaid":-8"""); assertNull(page(4)!!.yieldMoney)
        plant(5, ""","deletedAt":"2020-03-01T08:00:00Z""""); assertNull(page(5))
    }

    @Test
    fun overflowingEitherSubtotalOrTheirSumKeepsTheProfileAndPurchasePrice() = runTest {
        val maximum = "79228162514264337593543950335"
        for (soldChildren in 0..2) {
            rows.clear()
            plant(1, ""","pricePaid":8.05""")
            batch(11, 1)
            for ((index, amount) in listOf(maximum, "1").withIndex()) {
                if (index < soldChildren) child(2 + index, 1, amount = amount)
                else hand(20 + index, 11, amount)
            }
            assertEquals(PlantYield("8.05", null), page()!!.yieldMoney)
        }
    }

    @Test
    fun signedStoredPricesAreSummedBeforeChoosingWhetherThereIsIncome() = runTest {
        plant(1); child(2, 1, amount = "4.5"); batch(3, 1); hand(4, 3, "-4.50")
        assertNull(page()!!.yieldMoney)
        hand(5, 3, "0.125"); assertEquals(PlantYield(null, "0.125"), page()!!.yieldMoney)
    }

    @Test
    fun theProfileReadsTheTimelineOnceForZeroOneOrManyBatches() = runTest {
        for (count in listOf(0, 1, 12)) {
            rows.clear(); plant(1); batch(90, 9); hand(91, 90, "333")
            put("timeline", 92, """"subjectId":"${id(1)}","subjectType":"Plant","kind":"Note","occurredAt":"2026-01-01T10:00:00Z","text":"Keep my diary"""")
            repeat(count) { i -> batch(10 + i, 1); hand(30 + i, 10 + i, "1") }
            for (indexed in listOf(true, false)) {
                timelineReads = 0
                val shown = page(indexed = indexed)!!
                assertEquals(listOf(id(92)), shown.diary.flatMap { it.entries }.map { it.id })
                assertEquals(if (count == 0) null else PlantYield(null, count.toString()), shown.yieldMoney)
                assertEquals(1, timelineReads, "Timeline reads for $count batches, indexed=$indexed")
            }
        }
    }

    @Test
    fun childSalesAndCuttingHandoversAreSubtotalledSeparatelyLikePlantLineage() = runTest {
        plant(1); child(2, 1, amount = "10000000000000000000000000000")
        batch(10, 1); hand(20, 10, "0.3"); hand(21, 10, "0.3")
        assertEquals("10000000000000000000000000001", page()!!.yieldMoney!!.broughtIn)
    }

    @Test
    fun handoverSubtotalUsesWebTimelineOrderAcrossBatchesBeforeDecimalRounding() = runTest {
        val large = "10000000000000000000000000000"
        val earlier = "2026-01-01T10:00:00Z"; val later = "2026-01-02T10:00:00Z"
        fun times(occurred: String, created: String) = ""","occurredAt":"$occurred","createdAt":"$created""""
        // One large older amount (first by id), then two small ones. For equal event times CreatedAt breaks the tie.
        for (tied in listOf(false, true)) {
            rows.clear(); plant(1); batch(10, 1); batch(11, 1)
            hand(20, 10, large, more = times(if (tied) later else earlier, if (tied) earlier else later))
            hand(21, 11, "0.3", more = times(later, if (tied) later else earlier))
            hand(22, 10, "0.3", more = times(later, if (tied) later else earlier))
            for (indexed in listOf(false, true))
                assertEquals("10000000000000000000000000001", page(indexed = indexed)!!.yieldMoney!!.broughtIn)
        }
    }

    @Test
    fun exactAmountsAreRoundedOnlyForDisplayWithTheSameCurrencyConventionAsWeb() = runTest {
        plant(1); child(2, 1, amount = "9007199254740993.004"); batch(3, 1); hand(4, 3, "0.001")
        val income = page()!!.yieldMoney!!.broughtIn!!
        assertEquals("9007199254740993.005", income)
        assertEquals("9007199254740993,01", showMoney(income, "da-DK"))
        assertEquals("9007199254740993.01", showMoney(income, "en"))
    }
}
