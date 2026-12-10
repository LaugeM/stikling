using Stikling.Core.Models;
using Stikling.Core.Problems;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

public class ProblemLeadUpTests
{
    private static readonly DateOnly Started = new(2026, 10, 14);
    private static readonly DateTimeOffset Now = new(2026, 10, 20, 12, 0, 0, TimeSpan.Zero);

    private static DateOnly Ago(int days) => Started.AddDays(-days);

    private static DateOnly LocalDay(DateTimeOffset moment) => DateOnly.FromDateTime(moment.DateTime);

    private static Place Room(string name) => new() { Name = name, CreatedAt = Now };

    private static Place Spot(string name, Guid roomId) => new() { Name = name, RoomId = roomId, CreatedAt = Now };

    private static Plant InPlace(Guid? placeId, string name = "Monstera") =>
        new() { Nickname = name, PlaceId = placeId, CreatedAt = Now };

    private static Problem AProblem(Plant plant, DateOnly? started = null) => new()
    {
        SubjectType = SubjectType.Plant,
        SubjectId = plant.Id,
        StartedOn = started ?? Started,
        Signs = [nameof(ProblemSign.YellowLeaves)],
        CreatedAt = Now
    };

    private static TimelineEntry Entry(Plant plant, DateOnly day, TimelineKind kind, TimelineEvent? @event = null, int hour = 12) => new()
    {
        SubjectType = SubjectType.Plant,
        SubjectId = plant.Id,
        Kind = kind,
        Event = @event,
        OccurredAt = new DateTimeOffset(day.Year, day.Month, day.Day, hour, 0, 0, TimeSpan.Zero),
        CreatedAt = Now
    };

    private static CareLog Care(Plant plant, DateOnly day, CareKind kind, bool withProduct = false) => new()
    {
        PlantId = plant.Id,
        OccurredOn = day,
        Kind = kind,
        Products = withProduct ? [new ProductDose { Name = "Hydro feed" }] : [],
        CreatedAt = Now
    };

    private static PestCase Case(DateOnly started, Guid[] foundOn, Guid[]? covers = null, DateOnly? resolved = null) => new()
    {
        StartedOn = started,
        ResolvedOn = resolved,
        FoundOnPlantIds = [.. foundOn],
        PlantIds = [.. covers ?? []],
        CreatedAt = Now
    };

    private static PlaceReading Reading(Guid placeId, DateOnly day, int lux = 1200) => new()
    {
        PlaceId = placeId,
        Day = day,
        Lux = lux,
        CreatedAt = Now
    };

    private static IReadOnlyList<LeadUpItem> Of(
        Problem problem, Plant plant,
        TimelineEntry[]? timeline = null, CareLog[]? care = null, PestCase[]? cases = null,
        Plant[]? plants = null, Place[]? places = null, PlaceReading[]? readings = null) =>
        ProblemLeadUp.Of(
            problem, plant, timeline ?? [], care ?? [], cases ?? [],
            plants ?? [plant], new Places(places ?? []), readings ?? [], LocalDay);

    [Fact]
    public void The_window_runs_from_30_days_before_the_start_up_to_and_including_the_start_day()
    {
        var room = Room("Living room");
        var plant = InPlace(room.Id);
        var problem = AProblem(plant);

        var result = Of(problem, plant, places: [room], timeline:
        [
            Entry(plant, Ago(31), TimelineKind.Change),
            Entry(plant, Ago(30), TimelineKind.Change),
            Entry(plant, Ago(1), TimelineKind.Change),
            Entry(plant, Started, TimelineKind.Change),
            Entry(plant, Started.AddDays(1), TimelineKind.Change)
        ]);

        Assert.Equal([Ago(30), Ago(1), Started], result.Select(i => i.Day));
    }

    [Fact]
    public void Deleted_records_are_left_out()
    {
        var room = Room("Living room");
        var plant = InPlace(room.Id);
        var neighbour = InPlace(room.Id, "Hoya");
        var problem = AProblem(plant);

        var deletedEntry = Entry(plant, Ago(2), TimelineKind.Change);
        deletedEntry.DeletedAt = Now;
        var deletedCare = Care(plant, Ago(2), CareKind.Fertilised);
        deletedCare.DeletedAt = Now;
        var deletedCase = Case(Ago(2), [neighbour.Id]);
        deletedCase.DeletedAt = Now;
        var deletedReading = Reading(room.Id, Ago(2));
        deletedReading.DeletedAt = Now;

        var result = Of(problem, plant,
            plants: [plant, neighbour], places: [room],
            timeline: [deletedEntry], care: [deletedCare], cases: [deletedCase], readings: [deletedReading]);

        Assert.Empty(result);
    }

