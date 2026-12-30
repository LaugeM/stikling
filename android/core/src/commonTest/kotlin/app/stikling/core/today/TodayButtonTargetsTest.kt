package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlinx.datetime.*
import kotlin.test.*

class TodayButtonTargetsTest {
    private val day = LocalDate.parse("2026-11-01")
    private val zone = TimeZone.UTC
    private val plant = Plant("10000000-0000-4000-8000-000000000001", nickname = "Paper")
    private val sibling = plant.copy(id = "10000000-0000-4000-8000-000000000002", nickname = "Cork")
    private val room = Place(id = "10000000-0000-4000-8000-000000000003", name = "North")
    private val spot = room.copy(id = "10000000-0000-4000-8000-000000000004", name = "Desk", roomId = room.id)

    @Test fun roomIncludesSpotsButNotAbsentOrGonePlants() {
        val data = TodayData(places = Places(listOf(room, spot)), plants = listOf(plant.copy(placeId = spot.id), sibling,
            plant.copy(id = "10000000-0000-4000-8000-000000000005", placeId = room.id, livesElsewhere = true)))
        assertEquals(listOf(plant.id), LostWatering.selection(data, room.id).map { it.id })
        assertEquals(listOf(plant.id), LostWatering.selection(data, spot.id).map { it.id })
        assertEquals(2, LostWatering.selection(data, null).size)
    }

    @Test fun putOffAppliesOnlyToOneFlagAndPhotoRoundSkipsToFirstOfNextMonth() {
        val attention = Attention(reason = "Rotate", since = day)
        val data = TodayData(plants = listOf(plant.copy(attention = attention), sibling.copy(attention = attention)),
            settings = UserSettings(photoReminder = true))
        fun targets(d: TodayData) = TodayButtonTargets.of(d, TodaySections.forDay(d, day, zone).shown())
        val key = PutOffs.flag(plant.id, attention)
        assertEquals(Later(key), targets(data).later["attention:${plant.id}"])
        val changed = data.copy(putOffs = PutOffs(listOf(PutOff(id = PutOffs.id(key), key = key, until = day.plus(3, DateTimeUnit.DAY))), day))
        assertNull(targets(changed).later["attention:${plant.id}"])
        assertNotNull(targets(changed).later["attention:${sibling.id}"])
        assertEquals(LocalDate.parse("2026-12-01"), targets(changed).later["photoRound:photoRound"]?.skip?.until)
        assertEquals(listOf(1, 3, 7), TodayButtonTargets.days)
    }
}
