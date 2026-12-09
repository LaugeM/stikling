using Stikling.Core.Measurements;
using Stikling.Core.Models;

namespace Stikling.Core.Tests;

public class CurveEventsTests
{
    private static readonly DateOnly Today = new(2026, 10, 11);

    private static DateOnly Ago(int days) => Today.AddDays(-days);

    private static DateOnly LocalDay(DateTimeOffset moment) => DateOnly.FromDateTime(moment.DateTime);

    private static CareLog Care(Plant plant, DateOnly day, CareKind kind) =>
        new() { PlantId = plant.Id, OccurredOn = day, Kind = kind };

    private static TimelineEntry Change(Plant plant, DateOnly day, string text, Guid? treatmentId = null) => new()
    {
        SubjectType = SubjectType.Plant,
        SubjectId = plant.Id,
        Kind = TimelineKind.Change,
        OccurredAt = new DateTimeOffset(day.Year, day.Month, day.Day, 12, 0, 0, TimeSpan.Zero),
        Text = text,
        PestTreatmentId = treatmentId
    };

    private static PestTreatment Treated(Plant plant, DateOnly day) =>
        new() { PlantId = plant.Id, OccurredOn = day, Kind = PestTreatmentKind.Treated };

    private static IReadOnlyList<CurveEvent> Of(
        Plant plant, CareLog[]? care = null, TimelineEntry[]? timeline = null, PestTreatment[]? treatments = null) =>
        CurveEvents.Of(plant.Id, care ?? [], timeline ?? [], treatments ?? [], LocalDay);

    [Fact]
    public void A_repot_is_a_marker_on_its_day()
    {
        var plant = new Plant { Nickname = "Hoya" };

        Assert.Equal([new CurveEvent(Ago(3), CurveEventKind.Repotted, null)], Of(plant, [Care(plant, Ago(3), CareKind.Repotted)]));
    }

    [Fact]
    public void A_repot_is_matched_to_the_history_entry_written_the_same_day()
    {
        var plant = new Plant { Nickname = "Hoya" };
        var entry = Change(plant, Ago(3), "Repotted into a bigger pot");

        Assert.Equal(
            [new CurveEvent(Ago(3), CurveEventKind.Repotted, entry.Id)],
            Of(plant, [Care(plant, Ago(3), CareKind.Repotted)], [entry, Change(plant, Ago(1), "Repotted elsewhere")]));
    }

    [Fact]
    public void A_repot_with_no_entry_the_same_day_has_no_entry_id()
    {
        var plant = new Plant { Nickname = "Hoya" };

        Assert.Equal(
            [new CurveEvent(Ago(3), CurveEventKind.Repotted, null)],
            Of(plant, [Care(plant, Ago(3), CareKind.Repotted)], [Change(plant, Ago(2), "Repotted into a bigger pot")]));
    }

    [Fact]
    public void A_feed_is_a_marker_with_no_entry()
    {
        var plant = new Plant { Nickname = "Hoya" };

        Assert.Equal([new CurveEvent(Ago(2), CurveEventKind.Fed, null)], Of(plant, [Care(plant, Ago(2), CareKind.Fertilised)]));
    }

    [Fact]
    public void A_move_is_a_marker_on_the_entry()
    {
        var plant = new Plant { Nickname = "Hoya" };
        var to = Change(plant, Ago(4), "Moved to Hall");
        var from = Change(plant, Ago(1), "Light: Bright\nMoved from Kitchen to Hall");

        Assert.Equal(
            [new CurveEvent(Ago(4), CurveEventKind.Moved, to.Id), new CurveEvent(Ago(1), CurveEventKind.Moved, from.Id)],
            Of(plant, timeline: [to, from]));
    }

    [Fact]
    public void Placed_in_and_removed_from_are_not_moves()
    {
        var plant = new Plant { Nickname = "Hoya" };

        Assert.Empty(Of(plant, timeline: [Change(plant, Ago(1), "Placed in Hall"), Change(plant, Ago(1), "Removed from Hall")]));
    }

    [Fact]
    public void The_day_of_a_move_is_the_local_day_of_the_entry()
    {
        var plant = new Plant { Nickname = "Hoya" };
        var entry = Change(plant, Ago(4), "Moved to Hall");

        var result = CurveEvents.Of(plant.Id, [], [entry], [], _ => Ago(9));

        Assert.Equal([new CurveEvent(Ago(9), CurveEventKind.Moved, entry.Id)], result);
    }

