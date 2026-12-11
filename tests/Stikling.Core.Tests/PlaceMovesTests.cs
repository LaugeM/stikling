using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

/// <summary>Moving a plant or cutting by tapping where it goes, and taking the move back.</summary>
public class PlaceMovesTests
{
    private static readonly DateTimeOffset Now = new(2026, 4, 20, 12, 0, 0, TimeSpan.Zero);
    private static readonly TimeProvider Time = new FixedTime(Now);

    private static string Label(Enum value) => value.ToString();

    private readonly FakePlaceRepository places = new();
    private readonly FakePlantRepository plants = new();
    private readonly FakePropagationRepository propagations = new();
    private readonly FakeTimelineRepository timeline = new();
    private readonly FakeGrowLightRepository lights = new();
    private readonly FakeCareLogRepository careLogs = new();
    private readonly FakePropagationCareLogRepository cuttingLogs = new();
    private readonly FakePhotoRepository photos = new();
    private readonly PlantService plantService;
    private readonly PropagationService propagationService;
    private readonly GrowLightService lightService;
    private readonly PlaceMoves moves;

    private readonly Place room;
    private readonly Place sill;
    private readonly Place shelf;

    public PlaceMovesTests()
    {
        room = places.Add("Living room");
        sill = places.Add("Windowsill", room);
        shelf = places.Add("Shelf", room);
        plantService = new PlantService(plants, timeline, Time);
        propagationService = new PropagationService(propagations, plants, timeline, cuttingLogs, careLogs, photos, Time);
        lightService = new GrowLightService(lights, places: places);
        moves = new PlaceMoves(places, plants, propagations, timeline, plantService, propagationService, lightService);
    }

    private Plant AddPlant(string name, Place? place)
    {
        var plant = new Plant { Nickname = name, PlaceId = place?.Id };
        plants.Plants[plant.Id] = plant;
        return plant;
    }

    private Propagation AddCutting(string name, Place? place)
    {
        var cutting = new Propagation { Nickname = name, PlaceId = place?.Id };
        propagations.Propagations[cutting.Id] = cutting;
        return cutting;
    }

    private PlaceMoves WithFailingHistory()
    {
        var failing = new FailingOnceTimeline(timeline, _ => true);
        return new PlaceMoves(places, plants, propagations, failing,
            new PlantService(plants, failing, Time), propagationService, lightService);
    }

    [Fact]
    public async Task Moving_to_a_spot_saves_it_and_writes_the_history_line()
    {
        var plant = AddPlant("Aloe", sill);

        var move = await moves.MoveAsync(SubjectType.Plant, plant.Id, shelf.Id, Label);

        Assert.NotNull(move);
        Assert.Equal(SubjectType.Plant, move.Type);
        Assert.Equal(plant.Id, move.Id);
        Assert.Equal("Aloe", move.Name);
        Assert.Equal(sill.Id, move.From);
        Assert.Equal(shelf.Id, move.To);
        Assert.NotNull(move.EntryId);
        Assert.False(move.CameInside);
        Assert.Null(move.HistoryError);
        Assert.Equal(shelf.Id, plants.Plants[plant.Id].PlaceId);
        var entry = timeline.Entries.Single(e => e.Id == move.EntryId);
        Assert.Equal(SubjectType.Plant, entry.SubjectType);
        Assert.Equal(plant.Id, entry.SubjectId);
        var line = Assert.Single(entry.Lines ?? [], l => l.Key == "MovedFromTo");
        Assert.Equal("Living room / Windowsill", line.Args[0].Text);
        Assert.Equal("Living room / Shelf", line.Args[1].Text);
    }

    [Fact]
    public async Task Moving_under_a_grow_light_writes_the_light_line()
    {
        var lamp = new GrowLight { Name = "Shelf LED", PlaceId = shelf.Id };
        lights.Lights[lamp.Id] = lamp;
        var plant = AddPlant("Aloe", sill);

        var move = await moves.MoveAsync(SubjectType.Plant, plant.Id, shelf.Id, Label);

        var entry = timeline.Entries.Single(e => e.Id == move!.EntryId);
        var line = Assert.Single(entry.Lines ?? [], l => l.Key == "NowUnderGrowLight");
        Assert.Equal("Shelf LED", line.Args[0].Text);
    }

    [Fact]
    public async Task Moving_away_from_a_grow_light_writes_the_light_line()
    {
        var lamp = new GrowLight { Name = "Shelf LED", PlaceId = shelf.Id };
        lights.Lights[lamp.Id] = lamp;
        var plant = AddPlant("Aloe", shelf);

        var move = await moves.MoveAsync(SubjectType.Plant, plant.Id, sill.Id, Label);

        var entry = timeline.Entries.Single(e => e.Id == move!.EntryId);
        Assert.Contains(entry.Lines ?? [], l => l.Key == "NoLongerUnderGrowLight");
    }

