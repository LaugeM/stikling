using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Timeline;
using Stikling.Core.Today;
using Stikling.Core.Wishlist;

namespace Stikling.Core.Tests;

public class TodayServiceTests
{
    private static readonly DateTimeOffset Now = new(2026, 6, 15, 12, 0, 0, TimeSpan.Zero);
    private static readonly FixedTime Time = new(Now);
    private static readonly DateOnly Today = Time.Today();

    [Fact]
    public async Task LoadAsync_reads_the_timeline_once_and_computes_all_views_from_it()
    {
        var plants = new FakePlantRepository();
        var propagations = new FakePropagationRepository();
        var timeline = new FakeTimelineRepository();
        var photos = new FakePhotoRepository();
        var careLogs = new FakeCareLogRepository();
        var propagationLogs = new FakePropagationCareLogRepository();
        var stretches = new FakeAwayStretchRepository();
        var wishes = new FakeWishRepository();

        var plant = new Plant { Nickname = "Monstera" };
        plants.Plants[plant.Id] = plant;
        var cutting = new Propagation { Nickname = "Cutting", ParentPlantId = plant.Id, StartedOn = Today.AddDays(-10) };
        propagations.Propagations[cutting.Id] = cutting;

        // An away stretch whose day back is today, so BackTimelines is built too
        var away = new AwayStretch { From = Today.AddDays(-5), Until = Today, Kind = AwayKind.Away };
        stretches.Stretches[away.Id] = away;

        var olderNote = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            Kind = TimelineKind.Note,
            OccurredAt = Now.AddDays(-3),
            CreatedAt = Now.AddDays(-3),
            Text = "Check roots",
            ComesBackOn = Today
        };
        var plantChange = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            Kind = TimelineKind.Change,
            OccurredAt = Now.AddDays(-2),
            CreatedAt = Now.AddDays(-2),
            Text = "Moved to Living room"
        };
        var lookedOver = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            Kind = TimelineKind.Change,
            Event = TimelineEvent.LookedOver,
            OccurredAt = Now.AddDays(-1),
            CreatedAt = Now.AddDays(-1)
        };
        HistoryText.Set(lookedOver, [HistoryText.Line("LookedOver")]);

        var measured = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            Kind = TimelineKind.Change,
            Event = TimelineEvent.Measured,
            OccurredAt = Now.AddDays(-2).AddHours(1),
            CreatedAt = Now.AddDays(-2).AddHours(1)
        };
        var deletedChange = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            Kind = TimelineKind.Change,
            OccurredAt = Now.AddDays(-2),
            CreatedAt = Now.AddDays(-2),
            DeletedAt = Now
        };

        var cuttingNote = new TimelineEntry
        {
            SubjectType = SubjectType.Propagation,
            SubjectId = cutting.Id,
            Kind = TimelineKind.Note,
            OccurredAt = Now.AddHours(-2),
            CreatedAt = Now.AddHours(-2),
            Text = "Roots showing"
        };
        var deletedNote = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            Kind = TimelineKind.Note,
            OccurredAt = Now,
            CreatedAt = Now,
            DeletedAt = Now,
            Text = "Deleted"
        };
        timeline.Entries.AddRange([olderNote, plantChange, lookedOver, measured, deletedChange, cuttingNote, deletedNote]);

        var orders = new OrderService(new FakeOrderRepository(), new FakeOrderItemRepository(), new FakeSellerRepository(),
            plants, propagations, new PlantService(plants, timeline, Time),
            new PropagationService(propagations, plants, timeline, propagationLogs, careLogs, photos, Time),
            wishes, new WishService(wishes, photos, Time));
        var service = new TodayService(plants, propagations, timeline, photos,
            new FakePestCaseRepository(), new FakePestTreatmentRepository(), careLogs, propagationLogs,
            new FakePotRepository(), new FakeCareIntervalRepository(), new FakeFeedRepository(),
            new(new FakeSettingsRepository()), new(new FakePutOffRepository()), new(new FakeGrowLightRepository()),
            new(stretches), new(new FakeOwnCareKindRepository(), careLogs),
            new(new FakeProblemRepository(), new FakeProblemUpdateRepository(), timeline, Time),
            new(new FakePlaceRepository(), plants, propagations), orders, new FakeStocktakeRepository(), Time);

        var data = await service.LoadAsync(days: 30);

        Assert.Equal(1, timeline.Reads);
        Assert.Equal(5, data.Entries.Count);
        Assert.Equal(lookedOver.Id, data.Latest[plant.Id].Id);
        Assert.Equal(cuttingNote.Id, data.Latest[cutting.Id].Id);
        Assert.Equal(lookedOver.OccurredAt, data.LastActivity[plant.Id]);
        Assert.False(data.LastActivity.ContainsKey(cutting.Id));
        Assert.Equal([olderNote.Id], data.ComingBack.Select(e => e.Id));
        Assert.Equal([plantChange.Id], data.PlantChanges.Select(e => e.Id));
        Assert.True(data.BackTimelines.ContainsKey(Today));
        Assert.Contains(data.BackTimelines[Today], e => e.Id == plantChange.Id);
        Assert.Contains(data.BackTimelines[Today], e => e.Id == cuttingNote.Id);
    }

    [Fact]
    public void LatestPerSubject_breaks_ties_by_CreatedAt_and_skips_deleted_entries()
    {
        var subject = Guid.NewGuid();
        var at = Now.AddDays(-1);
        var first = new TimelineEntry { SubjectId = subject, OccurredAt = at, CreatedAt = at.AddMinutes(1) };
        var second = new TimelineEntry { SubjectId = subject, OccurredAt = at, CreatedAt = at.AddMinutes(5) };
        var deleted = new TimelineEntry { SubjectId = subject, OccurredAt = Now, CreatedAt = Now, DeletedAt = Now };

        var latest = TimelineViews.LatestPerSubject([first, second, deleted]);

        Assert.Equal(second.Id, latest[subject].Id);
    }

    [Fact]
    public async Task BackTimeline_LoadAsync_reads_the_timeline_once()
    {
        var timeline = new FakeTimelineRepository();
        var plantId = Guid.NewGuid();
        timeline.Entries.Add(new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plantId,
            Kind = TimelineKind.Note,
            OccurredAt = Now
        });

        var result = await BackTimeline.LoadAsync(timeline, Today, Time);

        Assert.Equal(1, timeline.Reads);
        Assert.Single(result);
    }

    [Fact]
    public void ForSubject_returns_only_that_subjects_live_entries_newest_first()
    {
        var a = Guid.NewGuid();
        var b = Guid.NewGuid();
        var older = new TimelineEntry { SubjectId = a, OccurredAt = Now.AddDays(-2) };
        var newer = new TimelineEntry { SubjectId = a, OccurredAt = Now.AddDays(-1) };
        var deleted = new TimelineEntry { SubjectId = a, OccurredAt = Now, DeletedAt = Now };
        var other = new TimelineEntry { SubjectId = b, OccurredAt = Now };

        var result = TimelineViews.ForSubject([older, newer, deleted, other], a);

        Assert.Equal([newer.Id, older.Id], result.Select(e => e.Id));
    }
}
