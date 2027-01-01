package app.stikling.core.plants

import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SpotHistoryStoredLinesTest {
    private fun id(n: Int) = "c2070000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun day(n: Int) = LocalDate(2026, 3, n)

    private fun change(n: Int, fields: String) = """
        {"id":"${id(100 + n)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Change",
         "occurredAt":"${day(n)}T12:00:00Z",$fields}
    """

    // The production page reads this same entry point, not just the period-formatting helper.
    private suspend fun history(status: String, vararg changes: String): PlantSpotRow {
        val store = TodayStore(Json.parseToJsonElement("""
            {"places":[{"id":"${id(2)}","name":"Reading room"},{"id":"${id(3)}","name":"Kitchen"}],
             "plants":[{"id":"${id(1)}","nickname":"Fern","placeId":"${id(2)}",
                        "status":"$status","createdAt":"2026-03-01T12:00:00Z"}],
             "timeline":[${changes.joinToString(",")}]}
        """).jsonObject)
        val spot = PlantHistoryPages(store, store.space, TimeZone.UTC).spot(id(2), "en")
        return requireNotNull(spot).plants.single().also { assertEquals(id(1), it.plantId) }
    }

    @Test
    fun blankStructuredLinesDoNotHideMovesOrTurnPartialMovesIntoWholeOnes() = runTest {
        val plant = history("Active",
            change(2, """"Lines":[null,{"Key":"PlacedIn","Args":[{"Text":"Reading room"}]},null]"""),
            change(5, """"lines":[{"key":"MovedFromTo","args":[{"text":"Reading room"},{"text":"Kitchen"}]},null]"""),
            // A null list is a legacy entry. It really did return here on the 9th.
            change(9, """"lines":null,"text":"Moved from Kitchen to Reading room""""),
            // The null argument has a position. Removing it would invent another move.
            change(11, """"lines":[{"key":"MovedFromTo","args":[{"text":"Reading room"},null,{"text":"Kitchen"}]}]"""),
            // A present array, even one containing only blank lines, wins over text.
            change(13, """"lines":[null],"text":"Removed from Reading room""""),
        )
        assertEquals(listOf(
            PlantSpotStay(day(9), true, null, SpotEnding.StillThere, emptyList()),
            PlantSpotStay(day(2), true, day(5), SpotEnding.MovedOn, emptyList()),
        ), plant.stays)
    }

    @Test
    fun theEndDayComesFromTheRealStatusLineAmongBlankSlotsNotALaterText() = runTest {
        val plant = history("Sold",
            change(3, """"text":"Placed in Reading room""""),
            change(7, """"lines":[null,{"key":"StatusChanged"},null]"""),
            change(10, """"lines":[null],"text":"Status: Sold (was Active)""""),
        )
        assertEquals(listOf(PlantSpotStay(day(3), true, day(7), SpotEnding.Sold, emptyList())), plant.stays)
    }

    @Test
    fun wrongTypesAreNotEmptySlotsOrLegacyEntries() = runTest {
        for (invalid in listOf("[17]", """{"key":"PlacedIn"}""")) {
            assertFailsWith<IllegalArgumentException> {
                history("Active", change(2, """"lines":$invalid,"text":"Placed in Reading room""""))
            }
        }
    }
}
