package app.stikling.core.leaves

import app.stikling.core.flowering.PastFloweringError
import app.stikling.core.flowering.UsualStart
import app.stikling.core.flowering.floweringMark
import app.stikling.core.goldenVectors
import app.stikling.core.model.FloweringMark
import app.stikling.core.model.FloweringStage
import app.stikling.core.model.LooseDate
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.string
import app.stikling.core.sync.wireJson
import app.stikling.core.today.FloweringNow
import app.stikling.core.today.Flowerings
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class FloweringAndLeavesTest {
    private val space = RecordSpace(RecordOwner.Collection, "sample")

    @Test
    fun aConfirmationKeepsTheDateAsStoredEvenWhenTwoMarksSortOnTheSameDay() {
        val today = LocalDate(2026, 12, 1)
        for (latest in listOf("2026", "2026-07", "2026-07-01")) {
            val date = LooseDate(latest)
            val first = FloweringMark("first", "fern", FloweringStage.InFlower, LooseDate(date.start.toString()),
                createdAt = Instant.parse("2026-07-01T10:00:00Z"))
            val confirmation = first.copy(id = "again", on = date, createdAt = Instant.parse("2026-07-02T10:00:00Z"))
            val period = Flowerings.of(listOf(confirmation, first), "fern", today).single()
            assertEquals(latest, period.lastMarkedOn.text)
            assertEquals(date.start, period.lastMarked)
            assertTrue(FloweringNow.of(listOf(period), today)!!.stale)
        }
    }

    @Test
    fun theUsualStartPastErrorsAndLeafListsAreTheOnesTheWebShows() {
        val cases = wireJson.parseToJsonElement(goldenVectors("flowering-and-leaves")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 33)
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").string!!
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected")
            fun day() = LocalDate.parse(input.getValue("today").string!!)
            fun rows(key: String, kind: String) = input.getValue(key).jsonArray.map { RawRecord.read(space, kind, it.toString()) }
            fun loose(key: String) = input[key].string?.let(::LooseDate)
            when (input.getValue("rule").string) {
                "usualStart" -> {
                    val reader = RecordReader(TimeZone.UTC)
                    val marks = rows("marks", "floweringMarks").mapNotNull { reader.floweringMark(it) }
                    val usual = UsualStart.of(Flowerings.of(marks, input.getValue("plant").string!!, day()), day())
                    val wanted = (expected as? JsonObject)?.let {
                        UsualStart(it.getValue("month").jsonPrimitive.int, it.getValue("lateThisYear").jsonPrimitive.boolean, it.getValue("years").jsonPrimitive.int)
                    }
                    assertEquals(wanted, usual, name)
                }
                "pastErrors" -> assertEquals(expected.jsonArray.map { PastFloweringError.valueOf(it.string!!) },
                    PastFloweringError.of(loose("buds"), loose("flower")!!, loose("until"), day()), name)
                "leaves" -> {
                    val leaves = rows("leaves", "leaves").mapNotNull { Leaf.read(it, TimeZone.UTC) }
                    val plant = LeafLog.ofPlant(RawRecord.read(space, "plants", input.getValue("plant").toString()), leaves)
                    val cutting = LeafLog.ofPropagation(input.getValue("cutting").string!!, leaves)
                    fun wanted(key: String) = expected.jsonObject.getValue(key).jsonArray.map {
                        it.jsonObject.getValue("id").string!! to it.jsonObject.getValue("asCutting").jsonPrimitive.boolean
                    }
                    assertEquals(wanted("plant"), plant.map { it.leaf.id to it.asCutting }, name)
                    assertEquals(wanted("cutting"), cutting.map { it.leaf.id to it.asCutting }, name)
                    assertEquals(expected.jsonObject.getValue("plantTrend").string, LeafTrend.of(plant.map { it.leaf }).name, name)
                    assertEquals(expected.jsonObject.getValue("cuttingTrend").string, LeafTrend.of(cutting.map { it.leaf }).name, name)
                }
                else -> error("Unknown rule in $name")
            }
        }
    }
}
