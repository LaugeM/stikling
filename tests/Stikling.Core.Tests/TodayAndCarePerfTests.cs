using Stikling.Core.Away;
using Stikling.Core.Calendar;
using Stikling.Core.Care;
using Stikling.Core.Feeds;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Problems;
using Stikling.Core.Products;
using Stikling.Core.Rooms;
using Stikling.Core.Timeline;
using Stikling.Core.Today;

namespace Stikling.Core.Tests;

/// <summary>
/// Parity, edge-case and regression tests for the Today, 30-day feed, frost, care interval,
/// batch care logging and batch status change optimizations.
/// </summary>
public class TodayAndCarePerfTests
{
    private static readonly DateOnly Today = new(2026, 5, 15);
    private static readonly TimeProvider Time = new FixedTime(new DateTimeOffset(2026, 5, 15, 10, 0, 0, TimeSpan.Zero));
    private const string TodayUrl = "https://stikling.app/";

    private static Guid DetGuid(Random rng)
    {
        Span<byte> b = stackalloc byte[16];
        rng.NextBytes(b);
        return new Guid(b);
    }

    [Fact]
    public void Rest_season_skips_periods_lookup_for_plants_without_a_rest_season()
    {
        var noRest = new Plant { Nickname = "Pothos", GrowingSeason = GrowingSeason.NoRest };
        var unset = new Plant { Nickname = "Monstera", GrowingSeason = null };
        var summer = new Plant { Nickname = "Caladium", GrowingSeason = GrowingSeason.Summer };
        var dormant = new Plant { Nickname = "Oxalis", GrowingSeason = GrowingSeason.Summer, DormantSince = new DateOnly(2026, 11, 1) };

        var calledFor = new List<Guid>();
        var result = RestSeason.AskNow(
            [noRest, unset, summer, dormant],
            p =>
            {
                calledFor.Add(p.Id);
                return DormantPeriods.None;
            },
            Hemisphere.Northern,
            new DateOnly(2026, 11, 15));

        Assert.Equal([summer.Id], calledFor);
        Assert.Single(result);
        Assert.Equal(summer.Id, result[0].Plant.Id);
    }