    [Fact]
    public void A_treatment_is_a_marker_matched_to_its_entry()
    {
        var plant = new Plant { Nickname = "Hoya" };
        var treatment = Treated(plant, Ago(5));
        var entry = Change(plant, Ago(5), "Treated with alcohol spray", treatment.Id);

        Assert.Equal(
            [new CurveEvent(Ago(5), CurveEventKind.Treated, entry.Id)],
            Of(plant, treatments: [treatment], timeline: [entry]));
    }

    [Fact]
    public void A_treatment_without_an_entry_is_a_marker_with_no_entry_id()
    {
        var plant = new Plant { Nickname = "Hoya" };

        Assert.Equal(
            [new CurveEvent(Ago(5), CurveEventKind.Treated, null)],
            Of(plant, treatments: [Treated(plant, Ago(5))]));
    }

    [Fact]
    public void A_check_is_not_a_marker()
    {
        var plant = new Plant { Nickname = "Hoya" };
        var checkedTreatment = new PestTreatment { PlantId = plant.Id, OccurredOn = Ago(6), Kind = PestTreatmentKind.Checked };

        Assert.Empty(Of(plant, treatments: [checkedTreatment]));
    }

    [Fact]
    public void Deleted_records_are_left_out()
    {
        var plant = new Plant { Nickname = "Hoya" };
        var deletedCare = Care(plant, Ago(1), CareKind.Repotted);
        deletedCare.DeletedAt = DateTimeOffset.UtcNow;
        var deletedEntry = Change(plant, Ago(2), "Moved to Hall");
        deletedEntry.DeletedAt = DateTimeOffset.UtcNow;
        var deletedTreatment = Treated(plant, Ago(3));
        deletedTreatment.DeletedAt = DateTimeOffset.UtcNow;

        Assert.Empty(Of(plant, [deletedCare], [deletedEntry], [deletedTreatment]));
    }

    [Fact]
    public void Another_plants_records_are_left_out()
    {
        var plant = new Plant { Nickname = "Hoya" };
        var other = new Plant { Nickname = "Ficus" };

        Assert.Empty(Of(plant,
            [Care(other, Ago(1), CareKind.Repotted), Care(other, Ago(1), CareKind.Fertilised)],
            [Change(other, Ago(1), "Moved to Hall")],
            [Treated(other, Ago(1))]));
    }

    [Fact]
    public void An_entry_for_a_propagation_is_left_out()
    {
        var plant = new Plant { Nickname = "Hoya" };
        var propagationEntry = new TimelineEntry
        {
            SubjectType = SubjectType.Propagation,
            SubjectId = Guid.NewGuid(),
            Kind = TimelineKind.Change,
            OccurredAt = new DateTimeOffset(Ago(1).Year, Ago(1).Month, Ago(1).Day, 12, 0, 0, TimeSpan.Zero),
            Text = "Moved to Hall"
        };

        Assert.Empty(Of(plant, timeline: [propagationEntry]));
    }

    [Fact]
    public void The_events_come_oldest_first_and_by_kind_on_the_same_day()
    {
        var plant = new Plant { Nickname = "Hoya" };
        var treatment = Treated(plant, Ago(2));
        var treatedEntry = Change(plant, Ago(2), "Treated", treatment.Id);
        var move = Change(plant, Ago(2), "Moved to Hall");

        var result = Of(plant,
            [Care(plant, Ago(2), CareKind.Fertilised), Care(plant, Ago(2), CareKind.Repotted), Care(plant, Ago(6), CareKind.Fertilised)],
            [move, treatedEntry],
            [treatment]);

        Assert.Equal(
            [
                new CurveEvent(Ago(6), CurveEventKind.Fed, null),
                new CurveEvent(Ago(2), CurveEventKind.Repotted, null),
                new CurveEvent(Ago(2), CurveEventKind.Moved, move.Id),
                new CurveEvent(Ago(2), CurveEventKind.Fed, null),
                new CurveEvent(Ago(2), CurveEventKind.Treated, treatedEntry.Id)
            ],
            result);
    }
}
