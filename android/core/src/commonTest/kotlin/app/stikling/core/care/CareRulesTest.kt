package app.stikling.core.care

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class CareRulesTest {
    private val utc = TimeZone.UTC
    private val dec20 = LocalDate(2026, 12, 20)

    private fun day(offset: Int) = dec20.plusDays(offset)

    private fun stretch(from: Int, until: Int, kind: AwayKind = AwayKind.Away, deleted: Boolean = false) =
        AwayStretch(
            id = "stretch-$from-$until-$kind",
            from = day(from),
            until = day(until),
            kind = kind,
            deletedAt = if (deleted) Instant.parse("2026-01-01T00:00:00Z") else null,
        )

    private fun plant(
        id: String = "plant",
        season: GrowingSeason? = null,
        name: String = "",
        dormantSince: LocalDate? = null,
        waterAt: Int? = null,
        wateringSince: LocalDate? = null,
        notLogged: List<NotLoggedStretch> = emptyList(),
        inCollection: Boolean = true,
        deleted: Boolean = false,
    ) = PlantCareSubject(
        id = id,
        growingSeason = season,
        dormantSince = dormantSince,
        waterAt = waterAt,
        wateringSince = wateringSince,
        notLogged = notLogged,
        inCollection = inCollection,
        deletedAt = if (deleted) Instant.parse("2026-01-01T00:00:00Z") else null,
        displayName = name,
    )

    private fun log(
        plant: PlantCareSubject,
        on: LocalDate,
        kind: CareKind = CareKind.Watered,
        moisture: Int? = null,
        createdAt: Instant = Instant.parse("2026-01-01T00:00:00Z"),
        deleted: Boolean = false,
    ) = CareLog(
        id = "log-$on-$kind-$moisture",
        plantId = plant.id,
        occurredOn = on,
        kind = kind,
        moisture = moisture,
        createdAt = createdAt,
        deletedAt = if (deleted) Instant.parse("2026-01-02T00:00:00Z") else null,
    )

    // Waterings starting on a day and then each gap after the one before
    private fun waterings(plant: PlantCareSubject, first: LocalDate, vararg gaps: Int): List<CareLog> {
        val logs = mutableListOf(log(plant, first))
        var on = first
        for (gap in gaps) {
            on = on.plusDays(gap)
            logs.add(log(plant, on))
        }
        return logs
    }

    private fun change(
        plant: PlantCareSubject,
        on: LocalDate,
        text: String,
        kind: TimelineKind = TimelineKind.Change,
        subjectType: SubjectType = SubjectType.Plant,
        subjectId: String = plant.id,
        deleted: Boolean = false,
        occurredAt: Instant = on.atStartOfDayIn(utc),
    ) = TimelineEntry(
        id = "entry-$on-$text",
        subjectId = subjectId,
        subjectType = subjectType,
        kind = kind,
        text = text,
        occurredAt = occurredAt,
        deletedAt = if (deleted) Instant.parse("2026-01-02T00:00:00Z") else null,
    )

    // AwayTime

    @Test
    fun stretchIsOnFromItsFirstDayUpToTheDayBack() {
        val s = stretch(0, 5)
        assertFalse(s.isOn(day(-1)))
        assertTrue(s.isOn(day(0)))
        assertTrue(s.isOn(day(4)))
        assertFalse(s.isOn(day(5)))
    }

    @Test
    fun overlappingAndTouchingStretchesAreOneSpan() {
        val spans = AwayTime.spans(
            listOf(stretch(10, 12), stretch(0, 5), stretch(3, 8), stretch(8, 9), stretch(20, 22)),
        )
        assertEquals(3, spans.size)
        assertEquals(day(0), spans[0].from)
        assertEquals(day(9), spans[0].until)
        assertEquals(3, spans[0].stretches.size)
        assertEquals(day(10), spans[1].from)
        assertEquals(day(12), spans[1].until)
        assertEquals(day(22), spans[2].until)
    }

    @Test
    fun quietTimeTouchingATripIsItsOwnSpan() {
        val stretches = listOf(stretch(0, 10), stretch(10, 17, AwayKind.Quiet))
        val spans = AwayTime.spans(stretches)
        assertEquals(2, spans.size)
        assertEquals(AwayKind.Quiet, AwayTime.current(stretches, day(10))?.kind)
    }

    @Test
    fun touchingJoinsOnlyTheSameKind() {
        // Same kind touching joins into one span
        val joined = AwayTime.spans(listOf(stretch(0, 5, AwayKind.Quiet), stretch(5, 8, AwayKind.Quiet)))
        assertEquals(1, joined.size)
        assertEquals(AwayKind.Quiet, joined[0].kind)
        // Different kinds touching stay two spans
        val split = AwayTime.spans(listOf(stretch(0, 5), stretch(5, 8, AwayKind.Quiet)))
        assertEquals(2, split.size)
        // Overlapping different kinds join, and the span is away when any stretch is
        val overlapped = AwayTime.spans(listOf(stretch(0, 6, AwayKind.Quiet), stretch(5, 8)))
        assertEquals(1, overlapped.size)
        assertEquals(AwayKind.Away, overlapped[0].kind)
    }

    @Test
    fun stretchInsideAnotherDoesNotShortenTheSpan() {
        val span = AwayTime.spans(listOf(stretch(0, 10), stretch(2, 4))).single()
        assertEquals(day(10), span.until)
    }

    @Test
    fun deletedStretchesAreIgnored() {
        assertTrue(AwayTime.spans(listOf(stretch(0, 5, deleted = true))).isEmpty())
        assertNull(AwayTime.current(listOf(stretch(0, 5, deleted = true)), day(0)))
        // A deleted one in between doesn't join the two around it
        assertEquals(
            2,
            AwayTime.spans(listOf(stretch(0, 5), stretch(4, 9, deleted = true), stretch(8, 10))).size,
        )
    }

    @Test
    fun currentIsTheSpanOnToday() {
        val stretches = listOf(stretch(0, 5), stretch(5, 7))
        assertNull(AwayTime.current(stretches, day(-1)))
        assertEquals(day(0), AwayTime.current(stretches, day(0))?.from)
        assertEquals(day(7), AwayTime.current(stretches, day(6))?.until)
        assertNull(AwayTime.current(stretches, day(7)))
        assertTrue(AwayTime.isOn(stretches, day(5)))
        assertFalse(AwayTime.isOn(stretches, day(7)))
    }

    @Test
    fun upcomingIsTheNextAwaySpanStartingWithinAWeek() {
        val stretches = listOf(stretch(3, 9), stretch(30, 33))
        assertEquals(day(3), AwayTime.upcoming(stretches, day(0))?.from)
        assertEquals(day(3), AwayTime.upcoming(stretches, day(-4))?.from)
        // Not before the week is out, not once it has started
        assertNull(AwayTime.upcoming(stretches, day(-5)))
        assertNull(AwayTime.upcoming(stretches, day(3)))
        assertEquals(day(30), AwayTime.upcoming(stretches, day(25))?.from)
        // A quiet stretch is never upcoming
        assertNull(AwayTime.upcoming(listOf(stretch(3, 9, AwayKind.Quiet)), day(0)))
    }

    @Test
    fun backDayShowsForTheDayItselfAndTheTwoAfter() {
        val stretches = listOf(stretch(0, 10))
        val back = day(10)
        assertNull(AwayTime.backDay(stretches, day(9)))
        assertEquals(back, AwayTime.backDay(stretches, back))
        assertEquals(back, AwayTime.backDay(stretches, day(11)))
        assertEquals(back, AwayTime.backDay(stretches, day(12)))
        assertNull(AwayTime.backDay(stretches, day(13)))
    }

    @Test
    fun noDayBackWhileAnotherSpanIsOn() {
        val stretches = listOf(stretch(0, 10), stretch(12, 20))
        assertEquals(day(10), AwayTime.backDay(stretches, day(11)))
        assertNull(AwayTime.backDay(stretches, day(12)))
    }

    @Test
    fun backDayIsTheLatestOneAndQuietStretchesHaveOneToo() {
        val stretches = listOf(stretch(0, 5), stretch(7, 9, AwayKind.Quiet))
        assertEquals(day(9), AwayTime.backDay(stretches, day(10)))
        assertEquals(day(5), AwayTime.backDay(stretches, day(6)))
        assertNull(AwayTime.backDay(listOf(stretch(0, 5, deleted = true)), day(5)))
    }

    @Test
    fun tripLeavesOutQuietTimeThatTouchesIt() {
        val span = AwayTime.spans(listOf(stretch(0, 8, AwayKind.Quiet), stretch(7, 20))).single()
        assertEquals(day(0), span.from)
        assertEquals(day(20), span.until)
        assertEquals(day(7), span.trip.from)
        assertEquals(day(20), span.trip.until)
        assertEquals(AwayKind.Away, span.trip.kind)
    }

    @Test
    fun tripIsTheSpanItselfWithoutAwayStretches() {
        val span = AwayTime.spans(listOf(stretch(0, 8, AwayKind.Quiet))).single()
        assertEquals(span, span.trip)
    }

    @Test
    fun leavesOutOnlyWhenTheGapOverlapsAnUnwateredStretch() {
        val away = listOf(stretch(10, 20))
        val noWaterings = emptyList<LocalDate>()
        // Touching a stretch doesn't overlap it
        assertFalse(AwayTime.leavesOut(away, noWaterings, day(5), day(10)))
        assertFalse(AwayTime.leavesOut(away, noWaterings, day(20), day(25)))
        // Overlapping with no watering inside leaves the gap out
        assertTrue(AwayTime.leavesOut(away, noWaterings, day(5), day(15)))
        // A watering inside the stretch means it was looked after, so the gap counts
        assertFalse(AwayTime.leavesOut(away, listOf(day(12)), day(5), day(15)))
        // A watering on the boundary is not inside
        assertTrue(AwayTime.leavesOut(away, listOf(day(10)), day(5), day(15)))
        // Deleted stretches are ignored
        assertFalse(AwayTime.leavesOut(listOf(stretch(10, 20, deleted = true)), noWaterings, day(5), day(15)))
    }

    // Seasons

    @Test
    fun hemisphereComesFromTheZone() {
        // No summer time in January, so the offset says nothing about the hemisphere.
        // Named zones need the runtime's time zone database, which not every JS runtime has;
        // the named-zone cases are in CareNamedZonesJvmTest.
        assertEquals(Hemisphere.Northern, Seasons.hemisphereOf(TimeZone.UTC, 2026))
        assertEquals(Hemisphere.Northern, Seasons.hemisphereOf(TimeZone.of("GMT"), 2026))
        assertEquals(Hemisphere.Northern, Seasons.hemisphereOf(TimeZone.of("-05:00"), 2026))
        assertEquals(Hemisphere.Northern, Seasons.hemisphereOf(TimeZone.of("+14:00"), 2026))
    }

    @Test
    fun daysShortenFromJuneToDecemberInTheNorth() {
        assertFalse(Seasons.daysShortening(LocalDate(2026, 6, 20), Hemisphere.Northern))
        assertTrue(Seasons.daysShortening(LocalDate(2026, 6, 21), Hemisphere.Northern))
        assertTrue(Seasons.daysShortening(LocalDate(2026, 12, 20), Hemisphere.Northern))
        assertFalse(Seasons.daysShortening(LocalDate(2026, 12, 21), Hemisphere.Northern))
        // The other half of the year in the south
        assertTrue(Seasons.daysShortening(LocalDate(2026, 6, 20), Hemisphere.Southern))
        assertFalse(Seasons.daysShortening(LocalDate(2026, 6, 21), Hemisphere.Southern))
        assertFalse(Seasons.daysShortening(LocalDate(2026, 12, 20), Hemisphere.Southern))
        assertTrue(Seasons.daysShortening(LocalDate(2026, 12, 21), Hemisphere.Southern))
    }

    @Test
    fun brighterHalfRunsBetweenTheEquinoxes() {
        assertFalse(Seasons.inBrighterHalf(LocalDate(2026, 3, 20), Hemisphere.Northern))
        assertTrue(Seasons.inBrighterHalf(LocalDate(2026, 3, 21), Hemisphere.Northern))
        assertTrue(Seasons.inBrighterHalf(LocalDate(2026, 9, 20), Hemisphere.Northern))
        assertFalse(Seasons.inBrighterHalf(LocalDate(2026, 9, 21), Hemisphere.Northern))
        assertTrue(Seasons.inBrighterHalf(LocalDate(2026, 3, 20), Hemisphere.Southern))
        assertFalse(Seasons.inBrighterHalf(LocalDate(2026, 3, 21), Hemisphere.Southern))
        assertFalse(Seasons.inBrighterHalf(LocalDate(2026, 9, 20), Hemisphere.Southern))
        assertTrue(Seasons.inBrighterHalf(LocalDate(2026, 9, 21), Hemisphere.Southern))
    }

    @Test
    fun sameTimeOfYearWrapsRoundNewYear() {
        assertTrue(Seasons.sameTimeOfYear(LocalDate(2026, 12, 20), LocalDate(2027, 1, 5)))
        assertTrue(Seasons.sameTimeOfYear(LocalDate(2025, 6, 15), LocalDate(2026, 6, 15)))
        assertFalse(Seasons.sameTimeOfYear(LocalDate(2026, 12, 1), LocalDate(2027, 2, 1)))
        assertFalse(Seasons.sameTimeOfYear(LocalDate(2026, 1, 1), LocalDate(2026, 6, 1)))
        assertTrue(Seasons.sameTimeOfYear(LocalDate(2026, 12, 20), LocalDate(2027, 1, 5), withinDays = 16))
        assertFalse(Seasons.sameTimeOfYear(LocalDate(2026, 12, 20), LocalDate(2027, 1, 5), withinDays = 15))
    }

    // DormantPeriods

    @Test
    fun periodsComeFromTheHistoryLines() {
        val plant = plant()
        val timeline = listOf(
            change(plant, LocalDate(2025, 11, 1), "Moved to Kitchen\nWent dormant"),
            change(plant, LocalDate(2026, 3, 1), "Woke up from dormancy"),
            // Another plant's entry says nothing about this plant
            change(plant, LocalDate(2026, 5, 1), "Went dormant", subjectId = "other"),
        )
        val periods = DormantPeriods.of(plant, timeline, utc)
        assertEquals(listOf(LocalDate(2025, 11, 1)), periods.starts)
        assertFalse(periods.contains(LocalDate(2025, 10, 31)))
        assertTrue(periods.contains(LocalDate(2025, 11, 1)))
        assertTrue(periods.contains(LocalDate(2026, 1, 15)))
        assertTrue(periods.contains(LocalDate(2026, 3, 1)))
        assertFalse(periods.contains(LocalDate(2026, 3, 2)))
        assertFalse(periods.contains(LocalDate(2026, 6, 1)))
    }

    @Test
    fun linesAreTrimmedAndAnOpenPeriodIsDroppedWhenNotDormant() {
        val plant = plant()
        val timeline = listOf(
            change(plant, LocalDate(2026, 1, 10), "  Went dormant  \nSomething else"),
        )
        val periods = DormantPeriods.of(plant, timeline, utc)
        assertTrue(periods.starts.isEmpty())
        assertFalse(periods.contains(LocalDate(2026, 2, 1)))
    }

    @Test
    fun dormantSinceStartsAnOpenPeriod() {
        val plant = plant(dormantSince = LocalDate(2026, 10, 1))
        val periods = DormantPeriods.of(plant, emptyList(), utc)
        assertEquals(listOf(LocalDate(2026, 10, 1)), periods.starts)
        assertFalse(periods.contains(LocalDate(2026, 9, 30)))
        assertTrue(periods.contains(LocalDate(2026, 10, 1)))
        assertTrue(periods.contains(LocalDate(2027, 1, 1)))
    }

    @Test
    fun theLocalDayIsReadInTheGivenZone() {
        val plant = plant()
        val timeline = listOf(
            change(plant, LocalDate(2026, 1, 1), "Went dormant", occurredAt = Instant.parse("2026-01-01T02:00:00Z")),
            change(plant, LocalDate(2026, 1, 2), "Woke up from dormancy", occurredAt = Instant.parse("2026-01-02T02:00:00Z")),
        )
        // Five hours behind UTC it is still the evening of 31 December. A fixed offset is used
        // because not every JS runtime has a time zone database; the named-zone case is in
        // CareNamedZonesJvmTest.
        assertEquals(
            listOf(LocalDate(2025, 12, 31)),
            DormantPeriods.of(plant, timeline, TimeZone.of("-05:00")).starts,
        )
        assertEquals(listOf(LocalDate(2026, 1, 1)), DormantPeriods.of(plant, timeline, utc).starts)
    }

    @Test
    fun deletedNonChangeAndOtherSubjectEntriesAreIgnored() {
        val plant = plant()
        val on = LocalDate(2026, 1, 10)
        val timeline = listOf(
            change(plant, on, "Went dormant", deleted = true),
            change(plant, on, "Went dormant", kind = TimelineKind.Note),
            change(plant, on, "Went dormant", subjectType = SubjectType.Propagation),
            change(plant, on, "Went dormant", subjectId = "other"),
            change(plant, on.plusDays(1), "Went dormant"),
            change(plant, on.plusDays(2), "Woke up from dormancy"),
        )
        assertEquals(listOf(on.plusDays(1)), DormantPeriods.of(plant, timeline, utc).starts)
    }

    @Test
    fun aSecondWentDormantLineDoesNotMoveAnOpenPeriod() {
        val plant = plant()
        val timeline = listOf(
            change(plant, LocalDate(2026, 1, 10), "Went dormant"),
            change(plant, LocalDate(2026, 2, 10), "Went dormant"),
            change(plant, LocalDate(2026, 3, 10), "Woke up from dormancy"),
        )
        val periods = DormantPeriods.of(plant, timeline, utc)
        assertEquals(listOf(LocalDate(2026, 1, 10)), periods.starts)
        assertTrue(periods.contains(LocalDate(2026, 2, 15)))
        assertFalse(periods.contains(LocalDate(2026, 3, 11)))
    }

    // RestSeason

    @Test
    fun defaultWindowStartsOnTheDayForTheSeasonAndHemisphere() {
        val cases = listOf(
            Triple(GrowingSeason.Summer, Hemisphere.Northern, LocalDate(2026, 11, 1)),
            Triple(GrowingSeason.Summer, Hemisphere.Southern, LocalDate(2026, 5, 1)),
            Triple(GrowingSeason.Winter, Hemisphere.Northern, LocalDate(2026, 6, 1)),
            Triple(GrowingSeason.Winter, Hemisphere.Southern, LocalDate(2026, 12, 1)),
        )
        for ((season, hemisphere, expected) in cases) {
            val plant = plant(season = season)
            assertNull(RestSeason.windowStart(plant, DormantPeriods.NONE, hemisphere, expected.plusDays(-1)))
            assertEquals(expected, RestSeason.windowStart(plant, DormantPeriods.NONE, hemisphere, expected))
            assertEquals(
                expected,
                RestSeason.windowStart(plant, DormantPeriods.NONE, hemisphere, expected.plusDays(RestSeason.WINDOW_DAYS - 1)),
            )
            assertNull(
                RestSeason.windowStart(plant, DormantPeriods.NONE, hemisphere, expected.plusDays(RestSeason.WINDOW_DAYS)),
            )
        }
    }

    @Test
    fun windowCanCrossNewYear() {
        val plant = plant(season = GrowingSeason.Summer)
        assertEquals(
            LocalDate(2025, 11, 1),
            RestSeason.windowStart(plant, DormantPeriods.NONE, Hemisphere.Northern, LocalDate(2026, 1, 15)),
        )
        assertEquals(
            LocalDate(2026, 11, 1),
            RestSeason.windowStart(plant, DormantPeriods.NONE, Hemisphere.Northern, LocalDate(2026, 12, 31)),
        )
        assertNull(RestSeason.windowStart(plant, DormantPeriods.NONE, Hemisphere.Northern, LocalDate(2026, 7, 1)))
    }

    @Test
    fun plantsThatDoNotRestAreNeverAsked() {
        val today = LocalDate(2026, 11, 20)
        assertNull(RestSeason.windowStart(plant(season = GrowingSeason.NoRest), DormantPeriods.NONE, Hemisphere.Northern, today))
        assertNull(RestSeason.windowStart(plant(season = null), DormantPeriods.NONE, Hemisphere.Northern, today))
    }

    @Test
    fun anEarlyRestMovesNextYearsWindowEarlier() {
        val plant = plant(season = GrowingSeason.Summer, dormantSince = LocalDate(2025, 10, 20))
        val periods = DormantPeriods.of(plant, emptyList(), utc)
        // 20 October minus 14 days
        assertNull(RestSeason.windowStart(plant, periods, Hemisphere.Northern, LocalDate(2026, 10, 5)))
        assertEquals(
            LocalDate(2026, 10, 6),
            RestSeason.windowStart(plant, periods, Hemisphere.Northern, LocalDate(2026, 10, 6)),
        )
    }

    @Test
    fun aLateRestDoesNotMoveTheWindowLater() {
        val plant = plant(season = GrowingSeason.Summer, dormantSince = LocalDate(2026, 1, 20))
        val periods = DormantPeriods.of(plant, emptyList(), utc)
        assertEquals(
            LocalDate(2026, 11, 1),
            RestSeason.windowStart(plant, periods, Hemisphere.Northern, LocalDate(2026, 11, 1)),
        )
    }

    @Test
    fun aRestFarFromItsSeasonIsLeftOut() {
        val plant = plant(season = GrowingSeason.Summer, dormantSince = LocalDate(2026, 7, 10))
        val periods = DormantPeriods.of(plant, emptyList(), utc)
        assertNull(RestSeason.windowStart(plant, periods, Hemisphere.Northern, LocalDate(2026, 10, 20)))
        assertEquals(
            LocalDate(2026, 11, 1),
            RestSeason.windowStart(plant, periods, Hemisphere.Northern, LocalDate(2026, 11, 1)),
        )
    }

    @Test
    fun windowStartingOn29FebruaryUsesThe28thInOtherYears() {
        val plant = plant(season = GrowingSeason.Summer, dormantSince = LocalDate(2024, 3, 14))
        val periods = DormantPeriods.of(plant, emptyList(), utc)
        assertEquals(
            LocalDate(2026, 2, 28),
            RestSeason.windowStart(plant, periods, Hemisphere.Southern, LocalDate(2026, 3, 1)),
        )
        assertEquals(
            LocalDate(2028, 2, 29),
            RestSeason.windowStart(plant, periods, Hemisphere.Southern, LocalDate(2028, 2, 29)),
        )
    }

    @Test
    fun askNowListsPlantsInTheirWindowByName() {
        val today = LocalDate(2026, 11, 20)
        val b = plant(id = "b", season = GrowingSeason.Summer, name = "Bravo")
        val a = plant(id = "a", season = GrowingSeason.Summer, name = "alpha")
        val summer = plant(id = "s", season = GrowingSeason.Winter, name = "Summer grower")
        val none = plant(id = "n", season = null, name = "No season")

        val asked = RestSeason.askNow(listOf(b, summer, none, a), { DormantPeriods.NONE }, Hemisphere.Northern, today)

        assertEquals(listOf(a, b), asked.map { it.first })
        assertTrue(asked.all { it.second == LocalDate(2026, 11, 1) })
    }

    @Test
    fun askNowLeavesOutPlantsThatAreDormantGoneOrDeleted() {
        val today = LocalDate(2026, 11, 20)
        val dormant = plant(id = "d", season = GrowingSeason.Summer, name = "Dormant", dormantSince = LocalDate(2026, 11, 10))
        val gone = plant(id = "g", season = GrowingSeason.Summer, name = "Gone", inCollection = false)
        val deleted = plant(id = "x", season = GrowingSeason.Summer, name = "Deleted", deleted = true)
        val kept = plant(id = "k", season = GrowingSeason.Summer, name = "Kept")

        val asked = RestSeason.askNow(listOf(dormant, gone, deleted, kept), { DormantPeriods.NONE }, Hemisphere.Northern, today)

        assertEquals(listOf(kept), asked.map { it.first })
    }

    @Test
    fun askNowSkipsAPlantThatAlreadyWentDormantThisSeason() {
        val today = LocalDate(2026, 11, 20)
        val plant = plant(season = GrowingSeason.Summer)
        val timeline = listOf(
            change(plant, LocalDate(2026, 11, 5), "Went dormant"),
            change(plant, LocalDate(2026, 11, 12), "Woke up from dormancy"),
        )
        val periods = DormantPeriods.of(plant, timeline, utc)
        assertTrue(RestSeason.askNow(listOf(plant), { periods }, Hemisphere.Northern, today).isEmpty())
    }

    @Test
    fun askNowAsksAgainWhenTheLastDormancyWasBeforeTheWindow() {
        val today = LocalDate(2026, 11, 20)
        val plant = plant(season = GrowingSeason.Summer)
        val timeline = listOf(
            change(plant, LocalDate(2025, 10, 20), "Went dormant"),
            change(plant, LocalDate(2026, 3, 1), "Woke up from dormancy"),
        )
        val periods = DormantPeriods.of(plant, timeline, utc)
        val asked = RestSeason.askNow(listOf(plant), { periods }, Hemisphere.Northern, today)
        // Learned from 20 October minus 14 days: 6 October
        assertEquals(LocalDate(2026, 10, 6), asked.single().second)
    }

    // WateringGuess

    @Test
    fun stillWetWaitsAQuarterOfTheUsualDaysRoundedAwayFromZero() {
        assertEquals(1, WateringGuess.stillWetWait(2))
        assertEquals(2, WateringGuess.stillWetWait(6))
        assertEquals(3, WateringGuess.stillWetWait(10))
        assertEquals(2, WateringGuess.stillWetWait(7))
        assertEquals(1, WateringGuess.stillWetWait(1))
        assertEquals(1, WateringGuess.stillWetWait(0))
    }

    @Test
    fun byTrendSaysWhenAFallingLineReachesTheLevel() {
        val on = LocalDate(2026, 5, 4)
        // One point a day from 7 reaches 3 in four days
        assertEquals(LocalDate(2026, 5, 8), WateringGuess.byTrend(on, 7, 3, -1.0))
        // Never before the day after
        assertEquals(LocalDate(2026, 5, 5), WateringGuess.byTrend(on, 7, 3, -50.0))
        // Flat, rising, or only off zero by rounding: no day from the trend, and no overflow
        assertNull(WateringGuess.byTrend(on, 7, 3, 0.0))
        assertNull(WateringGuess.byTrend(on, 7, 3, 0.5))
        assertNull(WateringGuess.byTrend(on, 7, 3, -1e-12))
        assertNull(WateringGuess.byTrend(on, 7, 3, -Double.MIN_VALUE))
        assertNull(WateringGuess.byTrend(on, 7, 3, Double.NaN))
        // Up to a year ahead is still trusted
        assertEquals(
            on.plusDays(WateringGuess.MAX_TREND_DAYS),
            WateringGuess.byTrend(on, 7, 3, -4.0 / WateringGuess.MAX_TREND_DAYS),
        )
        assertNull(WateringGuess.byTrend(on, 7, 3, -4.0 / (WateringGuess.MAX_TREND_DAYS + 1)))
    }

    @Test
    fun wateringsCountKindsThatAddWaterAndADayOnce() {
        val plant = plant()
        val start = LocalDate(2026, 3, 16)
        val logs = listOf(
            log(plant, start, CareKind.Watered),
            log(plant, start, CareKind.Fertilised),
            log(plant, start.plusDays(7), CareKind.Fertilised),
            log(plant, start.plusDays(14), CareKind.Flushed),
            log(plant, start.plusDays(21), CareKind.ToppedUp),
            log(plant, start.plusDays(21), CareKind.Watered),
            log(plant, start.plusDays(22), CareKind.Pruned),
            log(plant, start.plusDays(23), CareKind.Rotated),
            log(plant, start.plusDays(24), CareKind.Watered, deleted = true),
            log(plant(id = "other"), start.plusDays(25)),
        )
        assertEquals(
            listOf(start, start.plusDays(7), start.plusDays(14), start.plusDays(21)),
            WateringGuess.waterings(plant, logs),
        )
    }

    @Test
    fun gapsLeaveOutStretchesNotLogged() {
        val plant = plant(notLogged = listOf(NotLoggedStretch(LocalDate(2026, 3, 10), LocalDate(2026, 3, 20))))
        val logs = waterings(plant, LocalDate(2026, 3, 1), 7, 7, 7, 7)
        // Waterings on 03-01, 03-08, 03-15, 03-22, 03-29; the two gaps across the stretch go
        assertEquals(
            listOf(LocalDate(2026, 3, 1) to 7, LocalDate(2026, 3, 22) to 7),
            WateringGuess.gaps(plant, logs, emptyList()),
        )
    }

    @Test
    fun gapsLeaveOutAStretchAwayWithoutAWateringInside() {
        val plant = plant()
        val logs = waterings(plant, LocalDate(2026, 3, 1), 7, 7, 7, 7)
        val away = listOf(AwayStretch(id = "away", from = LocalDate(2026, 3, 23), until = LocalDate(2026, 3, 25)))
        // The last gap crosses the stretch and no watering falls inside it
        assertEquals(
            listOf(LocalDate(2026, 3, 1) to 7, LocalDate(2026, 3, 8) to 7, LocalDate(2026, 3, 15) to 7),
            WateringGuess.gaps(plant, logs, away),
        )
        // A watering inside the stretch, e.g. by a plant-sitter, keeps the gaps
        val sitter = logs + log(plant, LocalDate(2026, 3, 24))
        assertEquals(5, WateringGuess.gaps(plant, sitter, away).size)
    }

    @Test
    fun seasonFactorNeedsEightRatiosFromTwoPlants() {
        fun plantWithGaps(aprilGaps: Int, otherGaps: Int): Pair<PlantCareSubject, List<Pair<LocalDate, Int>>> {
            val gaps = mutableListOf<Pair<LocalDate, Int>>()
            for (i in 0 until aprilGaps) gaps.add(LocalDate(2025 + i % 2, 4, 1 + i) to 12)
            for (i in 0 until otherGaps) gaps.add(LocalDate(2025, 8, 1 + i) to 10)
            return plant(name = "P") to gaps
        }

        val four = List(4) { plantWithGaps(2, 4) }

        // 4 plants x 2 gaps in April, each 12 days against a usual of 10
        assertEquals(1.2, WateringSeasonFactor.forMonth(four, 4))
        // Three plants make only six ratios
        assertNull(WateringSeasonFactor.forMonth(four.take(3), 4))
        // Plants with fewer than six gaps are left out
        assertNull(WateringSeasonFactor.forMonth(four.take(3) + listOf(plantWithGaps(2, 3), plantWithGaps(2, 1)), 4))
        // One plant with plenty of April gaps is not enough
        assertNull(WateringSeasonFactor.forMonth(listOf(plantWithGaps(8, 4)), 4))
        // No ratios for a month nobody watered in
        assertNull(WateringSeasonFactor.forMonth(four, 1))
    }

    // WateringSeasons

    @Test
    fun wateringSeasonsGivesARangeForEachHalf() {
        val plant = plant()
        val seasons = WateringSeasons.of(
            plant,
            waterings(plant, LocalDate(2025, 8, 25), 9, 10, 12, 15, 20, 24),
            emptyList(),
            false,
            Hemisphere.Northern,
            emptyList(),
            utc,
        )
        assertEquals(DayRange(9, 12), seasons?.brighter)
        assertEquals(DayRange(15, 24), seasons?.darker)
    }

    @Test
    fun wateringSeasonsSaysNothingWithTooFewGapsInEitherHalf() {
        val plant = plant()
        val first = LocalDate(2025, 8, 25)
        // Only two gaps in the darker half
        assertNull(WateringSeasons.of(plant, waterings(plant, first, 9, 10, 12, 15, 20), emptyList(), false, Hemisphere.Northern, emptyList(), utc))
        // Only two gaps in the brighter half
        assertNull(WateringSeasons.of(plant, waterings(plant, first.plusDays(9), 10, 12, 15, 20, 24), emptyList(), false, Hemisphere.Northern, emptyList(), utc))
    }

    @Test
    fun wateringSeasonsSwapsTheHalvesInTheSouth() {
        val plant = plant()
        val seasons = WateringSeasons.of(
            plant,
            waterings(plant, LocalDate(2025, 8, 25), 9, 10, 12, 15, 20, 24),
            emptyList(),
            false,
            Hemisphere.Southern,
            emptyList(),
            utc,
        )
        assertEquals(DayRange(15, 24), seasons?.brighter)
        assertEquals(DayRange(9, 12), seasons?.darker)
    }

    @Test
    fun wateringSeasonsSaysNothingUnderAGrowLight() {
        val plant = plant()
        assertNull(
            WateringSeasons.of(
                plant,
                waterings(plant, LocalDate(2025, 8, 25), 9, 10, 12, 15, 20, 24),
                emptyList(),
                true,
                Hemisphere.Northern,
                emptyList(),
                utc,
            ),
        )
    }

    @Test
    fun wateringSeasonsLeavesOutGapsTouchingARest() {
        val plant = plant()
        val first = LocalDate(2025, 8, 25)

        // A gap a rest began in is left out
        val logs = waterings(plant, first, 9, 10, 12, 15, 20, 24, 90)
        val lastDay = logs[logs.size - 2].occurredOn
        val timeline = listOf(
            change(plant, lastDay.plusDays(3), "Went dormant"),
            change(plant, lastDay.plusDays(60), "Woke up from dormancy"),
        )
        val seasons = WateringSeasons.of(plant, logs, timeline, false, Hemisphere.Northern, emptyList(), utc)
        assertEquals(DayRange(15, 24), seasons?.darker)

        // A rest that began on the day of the next watering leaves the gap in
        val weekly = waterings(plant, first, 9, 10, 12, 15, 20, 24)
        val last = weekly.last().occurredOn
        val touching = listOf(
            change(plant, last, "Went dormant"),
            change(plant, last.plusDays(5), "Woke up from dormancy"),
        )
        val kept = WateringSeasons.of(plant, weekly, touching, false, Hemisphere.Northern, emptyList(), utc)
        assertEquals(DayRange(15, 24), kept?.darker)

        // Gaps started during a rest are left out too
        val during = listOf(
            change(plant, weekly[4].occurredOn, "Went dormant"),
            change(plant, weekly.last().occurredOn, "Woke up from dormancy"),
        )
        assertNull(WateringSeasons.of(plant, weekly, during, false, Hemisphere.Northern, emptyList(), utc))
    }

    @Test
    fun wateringSeasonsLeavesOutGapsAcrossAStretchAway() {
        val plant = plant()
        val logs = waterings(plant, LocalDate(2025, 8, 25), 9, 10, 12, 15, 20, 24)
        val away = AwayStretch(
            id = "away",
            from = logs[5].occurredOn.plusDays(1),
            until = logs[6].occurredOn.plusDays(-1),
        )
        assertNull(WateringSeasons.of(plant, logs, emptyList(), false, Hemisphere.Northern, listOf(away), utc))
    }

    @Test
    fun oneLongGapDoesNotStretchTheRange() {
        val plant = plant()
        val seasons = WateringSeasons.of(
            plant,
            waterings(plant, LocalDate(2025, 8, 25), 9, 10, 12, 15, 16, 17, 18, 60),
            emptyList(),
            false,
            Hemisphere.Northern,
            emptyList(),
            utc,
        )
        assertEquals(DayRange(16, 18), seasons?.darker)
    }

    @Test
    fun lowAndHighAreTheSameWhenTheGapsAre() {
        val plant = plant()
        val seasons = WateringSeasons.of(
            plant,
            waterings(plant, LocalDate(2025, 9, 1), 7, 7, 7, 14, 14, 14),
            emptyList(),
            false,
            Hemisphere.Northern,
            emptyList(),
            utc,
        )
        assertEquals(DayRange(7, 7), seasons?.brighter)
        assertEquals(DayRange(14, 14), seasons?.darker)
    }
}