    [Fact]
    public async Task Moving_to_the_room_itself_works()
    {
        var plant = AddPlant("Aloe", sill);

        var move = await moves.MoveAsync(SubjectType.Plant, plant.Id, room.Id, Label);

        Assert.Equal(room.Id, move!.To);
        Assert.Equal(room.Id, plants.Plants[plant.Id].PlaceId);
    }

    [Fact]
    public async Task Moving_to_another_room_works()
    {
        var kitchen = places.Add("Kitchen");
        var plant = AddPlant("Basil", sill);

        var move = await moves.MoveAsync(SubjectType.Plant, plant.Id, kitchen.Id, Label);

        Assert.Equal(kitchen.Id, move!.To);
        Assert.Equal(kitchen.Id, plants.Plants[plant.Id].PlaceId);
    }

    [Fact]
    public async Task Moving_a_cutting_works()
    {
        var cutting = AddCutting("Basil", sill);

        var move = await moves.MoveAsync(SubjectType.Propagation, cutting.Id, shelf.Id, Label);

        Assert.NotNull(move);
        Assert.Equal(SubjectType.Propagation, move.Type);
        Assert.Equal("Basil", move.Name);
        Assert.Equal(sill.Id, move.From);
        Assert.Equal(shelf.Id, move.To);
        Assert.NotNull(move.EntryId);
        Assert.False(move.CameInside);
        Assert.Equal(shelf.Id, propagations.Propagations[cutting.Id].PlaceId);
        Assert.Contains(timeline.Entries, e => e.Id == move.EntryId && e.SubjectType == SubjectType.Propagation);
    }

    [Fact]
    public async Task Moving_to_where_it_already_is_returns_null()
    {
        var plant = AddPlant("Aloe", sill);

        Assert.Null(await moves.MoveAsync(SubjectType.Plant, plant.Id, sill.Id, Label));
        Assert.Equal(sill.Id, plants.Plants[plant.Id].PlaceId);
        Assert.Empty(timeline.Entries);
    }

    [Fact]
    public async Task A_place_merged_into_the_target_counts_as_already_there()
    {
        var old = places.Add("Old shelf", room);
        old.MergedIntoId = shelf.Id;
        old.DeletedAt = DateTimeOffset.UnixEpoch;
        var plant = AddPlant("Aloe", old);

        Assert.Null(await moves.MoveAsync(SubjectType.Plant, plant.Id, shelf.Id, Label));
    }

    [Fact]
    public async Task Moving_to_a_place_in_a_room_left_behind_throws()
    {
        var before = places.Add("Old living room");
        before.LeftOn = new DateOnly(2026, 1, 1);
        var oldSpot = places.Add("Shelf", before);
        var plant = AddPlant("Aloe", sill);

        await Assert.ThrowsAsync<InvalidOperationException>(
            () => moves.MoveAsync(SubjectType.Plant, plant.Id, oldSpot.Id, Label));
    }

    [Fact]
    public async Task Moving_to_a_place_that_is_gone_throws()
    {
        var plant = AddPlant("Aloe", sill);

        await Assert.ThrowsAsync<InvalidOperationException>(
            () => moves.MoveAsync(SubjectType.Plant, plant.Id, Guid.NewGuid(), Label));
    }

    [Fact]
    public async Task A_plant_that_is_gone_or_not_in_the_collection_is_not_moved()
    {
        var died = AddPlant("Died", sill);
        died.Status = PlantStatus.Died;
        var potted = AddPlant("Potted", sill);
        potted.PottedWithPlantId = Guid.NewGuid();
        var deleted = AddPlant("Deleted", sill);
        deleted.DeletedAt = DateTimeOffset.UnixEpoch;

        Assert.Null(await moves.MoveAsync(SubjectType.Plant, died.Id, shelf.Id, Label));
        Assert.Null(await moves.MoveAsync(SubjectType.Plant, potted.Id, shelf.Id, Label));
        Assert.Null(await moves.MoveAsync(SubjectType.Plant, deleted.Id, shelf.Id, Label));
        Assert.Equal(sill.Id, plants.Plants[died.Id].PlaceId);
    }

    [Fact]
    public async Task A_finished_propagation_is_not_moved()
    {
        var cutting = AddCutting("Basil", sill);
        cutting.Stage = PropagationStage.Done;

        Assert.Null(await moves.MoveAsync(SubjectType.Propagation, cutting.Id, shelf.Id, Label));
    }

