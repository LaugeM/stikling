package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlin.time.Instant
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

    @Test fun bringInPutOutAndWinterLightEachAnswerForTheirWholeList() {
        val patio = Place("out", name = "Patio", outdoors = true)
        val hall = Place("in", name = "Hall")
        val fern = plant.copy(placeId = patio.id, lowestTemperature = 2.0, likesLight = LightLevel.BrightIndirect)
        val bright = sibling.copy(placeId = hall.id, likesLight = LightLevel.DirectSun)
        val settings = UserSettings(firstFrost = "11-05", lastFrost = "04-20")
        val moved = TimelineEntry("m", bright.id, kind = TimelineKind.Change, occurredAt = Instant.parse("2025-09-01T12:00:00Z"),
            lines = listOf(HistoryLine("MovedFromTo", listOf(HistoryArg("Patio"), HistoryArg("Hall")))))
        val data = TodayData(plants = listOf(fern, bright), places = Places(listOf(patio, hall)), settings = settings,
            plantChanges = listOf(moved))
        fun sections(d: TodayData, on: LocalDate) = TodaySections.forDay(d, on, zone).shown()
        fun targets(d: TodayData, on: LocalDate) = TodayButtonTargets.of(d, sections(d, on))

        val autumn = LocalDate.parse("2026-11-01")
        val winter = checkNotNull(sections(data, autumn).winterLightSeason)
        val arranged = targets(data, autumn)
        val bring = arranged.later["bringIn:${TodayButtonTargets.SeasonRow}"]
        assertEquals(Skip(SkipKind.Year, "bring-in:2026", LocalDate.parse("2026-11-20")), bring?.skip)
        assertEquals("bring-in:2026", bring?.key)
        val light = arranged.later["winterLight:${TodayButtonTargets.SeasonRow}"]
        assertEquals("winter-light:${winter.start.year}", light?.key)
        assertEquals(Skip(SkipKind.Winter, light?.key.orEmpty(), winter.end.plusDays(1)), light?.skip)

        val spring = LocalDate.parse("2026-05-01")
        assertEquals(Skip(SkipKind.Year, "put-out:2026", LocalDate.parse("2026-05-19")),
            targets(data, spring).later["putOut:${TodayButtonTargets.SeasonRow}"]?.skip)

        // Once put off, the list goes until its day and no put-off is left on the targets for it
        val held = data.copy(putOffs = PutOffs(listOf(PutOff("o", "bring-in:2026", LocalDate.parse("2026-11-20"))), autumn))
        assertTrue(sections(held, autumn).bringInNow.isEmpty())
        assertNull(targets(held, autumn).later["bringIn:${TodayButtonTargets.SeasonRow}"])
        assertNotNull(targets(held, autumn).later["winterLight:${TodayButtonTargets.SeasonRow}"])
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