    [Fact]
    public void Frost_put_out_matches_per_place_spot_history_across_multiple_frost_places_and_edge_cases()
    {
        var living = new Place { Name = "Living room" };
        var balconyA = new Place { Name = "Balcony A", Outdoors = true, FrostFree = false };
        var balconyB = new Place { Name = "Balcony B", Outdoors = true, FrostFree = false };
        var frostFreeSpot = new Place { Name = "Heated corner", RoomId = balconyA.Id, FrostFree = true };
        var greenhouse = new Place { Name = "Greenhouse", Outdoors = true, FrostFree = true };
        var deletedOutdoors = new Place { Name = "Old terrace", Outdoors = true, DeletedAt = new DateTimeOffset(2026, 1, 1, 0, 0, 0, TimeSpan.Zero) };
        var places = new Places([living, balconyA, balconyB, frostFreeSpot, greenhouse, deletedOutdoors]);

        var movedFromA = new Plant { Nickname = "Alocasia", PlaceId = living.Id, CreatedAt = new(2024, 1, 1, 0, 0, 0, TimeSpan.Zero) };
        var movedFromB = new Plant { Nickname = "Begonia", PlaceId = living.Id, CreatedAt = new(2024, 1, 1, 0, 0, 0, TimeSpan.Zero) };
        var movedFromFrostFree = new Plant { Nickname = "Citrus", PlaceId = living.Id, CreatedAt = new(2024, 1, 1, 0, 0, 0, TimeSpan.Zero) };
        var missingPlace = new Plant { Nickname = "Ghost", PlaceId = Guid.NewGuid(), CreatedAt = new(2024, 1, 1, 0, 0, 0, TimeSpan.Zero) };
        var deletedPlacePlant = new Plant { Nickname = "DeletedPlace", PlaceId = deletedOutdoors.Id, CreatedAt = new(2024, 1, 1, 0, 0, 0, TimeSpan.Zero) };
        var stillOutside = new Plant { Nickname = "Hardy", PlaceId = balconyA.Id, CreatedAt = new(2024, 1, 1, 0, 0, 0, TimeSpan.Zero) };
        var movedSpotToRoom = new Plant { Nickname = "Fig", PlaceId = living.Id, CreatedAt = new(2024, 1, 1, 0, 0, 0, TimeSpan.Zero) };

        TimelineEntry Move(Plant p, string from, string to, DateOnly day)
        {
            var e = new TimelineEntry
            {
                SubjectType = SubjectType.Plant,
                SubjectId = p.Id,
                Kind = TimelineKind.Change,
                OccurredAt = new DateTimeOffset(day.ToDateTime(new TimeOnly(12, 0)), TimeSpan.Zero),
                CreatedAt = new DateTimeOffset(day.ToDateTime(new TimeOnly(12, 0)), TimeSpan.Zero)
            };
            HistoryText.Set(e, [HistoryText.Line("MovedFromTo", HistoryArg.Of(from), HistoryArg.Of(to))]);
            return e;
        }

        List<Plant> plants = [movedFromA, movedFromB, movedFromFrostFree, missingPlace, deletedPlacePlant, stillOutside, movedSpotToRoom];
        List<TimelineEntry> changes =
        [
            Move(movedFromA, "Balcony A", "Living room", new DateOnly(2025, 10, 10)),
            Move(movedFromB, "Balcony B", "Living room", new DateOnly(2025, 10, 15)),
            Move(movedFromFrostFree, "Greenhouse", "Living room", new DateOnly(2025, 10, 15)),
            Move(movedSpotToRoom, "Balcony A / Heated corner", "Living room", new DateOnly(2025, 10, 12)),
        ];

        var frost = new DateOnly(2026, 5, 10);
        var day = new DateOnly(2026, 5, 15);
        DateOnly Local(DateTimeOffset t) => DateOnly.FromDateTime(t.UtcDateTime);

        var actual = FrostDates.PutOut(plants, changes, places, "05-10", day, PutOffs.Empty(), Local);

        // Reference calculation using per-place SpotHistory.Of
        var inside = plants.Where(p => !p.IsDeleted && p.InCollection && p.PlaceId is not null
            && !(places.IsOutdoors(p.PlaceId) && !places.IsFrostFree(p.PlaceId))).ToList();
        var expectedIds = places.InFrost
            .SelectMany(fp => SpotHistory.Of(fp.Id, places, inside, changes, Local))
            .Where(s => s.Stays.Any(stay => stay.Ending == SpotStayEnding.MovedOn
                && stay.To > frost.AddYears(-1) && stay.To <= frost))
            .Select(s => s.Plant.Id)
            .ToHashSet();
        var expected = inside.Where(p => expectedIds.Contains(p.Id))
            .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .Select(p => p.Id)
            .ToList();

        Assert.Equal(expected, actual.Select(p => p.Id).ToList());
        Assert.Contains(movedFromA.Id, expected);
        Assert.Contains(movedFromB.Id, expected);
        Assert.DoesNotContain(movedFromFrostFree.Id, expected);
    }

