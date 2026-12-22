package app.stikling.core.today

import app.stikling.core.goldenVectors
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** Every section of Today before and after [TodaySections.shown], against the C# of the web app. */
class TodayEasyGoldenVectorsTest {
    private val zone = TimeZone.UTC

    @Test
    fun anEasyDayCutsTheSameSectionsAsTheWeb() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("today-easy")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val input = case.getValue("input").jsonObject
            val now = Instant.parse(input.getValue("now").jsonPrimitive.content)
            val store = TodayStore(input.getValue("collection").jsonObject)
            val day = now.day(zone)
            val data = TodayLoader(store, store.person).load(store.space, day, zone)
            val full = TodaySections.forDay(data, day, zone, now)
            val expected = case.getValue("expected").jsonObject

            // Field by field, so a failure names the section that differs
            for ((part, sections) in listOf("full" to full, "shown" to full.shown())) {
                val observed = observe(sections)
                val wanted = expected.getValue(part).jsonObject
                assertEquals(wanted.keys, observed.keys, "$name, $part")
                for ((field, value) in wanted) assertEquals(value, observed.getValue(field), "$name, $part, $field")
            }
        }
    }

    private fun observe(s: TodaySections) = buildJsonObject {
        fun ids(field: String, ids: List<String>) = putJsonArray(field) { ids.forEach { add(it) } }
        put("isEasyDay", s.isEasyDay)
        put("away", s.away)
        put("holding", s.holding)
        put("dueCount", s.dueCount)
        put("wateringOn", s.wateringOn)
        ids("backRows", s.backRows.map { it.subject.id })
        put("round", s.roundSuggestion?.room?.id)
        ids("dueTreatments", s.dueTreatments.map { it.case.id })
        ids("dueChecks", s.dueChecks.map { it.case.id })
        ids("ready", s.readyNow.map { it.case.id })
        ids("planDone", s.planDoneNow.map { it.case.id })
        ids("flagged", s.flaggedNow.map { it.subject.id })
        ids("lookAgain", s.lookAgainNow.map { it.problem.id })
        ids("quarantine", s.quarantineNow.map { it.id })
        ids("transition", s.transitionNow.map { it.id })
        ids("rest", s.restNow.map { it.plant.id })
        ids("winterLight", s.winterLightNow.map { it.id })
        put("winterSeason", s.winterLightSeason != null)
        ids("bringIn", s.bringInNow.map { it.id })
        put("firstFrost", s.firstFrost?.toString())
        ids("putOut", s.putOutNow.map { it.id })
        put("lastFrost", s.lastFrost?.toString())
        put("daylight", s.daylight != null)
        put("outerPot", s.outerPot.due.size)
        ids("wateringDue", s.wateringDue.map { it.plant.id })
        ids("waterNow", s.waterNow.map { it.plant.id })
        ids("waterComing", s.waterComing.map { it.plant.id })
        put("nextRound", s.nextRound?.count)
        put("careItems", s.careItems.size)
        ids("careNow", s.careNow.flatMap { group -> group.items.map { it.plant.id } })
        ids("careComing", s.careComing.flatMap { group -> group.items.map { it.plant.id } })
        put("careNextRound", s.careNextRound?.count)
        ids("orders", s.ordersArriving.map { it.orderId })
        ids("checks", s.checks.map { it.propagation.id })
        ids("checksNow", s.checksNow.map { it.propagation.id })
        put("nextRoundChecks", s.nextRoundChecks?.count)
        ids("waterChanges", s.waterChanges.map { it.propagation.id })
        ids("photos", s.photosDue.map { it.subject.id })
        put("photoRoundShows", s.photoRoundShows)
        put("stocktakeShows", s.stocktakeShows)
        put("stocktakeRemaining", s.stocktakeRemaining)
        put("stocktakeTotal", s.stocktakeTotal)
        put("goodMonths", s.goodMonthsNow.size)
    }
}