    [Fact]
    public async Task Moving_in_from_outdoors_marks_it_as_came_inside()
    {
        var balcony = places.Add("Balcony");
        balcony.Outdoors = true;
        var table = places.Add("Table", balcony);
        var plant = AddPlant("Aloe", table);

        var move = await moves.MoveAsync(SubjectType.Plant, plant.Id, sill.Id, Label);

        Assert.True(move!.CameInside);
    }

    [Fact]
    public async Task A_plant_already_in_quarantine_does_not_count_as_came_inside()
    {
        var balcony = places.Add("Balcony");
        balcony.Outdoors = true;
        var table = places.Add("Table", balcony);
        var plant = AddPlant("Aloe", table);
        plant.QuarantinedSince = new DateOnly(2026, 4, 1);

        var move = await moves.MoveAsync(SubjectType.Plant, plant.Id, sill.Id, Label);

        Assert.False(move!.CameInside);
    }

    [Fact]
    public async Task When_the_history_fails_after_the_save_the_move_is_kept_with_the_error()
    {
        var plant = AddPlant("Aloe", sill);

        var move = await WithFailingHistory().MoveAsync(SubjectType.Plant, plant.Id, shelf.Id, Label);

        Assert.NotNull(move);
        Assert.Null(move.EntryId);
        Assert.Equal("Offline", move.HistoryError);
        Assert.Equal(shelf.Id, plants.Plants[plant.Id].PlaceId);
        Assert.Empty(timeline.Entries);

        Assert.True(await WithFailingHistory().UndoAsync(move));
        Assert.Equal(sill.Id, plants.Plants[plant.Id].PlaceId);
    }

    [Fact]
    public async Task Undo_puts_it_back_and_takes_the_history_line_off()
    {
        var plant = AddPlant("Aloe", sill);
        var other = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            Kind = TimelineKind.Change,
            OccurredAt = Now
        };
        timeline.Entries.Add(other);
        var move = (await moves.MoveAsync(SubjectType.Plant, plant.Id, shelf.Id, Label))!;

        Assert.True(await moves.UndoAsync(move));

        Assert.Equal(sill.Id, plants.Plants[plant.Id].PlaceId);
        Assert.True(timeline.Entries.Single(e => e.Id == move.EntryId).IsDeleted);
        Assert.False(other.IsDeleted);
    }

    [Fact]
    public async Task Undo_of_a_cutting_puts_it_back()
    {
        var cutting = AddCutting("Basil", sill);
        var move = (await moves.MoveAsync(SubjectType.Propagation, cutting.Id, shelf.Id, Label))!;

        Assert.True(await moves.UndoAsync(move));

        Assert.Equal(sill.Id, propagations.Propagations[cutting.Id].PlaceId);
        Assert.True(timeline.Entries.Single(e => e.Id == move.EntryId).IsDeleted);
    }

    [Fact]
    public async Task Undo_is_refused_when_it_has_been_moved_again_since()
    {
        var plant = AddPlant("Aloe", sill);
        var first = (await moves.MoveAsync(SubjectType.Plant, plant.Id, shelf.Id, Label))!;
        await moves.MoveAsync(SubjectType.Plant, plant.Id, room.Id, Label);

        Assert.False(await moves.UndoAsync(first));

        Assert.Equal(room.Id, plants.Plants[plant.Id].PlaceId);
        Assert.False(timeline.Entries.Single(e => e.Id == first.EntryId).IsDeleted);
    }

    [Fact]
    public async Task Undo_is_refused_when_the_place_it_came_from_is_gone()
    {
        var plant = AddPlant("Aloe", sill);
        var move = (await moves.MoveAsync(SubjectType.Plant, plant.Id, shelf.Id, Label))!;
        await places.DeleteAsync(sill.Id);

        Assert.False(await moves.UndoAsync(move));

        Assert.Equal(shelf.Id, plants.Plants[plant.Id].PlaceId);
    }

    [Fact]
    public async Task Undo_is_refused_when_the_place_it_came_from_is_in_a_room_left_behind()
    {
        var before = places.Add("Old living room");
        before.LeftOn = new DateOnly(2026, 1, 1);
        var oldSpot = places.Add("Shelf", before);
        var plant = AddPlant("Aloe", oldSpot);
        var move = (await moves.MoveAsync(SubjectType.Plant, plant.Id, sill.Id, Label))!;

        Assert.False(await moves.UndoAsync(move));

        Assert.Equal(sill.Id, plants.Plants[plant.Id].PlaceId);
    }
}