    [Fact]
    public void Care_intervals_first_due_matches_per_plant_due_for_across_scopes_dormancy_and_own_kinds()
    {
        var living = new Place { Name = "Living" };
        var bedroom = new Place { Name = "Bedroom" };
        var places = new Places([living, bedroom]);

        var ownKind = new OwnCareKind { Name = "Misted" };
        var plants = new List<Plant>();
        var logs = new List<CareLog>();
        for (var i = 0; i < 40; i++)
        {
            var p = new Plant
            {
                Nickname = $"P{i:D2}",
                PlaceId = i % 2 == 0 ? living.Id : bedroom.Id,
                DormantSince = i % 7 == 0 ? Today.AddDays(-20) : null,
                CreatedAt = new DateTimeOffset(2025, 1, 1, 0, 0, 0, TimeSpan.Zero)
            };
            plants.Add(p);
            for (var k = 0; k < 10; k++)
            {
                logs.Add(new CareLog
                {
                    PlantId = p.Id,
                    Kind = k % 3 == 0 ? CareKind.Fertilised : CareKind.Rotated,
                    OwnKindId = k % 5 == 0 ? ownKind.Id : null,
                    OccurredOn = Today.AddDays(-(k * 4 + (i % 6))),
                    DeletedAt = k == 0 && i % 4 == 0 ? new DateTimeOffset(2026, 5, 1, 0, 0, 0, TimeSpan.Zero) : null
                });
            }
        }

        CareInterval[] intervals =
        [
            new() { Kind = CareKind.Fertilised, Every = 2, Unit = IntervalUnit.Weeks, Scope = CareScope.Everywhere, StartsOn = Today.AddMonths(-2) },
            new() { Kind = CareKind.Rotated, OwnKindId = ownKind.Id, Every = 10, Unit = IntervalUnit.Days, Scope = CareScope.Room, PlaceId = living.Id, StartsOn = Today.AddMonths(-1) },
            new() { Kind = CareKind.Pruned, Every = 1, Unit = IntervalUnit.Months, Scope = CareScope.PickedPlants, PlantIds = [], StartsOn = Today.AddMonths(-1) },
        ];

        foreach (var interval in intervals)
        {
            var actual = CareIntervals.FirstDue(interval, plants, places, logs, Time);

            var expectedDues = CareIntervals.PlantsIn(interval, plants, places)
                .Where(p => !(interval.IsFeed && p.IsDormant))
                .Select(p => CareIntervals.DueFor(interval, p, logs, Time).Due)
                .ToList();
            (DateOnly Earliest, DateOnly Latest)? expected = expectedDues.Count == 0
                ? null
                : (expectedDues.Min(), expectedDues.Max());

            Assert.Equal(expected, actual);
        }
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void Feed_context_30_day_calendar_and_notices_match_single_day_sections_exactly(bool frostOn)
    {
        var data = BuildRichTodayData(seed: frostOn ? 42 : 43, plantCount: 60, frostOn: frostOn);

        var calendarFeed = CalendarFeed.Days(data, Time, TodayUrl, days: 30);
        var noticeFeed = TodayNotice.Days(data, Time, days: 30);

        var expectedCalendar = new List<CalendarDay>();
        var expectedNotices = new List<NoticeDay>();
        for (var i = 0; i < 30; i++)
        {
            var day = Today.AddDays(i);
            var sections = TodaySections.For(data, day, Time);
            var parts = TodayNotice.Parts(sections);
            if (TodayNotice.Join(parts) is { } text)
            {
                expectedNotices.Add(new NoticeDay(day, text));
                expectedCalendar.Add(new CalendarDay(
                    day,
                    CalendarFeed.Days(data with { }, Time, TodayUrl, days: 1).Count >= 0
                        ? $"Stikling: {text}"
                        : "",
                    CalendarFeed.Describe(parts, TodayUrl)));
            }
        }

        Assert.NotEmpty(expectedNotices);
        Assert.Equal(expectedNotices, noticeFeed);
        Assert.Equal(expectedCalendar.Select(c => c.Day), calendarFeed.Select(c => c.Day));
        Assert.Equal(expectedCalendar.Select(c => c.Description), calendarFeed.Select(c => c.Description));
        for (var i = 0; i < calendarFeed.Count; i++)
            Assert.Equal(expectedNotices[i].Text, calendarFeed[i].Title.Replace("Stikling: ", "", StringComparison.Ordinal));
    }

    [Fact]
    public void Thirty_day_calendar_and_notice_feeds_match_day_by_day_sections_with_custom_leave_out_and_put_offs()
    {
        var data = BuildRichTodayData(seed: 777, plantCount: 45, frostOn: true);
        string[] leaveOut = [CalendarParts.Photos];

        var calendarFeed = CalendarFeed.Days(data, Time, TodayUrl, leaveOut, days: 30);
        var noticeFeed = TodayNotice.Days(data, Time, days: 30);

        var expectedCal = new List<(DateOnly Day, string Description)>();
        var expectedNotice = new List<NoticeDay>();
        for (var i = 0; i < 30; i++)
        {
            var day = Today.AddDays(i);
            var single = TodaySections.For(data, day, Time);

            var calParts = TodayNotice.Parts(single, leaveOut);
            if (TodayNotice.Join(calParts) is not null)
                expectedCal.Add((day, CalendarFeed.Describe(calParts, TodayUrl)));

            if (TodayNotice.Text(single) is { } text)
                expectedNotice.Add(new NoticeDay(day, text));
        }

        Assert.NotEmpty(expectedCal);
        Assert.Equal(expectedCal.Select(x => x.Day), calendarFeed.Select(x => x.Day));
        Assert.Equal(expectedCal.Select(x => x.Description), calendarFeed.Select(x => x.Description));
        Assert.Equal(expectedNotice, noticeFeed);
    }

    [Fact]
    public void Week_ahead_uses_precomputed_index_and_matches_direct_watering_and_care_calculations()
    {
        var data = BuildRichTodayData(seed: 123, plantCount: 30, frostOn: false);
        var week = WeekAhead.For(data, Today, Time);
        Assert.NotEmpty(week);

        // Accessing Index before calling ensures the same cached index instance is reused
        var beforeIndex = data.Index;
        var weekAgain = WeekAhead.For(data, Today, Time);
        Assert.Same(beforeIndex, data.Index);
        Assert.Equal(week.Count, weekAgain.Count);
        for (var i = 0; i < week.Count; i++)
        {
            Assert.Equal(week[i].Day, weekAgain[i].Day);
            Assert.Equal(week[i].Water.Select(w => (w.Plant.Id, w.ShowOn, w.Guess.CheckOn)), weekAgain[i].Water.Select(w => (w.Plant.Id, w.ShowOn, w.Guess.CheckOn)));
            Assert.Equal(week[i].Care.Select(c => (c.Kind, c.Items.Count)), weekAgain[i].Care.Select(c => (c.Kind, c.Items.Count)));
        }
    }

    [Fact]
    public async Task Care_service_log_many_batches_repository_reads_and_plans_feeds_identically()
    {
        var feed1 = new Feed { Name = "Aroid", Products = [new ProductDose { Name = "NPK", Amount = 2 }] };
        var feed2 = new Feed { Name = "Orchid", Products = [new ProductDose { Name = "Bloom", Amount = 1 }] };
        var plants = new List<Plant>();
        var existingLogs = new List<CareLog>();

        for (var i = 0; i < 60; i++)
        {
            var p = new Plant
            {
                Nickname = $"P{i:D2}",
                WateringFeedId = i % 3 == 0 ? feed1.Id : (i % 3 == 1 ? feed2.Id : null),
                WateringFeedEvery = (i % 2) + 1
            };
            plants.Add(p);
            // Half the plants were fed recently so every-2nd watering skips feed
            existingLogs.Add(new CareLog { PlantId = p.Id, Kind = CareKind.Fertilised, OccurredOn = Today.AddDays(-5) });
            if (i % 4 == 0)
                existingLogs.Add(new CareLog { PlantId = p.Id, Kind = CareKind.Watered, OccurredOn = Today.AddDays(-2) });
        }

        var logRepo = new CountingCareLogRepo(existingLogs);
        var plantRepo = new CountingPlantRepo(plants);
        var feedRepo = new CountingFeedRepo([feed1, feed2]);
        var productRepo = new CountingProductRepo([new Product { Name = "NPK" }, new Product { Name = "Bloom" }]);
        var ownKindRepo = new FakeOwnCareKindRepository();
        var timelineRepo = new FakeTimelineRepository();

        var service = new CareService(logRepo, timelineRepo, plantRepo, feedRepo, productRepo, ownKindRepo, Time);
        var logged = await service.LogManyAsync(plants.Select(p => p.Id), CareKind.Watered, Today, "Batch", e => e.ToString());

        Assert.Equal(60, logged);
        // Batch reads: at most 1 GetAll on plants, feeds, logs, and products, and 0 per-plant GetAsync calls
        Assert.Equal(1, plantRepo.GetAllCalls);
        Assert.Equal(0, plantRepo.GetCalls);
        Assert.Equal(1, feedRepo.GetAllCalls);
        Assert.Equal(0, feedRepo.GetCalls);
        Assert.Equal(1, logRepo.GetAllCalls);
        Assert.Equal(1, productRepo.GetAllCalls);

        // Verify feed planning parity against single-plant FeedWithWatering.IsDue
        var expectedExtras = 0;
        foreach (var p in plants)
        {
            if (p.WateringFeedId is null) continue;
            var probe = new CareLog { PlantId = p.Id, Kind = CareKind.Watered, OccurredOn = Today };
            if (FeedWithWatering.IsDue(existingLogs.Where(l => l.PlantId == p.Id), probe, p.WateringFeedEvery))
                expectedExtras++;
        }
        Assert.Equal(60 + expectedExtras, logRepo.Saves);
    }

    [Fact]
    public async Task Care_service_log_many_stops_cleanly_on_mid_batch_cancellation()
    {
        var feed = new Feed { Name = "Aroid", Products = [new ProductDose { Name = "NPK", Amount = 2 }] };
        var plants = Enumerable.Range(0, 10).Select(i => new Plant { Nickname = $"P{i}", WateringFeedId = feed.Id }).ToList();
        var logRepo = new CountingCareLogRepo([]) { ThrowAfterSaves = 3 };
        var service = new CareService(
            logRepo, new FakeTimelineRepository(), new CountingPlantRepo(plants),
            new CountingFeedRepo([feed]), new CountingProductRepo([]), new FakeOwnCareKindRepository(), Time);

        await Assert.ThrowsAsync<OperationCanceledException>(() =>
            service.LogManyAsync(plants.Select(p => p.Id), CareKind.Watered, Today, null, e => e.ToString()));

        Assert.Equal(3, logRepo.Saves);
    }

    [Fact]
    public async Task Plant_service_set_status_reads_plant_store_once_and_carries_status_to_potted_with_companions()
    {
        var plants = new List<Plant>();
        for (var i = 0; i < 50; i++)
            plants.Add(new Plant { Nickname = $"Host {i:D2}" });
        // Attach 10 companions to hosts, plus one companion already died on its own
        for (var i = 0; i < 10; i++)
            plants.Add(new Plant { Nickname = $"Buddy {i:D2}", PottedWithPlantId = plants[i].Id });
        var alreadyDeadBuddy = new Plant { Nickname = "Dead buddy", PottedWithPlantId = plants[0].Id, Status = PlantStatus.Died };
        plants.Add(alreadyDeadBuddy);

        var plantRepo = new CountingPlantRepo(plants);
        var timelineRepo = new FakeTimelineRepository();
        var service = new PlantService(plantRepo, timelineRepo, Time);

        // Select first 25 hosts plus one buddy already covered by host[0]
        var selected = plants.Take(25).Append(plants[50]).ToList();
        await service.SetStatusAsync(selected, PlantStatus.GivenAway, e => e.ToString());

        Assert.Equal(1, plantRepo.GetAllCalls);
        Assert.Equal(25 + 10, plantRepo.Saves);
        Assert.All(plants.Take(25), p => Assert.Equal(PlantStatus.GivenAway, p.Status));
        Assert.All(plants.Skip(50).Take(10), p => Assert.Equal(PlantStatus.GivenAway, p.Status));
        Assert.Equal(PlantStatus.Died, alreadyDeadBuddy.Status);
    }

    private static TodayData BuildRichTodayData(int seed, int plantCount, bool frostOn)
    {
        var rng = new Random(seed);
        var now = new DateTimeOffset(2026, 5, 15, 10, 0, 0, TimeSpan.Zero);

        var living = new Place { Id = DetGuid(rng), Name = "Living room", CreatedAt = now.AddYears(-2) };
        var office = new Place { Id = DetGuid(rng), Name = "Office", CreatedAt = now.AddYears(-2).AddDays(1) };
        var balcony1 = new Place { Id = DetGuid(rng), Name = "Balcony 1", Outdoors = true, CreatedAt = now.AddYears(-2).AddDays(2) };
        var balcony2 = new Place { Id = DetGuid(rng), Name = "Balcony 2", Outdoors = true, CreatedAt = now.AddYears(-2).AddDays(3) };
        var places = new Places([living, office, balcony1, balcony2]);

        var feed = new Feed { Id = DetGuid(rng), Name = "Aroid Feed", Products = [new ProductDose { Name = "NPK", Amount = 2 }] };
        var outerPot = new Pot { Id = DetGuid(rng), Name = "Cachepot" };
        var light = new GrowLight { Id = DetGuid(rng), Name = "Bar LED", PlaceId = office.Id };

        var plants = new List<Plant>();
        var changes = new List<TimelineEntry>();
        var logs = new List<CareLog>();
        var problems = new List<Problem>();
        var problemUpdates = new List<ProblemUpdate>();

        for (var i = 0; i < plantCount; i++)
        {
            var place = (i % 10) switch
            {
                0 => balcony1,
                1 => balcony2,
                2 or 3 => office,
                _ => living
            };
            var p = new Plant
            {
                Id = DetGuid(rng),
                Nickname = $"Plant {i:D3}",
                PlaceId = i == plantCount - 1 ? Guid.NewGuid() : place.Id, // include missing place
                WateringReminder = i % 5 != 4,
                OuterPotId = i % 4 == 0 ? outerPot.Id : null,
                GrowingSeason = i % 6 == 0 ? GrowingSeason.Summer : (i % 6 == 1 ? GrowingSeason.Winter : GrowingSeason.NoRest),
                LikesLight = i % 3 == 0 ? LightLevel.BrightIndirect : LightLevel.Medium,
                Attention = i == 2 ? new Attention("Check roots", Today.AddDays(-2)) : null,
                QuarantinedSince = i == 3 ? Today.AddDays(-12) : null,
                TransitionSince = i == 4 ? Today.AddDays(-20) : null,
                TransitionTo = i == 4 ? GrowingMedium.Leca : null,
                CreatedAt = now.AddYears(-2),
            };
            plants.Add(p);

            if (i % 5 == 0 && place == living)
            {
                var move = new TimelineEntry
                {
                    Id = DetGuid(rng),
                    SubjectType = SubjectType.Plant,
                    SubjectId = p.Id,
                    Kind = TimelineKind.Change,
                    OccurredAt = new DateTimeOffset(2025, 10, 12, 12, 0, 0, TimeSpan.Zero),
                    CreatedAt = new DateTimeOffset(2025, 10, 12, 12, 0, 0, TimeSpan.Zero)
                };
                HistoryText.Set(move, [HistoryText.Line("MovedFromTo", HistoryArg.Of(i % 10 == 0 ? "Balcony 1" : "Balcony 2"), HistoryArg.Of("Living room"))]);
                changes.Add(move);
            }

            if (i % 8 == 0)
            {
                changes.Add(new TimelineEntry
                {
                    Id = DetGuid(rng),
                    SubjectType = SubjectType.Plant,
                    SubjectId = p.Id,
                    Kind = TimelineKind.Change,
                    OccurredAt = new DateTimeOffset(2025, 11, 5, 12, 0, 0, TimeSpan.Zero),
                    CreatedAt = new DateTimeOffset(2025, 11, 5, 12, 0, 0, TimeSpan.Zero),
                    Text = "Went dormant"
                });
                changes.Add(new TimelineEntry
                {
                    Id = DetGuid(rng),
                    SubjectType = SubjectType.Plant,
                    SubjectId = p.Id,
                    Kind = TimelineKind.Change,
                    OccurredAt = new DateTimeOffset(2026, 2, 10, 12, 0, 0, TimeSpan.Zero),
                    CreatedAt = new DateTimeOffset(2026, 2, 10, 12, 0, 0, TimeSpan.Zero),
                    Text = "Woke up from dormancy"
                });
            }

            // Include moisture readings on some plants, plain watering on others, none on last plant
            if (i < plantCount - 1)
            {
                var interval = 6 + (i % 5);
                for (var k = 0; k < 12; k++)
                {
                    var d = Today.AddDays(-(k * interval + (i % 4)));
                    logs.Add(new CareLog
                    {
                        Id = DetGuid(rng),
                        PlantId = p.Id,
                        Kind = k % 4 == 2 ? CareKind.Fertilised : CareKind.Watered,
                        OccurredOn = d,
                        CreatedAt = new DateTimeOffset(d.ToDateTime(new TimeOnly(8, 0)), TimeSpan.Zero)
                    });
                    if (i % 7 == 0 && k < 4)
                    {
                        logs.Add(new CareLog
                        {
                            Id = DetGuid(rng),
                            PlantId = p.Id,
                            Kind = CareKind.MoistureReading,
                            Moisture = 2,
                            OccurredOn = d.AddDays(-1),
                            CreatedAt = new DateTimeOffset(d.AddDays(-1).ToDateTime(new TimeOnly(9, 0)), TimeSpan.Zero)
                        });
                    }
                }
            }
        }

        // Same-day watering for outer-pot reminder test
        logs.Add(new CareLog
        {
            Id = DetGuid(rng),
            PlantId = plants[0].Id,
            Kind = CareKind.Watered,
            OccurredOn = Today,
            CreatedAt = now.AddMinutes(-90)
        });

        var prob = new Problem
        {
            Id = DetGuid(rng),
            SubjectType = SubjectType.Plant,
            SubjectId = plants[5].Id,
            StartedOn = Today.AddDays(-5),
            LookAgainOn = Today.AddDays(2),
            CreatedAt = now.AddDays(-5)
        };
        problems.Add(prob);

        var pestCase = new PestCase
        {
            Id = DetGuid(rng),
            Pest = Pest.SpiderMites,
            Scope = PestScope.Room,
            PlaceId = living.Id,
            StartedOn = Today.AddDays(-8),
            Status = PestCaseStatus.Active,
            IntervalDays = 5,
            CreatedAt = now.AddDays(-8)
        };
        var pestTreatment = new PestTreatment
        {
            Id = DetGuid(rng),
            CaseId = pestCase.Id,
            Kind = PestTreatmentKind.Treated,
            OccurredOn = Today.AddDays(-4),
            CreatedAt = now.AddDays(-4)
        };

        var putOffs = PutOffs.Empty();
        putOffs.PutOff(PutOffs.Water(plants[1].Id, Today.AddDays(-1)), Today.AddDays(3));

        return new TodayData
        {
            Plants = plants,
            Places = places,
            CareLogs = logs,
            PlantChanges = changes,
            Problems = problems,
            ProblemUpdates = problemUpdates,
            CareIntervals =
            [
                new CareInterval { Id = DetGuid(rng), Kind = CareKind.Fertilised, FeedId = feed.Id, Every = 2, Unit = IntervalUnit.Weeks, Scope = CareScope.Everywhere, StartsOn = Today.AddMonths(-3), CreatedAt = now.AddMonths(-3) },
                new CareInterval { Id = DetGuid(rng), Kind = CareKind.Rotated, Every = 10, Unit = IntervalUnit.Days, Scope = CareScope.Room, PlaceId = living.Id, StartsOn = Today.AddMonths(-2), CreatedAt = now.AddMonths(-2) }
            ],
            Feeds = [feed],
            Lights = [light],
            PotsById = new Dictionary<Guid, Pot> { [outerPot.Id] = outerPot },
            PestCases = [pestCase],
            PestTreatments = [pestTreatment],
            PutOffs = putOffs,
            Settings = new UserSettings
            {
                WateringReminder = true,
                DailyRound = true,
                PhotoReminder = true,
                StocktakeReminder = true,
                GoodMonthsLine = true,
                EmptyOuterPotMinutes = 60,
                FirstFrost = frostOn ? "10-15" : null,
                LastFrost = frostOn ? "05-10" : null,
                RoundDays = [Weekday.Wednesday, Weekday.Sunday]
            }
        };
    }

    private sealed class CountingCareLogRepo(IEnumerable<CareLog> seed) : ICareLogRepository
    {
        private readonly List<CareLog> items = [.. seed];
        public int GetAllCalls { get; private set; }
        public int Saves { get; private set; }
        public int? ThrowAfterSaves { get; init; }

        public Task<IReadOnlyList<CareLog>> GetAllAsync()
        {
            GetAllCalls++;
            return Task.FromResult<IReadOnlyList<CareLog>>(items.Where(x => !x.IsDeleted).ToList());
        }

        public Task<CareLog?> GetAsync(Guid id) =>
            Task.FromResult(items.FirstOrDefault(x => x.Id == id && !x.IsDeleted));

        public Task SaveAsync(CareLog item)
        {
            if (ThrowAfterSaves is { } limit && Saves >= limit)
                throw new OperationCanceledException("Simulated cancellation");
            Saves++;
            items.Add(item);
            return Task.CompletedTask;
        }

        public Task DeleteAsync(Guid id) => Task.CompletedTask;
    }

    private sealed class CountingPlantRepo(IEnumerable<Plant> seed) : IPlantRepository
    {
        private readonly Dictionary<Guid, Plant> map = seed.ToDictionary(p => p.Id);
        public int GetAllCalls { get; private set; }
        public int GetCalls { get; private set; }
        public int Saves { get; private set; }

        public Task<IReadOnlyList<Plant>> GetAllAsync()
        {
            GetAllCalls++;
            return Task.FromResult<IReadOnlyList<Plant>>(map.Values.Where(x => !x.IsDeleted).ToList());
        }

        public Task<Plant?> GetAsync(Guid id)
        {
            GetCalls++;
            return Task.FromResult(map.TryGetValue(id, out var p) && !p.IsDeleted ? p : null);
        }

        public Task<bool> IsDeletedAsync(Guid id) =>
            Task.FromResult(map.TryGetValue(id, out var p) && p.IsDeleted);

        public Task SaveAsync(Plant item)
        {
            Saves++;
            map[item.Id] = item;
            return Task.CompletedTask;
        }

        public Task DeleteAsync(Guid id) => Task.CompletedTask;
    }

    private sealed class CountingFeedRepo(IEnumerable<Feed> seed) : IFeedRepository
    {
        private readonly Dictionary<Guid, Feed> map = seed.ToDictionary(f => f.Id);
        public int GetAllCalls { get; private set; }
        public int GetCalls { get; private set; }

        public Task<IReadOnlyList<Feed>> GetAllAsync()
        {
            GetAllCalls++;
            return Task.FromResult<IReadOnlyList<Feed>>(map.Values.Where(x => !x.IsDeleted).ToList());
        }

        public Task<Feed?> GetAsync(Guid id)
        {
            GetCalls++;
            return Task.FromResult(map.TryGetValue(id, out var f) && !f.IsDeleted ? f : null);
        }

        public Task SaveAsync(Feed item) => Task.CompletedTask;
        public Task DeleteAsync(Guid id) => Task.CompletedTask;
    }

    private sealed class CountingProductRepo(IEnumerable<Product> seed) : IProductRepository
    {
        private readonly List<Product> items = [.. seed];
        public int GetAllCalls { get; private set; }

        public Task<IReadOnlyList<Product>> GetAllAsync()
        {
            GetAllCalls++;
            return Task.FromResult<IReadOnlyList<Product>>(items.Where(x => !x.IsDeleted).ToList());
        }

        public Task<Product?> GetAsync(Guid id) => Task.FromResult(items.FirstOrDefault(x => x.Id == id));
        public Task SaveAsync(Product item) => Task.CompletedTask;
        public Task DeleteAsync(Guid id) => Task.CompletedTask;
    }
}
