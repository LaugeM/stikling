package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class TodayRulesTest {
    private val now = Instant.parse("2026-04-20T12:00:00Z")
    private val zone = TimeZone.UTC
    private val today = now.day(zone)
    private fun day(offset: Int) = today.plusDays(offset)
    private val fern = Plant("a", nickname = "Fern")
    private val fig = Plant("b", nickname = "Fig")
    private val cutting = Propagation("c", startedOn = day(-30))
    private fun weekly(plant: Plant, ago: Int = 7) =
        (0..8).map { CareLog("${plant.id}$it", plant.id, day(-ago - it * 7)) }
    private fun sections(data: TodayData, offset: Int = 0, language: String = "en") =
        TodaySections.forDay(data, day(offset), zone, now, language)

    @Test
    fun quarantineStartsOnTheLastDayAndRemainsOverdue() {
        val data = TodayData(plants = listOf(fern.copy(quarantinedSince = day(-9))))
        val days = TodayNotice.days(data, now, zone)
        assertEquals(25, days.size)
        assertEquals(day(5), days.first().day)
        assertTrue(days.all { it.text == "Quarantine is up for Fern" })
        assertTrue(sections(data, 4).quarantineNow.isEmpty())
    }

    @Test
    fun quarantineUsesEachLengthAndOnlyPlantsStillHere() {
        val old = fig.copy(quarantinedSince = day(-5), quarantineDays = 3)
        val due = fern.copy(quarantinedSince = day(-14))
        val data = TodayData(plants = listOf(
            due, old, Plant("none"), due.copy(id = "d", deletedAt = now), old.copy(id = "e", livesElsewhere = true),
            old.copy(id = "f", status = PlantStatus.Sold), old.copy(id = "g", pottedWithPlantId = "a"),
        ))
        assertEquals(listOf(old, due), sections(data).quarantineNow)
    }

    @Test
    fun blankDaysAndOneOrSeveralFlags() {
        val flag = Attention("Dry", today)
        assertTrue(TodayNotice.days(TodayData(plants = listOf(fern)), now, zone).isEmpty())
        val data = TodayData(plants = listOf(fern.copy(attention = flag)))
        assertEquals("Fern needs attention", TodayNotice.text(sections(data)))
        val both = data.copy(plants = data.plants + fig.copy(attention = flag))
        assertEquals("2 need attention", TodayNotice.text(sections(both)))
        assertNull(TodayNotice.join(emptyList()))
        assertEquals("a · b · c · d", TodayNotice.join(listOf("a", "b", "c", "d")))
        assertEquals("a · b · c · d · e", TodayNotice.join(listOf("a", "b", "c", "d", "e")))
        assertEquals("a · b · c · d · and 2 more", TodayNotice.join(listOf("a", "b", "c", "d", "e", "f")))
    }

    @Test
    fun deferredFlagsAndTimeAwayHaveNoNoticeUntilTheyEnd() {
        val flag = Attention("Dry", today)
        val later = PutOff("p", PutOffs.flag(fern.id, flag), day(2))
        val data = TodayData(plants = listOf(fern.copy(attention = flag)), putOffs = PutOffs(listOf(later), today))
        val days = TodayNotice.days(data, now, zone)
        assertEquals(28, days.size)
        assertEquals(day(2), days.first().day)
        val away = data.copy(putOffs = PutOffs(), stretches = listOf(AwayStretch("trip", day(1), day(4))))
        assertEquals(listOf(today, day(4), day(5)), TodayNotice.days(away, now, zone, 6).map { it.day })
        assertEquals(0, sections(away, 1).dueCount)
        assertTrue(sections(away, 4).holding)
        assertFalse(sections(away, 7).holding)
    }

    @Test
    fun onlyTopWateredPlantsGiveSoilChecks() {
        val data = TodayData(
            plants = listOf(fern, fig), careLogs = weekly(fern) + weekly(fig, 8),
            settings = UserSettings(wateringReminder = true),
        )
        assertEquals("Check the soil of 2 plants", TodayNotice.text(sections(data)))
        val reservoir = fig.copy(outerPotId = "pot")
        val mixed = data.copy(plants = listOf(fern, reservoir), potsById = mapOf("pot" to Pot("pot", PotWatering.Wick)))
        assertEquals("Check the soil of Fern", TodayNotice.text(sections(mixed)))
        assertNull(TodayNotice.text(sections(mixed.copy(plants = listOf(reservoir)))))
        val busy = data.copy(plants = listOf(fern.copy(attention = Attention("Dry", today), quarantinedSince = day(-14)), fig))
        assertEquals(4, sections(busy).dueCount)
        assertEquals(2, sections(busy).waterNow.size)
    }

    @Test
    fun finishedThisMonthCountsUnitsAndSkipsOlderOrDeletedBatches() {
        val first = cutting.copy(finishedOn = day(-3), pottedUpCount = 2, failedCount = 1)
        val other = cutting.copy(finishedOn = day(-10), pottedUpCount = 1)
        val past = first.copy(finishedOn = day(-40))
        assertEquals(MonthResult(3, 4), TodayBoard.finishedThisMonth(listOf(first, other, past, other.copy(deletedAt = now)), today))
        assertNull(TodayBoard.finishedThisMonth(listOf(cutting, past), today))
    }

    @Test
    fun propagationChecksUseTheLatestOfStartNoteAndCareAndShowLongestWaitFirst() {
        val nine = cutting.copy(id = "nine", startedOn = day(-9))
        val data = TodayData(
            propagations = listOf(
                nine, cutting, cutting.copy(id = "new", startedOn = day(-2)),
                cutting.copy(id = "done", stage = PropagationStage.Done), cutting.copy(id = "deleted", deletedAt = now),
                cutting.copy(id = "asleep", dormantSince = today), cutting.copy(id = "lost", stage = PropagationStage.Failed),
            ),
            latest = mapOf("c" to TimelineEntry("note", "c", occurredAt = now - 11.days)),
            propagationCareLogs = listOf(PropagationCareLog("water", "c", day(-10))),
        )
        assertEquals(listOf(10, 9), sections(data).checks.map { it.daysSince })
        val recent = data.copy(latest = mapOf("c" to TimelineEntry("note", "c", occurredAt = now - 3.days)))
        assertEquals(nine, sections(recent).checks.single().propagation)
        val watered = data.copy(propagationCareLogs = listOf(PropagationCareLog("water", "c", day(-1))))
        assertEquals(nine, sections(watered).checks.single().propagation)
    }

    @Test
    fun localMidnightSetsTheWeekAndRecentActivityCutoffs() {
        val east = FixedOffsetTimeZone(UtcOffset(hours = 2))
        val note = TimelineEntry("note", "c", occurredAt = Instant.parse("2026-04-12T22:30:00Z"))
        val data = TodayData(propagations = listOf(cutting), latest = mapOf("c" to note))
        assertEquals(7, TodaySections.forDay(data, today, east).checks.single().daysSince)
        assertEquals(Instant.parse("2026-03-20T22:00:00Z"), TodayBoard.latelySince(today, east))
        assertEquals(now, shifted(now, today, east))
        assertEquals(now + 3.days, shifted(now, day(3), east))
    }

    @Test
    fun latelyReadsTheTypedSubjectFromTheLocalCollectionBeforeTakingEight() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        // Eight plant entries are newer than the cutting's note. A pot and a reference photo must not displace it.
        val entries = ((1..8).map { n ->
            """{"id":"${id(10 + n)}","subjectId":"${id(1).uppercase()}","subjectType":"Plant","occurredAt":"2026-04-20T12:00:00Z"}"""
        } + listOf(
            """{"id":"${id(25)}","subjectId":"${id(1)}","subjectType":"Pot","occurredAt":"2026-04-20T13:00:00Z"}""",
            """{"id":"${id(26)}","subjectId":"${id(1)}","subjectType":"Propagation","occurredAt":"2026-04-20T11:00:00Z"}""",
            """{"id":"${id(27)}","subjectId":"${id(1)}","subjectType":"Propagation","occurredAt":"2026-04-20T14:00:00Z","photoIds":["${id(30)}"]}""",
            """{"id":"${id(28)}","subjectId":"${id(1)}","subjectType":"Propagation","occurredAt":"2026-04-20T12:30:00Z"}""",
        )).joinToString(",")
        suspend fun read(plant: String): List<RecentEntry> {
            val store = TodayStore(Json.parseToJsonElement("""{
                "plants":[$plant], "propagations":[{"id":"${id(1)}","nickname":"Glass"}],
                "photos":[{"id":"${id(30)}","subjectType":"Propagation","subjectId":"${id(1)}","isReference":true}],
                "timeline":[$entries]
            }""").jsonObject)
            val snapshot = TodayLoader(store, store.person).load(store.space, today, zone)
            return TodayBoard.lately(snapshot, today, zone)
        }
        val alive = read("""{"id":"${id(1)}","nickname":"Fern"}""")
        assertEquals(8, alive.size)
        assertEquals(id(28), alive.first().entry.id)
        assertTrue(alive.first().subject is Propagation)
        assertTrue(alive.drop(1).all { it.subject is Plant && it.entry.subjectType == SubjectType.Plant })
        val gone = read("""{"id":"${id(1)}","deletedAt":"2026-04-20T15:00:00Z"}""")
        assertEquals(listOf(id(28), id(26)), gone.map { it.entry.id })
        assertTrue(gone.all { it.subject is Propagation && it.subject.nickname == "Glass" })
    }

    @Test
    fun latelyReadsStoredEnumListsSkippingOnlyNullItems() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        fun entry(n: Int, enums: String) = """{
            "id":"${id(n)}","subjectId":"${id(1)}","kind":"Change","occurredAt":"$now",
            "lines":[{"key":"ProblemUpdateActions","args":[{"enums":$enums}]}]
        }"""
        val entries = listOf(
            entry(2, """["CareKind.Watered",null]"""),
            entry(3, "[null,null]"),
            entry(4, """["CareKind.Fertilised","CareKind.Watered","CareKind.Fertilised"]"""),
            entry(5, "null"),
            entry(6, """["CareKind.Watered",null,42]"""),
            entry(7, """"CareKind.Watered""""),
        ).joinToString(",")
        val store = TodayStore(Json.parseToJsonElement("""{
            "plants":[{"id":"${id(1)}","nickname":"Fern"}],"timeline":[$entries]
        }""").jsonObject)
        val data = TodayLoader(store, store.person).load(store.space, today, zone)
        val shown = TodayBoard.lately(data, today, zone).associate { (entry, _) ->
            entry.id to entry.lines.orEmpty().single().args.single().enums
        }
        assertEquals(mapOf(
            id(2) to listOf("CareKind.Watered"), id(3) to emptyList(),
            id(4) to listOf("CareKind.Fertilised", "CareKind.Watered", "CareKind.Fertilised"), id(5) to null,
        ), shown)
        assertEquals(2, data.unreadable)
    }

    @Test
    fun activityFiltersBeforeLimitingAndIncludesTheBoundary() {
        val since = TodayBoard.latelySince(today, zone)
        val note = TimelineEntry("1", "a", kind = TimelineKind.Note, occurredAt = since)
        val recent = note.copy(id = "2", occurredAt = now)
        val rows = listOf(
            note, recent, recent.copy(id = "3", subjectId = "gone"), recent.copy(id = "4", deletedAt = now),
            recent.copy(id = "5", event = TimelineEvent.LookedOver), recent.copy(id = "6", event = TimelineEvent.MovedHouse),
            recent.copy(id = "7", photoIds = listOf("ref")), note.copy(id = "8", occurredAt = since - 1.days),
        )
        assertEquals(listOf(recent, note), TodayBoard.recentActivity(rows, setOf("a"), since, 2, setOf("ref")))
        assertEquals(listOf(recent), TodayBoard.recentActivity(rows, setOf("a"), since, 1))
        assertTrue(TodayBoard.recentActivity(rows, setOf("a"), now + 1.days).isEmpty())
        assertNull(TodayBoard.daysSinceBackup(null, today))
        assertEquals(0, TodayBoard.daysSinceBackup(day(1), today))
        assertEquals(5, TodayBoard.daysSinceBackup(day(-5), today))
    }

    @Test
    fun indexGroupsByPlantAndIsRebuiltForAChangedSnapshot() {
        val logs = weekly(fern) + weekly(fig)
        val changes = listOf(TimelineEntry("1", "a"), TimelineEntry("2", "b"))
        val data = TodayData(careLogs = logs, plantChanges = changes)
        assertSame(data.index, data.index)
        assertEquals(weekly(fern), data.index.careLogsByPlant["a"])
        assertEquals(listOf(changes.last()), data.index.plantChangesBySubject["b"])
        assertTrue(data.index.careLogsByPlant["none"].orEmpty().isEmpty())
        val copy = data.copy(careLogs = logs + CareLog("new", "a", today))
        assertNotSame(copy.index, data.index)
        assertEquals(10, copy.index.careLogsByPlant.getValue("a").size)
        assertEquals(9, data.index.careLogsByPlant.getValue("a").size)
    }

    @Test
    fun monthlyCacheGivesTheSameThirtyDaysAsIndependentCalls() {
        val data = TodayData(plants = listOf(fern, fig), careLogs = weekly(fern) + weekly(fig, 10),
            settings = UserSettings(wateringReminder = true))
        val expected = (0..29).mapNotNull { i -> TodayNotice.text(sections(data, i))?.let { NoticeDay(day(i), it) } }
        assertTrue(expected.isNotEmpty())
        assertEquals(expected, TodayNotice.days(data, now, zone))
    }

    @Test
    fun goodMonthsAreOptionalOnTheFirstAndDoNotCountAsDue() {
        val data = TodayData(plants = listOf(fern.copy(goodMonths = mapOf("Repotting" to listOf(5, 5), "New" to listOf(5)))))
        val first = day(11)
        assertEquals(1, first.day)
        assertTrue(sections(data, 11).goodMonthsNow.isEmpty())
        val enabled = data.copy(settings = UserSettings(goodMonthsLine = true, easyDay = first))
        val raw = sections(enabled, 11)
        assertTrue(raw.isEasyDay)
        assertEquals(listOf(GoodMonthCount(GoodMonthKind.Repotting, 1)), raw.goodMonthsNow)
        assertTrue(sections(enabled, 12).goodMonthsNow.isEmpty())
        assertEquals(sections(data, 11).dueCount, raw.dueCount)
    }

    @Test
    fun wateringAndCareShareOneCountAtTheNextRound() {
        val data = TodayData(
            plants = listOf(fern, fig), careLogs = weekly(fern, 5),
            settings = UserSettings(wateringReminder = true, roundDays = listOf(Weekday.Wednesday)),
            careIntervals = listOf(CareInterval("interval", startsOn = day(-12))),
            propagations = listOf(cutting.copy(startedOn = day(-5))),
        )
        val board = sections(data)
        assertEquals(NextRoundCount(day(2), 2), board.nextRound)
        assertNull(board.careNextRound)
        assertEquals(NextRoundCount(day(2), 1), board.nextRoundChecks)
        assertTrue(board.waterComing.isEmpty())
        val week = WeekAhead.forDay(data.copy(stretches = listOf(AwayStretch("trip", day(2), day(4)))), today, zone)
        assertEquals(listOf(day(2), day(3), day(4)), week.map { it.day })
        assertEquals(3, week.last().count)
    }

    @Test
    fun aNextRoundCardBuiltAgainStaysDueNowAsTheRoundBuildsIt() {
        val data = TodayData(
            plants = listOf(fern), careLogs = weekly(fern, 5),
            settings = UserSettings(wateringReminder = true, roundDays = listOf(Weekday.Wednesday)),
        )
        val card = GoingRound.forNext(data, today, zone).single()
        assertTrue(card.dueNow)

        // The plant's own check day is still ahead, so worked out alone it isn't due
        assertFalse(GoingRound.refreshed(card, fern, null, data, today, zone, "en").dueNow)
        assertTrue(GoingRound.refreshed(card, fern, null, data, today, zone, "en", keepDue = true).dueNow)
    }

    @Test
    fun careFollowsOwnKindAndUsesTranslatedLabelAndFeed() {
        val interval = CareInterval("one", feedId = "feed", startsOn = day(-14))
        val data = TodayData(
            plants = listOf(fern, fig.copy(dormantSince = today)),
            feeds = listOf(Feed("feed", " Mix ")),
            careIntervals = listOf(interval, interval.copy(id = "two", every = 3)),
        )
        assertEquals("Fertilise with Mix: Fern", TodayNotice.text(sections(data)))
        assertEquals("Gød med Mix: Fern", TodayNotice.text(sections(data, language = "da")))
        val own = data.copy(careIntervals = listOf(interval.copy(ownKindId = "own")),
            ownCareKinds = listOf(OwnCareKind("own", "Dust")))
        assertEquals("Dust: 2 plants", TodayNotice.text(sections(own)))
        assertTrue(sections(own.copy(ownCareKinds = listOf(OwnCareKind("own", "Mist", CareKind.Watered)))).careItems.isEmpty())
    }

    @Test
    fun pestPlansUseCompletedStepsAndMonitoringNeedsARecentCheck() {
        val plan = PestCase("p", startedOn = day(-30), planStartedOn = day(-30),
            planSteps = listOf(PlanStep("one"), PlanStep("two", 4)))
        val first = PestTreatment("t", caseId = "p", occurredOn = day(-5), planStepId = "one")
        val watch = PestCase("m", startedOn = day(-28), status = PestCaseStatus.Monitoring)
        val check = PestTreatment("c", caseId = "m", occurredOn = day(-6), kind = PestTreatmentKind.Checked)
        val data = TodayData(pestCases = listOf(plan, watch), pestTreatments = listOf(first, check))
        assertEquals("two", sections(data).dueTreatments.single().step?.id)
        assertEquals(watch, sections(data).readyNow.single().case)
        assertEquals(watch, sections(data, 1).dueChecks.single().case)
        val done = data.copy(pestTreatments = data.pestTreatments + first.copy(id = "s", planStepId = "two", skipped = true))
        assertEquals(day(-1), sections(done).planDoneNow.single().planDoneOn)
        val repeat = done.copy(pestCases = listOf(plan.copy(planRepeatAfterDays = 5)))
        assertEquals(2, sections(repeat).dueTreatments.single().round)
        val moved = repeat.copy(putOffs = PutOffs(listOf(PutOff("move", "step:p:one:2", day(1)))))
        assertTrue(sections(moved).dueTreatments.isEmpty())
    }

    @Test
    fun newerProblemUpdatesCanClearTheReminderAndReopeningCanResetIt() {
        val problem = Problem("p", "a", day(-10), day(-5))
        val data = TodayData(plants = listOf(fern), problems = listOf(problem))
        assertEquals("Look again at Fern", TodayNotice.text(sections(data)))
        val updated = data.copy(problemUpdates = listOf(ProblemUpdate("u", "p", day(-4))))
        assertTrue(sections(updated).lookAgainNow.isEmpty())
        val reopened = updated.copy(problems = listOf(problem.copy(reopenedOn = day(-1), lookAgainOn = today)))
        assertEquals(today, sections(reopened).lookAgainNow.single().since)
    }

    @Test
    fun roundsUseOldestRoomAndRespectSpotOrderAndReadingUpdates() {
        val room = Place(id(30), "Room", roundOrder = listOf("b", "a"))
        val spot = Place(id(31), "Window", roomId = id(30))
        val data = TodayData(
            places = Places(listOf(room, spot, Place(id(32), "Other"))),
            plants = listOf(fern.copy(placeId = id(31)), fig.copy(placeId = id(30))),
            propagations = listOf(cutting.copy(placeId = id(32), waterChangeDays = 3)),
            settings = UserSettings(dailyRound = true),
            careLogs = listOf(CareLog("read", "a", today, CareKind.MoistureReading, 3, updatedAt = now),
                CareLog("old", "a", today, CareKind.MoistureReading, 7)),
            lastActivity = mapOf("c" to now - 1.days),
        )
        assertEquals(room, sections(data).roundSuggestion?.room)
        assertEquals(30, sections(data).waterChanges.single().daysSince)
        val cards = GoingRound.forPlace(id(30), data, today, zone)
        assertEquals(listOf("b", "a"), cards.map { it.subject.id })
        assertEquals("a", GoingRound.startingAt(cards, id(31), data.places).first().subject.id)
        val days = GoingRound.days(cards, data.careLogs, emptyList(), today, zone)
        assertEquals(RoundSummary(0, 0, 1, 0, 1), GoingRound.summarise(days))
        val pass = WateringPass(data, today, "en").rows(listOf(id(30))).single()
        assertTrue(pass.rows.single { it.plant.id == "a" }.dry)
    }

    @Test
    fun outerPotUsesRealMinutesAndOnlyTheLatestWatering() {
        val log = CareLog("water", "a", today, createdAt = Instant.parse("2026-04-20T11:30:00Z"))
        val data = TodayData(plants = listOf(fern.copy(outerPotId = "pot")), careLogs = listOf(log))
        val at = Instant.parse("2026-04-20T12:30:00Z")
        assertEquals(at, sections(data).outerPot.nextDueAt)
        assertEquals("water", OuterPotReminders.find(data, at, zone).due.single().careLogId)
        val emptied = data.copy(careLogs = listOf(log, log.copy(id = "new", createdAt = now, outerPotEmptiedAt = now)))
        assertNull(sections(emptied).outerPot.nextDueAt)
    }

    @Test
    fun frostUsesLastYearsMovesAndWinterLightIgnoresLitAndOutdoorPlants() {
        val outside = Place(id(33), "Patio", outdoors = true)
        val inside = Place(id(34), "Room")
        val bright = fern.copy(placeId = id(34), likesLight = LightLevel.DirectSun)
        val move = TimelineEntry("m", "a", kind = TimelineKind.Change, text = "Moved from Patio to Room", occurredAt = now - 120.days)
        val data = TodayData(
            plants = listOf(bright, fig.copy(placeId = id(33), likesLight = LightLevel.DirectSun)),
            places = Places(listOf(outside, inside)), plantChanges = listOf(move),
            settings = UserSettings(lastFrost = "04-19", firstFrost = "04-27", latitude = 56.0),
        )
        assertEquals(bright, sections(data).putOutNow.single())
        assertEquals("b", sections(data).bringInNow.single().id)
        val lines = listOf(HistoryLine("MovedFromTo", listOf(HistoryArg("Patio"), HistoryArg("Room"))))
        assertEquals(bright, sections(data.copy(plantChanges = listOf(move.copy(text = null, lines = lines)))).putOutNow.single())
        assertEquals(bright, sections(data, -120).winterLightNow.single())
        val lit = data.copy(lights = listOf(GrowLight("lamp", placeId = id(34))))
        assertTrue(sections(lit, -120).winterLightNow.isEmpty())
        assertTrue(Daylight.today(LocalDate(2026, 6, 21), 90.0).midnightSun)
    }

    @Test
    fun ordersFollowMergedAndRenamedSellers() {
        val id = "070536fd-e028-55b3-8f42-12810da93554"
        assertEquals(id, sellerId("Fern Shop"))
        val sellers = listOf(Seller(id, "Former", mergedIntoId = id(35), deletedAt = now), Seller(id(35), "New"))
        val orders = orderViews(listOf(Order("order", sellerName = " Fern   Shop ", expectedOn = today)),
            listOf(OrderItem("i", "order")), sellers)
        val board = sections(TodayData(orders = orders))
        assertEquals(OrderArriving("order", "New", today, true), board.ordersArriving.single())
        assertEquals(0, board.dueCount)
    }

    @Test
    fun ordersFromADeletedSellerKeepItsLastName() {
        fun shown(vararg sellers: Seller) =
            orderViews(listOf(Order("order", id(35), "Former")), emptyList(), sellers.toList()).single()
        val renamed = shown(Seller(id(35), "New", deletedAt = now))
        assertEquals("New" to null, renamed.sellerName to renamed.sellerId)
        val merged = shown(Seller(id(35), "Old", mergedIntoId = id(36), deletedAt = now), Seller(id(36), "New", deletedAt = now))
        assertEquals("New" to null, merged.sellerName to merged.sellerId)
        // The server strips a deleted record, so there is no name to take from it
        assertEquals("Former", shown(Seller(id(35), deletedAt = now)).sellerName)
    }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')

    @Test
    fun loaderReadsEveryKindAndKeepsDistinctTimelineViews() = runTest {
        val plant = id(1)
        val store = TodayStore(Json.parseToJsonElement("""
            {
              "settings":{"id":"$SETTINGS_ID","photoReminder":true,"stocktakeReminder":true},
              "plants":[{"id":"$plant","nickname":"Fern","extra":42,"acquiredOn":"2026-03","nameQualifier":"Future"},
                        {"id":"${id(2)}","deletedAt":"$now","status":"Future"}],
              "awayStretches":[{"id":"${id(3)}","from":"2026-04-17","until":"2026-04-20"}],
              "timeline":[
                {"id":"${id(4)}","subjectId":"$plant","kind":"Change","event":"Future","occurredAt":"2026-04-16T00:00:00Z"},
                {"id":"${id(5)}","subjectId":"$plant","kind":"Change","event":"Measured","occurredAt":"2026-04-19T23:59:59.9999999Z"},
                {"id":"${id(6)}","subjectId":"$plant","kind":"Change","event":"LookedOver","occurredAt":"2026-04-20T00:00:00Z"},
                {"id":"${id(7)}","subjectId":"$plant","kind":"Note","comesBackOn":"2026-04-25","occurredAt":"$now","createdAt":"$now"},
                {"id":"${id(8)}","subjectId":"$plant","kind":"Note","comesBackOn":"2026-04-25","cameBackDoneOn":"2026-04-20","occurredAt":"$now"},
                {"id":"${id(9)}","subjectId":"$plant","kind":"Note","occurredAt":"2026-04-21T00:00:00Z","deletedAt":"$now"}
              ],
              "photos":[{"id":"${id(10)}","subjectId":"$plant","isReference":true,"takenAt":"$now"},
                        {"id":"${id(11)}","subjectId":"$plant","takenAt":"2026-03-20T12:00:00Z"}],
              "stocktakeEntries":[{"id":"${id(12)}","plantId":"$plant","answer":"NewAnswer","on":"2026-04-20"}],
              "places":[{"id":"${id(13)}","name":"Old","mergedIntoId":"${id(14)}","deletedAt":"$now"},
                        {"id":"${id(14)}","name":"New"}]
            }
        """).jsonObject)
        val data = TodayLoader(store, store.person).load(store.space, today, zone, 3)
        assertEquals(25, store.reads.size)
        assertTrue(data.plants.single().wateringReminder)
        assertFalse(data.settings.wateringReminder)
        assertEquals(LocalDate(2026, 3, 1), data.plants.single().acquiredOn?.start)
        assertNull(data.plants.single().nameQualifier)
        assertNull(data.stocktakeEntries.single().answer)
        assertEquals("New", data.places.nameOf(id(13)))
        assertEquals(id(7), data.latest[plant]?.id)
        assertEquals(Instant.parse("2026-04-19T23:59:59.9999999Z"), data.lastActivity[plant])
        assertEquals(id(7), data.comingBack.single().id)
        assertEquals(id(4), data.plantChanges.single().id)
        assertEquals(listOf(4, 6, 7, 8).map(::id), data.backTimelines.getValue(today).map { it.id })
        assertEquals(id(11), data.newestPhotos[plant]?.id)
        assertEquals(plant, sections(data).photosDue.single().subject.id)
    }

    @Test
    fun loaderReadsDeletedSellersForTheNamesOfTheirOrders() = runTest {
        val store = TodayStore(Json.parseToJsonElement("""{
              "orders":[{"id":"${id(1)}","sellerId":"${id(2)}","sellerName":"Former"}],
              "sellers":[{"id":"${id(2)}","name":"New","deletedAt":"$now"}]
            }""").jsonObject)

        val data = TodayLoader(store, store.person).load(store.space, today, zone)

        assertEquals("New" to null, data.orders.single().let { it.sellerName to it.sellerId })
    }

    @Test
    fun aRecordWithAnUnknownEnumValueIsLeftOutAndCounted() = runTest {
        val store = TodayStore(Json.parseToJsonElement("""{
              "settings":{"id":"$SETTINGS_ID","wateringReminder":true,"notifyOn":"Future"},
              "plants":[{"id":"${id(1)}","nickname":"Fern"},{"id":"${id(2)}","status":"Future"},
                        {"id":"${id(3)}","status":"Future","deletedAt":"$now"}],
              "careLogs":[{"id":"${id(4)}","plantId":"${id(1)}","occurredOn":"$today","kind":"Watered"},
                          {"id":"${id(5)}","plantId":"${id(1)}","occurredOn":"$today","kind":"Future"}]
            }""").jsonObject)

        val data = TodayLoader(store, store.person).load(store.space, today, zone)

        assertEquals(listOf(id(1)), data.plants.map { it.id })
        assertEquals(listOf(id(4)), data.careLogs.map { it.id })
        // Only the setting that can't be read has its default
        assertEquals(UserSettings(wateringReminder = true), data.settings)
        // The deleted one is never decoded, so it is not counted
        assertEquals(3, data.unreadable)
    }

    @Test
    fun unknownVisitPatternShowsNoVisitsInsteadOfFailing() = runTest {
        val away = """{"id":"${id(9)}","from":"${day(-1)}","until":"${day(10)}","kind":"Away"}"""
        val sheet = """{"id":"$SITTER_SHEET_ID","visits":"Monthly"}"""
        val store = TodayStore(Json.parseToJsonElement(
            """{"awayStretches":[$away],"sitterSheets":[$sheet]}""").jsonObject)
        val data = TodayLoader(store, store.person).load(store.space, today, zone)
        assertNull(data.sitterSheet.visits)
        assertEquals(emptyList(), SitterVisits.forDay(data, today))
        assertEquals(3, SitterVisits.forDay(data.copy(sitterSheet = SitterSheet()), today).size)
    }

    @Test
    fun stocktakeOnlyCountsRecentKnownAnswersAndSkipsMissingPlants() {
        val date = LocalDate(2026, 3, 1)
        val data = TodayData(plants = listOf(fern, fig), settings = UserSettings(stocktakeReminder = true),
            stocktakeEntries = listOf(StocktakeEntry("first", "a", date.plusDays(-30), StocktakeAnswer.LabelLost),
                StocktakeEntry("second", "b", date.plusDays(-31), StocktakeAnswer.Here),
                StocktakeEntry("future", "b", date.plusDays(1), StocktakeAnswer.Here)))
        val board = TodaySections.forDay(data, date, zone)
        assertEquals(1, board.stocktakeRemaining)
        assertTrue(board.stocktakeShows)
        assertEquals(1, board.dueCount)
        assertFalse(sections(data).stocktakeShows)
    }

    @Test
    fun accentsAndDanishLettersFollowTheSelectedLanguage() {
        val data = TodayData(plants = listOf("Zulu", "Æble", "Ørn", "Ål", "Én").map {
            Plant(it, nickname = it, attention = Attention("dry", today))
        })
        assertEquals(listOf("Én", "Zulu", "Æble", "Ørn", "Ål"), sections(data, language = "da").flaggedNow.map { it.name })
        assertEquals("Zulu", sections(data).flaggedNow.last().name)
    }

    @Test
    fun olderTimestampsUseTheGivenZoneAndIdsCompareByValue() {
        val reader = RecordReader(FixedOffsetTimeZone(UtcOffset(hours = 2)))
        val fields = buildJsonObject {
            put("id", id(1).uppercase())
            put("subjectId", id(2).uppercase())
            put("occurredAt", "2026-04-20T13:00:00.123456789")
        }
        val entry = assertNotNull(reader.decode<TimelineEntry>(fields))
        assertEquals(id(1), entry.id)
        assertEquals(id(2), entry.subjectId)
        assertEquals(Instant.parse("2026-04-20T11:00:00.1234567Z"), entry.occurredAt)
    }

    @Test
    fun onlyMeasuredIgnoresCaseWhenReadingTimelineEvents() {
        val reader = RecordReader(zone)
        fun change(event: String) = assertNotNull(reader.decode<TimelineEntry>(buildJsonObject {
            put("id", id(1))
            put("kind", "Change")
            put("event", event)
        }))

        val measurement = change(" mEaSuReD ")
        assertEquals(TimelineEvent.Measured, measurement.event)
        assertTrue(TimelineActivity.counts(measurement))
        assertNull(change(" lookedover ").event)
        assertEquals(TimelineEvent.LookedOver, change(" LookedOver ").event)
    }

    @Test
    fun problemSignsReadLikeCore() {
        val problem = Problem("p", signs = listOf("YellowLeaves", "Nonsense", " Drooping ", "spots", "3", "Spots,Drooping", "RootRot"))
        assertEquals(
            listOf(ProblemSign.YellowLeaves, ProblemSign.Drooping, ProblemSign.Spots, ProblemSign.Spots, ProblemSign.RootRot),
            problem.knownSigns,
        )
        assertEquals("Yellow leaves, drooping, spots on leaves, spots on leaves, root rot",
            ProblemText.signs(problem.knownSigns, "en"))
        assertEquals("Gule blade, hængende", ProblemText.signs(listOf(ProblemSign.YellowLeaves, ProblemSign.Drooping), "da-DK"))
        assertEquals("", ProblemText.signs(emptyList(), "en"))
    }

    @Test
    fun problemDaysLastedStopAtTheClosingDayAndNeverGoBelowZero() {
        val open = Problem("p", startedOn = day(-10))
        assertEquals(10, ProblemText.daysLasted(open, today))
        assertEquals(6, ProblemText.daysLasted(open.copy(closedOn = day(-4)), today))
        assertEquals(0, ProblemText.daysLasted(open.copy(startedOn = day(3)), today))
    }

    @Test
    fun needsAHandLineTidiesTheMarks() {
        val plant = Plant("a", needsAHand = listOf("  High   up ", null, "high up", "", "HEAVY", "Æble", "æble"))
        assertEquals(listOf("High up", "HEAVY", "Æble"), NeedsAHand.normalize(plant.needsAHand))
        assertEquals("high up, heavy, æble", NeedsAHand.line(plant, "en"))
        assertEquals("high up, heavy, æble", NeedsAHand.line(plant, "da"))
        assertNull(NeedsAHand.line(Plant("b"), "en"))
        assertNull(NeedsAHand.line(Plant("c", needsAHand = listOf(null, " ", "\u00a0")), "da"))
    }

    @Test
    fun needsAHandMatchesCasesOnePieceAtATime() {
        // The dotless i and the long s are not capitals of i and s, and an uppercase sharp s is not an sharp s
        assertEquals(listOf("\u0131", "I"), NeedsAHand.normalize(listOf("\u0131", "I")))
        assertEquals(listOf("\u017f", "S"), NeedsAHand.normalize(listOf("\u017f", "S", "s")))
        assertEquals(listOf("\u00df", "SS"), NeedsAHand.normalize(listOf("\u00df", "SS", "ss")))
        assertEquals(listOf("\u03a3"), NeedsAHand.normalize(listOf("\u03a3", "\u03c2", "\u03c3")))
        // A capital sigma at the end of a word still gives the small one, and a dotted capital I gives i
        assertEquals("\u03b1\u03c3, i", NeedsAHand.line(Plant("a", needsAHand = listOf("\u0391\u03a3", "\u0130")), "en"))
    }

    private fun mark(plant: String, stage: FloweringStage?, ago: Int, id: String = "$plant$stage$ago") =
        FloweringMark(id, plant, stage, LooseDate(day(-ago).toString()), createdAt = now)
    private val pollen = Pollen("x", fromName = "Typed", genus = "Hoya", collectedOn = day(-20), keptIn = PollenStorage.Freezer)
    private val hoya = Plant("h", nickname = "Hoya", genus = "Hoya")

    @Test
    fun aPlantInFlowerGetsThePollenOfItsGenus() {
        val data = TodayData(
            plants = listOf(hoya), floweringMarks = listOf(mark("h", FloweringStage.Buds, 10)),
            pollen = listOf(pollen, pollen.copy(id = "y", genus = " hoya ", collectedOn = day(-3), keptIn = null)),
        )
        val match = PollenMatches.forDay(data, today).single()
        assertEquals(FloweringStage.Buds, match.stage)
        assertEquals(day(-10), match.since)
        assertEquals(listOf("y", "x"), match.pollen.map { it.pollen.id })
        assertEquals("pollen:h:${day(-10)}", match.putOffKey)
        assertEquals("Pollen from Typed. Collected 2 weeks ago · freezer", PollenText.todayLine(match.pollen[1], today, "en"))
        assertEquals("Pollen fra Typed. Samlet for 2 uger siden · fryser", PollenText.todayLine(match.pollen[1], today, "da"))
        assertEquals("Collected 3 days ago", PollenText.line(match.pollen[0].pollen, today, "en"))
    }

    @Test
    fun noPollenCardWhenDoneStaleCrossedPutOffOrOwnPollen() {
        val flowering = listOf(mark("h", FloweringStage.InFlower, 10))
        val base = TodayData(plants = listOf(hoya), floweringMarks = flowering, pollen = listOf(pollen))
        assertEquals(1, PollenMatches.forDay(base, today).size)
        assertTrue(PollenMatches.forDay(base.copy(floweringMarks = flowering + mark("h", FloweringStage.Done, 2)), today).isEmpty())
        assertTrue(PollenMatches.forDay(base.copy(floweringMarks = listOf(mark("h", FloweringStage.InFlower, 121))), today).isEmpty())
        assertEquals(1, PollenMatches.forDay(base.copy(floweringMarks = listOf(mark("h", FloweringStage.InFlower, 120))), today).size)
        assertTrue(PollenMatches.forDay(base.copy(crosses = listOf(Cross("c", "h", day(-10)))), today).isEmpty())
        assertEquals(1, PollenMatches.forDay(base.copy(crosses = listOf(Cross("c", "h", day(-11)))), today).size)
        assertTrue(PollenMatches.forDay(base.copy(pollen = listOf(pollen.copy(fromPlantId = "h"))), today).isEmpty())
        assertTrue(PollenMatches.forDay(base.copy(pollen = listOf(pollen.copy(usedUpOn = day(-1)))), today).isEmpty())
        assertTrue(PollenMatches.forDay(base.copy(pollen = listOf(pollen.copy(genus = "Ficus"))), today).isEmpty())
        val putOff = PutOffs(listOf(PutOff("o", PutOffs.pollen("h", day(-10)), day(1))), today)
        assertTrue(PollenMatches.forDay(base.copy(putOffs = putOff), today).isEmpty())
    }

    @Test
    fun pollenWithoutAGenusTakesItFromItsPlantAndTheMatchesSortByName() {
        val donor = Plant("d", nickname = "Donor", genus = "Ficus")
        val data = TodayData(
            plants = listOf(donor, Plant("b", nickname = "beta", genus = "Ficus"), Plant("a", nickname = "Alpha", genus = "ficus")),
            floweringMarks = listOf(mark("a", FloweringStage.Buds, 5), mark("b", FloweringStage.Buds, 6)),
            pollen = listOf(Pollen("p", fromPlantId = "d", collectedOn = day(-1))),
        )
        val matches = PollenMatches.forDay(data, today)
        assertEquals(listOf("Alpha", "beta"), matches.map { it.plant.nickname })
        assertEquals("Donor", matches[0].pollen.single().title)
        assertEquals("a plant you no longer have", ParentRef.of("d", "  ", emptyMap(), "en").name)
        assertEquals("Typed", ParentRef.of(null, "  Typed ", emptyMap(), "en").name)
        assertEquals("en plante du ikke har mere", ParentRef.of("d", null, emptyMap(), "da").name)
    }

    @Test
    fun floweringsFollowTheMarks() {
        val marks = listOf(
            mark("h", FloweringStage.Buds, 400), mark("h", FloweringStage.InFlower, 380), mark("h", FloweringStage.Done, 350),
            mark("h", FloweringStage.Buds, 300), mark("h", FloweringStage.Buds, 290), mark("h", FloweringStage.InFlower, 280),
            mark("h", FloweringStage.Buds, 100), mark("h", FloweringStage.Done, 5), mark("h", FloweringStage.Done, 5, "again"),
            mark("h", null, 1), mark("g", FloweringStage.Buds, 1),
        )
        val periods = Flowerings.of(marks, "h", today)
        assertEquals(listOf(FloweringStage.Done, FloweringStage.InFlower, FloweringStage.Done), periods.map { it.currentStage })
        assertEquals(listOf(false, true, false), periods.map { it.endUnknown })
        assertEquals(3, periods[2].marks.size)
        assertNull(FloweringNow.of(periods, today))
        assertEquals(FloweringStage.Buds, FloweringNow.of(Flowerings.of(listOf(mark("h", FloweringStage.Buds, 10)), "h", today), today)?.stage)
        assertNull(FloweringNow.of(Flowerings.of(listOf(mark("h", FloweringStage.Buds, 400)), "h", today), today))
        assertNull(FloweringNow.of(emptyList(), today))
    }

    @Test
    fun aBackupIsAskedForOnlyWhenThereIsSomethingToLose() {
        val mine = TodayData(plants = listOf(Plant("mine")))
        assertNull(TodayReminders.backup(TodayData(), null, false, today))
        assertNull(TodayReminders.backup(TodayData(plants = listOf(Plant("7db60cf3-d06e-457c-a97c-ff19251aa1a5"))), null, false, today))
        assertEquals(BackupDue.Never, TodayReminders.backup(mine, null, false, today))
        assertNull(TodayReminders.backup(mine, null, true, today))
        assertNull(TodayReminders.backup(mine, day(-29), false, today))
        assertEquals(BackupDue.DaysAgo(30), TodayReminders.backup(mine, day(-30), false, today))
        assertNull(TodayReminders.backup(mine, day(5), false, today))
        assertEquals("No backup yet. Your plants live on this device only.", TodayReminders.backupText(BackupDue.Never, "en"))
        assertEquals("Du tog sidst en sikkerhedskopi for 30 dage siden.", TodayReminders.backupText(BackupDue.DaysAgo(30), "da"))
        assertEquals("yesterday", TodayReminders.daysAgo(1, "en"))
    }

    @Test
    fun aTripComingUpIsOnlyMentionedWhenNobodyIsAway() {
        val trip = AwayStretch("t", day(3), day(10))
        assertEquals(day(3), TodayReminders.upcomingAway(TodayData(stretches = listOf(trip)), today)?.from)
        assertNull(TodayReminders.upcomingAway(TodayData(stretches = listOf(trip, AwayStretch("q", day(-1), day(2), AwayKind.Quiet))), today))
    }

    @Test
    fun aFinishedPlanIsNamedAsStored() {
        assertEquals("Done with Neem oil", PestText.doneWith(PestCase("a", planName = "Neem oil"), "en"))
        assertEquals("Færdig med ", PestText.doneWith(PestCase("a"), "da"))
    }

    private fun promise(id: String, subject: String, to: String?, ago: Int, state: PromiseState? = PromiseState.Reserved) =
        Promise(id, PromiseOf.Propagation, subject, to, madeOn = day(-ago), state = state)

    @Test
    fun rootedBatchesShowWhoTheyAreReservedFor() {
        val rooted = Propagation("r", nickname = "Pothos", stage = PropagationStage.Rooted, initialCount = 3)
        val data = TodayData(
            propagations = listOf(
                rooted, Propagation("e", nickname = "Empty", stage = PropagationStage.Rooted, initialCount = 2, givenAwayCount = 2),
                Propagation("s", nickname = "Started", initialCount = 2),
            ),
            promises = listOf(
                promise("1", "r", " anna ", 5), promise("2", "r", "Ben", 9), promise("3", "r", "ANNA", 1),
                promise("4", "r", "Cleo", 2, PromiseState.Asked), promise("5", "r", "  ", 3),
                promise("6", "e", "Dan", 1), promise("7", "s", "Eve", 1),
            ),
        )
        val item = PromiseRules.rootedReservations(data).single()
        assertEquals("r", item.propagation.id)
        assertEquals(listOf("3", "5", "1", "2"), item.promises.map { it.id })
        assertEquals(listOf("Ben", "anna"), PromiseRules.reservedNames(item.promises, PromiseOf.Propagation, "r"))
        assertEquals("Reserved for Ben, anna, rooted, ready to hand over", PromiseRules.todayLine(item, "en"))
        assertEquals("Reserveret og har slået rødder", PromiseRules.heading("da"))
        assertEquals(3, rooted.remainingCount)
    }
}
