using Stikling.Core.Calendar;
using Stikling.Core.Models;
using Stikling.Core.Today;

namespace Stikling.Core.Tests;

public class TodayIndexTests
{
    private static readonly DateOnly Today = new(2026, 4, 20);
    private static readonly TimeProvider Time = new FixedTime(new DateTimeOffset(2026, 4, 20, 12, 0, 0, TimeSpan.Zero));

    private readonly List<Plant> plants = [];
    private readonly List<CareLog> logs = [];
    private readonly List<TimelineEntry> changes = [];

    private TodayData Data() => new()
    {
        Plants = plants,
        CareLogs = logs,
        PlantChanges = changes,
        Settings = new UserSettings { WateringReminder = true }
    };

    // Nine weekly waterings, so the plant has enough gaps for a watering season factor
    private Plant Weekly(string name, DateOnly last)
    {
        var plant = new Plant { Nickname = name };
        plants.Add(plant);
        for (var i = 0; i < 9; i++)
            logs.Add(new CareLog { PlantId = plant.Id, Kind = CareKind.Watered, OccurredOn = last.AddDays(-7 * i) });
        return plant;
    }

    [Fact]
    public void The_index_groups_logs_and_changes_by_plant_like_a_manual_grouping()
    {
        var a = new Plant { Nickname = "A" };
        var b = new Plant { Nickname = "B" };
        plants.AddRange([a, b]);
        logs.Add(new CareLog { PlantId = a.Id, Kind = CareKind.Watered, OccurredOn = Today });
        logs.Add(new CareLog { PlantId = b.Id, Kind = CareKind.Watered, OccurredOn = Today });
        logs.Add(new CareLog { PlantId = a.Id, Kind = CareKind.Repotted, OccurredOn = Today.AddDays(-1) });
        changes.Add(new TimelineEntry { SubjectType = SubjectType.Plant, SubjectId = a.Id, Kind = TimelineKind.Change, OccurredAt = new DateTimeOffset(2026, 4, 19, 9, 0, 0, TimeSpan.Zero), Text = "Repotted" });
        changes.Add(new TimelineEntry { SubjectType = SubjectType.Plant, SubjectId = b.Id, Kind = TimelineKind.Note, OccurredAt = new DateTimeOffset(2026, 4, 20, 9, 0, 0, TimeSpan.Zero), Text = "Hi" });
        var data = Data();

        Assert.Equal(logs.Where(l => l.PlantId == a.Id), data.Index.CareLogsByPlant[a.Id]);
        Assert.Equal(logs.Where(l => l.PlantId == b.Id), data.Index.CareLogsByPlant[b.Id]);
        Assert.Empty(data.Index.CareLogsByPlant[Guid.NewGuid()]);
        Assert.Equal(changes.Where(c => c.SubjectId == a.Id), data.Index.PlantChangesBySubject[a.Id]);
        Assert.Single(data.Index.PlantChangesBySubject[b.Id]);
    }

    [Fact]
    public void The_index_is_worked_out_once_and_rebuilt_when_the_lists_are_replaced()
    {
        var a = new Plant { Nickname = "A" };
        plants.Add(a);
        logs.Add(new CareLog { PlantId = a.Id, Kind = CareKind.Watered, OccurredOn = Today });
        var data = Data();

        Assert.Same(data.Index, data.Index);

        var changed = data with { CareLogs = [.. logs, new CareLog { PlantId = a.Id, Kind = CareKind.Rotated, OccurredOn = Today }] };

        Assert.NotSame(data.Index, changed.Index);
        Assert.Equal(2, changed.Index.CareLogsByPlant[a.Id].Count());
        Assert.Single(data.Index.CareLogsByPlant[a.Id]);
    }

    [Fact]
    public void The_30_day_notice_feed_matches_the_days_worked_out_one_by_one_without_a_shared_cache()
    {
        Weekly("Fern", Today.AddDays(-7));
        Weekly("Cactus", Today.AddDays(-10));
        var data = Data();

        var feed = TodayNotice.Days(data, Time);

        var expected = new List<NoticeDay>();
        for (var i = 0; i < TodayNotice.DaysAhead; i++)
        {
            var day = Today.AddDays(i);
            if (TodayNotice.Text(TodaySections.For(data, day, Time)) is { } text)
                expected.Add(new NoticeDay(day, text));
        }

        Assert.NotEmpty(expected);
        Assert.Equal(expected, feed);
    }

    [Fact]
    public void The_calendar_feed_matches_the_days_worked_out_one_by_one_without_a_shared_cache()
    {
        Weekly("Fern", Today.AddDays(-7));
        Weekly("Cactus", Today.AddDays(-10));
        var data = Data();

        var feed = CalendarFeed.Days(data, Time, "today");

        var expected = new List<(DateOnly Day, string Description)>();
        for (var i = 0; i < TodayNotice.DaysAhead; i++)
        {
            var day = Today.AddDays(i);
            var parts = TodayNotice.Parts(TodaySections.For(data, day, Time));
            if (TodayNotice.Join(parts) is not null)
                expected.Add((day, CalendarFeed.Describe(parts, "today")));
        }

        Assert.NotEmpty(expected);
        Assert.Equal(expected.Select(e => e.Day), feed.Select(d => d.Day));
        Assert.Equal(expected.Select(e => e.Description), feed.Select(d => d.Description));
    }
}
