package app.stikling.core.problems

import app.stikling.core.care.MoistureReading
import app.stikling.core.goldenVectors
import app.stikling.core.model.ProblemSign
import app.stikling.core.today.TodayStore
import app.stikling.core.today.day
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class SymptomGoldenVectorsTest {
    private val today = LocalDate(2026, 11, 1)
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.contentOrNull
    private fun JsonObject.texts(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }
    private fun cases(file: String) = Json.parseToJsonElement(goldenVectors(file)).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }

    private fun facts(name: String?): SymptomFacts {
        val parts = name?.split(':') ?: return SymptomFacts()
        val number = parts.getOrNull(1)?.toInt()
        fun changed(kind: PlantChangeKind) = SymptomFacts(changes = listOf(PlantChange(kind, today)))
        return when (parts[0]) {
            "Arrived" -> changed(PlantChangeKind.Arrived)
            "Repotted" -> changed(PlantChangeKind.Repotted)
            "Moved" -> changed(PlantChangeKind.Moved)
            "DarkerThanItLikes" -> SymptomFacts(light = LightFit.Darker)
            "BrighterThanItLikes" -> SymptomFacts(light = LightFit.Brighter)
            "LikesDryOut" -> SymptomFacts(likesDryOut = true)
            "LikesHumidity" -> SymptomFacts(likesHighHumidity = true)
            "Meter" -> SymptomFacts(meter = MoistureReading(number!!, today, 0), dryAt = parts[2].toInt())
            "WateredRecently" -> SymptomFacts(wateredRecently = true)
            "LongerThanUsual" -> SymptomFacts(longerThanUsual = true)
            "FedLastMonth" -> SymptomFacts(fedLastMonth = true)
            "Feedings" -> SymptomFacts(feedingsLast3Months = number)
            "NotRepotted" -> SymptomFacts(notRepottedInTwoYears = true)
            "PestCase" -> SymptomFacts(openPestCase = true)
            "Resting" -> SymptomFacts(resting = true)
            "WaterCulture" -> SymptomFacts(waterCulture = true)
            "DarkerHalf" -> SymptomFacts(darkerHalf = true)
            "HeatingHalf" -> SymptomFacts(heatingHalf = true)
            else -> error(name)
        }
    }

    @Test
    fun causesAreRankedAsOnTheWeb() {
        val cases = cases("symptom-check")
        assertTrue(cases.size >= ProblemSign.entries.size)
        for (case in cases) {
            val signs = case.getValue("input").jsonObject.texts("signs").map(ProblemSign::valueOf)
            for (asked in case.getValue("expected").jsonArray.map { it.jsonObject }) {
                val causes = SymptomCheck.rank(
                    signs, WhichLeaves.valueOf(asked.text("leaves")!!), HowFast.valueOf(asked.text("speed")!!),
                    SoilNow.valueOf(asked.text("soil")!!), facts(asked.text("fact")),
                )
                assertEquals(
                    asked.texts("causes"),
                    causes.map { "${it.kind} ${it.points} [${it.because.joinToString(" ")}] [${it.sources.joinToString(" ")}]" },
                    "$signs $asked",
                )
            }
        }
    }

    // The words are the app's, so the numbers in the web's English line are what is compared here
    private fun duration(days: Int) = when {
        days == 1 -> "1 day"
        days < 14 -> "$days days"
        else -> "${days / 7} weeks"
    }
    private fun ago(days: Int) = if (days == 0) "today" else "${duration(days)} ago"
    private fun numbered(line: SymptomFactLine) = when (line.kind) {
        SymptomFactKind.Arrived, SymptomFactKind.Repotted, SymptomFactKind.Moved -> "${line.kind} ${ago(line.numbers.single())}"
        SymptomFactKind.MeterReading -> "Last meter reading ${line.numbers[0]}, ${ago(line.numbers[1])}"
        SymptomFactKind.WateredRecently -> "Watered ${ago(line.numbers.single())}"
        SymptomFactKind.LongerThanUsual ->
            "${duration(line.numbers[0])} since it was watered, longer than its usual ${duration(line.numbers[1])}"
        SymptomFactKind.FedOften -> "Fed on ${line.numbers.single()} days in the last 3 months"
        SymptomFactKind.Resting -> if (line.dormant) "Marked as dormant" else "Rests at this time of year"
        else -> null.also { assertTrue(line.numbers.isEmpty()) }
    }

    @Test
    fun factsAreGatheredAsOnTheWeb() = runTest {
        for (case in cases("symptom-facts")) {
            val name = case.text("name")!!
            val input = case.getValue("input").jsonObject
            val store = TodayStore(input.getValue("collection").jsonObject)
            val now = Instant.parse(input.text("now")!!)
            val book = ProblemReader(store, store.space, store.person, TimeZone.UTC).load(now.day(TimeZone.UTC), "en")
            val found = book.symptoms(input.text("plantId")!!)!!
            val want = case.getValue("expected").jsonObject

            assertEquals(want.texts("changes"), found.facts.changes.map { "${it.kind} ${it.day}" }, name)
            assertEquals(want.text("meter"), found.facts.meter?.let { "${it.value} ${it.on} ${it.daysAgo}" }, name)
            assertEquals(want.getValue("dryAt").jsonPrimitive.int, found.facts.dryAt, name)
            assertEquals(want.getValue("feedings").jsonPrimitive.intOrNull, found.facts.feedingsLast3Months, name)
            assertEquals(want.texts("facts"), SymptomFactKind.entries.filter(found.facts::has).map { it.name }, name)
            assertEquals(want.text("soil"), found.soilFromMeter?.name, name)
            assertEquals(want.text("meterDay"), found.meterDay?.toString(), name)
            val lines = want.getValue("lines").jsonArray.map { it.jsonObject }
            assertEquals(lines.map { it.text("kind") }, found.lines.map { it.kind.name }, name)
            for ((line, shown) in lines.zip(found.lines)) numbered(shown)?.let { assertEquals(line.text("text"), it, name) }
            assertNull(book.symptoms("abcdef00-1234-4567-89ab-000000000099"))
        }
    }

    @Test
    fun everyFactThatIsUntickedIsTakenOut() {
        val all = SymptomFacts(
            changes = PlantChangeKind.entries.map { PlantChange(it, today) }, light = LightFit.Darker, likesDryOut = true,
            likesHighHumidity = true, meter = MoistureReading(8, today, 0), wateredRecently = true, longerThanUsual = true,
            fedLastMonth = true, feedingsLast3Months = 6, notRepottedInTwoYears = true, openPestCase = true, resting = true,
            waterCulture = true, darkerHalf = true, heatingHalf = true,
        )
        val held = SymptomFactKind.entries.filter(all::has)
        for (kind in held) assertEquals(held - kind, SymptomFactKind.entries.filter(all.without(listOf(kind))::has))
        assertEquals(SymptomFacts(), all.without(SymptomFactKind.entries))
        // One that isn't there changes nothing, though it shares its field with one that is
        assertEquals(all, all.without(listOf(SymptomFactKind.NotFed, SymptomFactKind.BrighterThanItLikes)))
    }
}
