package app.stikling.core.today

import app.stikling.core.care.WateringForm
import app.stikling.core.model.Feed
import app.stikling.core.model.Plant
import app.stikling.core.settings.WaterCheck
import kotlinx.serialization.json.Json
import kotlin.test.*

class WaterPassChoiceTest {
    @Test fun noFeedIsDifferentFromNotPickingAndSurvivesAStoppedApp() {
        val own = Feed(id = "own", name = "Own")
        val rest = Feed(id = "rest", name = "Other")
        val row = PassRow(Plant("p"), WateringForm.TopWatered, null, 3, null, false, false, own)
        val choice = WaterPassChoice(roundFeed = rest.id)
        val options = listOf(own, rest)
        assertEquals(own, choice.feed(row, options))
        assertEquals(rest, choice.feed(row.copy(defaultFeed = null), options))
        val picked = choice.copy(overrides = mapOf("p" to null))
        assertNull(Json.decodeFromString<WaterPassChoice>(Json.encodeToString(picked)).feed(row, options))
        assertNull(choice.copy(overrides = mapOf("p" to "removed")).feed(row, options))
    }

    @Test fun methodSwitchesKeepBothAnswersAndCuttingsDoNotShareAPlantsTouch() {
        val choice = WaterPassChoice(dryByTouch = mapOf("plant:p" to true, "propagation:p" to false))
        val reading = RoundReading("r", 7)
        assertEquals(PassAnswer(true, null), choice.answer("plant:p", WaterCheck.Soil, reading, false, false))
        assertEquals(PassAnswer(false, 7), choice.answer("plant:p", WaterCheck.Meter, reading, false, false))
        assertEquals(PassAnswer(false, null), choice.answer("plant:p", WaterCheck.Soil, reading, false, true))
        assertEquals(PassAnswer(false, null), choice.answer("propagation:p", WaterCheck.Soil, null, false, false))
        assertNull(choice.answer("plant:q", WaterCheck.Meter, null, false, false))
    }
}
