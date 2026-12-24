using Stikling.Core.Care;
using Stikling.Core.Mcp;
using Stikling.Core.Models;

namespace Stikling.Core.Tests;

public class RecentCareTests
{
    private static readonly DateOnly Today = new(2026, 12, 15);
    private static readonly Guid PlantId = Guid.NewGuid();

    private static CareLog Log(int daysAgo, CareKind kind = CareKind.Watered, Guid? plant = null) =>
        new() { PlantId = plant ?? PlantId, OccurredOn = Today.AddDays(-daysAgo), Kind = kind };

    [Fact]
    public void Entries_come_newest_first_and_only_from_the_window()
    {
        var result = RecentCare.For([Log(10), Log(0), Log(3, CareKind.Fertilised), Log(14), Log(13)], PlantId, Today, 14);

        Assert.Equal([Today, Today.AddDays(-3), Today.AddDays(-10), Today.AddDays(-13)], result.Entries.Select(e => e.Date));
        Assert.Equal("Fertilised", result.Entries[1].Kind);
        Assert.Equal(4, result.Total);
    }

    [Fact]
    public void Other_plants_deleted_entries_and_future_days_are_left_out()
    {
        var deleted = Log(1);
        deleted.DeletedAt = DateTimeOffset.UtcNow;

        var result = RecentCare.For([Log(1, plant: Guid.NewGuid()), deleted, Log(-1), Log(2)], PlantId, Today, 14);

        Assert.Equal([Today.AddDays(-2)], result.Entries.Select(e => e.Date));
    }

    [Fact]
    public void The_days_are_kept_between_one_and_sixty()
    {
        var logs = new[] { Log(0), Log(1), Log(59), Log(60) };

        Assert.Single(RecentCare.For(logs, PlantId, Today, 0).Entries);
        Assert.Equal(3, RecentCare.For(logs, PlantId, Today, 1000).Entries.Count);
    }

    [Fact]
    public void At_most_thirty_are_returned_but_the_total_counts_them_all()
    {
        var logs = Enumerable.Range(0, 40).Select(i => Log(i % 14)).ToList();

        var result = RecentCare.For(logs, PlantId, Today, 14);

        Assert.Equal(RecentCare.MaxEntries, result.Entries.Count);
        Assert.Equal(40, result.Total);
    }

    [Fact]
    public void Care_of_an_own_kind_goes_by_the_last_name_the_kind_had()
    {
        var renamed = new OwnCareKind { Name = "Wiped leaves" };
        var removed = new OwnCareKind { Name = "Showered", DeletedAt = DateTimeOffset.UtcNow };
        var stripped = new OwnCareKind { DeletedAt = DateTimeOffset.UtcNow }; // the server drops the name when a kind is removed
        CareLog Own(int daysAgo, Guid kind) =>
            new() { PlantId = PlantId, OccurredOn = Today.AddDays(-daysAgo), Kind = CareKind.Rotated, OwnKindId = kind, OwnKindName = "First name" };

        var result = RecentCare.For([Own(0, renamed.Id), Own(1, removed.Id), Own(2, stripped.Id), Own(3, Guid.NewGuid())], PlantId, Today, 14,
            CareLabels.Names([renamed, removed, stripped]));

        Assert.Equal(["Wiped leaves", "Showered", "First name", "First name"], result.Entries.Select(e => e.Kind));
    }

    [Fact]
    public void A_reading_and_a_note_are_told()
    {
        var reading = Log(1, CareKind.MoistureReading);
        reading.Moisture = 3;
        reading.Notes = "  Top soil dry ";

        var entry = Assert.Single(RecentCare.For([reading], PlantId, Today, 14).Entries);

        Assert.Equal(3, entry.Moisture);
        Assert.Equal("Top soil dry", entry.Note);
    }
}