    [Fact]
    public void A_move_line_counts_and_a_problem_line_note_and_photo_do_not()
    {
        var room = Room("Living room");
        var plant = InPlace(room.Id);
        var problem = AProblem(plant);

        var result = Of(problem, plant, places: [room], timeline:
        [
            Entry(plant, Ago(6), TimelineKind.Change, TimelineEvent.Problem),
            Entry(plant, Ago(6), TimelineKind.Change, TimelineEvent.LookedOver),
            Entry(plant, Ago(6), TimelineKind.Change, TimelineEvent.Measured),
            Entry(plant, Ago(5), TimelineKind.Note),
            Entry(plant, Ago(5), TimelineKind.Photo),
            Entry(plant, Ago(4), TimelineKind.Change),
            Entry(plant, Ago(3), TimelineKind.Change, TimelineEvent.MovedHouse),
            Entry(plant, Ago(3), TimelineKind.Change, TimelineEvent.Pest),
            Entry(plant, Ago(2), TimelineKind.Created, TimelineEvent.Arrived),
            Entry(plant, Ago(2), TimelineKind.Change, TimelineEvent.Arrived)
        ]);

        Assert.Equal([Ago(4), Ago(3), Ago(3), Ago(2)], result.Select(i => i.Day));
        Assert.All(result, i => Assert.Equal(LeadUpKind.History, i.Kind));
    }

    [Fact]
    public void A_feed_counts_and_a_watering_or_a_top_up_without_a_product_does_not()
    {
        var room = Room("Living room");
        var plant = InPlace(room.Id);
        var other = InPlace(room.Id, "Hoya");
        var problem = AProblem(plant);

        var result = Of(problem, plant, plants: [plant, other], places: [room], care:
        [
            Care(plant, Ago(4), CareKind.Fertilised, withProduct: true),
            Care(plant, Ago(3), CareKind.Fertilised),
            Care(plant, Ago(3), CareKind.ToppedUp, withProduct: true),
            Care(plant, Ago(2), CareKind.ToppedUp),
            Care(plant, Ago(2), CareKind.Watered, withProduct: true),
            Care(other, Ago(1), CareKind.Fertilised)
        ]);

        Assert.Equal([Ago(4), Ago(3), Ago(3)], result.Select(i => i.Day));
        Assert.All(result, i => Assert.Equal(LeadUpKind.Fed, i.Kind));
    }

    [Fact]
    public void A_pest_case_on_another_plant_in_the_same_room_counts_and_one_in_another_room_does_not()
    {
        var living = Room("Living room");
        var window = Spot("By the window", living.Id);
        var kitchen = Room("Kitchen");
        var plant = InPlace(living.Id);
        var neighbour = InPlace(living.Id, "Hoya");
        var neighbourInSpot = InPlace(window.Id, "Fern");
        var elsewhere = InPlace(kitchen.Id, "Basil");
        var problem = AProblem(plant);

        var result = Of(problem, plant,
            plants: [plant, neighbour, neighbourInSpot, elsewhere],
            places: [living, window, kitchen],
            cases:
            [
                Case(Ago(5), [neighbour.Id]),
                Case(Ago(4), [neighbourInSpot.Id]),
                Case(Ago(3), [elsewhere.Id]),
                Case(Ago(3), [plant.Id]),
                Case(Ago(2), [elsewhere.Id], covers: [neighbour.Id])
            ]);

        Assert.Equal([Ago(5), Ago(4), Ago(2)], result.Select(i => i.Day));
        Assert.All(result, i => Assert.Equal(LeadUpKind.PestNearby, i.Kind));
        Assert.Same(neighbour, result[0].NearbyPlant);
        Assert.Same(neighbourInSpot, result[1].NearbyPlant);
        Assert.Same(neighbour, result[2].NearbyPlant);
    }

