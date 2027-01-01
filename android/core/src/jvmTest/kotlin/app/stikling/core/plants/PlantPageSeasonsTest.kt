package app.stikling.core.plants

import app.stikling.core.care.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

/** Real PlantReader.page, including its record selection, personal settings, timezone and plant switch. */
class PlantPageSeasonsTest {
    private val collection = RecordSpace(RecordOwner.Collection, "trial")
    private val person = RecordSpace(RecordOwner.Person, "reader")
    private val rows = mutableMapOf<RecordKey, RawRecord>()
    private fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private fun put(kind: String, n: Int, fields: String, space: RecordSpace = collection) {
        val raw = RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")
        rows[raw.key] = raw
    }
    private fun settings(enabled: Boolean, owner: RecordSpace = person) =
        put("settings", 90, """"wateringReminder":$enabled""", owner)

    private val store = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
        override suspend fun list(space: RecordSpace, kind: String) = rows.values.filter { it.key.space == space && it.key.kind == kind }
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
            list(space, kind).filter { it.key.id in ids }
        override suspend fun find(key: RecordKey) = rows[key]
    }
    private suspend fun page(
        n: Int = 1, zone: TimeZone = TimeZone.UTC, role: CollectionRole = CollectionRole.Viewer, who: String? = person.id,
    ) = assertNotNull(PlantReader(store, collection, zone).page(id(n), "en", who, role, LocalDate(2026, 12, 31)))

    private val dates = listOf("2025-08-25", "2025-09-03", "2025-09-13", "2025-09-25", "2025-10-10", "2025-10-30", "2025-11-23")
    private val both = WateringSeasons(DayRange(9, 12), DayRange(15, 24))
    private fun water(n: Int = 1, days: List<String> = dates, kind: String = "Watered") =
        days.forEachIndexed { index, day ->
            put("careLogs", n * 100 + index, """"plantId":"${id(n)}","occurredOn":"$day","kind":"$kind"""")
        }
    private fun plant(n: Int = 1, extra: String = "") = put("plants", n, """"nickname":"Fern$n"$extra""")
    private fun change(n: Int, day: String, text: String) =
        put("timeline", n, """"subjectId":"${id(1)}","kind":"Change","text":"$text","occurredAt":"$day"""")

    @Test fun profileShowsOverlappingPeriodsWithoutCareLogsOrReminders() = runTest {
        plant(extra = ""","notLogged":[null,{"from":"2020-12-01","to":"2020-12-08","other":1},
            {"from":"2020-12-04","to":"2020-12-09","future":2}]""")
        fun day(n: Int) = LocalDate(2020, 12, n)
        assertEquals(listOf(NotLoggedStretch(day(1), day(8)), NotLoggedStretch(day(4), day(9))), page().notLogged)
        plant(extra = ""","notLogged":null""")
        assertTrue(page().notLogged.isEmpty())
    }

    @Test fun ownHistoryHasBothRangesForEveryRoleAndTheHemisphereComesFromTheDevice() = runTest {
        plant(); settings(true); water()
        for (role in CollectionRole.entries) assertEquals(both, page(zone = TimeZone.of("Europe/Copenhagen"), role = role).wateringSeasons)
        assertEquals(WateringSeasons(both.darker, both.brighter), page(zone = TimeZone.of("Australia/Sydney")).wateringSeasons)
    }

    @Test fun sameBoundsAreRetainedAndCurrentPotOrMediumSelectsTheWording() = runTest {
        plant(); settings(true)
        val daily = (18..24).map { "2025-09-$it" }
        water(days = daily)
        val one = WateringSeasons(DayRange(1, 1), DayRange(1, 1))
        assertEquals(one, page().wateringSeasons)
        assertEquals(WateringForm.TopWatered, page().form)
        plant(extra = ""","innerPotId":"${id(44)}"""")
        put("pots", 44, """"selfWatering":"Wick"""")
        assertEquals(WateringForm.Reservoir, page().form)
        plant(extra = ""","medium":"Water""""); water(days = daily, kind = "ToppedUp")
        assertEquals(WateringForm.InWater, page().form)
        assertEquals(one, page().wateringSeasons)
    }

    @Test fun neitherInsufficientHistoryNorSwitchingPlantReusesAnotherPlantsRanges() = runTest {
        settings(true); plant(); water(); plant(2)
        water(2, dates.dropLast(1))
        assertEquals(both, page(1).wateringSeasons)
        assertNull(page(2).wateringSeasons)
        // The extra row is deleted: it still isn't a third dark gap, even if it mentions both plants.
        put("careLogs", 250, """"plantId":"${id(2)}","notes":"${id(1)}","occurredOn":"${dates.last()}","deletedAt":"2025-12-01T10:00:00Z"""")
        assertNull(page(2).wateringSeasons)
        water(2, dates)
        assertEquals(both, page(2).wateringSeasons)
    }

    @Test fun growLightOnTheMergedSpotOrItsRoomHidesTheLineButASiblingsLightDoesNot() = runTest {
        plant(extra = ""","placeId":"${id(11)}""""); water(); settings(true)
        put("places", 10, """"name":"Room"""")
        put("places", 11, """"mergedIntoId":"${id(12)}","deletedAt":"2025-06-01T12:00:00Z"""")
        put("places", 12, """"name":"Shelf","roomId":"${id(10)}"""")
        put("places", 13, """"name":"Other shelf","roomId":"${id(10)}"""")
        for (lit in listOf(10,11,12)) {
            put("growLights", 20, """"placeId":"${id(lit)}"""")
            assertNull(page().wateringSeasons)
        }
        put("growLights", 20, """"placeId":"${id(13)}"""")
        assertEquals(both, page().wateringSeasons)
        put("growLights", 20, """"placeId":"${id(10)}","deletedAt":"2025-05-01T12:00:00Z"""")
        assertEquals(both, page().wateringSeasons)
    }

    @Test fun closedRestUsesItsLocalDayRatherThanUtcAndAnOpenRestUsesThePlantsChosenSince() = runTest {
        plant(); water(); settings(true)
        change(30, "2025-11-22T23:30:00Z", "Went dormant")
        change(31, "2025-11-26T14:00:00Z", "Woke up from dormancy")
        // The rest started at the end of the last gap in Copenhagen, but inside that gap in UTC.
        assertEquals(both, page(zone = TimeZone.of("Europe/Copenhagen")).wateringSeasons)
        assertNull(page(zone = TimeZone.UTC).wateringSeasons)
        plant(extra = ""","dormantSince":"2025-11-19"""")
        assertNull(page(zone = TimeZone.of("Europe/Copenhagen")).wateringSeasons)
    }

    @Test fun aMeasurementOrVisitWhoseNoteMentionsDormancyIsNotADormancyChange() = runTest {
        plant(); water(); settings(true)
        change(31, "2025-11-25T10:00:00Z", "Woke up from dormancy")
        for (event in listOf("Measured", "LookedOver")) {
            put("timeline", 30, """"subjectId":"${id(1)}","kind":"Change","event":"$event","text":"Went dormant","occurredAt":"2025-10-25T12:00:00Z"""")
            assertEquals(both, page().wateringSeasons)
        }
    }

    @Test fun awayAndUnloggedGapsAndAHistoryStartingOverDoNotSupplyASeason() = runTest {
        plant(); water(); settings(true)
        put("awayStretches", 26, """"from":"2025-11-10","until":"2025-11-15"""")
        assertNull(page().wateringSeasons)
        put("awayStretches", 26, """"deletedAt":"2025-12-01T10:00:00Z"""")
        assertEquals(both, page().wateringSeasons)
        plant(extra = ""","notLogged":[null,{"from":"2025-11-10","to":"2025-11-15"}]""")
        assertNull(page().wateringSeasons)
        plant(extra = ""","wateringSince":"2025-08-26"""")
        assertNull(page().wateringSeasons)
    }

    @Test fun bothSwitchesAndInCollectionAreRequiredWithoutWritingEitherSetting() = runTest {
        plant(); water()
        settings(true, MainSpaces.person)
        assertNull(page().wateringSeasons, "another person's settings are not the reader's")
        assertEquals(both, page(who = null).wateringSeasons)
        settings(true)
        assertEquals(both, page().wateringSeasons)
        settings(false)
        assertNull(page().wateringSeasons)
        settings(true)
        for (change in listOf(""""wateringReminder":false""", """"status":"Sold"""", """"pottedWithPlantId":"${id(3)}"""", """"livesElsewhere":true""")) {
            plant(extra = ",$change")
            assertNull(page().wateringSeasons)
        }
    }
}