    [Fact]
    public void A_case_resolved_before_the_window_is_left_out_and_one_from_before_the_window_keeps_its_own_start()
    {
        var living = Room("Living room");
        var plant = InPlace(living.Id);
        var neighbour = InPlace(living.Id, "Hoya");
        var problem = AProblem(plant);

        var result = Of(problem, plant, plants: [plant, neighbour], places: [living], cases:
        [
            Case(Ago(40), [neighbour.Id], resolved: Ago(31)),
            Case(Ago(40), [neighbour.Id], resolved: Ago(30)),
            Case(Ago(10), [neighbour.Id], resolved: Ago(5)),
            Case(Started.AddDays(1), [neighbour.Id])
        ]);

        Assert.Equal([Ago(40), Ago(10)], result.Select(i => i.Day));
    }

    [Fact]
    public void The_readings_of_the_spot_count_and_the_room_readings_are_used_only_when_the_spot_has_none()
    {
        var living = Room("Living room");
        var window = Spot("By the window", living.Id);
        var plant = InPlace(window.Id);
        var problem = AProblem(plant);

        var withOwn = Of(problem, plant, places: [living, window], readings:
        [
            Reading(window.Id, Ago(6)),
            Reading(window.Id, Ago(40)),
            Reading(living.Id, Ago(3))
        ]);
        Assert.Equal([Ago(6)], withOwn.Select(i => i.Day));
        Assert.Equal(LeadUpKind.Reading, withOwn[0].Kind);
        Assert.Equal(window.Id, withOwn[0].Reading!.PlaceId);

        // Older readings of its own still count as the spot having readings, so the room's aren't used
        var olderOnly = Of(problem, plant, places: [living, window], readings:
        [
            Reading(window.Id, Ago(40)),
            Reading(living.Id, Ago(3))
        ]);
        Assert.Empty(olderOnly);

        var fallback = Of(problem, plant, places: [living, window], readings: [Reading(living.Id, Ago(3))]);
        Assert.Equal([Ago(3)], fallback.Select(i => i.Day));
        Assert.Equal(living.Id, fallback[0].Reading!.PlaceId);
    }

    [Fact]
    public void A_plant_without_a_place_has_no_nearby_pests_and_no_readings()
    {
        var living = Room("Living room");
        var neighbour = InPlace(living.Id, "Hoya");
        var plant = InPlace(null);
        var problem = AProblem(plant);

        var result = Of(problem, plant, plants: [plant, neighbour], places: [living],
            cases: [Case(Ago(2), [neighbour.Id])], readings: [Reading(living.Id, Ago(2))]);

        Assert.Empty(result);
    }

    [Fact]
    public void Items_are_ordered_by_day_then_kind_then_time_within_the_kind()
    {
        var living = Room("Living room");
        var plant = InPlace(living.Id);
        var neighbour = InPlace(living.Id, "Hoya");
        var problem = AProblem(plant);

        var result = Of(problem, plant, plants: [plant, neighbour], places: [living],
            timeline:
            [
                Entry(plant, Ago(5), TimelineKind.Change),
                Entry(plant, Ago(2), TimelineKind.Change, hour: 15),
                Entry(plant, Ago(2), TimelineKind.Change, hour: 9)
            ],
            care: [Care(plant, Ago(2), CareKind.Fertilised)],
            cases: [Case(Ago(2), [neighbour.Id])],
            readings: [Reading(living.Id, Ago(2))]);

        Assert.Equal(
            [
                (Ago(5), LeadUpKind.History),
                (Ago(2), LeadUpKind.History),
                (Ago(2), LeadUpKind.History),
                (Ago(2), LeadUpKind.Fed),
                (Ago(2), LeadUpKind.PestNearby),
                (Ago(2), LeadUpKind.Reading)
            ],
            result.Select(i => (i.Day, i.Kind)));
        Assert.Equal(9, result[1].Entry!.OccurredAt.Hour);
        Assert.Equal(15, result[2].Entry!.OccurredAt.Hour);
    }

    [Fact]
    public void A_pest_treatment_or_check_line_is_left_out_but_a_pest_found_line_counts()
    {
        var plant = InPlace(null);
        var problem = AProblem(plant);
        var found = Entry(plant, Ago(5), TimelineKind.Change, TimelineEvent.Pest);
        var treated = Entry(plant, Ago(4), TimelineKind.Change, TimelineEvent.Pest);
        treated.PestTreatmentId = Guid.NewGuid();

        var result = Of(problem, plant, timeline: [found, treated]);

        Assert.Equal([found.Id], result.Select(i => i.Entry!.Id));
    }
}
