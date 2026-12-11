using Stikling.Core.Models;
using Stikling.Core.Pots;
using Stikling.Core.Readings;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

/// <summary>The colours the room map draws with: last watered, light and pests.</summary>
public class MapColoursTests
{
    private static readonly DateOnly Today = new(2026, 4, 20);

    private readonly FakePlaceRepository places = new();
    private readonly Place room;
    private readonly Place sill;
    private readonly Place shelf;

    public MapColoursTests()
    {
        room = places.Add("Living room");
        sill = places.Add("Windowsill", room);
        shelf = places.Add("Shelf", room);
    }

    private static Plant Plant(string name, Place? place = null) => new() { Nickname = name, PlaceId = place?.Id };

    private static Propagation Cutting(string name, Place? place = null) => new() { Nickname = name, PlaceId = place?.Id };

    private static MapItem ItemOf(Plant plant) => MapItem.Of(plant);

    private static MapItem ItemOf(Propagation cutting) => MapItem.Of(cutting, ContainerList.None);

    private static CareLog Log(Plant plant, CareKind kind, int daysAgo) =>
        new() { PlantId = plant.Id, Kind = kind, OccurredOn = Today.AddDays(-daysAgo) };

    private static PropagationCareLog CuttingLog(Propagation cutting, PropagationCareKind kind, int daysAgo) =>
        new() { PropagationId = cutting.Id, Kind = kind, OccurredOn = Today.AddDays(-daysAgo) };

    private static LastWatered WaterOf(MapItem item, IEnumerable<CareLog> logs, IEnumerable<PropagationCareLog> cuttingLogs) =>
        MapWater.For([item], logs, cuttingLogs, Today)[item.Id];

    // Last watered

    [Theory]
    [InlineData(0, 0, WaterGroup.Week)]
    [InlineData(6, 6, WaterGroup.Week)]
    [InlineData(7, 7, WaterGroup.TwoWeeks)]
    [InlineData(13, 13, WaterGroup.TwoWeeks)]
    [InlineData(14, 14, WaterGroup.Longer)]
    public void Days_group_into_under_a_week_under_two_and_longer(int daysAgo, int days, WaterGroup group)
    {
        var plant = Plant("Aloe");

        var water = WaterOf(ItemOf(plant), [Log(plant, CareKind.Watered, daysAgo)], []);

        Assert.Equal(new LastWatered(days, group, false), water);
    }

    [Fact]
    public void A_log_dated_after_today_counts_as_zero_days()
    {
        var plant = Plant("Aloe");
        var log = Log(plant, CareKind.Watered, 0);
        log.OccurredOn = Today.AddDays(2);

        Assert.Equal(new LastWatered(0, WaterGroup.Week, false), WaterOf(ItemOf(plant), [log], []));
    }

    [Fact]
    public void Topping_up_counts_as_watered()
    {
        var plant = Plant("Aloe");

        Assert.Equal(new LastWatered(3, WaterGroup.Week, false), WaterOf(ItemOf(plant), [Log(plant, CareKind.ToppedUp, 3)], []));
    }

    [Fact]
    public void An_own_kind_stored_as_watered_counts()
    {
        var plant = Plant("Aloe");
        var log = Log(plant, CareKind.Watered, 2);
        log.OwnKindId = Guid.NewGuid();
        log.OwnKindName = "Soaked";

        Assert.Equal(new LastWatered(2, WaterGroup.Week, false), WaterOf(ItemOf(plant), [log], []));
    }

    [Fact]
    public void A_deleted_log_does_not_count()
    {
        var plant = Plant("Aloe");
        var log = Log(plant, CareKind.Watered, 2);
        log.DeletedAt = DateTimeOffset.UnixEpoch;

        Assert.Equal(new LastWatered(null, WaterGroup.NotLogged, false), WaterOf(ItemOf(plant), [log], []));
    }

    [Fact]
    public void A_not_logged_stretch_before_the_last_watering_does_not_count()
    {
        var plant = Plant("Aloe");
        plant.NotLogged.Add(new NotLoggedStretch(Today.AddDays(-40), Today.AddDays(-35)));

        Assert.Equal(new LastWatered(10, WaterGroup.TwoWeeks, false), WaterOf(ItemOf(plant), [Log(plant, CareKind.Watered, 10)], []));
    }

    [Fact]
    public void A_not_logged_stretch_since_the_last_watering_counts_as_not_logged()
    {
        var plant = Plant("Aloe");
        plant.NotLogged.Add(new NotLoggedStretch(Today.AddDays(-30), Today.AddDays(-5)));

        Assert.Equal(new LastWatered(null, WaterGroup.NotLogged, false), WaterOf(ItemOf(plant), [Log(plant, CareKind.Watered, 10)], []));
    }

    [Fact]
    public void A_log_before_the_plant_started_counting_is_not_logged()
    {
        var plant = Plant("Aloe");
        plant.WateringSince = Today.AddDays(-5);

        Assert.Equal(new LastWatered(null, WaterGroup.NotLogged, false), WaterOf(ItemOf(plant), [Log(plant, CareKind.Watered, 10)], []));
        Assert.Equal(new LastWatered(3, WaterGroup.Week, false), WaterOf(ItemOf(plant), [Log(plant, CareKind.Watered, 3)], []));
    }

    [Fact]
    public void A_cutting_water_change_is_marked_as_one()
    {
        var cutting = Cutting("Basil");

        Assert.Equal(new LastWatered(4, WaterGroup.Week, true), WaterOf(ItemOf(cutting), [], [CuttingLog(cutting, PropagationCareKind.ChangedWater, 4)]));
        Assert.Equal(new LastWatered(4, WaterGroup.Week, false), WaterOf(ItemOf(cutting), [], [CuttingLog(cutting, PropagationCareKind.Watered, 4)]));
    }

    [Fact]
    public void The_newest_cutting_log_wins()
    {
        var cutting = Cutting("Basil");
        var logs = new[] { CuttingLog(cutting, PropagationCareKind.ChangedWater, 5), CuttingLog(cutting, PropagationCareKind.Watered, 2) };

        Assert.Equal(new LastWatered(2, WaterGroup.Week, false), WaterOf(ItemOf(cutting), [], logs));
    }

    [Fact]
    public void Nothing_logged_is_not_logged()
    {
        Assert.Equal(new LastWatered(null, WaterGroup.NotLogged, false), WaterOf(ItemOf(Plant("Aloe")), [], []));
        Assert.Equal(new LastWatered(null, WaterGroup.NotLogged, false), WaterOf(ItemOf(Cutting("Basil")), [], []));
    }

    [Fact]
    public void The_same_days_give_the_same_group_whatever_the_plants_own_pace()
    {
        var usual = Plant("Usual");
        var logs = new List<CareLog>();
        for (var i = 0; i < 4; i++)
            logs.Add(Log(usual, CareKind.Watered, 10 + 7 * i));
        var once = Plant("Once");
        logs.Add(Log(once, CareKind.Watered, 10));
        var items = new[] { ItemOf(usual), ItemOf(once) };

        var water = MapWater.For(items, logs, [], Today);

        Assert.Equal(new LastWatered(10, WaterGroup.TwoWeeks, false), water[usual.Id]);
        Assert.Equal(water[usual.Id], water[once.Id]);
    }

    // Light

    private static PlaceReading Reading(Guid placeId, int? lux, int dayOffset = 0, TimeOnly? time = null, DateTimeOffset? created = null) =>
        new()
        {
            PlaceId = placeId,
            Day = Today.AddDays(dayOffset),
            Time = time,
            Lux = lux,
            CreatedAt = created ?? new DateTimeOffset(2026, 1, 1, 0, 0, 0, TimeSpan.Zero)
        };

    private IReadOnlyDictionary<Guid, PlaceLight> LightsOf(
        IEnumerable<PlaceReading> readings, IEnumerable<GrowLight>? lights = null, params Guid[] placeIds) =>
        MapLight.For(placeIds, readings, lights ?? [], places.Current);

    private Guid[] PlaceIds => [room.Id, sill.Id, shelf.Id];

    [Fact]
    public void A_spot_takes_its_own_newest_reading()
    {
        var light = LightsOf([Reading(sill.Id, 3000)], placeIds: PlaceIds);

        Assert.Equal(3000, light[sill.Id].Lux);
        Assert.Equal(LightLevel.Medium, light[sill.Id].Level);
        Assert.Equal(Today, light[sill.Id].On);
        Assert.Null(light[room.Id].Lux);
        Assert.Null(light[shelf.Id].Lux);
    }

    [Fact]
    public void A_spot_never_takes_the_rooms_reading()
    {
        var light = LightsOf([Reading(room.Id, 8000)], placeIds: PlaceIds);

        Assert.Equal(8000, light[room.Id].Lux);
        Assert.Null(light[sill.Id].Lux);
        Assert.Null(light[sill.Id].Level);
        Assert.Null(light[sill.Id].On);
    }

    [Fact]
    public void The_newest_reading_wins_by_day_then_time()
    {
        var readings = new[]
        {
            Reading(sill.Id, 9000, dayOffset: -1),
            Reading(sill.Id, 8000, time: null),
            Reading(sill.Id, 3000, time: new TimeOnly(8, 0))
        };

        Assert.Equal(3000, LightsOf(readings, placeIds: PlaceIds)[sill.Id].Lux);
    }

    [Fact]
    public void Readings_on_the_same_day_and_time_go_by_when_they_were_written()
    {
        var early = new DateTimeOffset(2026, 1, 1, 0, 0, 0, TimeSpan.Zero);
        var readings = new[]
        {
            Reading(sill.Id, 3000, time: new TimeOnly(8, 0), created: early.AddHours(1)),
            Reading(sill.Id, 5000, time: new TimeOnly(8, 0), created: early.AddHours(2))
        };

        Assert.Equal(5000, LightsOf(readings, placeIds: PlaceIds)[sill.Id].Lux);
    }

    [Fact]
    public void A_merged_spots_reading_counts_for_where_it_went()
    {
        var old = places.Add("Old windowsill", room);
        old.MergedIntoId = sill.Id;
        old.DeletedAt = DateTimeOffset.UnixEpoch;

        var light = LightsOf([Reading(old.Id, 4000)], placeIds: PlaceIds);

        Assert.Equal(4000, light[sill.Id].Lux);
    }

    [Fact]
    public void A_removed_reading_is_left_out()
    {
        var removed = Reading(sill.Id, 9000);
        removed.DeletedAt = DateTimeOffset.UnixEpoch;

        var light = LightsOf([removed, Reading(sill.Id, 1000, dayOffset: -1)], placeIds: PlaceIds);

        Assert.Equal(1000, light[sill.Id].Lux);
        Assert.Equal(Today.AddDays(-1), light[sill.Id].On);
    }

    [Fact]
    public void A_reading_with_no_lux_gives_no_light()
    {
        var reading = Reading(sill.Id, null);
        reading.TemperatureC = 20;

        var light = LightsOf([reading], placeIds: PlaceIds)[sill.Id];

        Assert.Null(light.Lux);
        Assert.Null(light.Level);
        Assert.Null(light.On);
    }

    [Theory]
    [InlineData(2152, LightLevel.Low)]
    [InlineData(2153, LightLevel.Medium)]
    [InlineData(5381, LightLevel.Medium)]
    [InlineData(5382, LightLevel.BrightIndirect)]
    [InlineData(10763, LightLevel.BrightIndirect)]
    [InlineData(10764, LightLevel.DirectSun)]
    public void Each_light_guess_cut_off(int lux, LightLevel level) =>
        Assert.Equal(level, LightGuess.For(lux));

    [Fact]
    public void A_grow_light_on_the_spot_lights_only_the_spot()
    {
        var lamp = new GrowLight { Name = "Shelf LED", PlaceId = sill.Id };

        var light = LightsOf([], [lamp], PlaceIds);

        Assert.Equal(["Shelf LED"], light[sill.Id].Lamps.Select(l => l.Name));
        Assert.Empty(light[room.Id].Lamps);
    }

    [Fact]
    public void A_grow_light_on_the_room_lights_the_room_and_its_spots()
    {
        var lamp = new GrowLight { Name = "Ceiling light", PlaceId = room.Id };

        var light = LightsOf([], [lamp], PlaceIds);

        Assert.Equal(["Ceiling light"], light[room.Id].Lamps.Select(l => l.Name));
        Assert.Equal(["Ceiling light"], light[sill.Id].Lamps.Select(l => l.Name));
        Assert.Equal(["Ceiling light"], light[shelf.Id].Lamps.Select(l => l.Name));
    }

    // Pests

    private readonly List<PestCase> cases = [];
    private readonly List<PestTreatment> treatments = [];

    private PestCase Case(PestScope scope, Place? place = null, int startedDaysAgo = 10) =>
        new()
        {
            Scope = scope,
            PlaceId = place?.Id,
            StartedOn = Today.AddDays(-startedDaysAgo)
        };

    private PestTreatment Check(PestCase item, Plant plant, int daysAgo) =>
        new()
        {
            CaseId = item.Id,
            PlantId = plant.Id,
            Kind = PestTreatmentKind.Checked,
            OccurredOn = Today.AddDays(-daysAgo)
        };

    private PestsInRoom PestsOf(IEnumerable<MapItem> items) =>
        MapPests.For(items, cases, treatments, places.Current, Today);

    [Fact]
    public void A_plant_the_pest_was_found_on_is_seen()
    {
        var seen = Plant("Seen", sill);
        var other = Plant("Other", shelf);
        var item = Case(PestScope.Everywhere);
        item.FoundOnPlantIds.Add(seen.Id);
        cases.Add(item);

        var pests = PestsOf([ItemOf(seen), ItemOf(other)]);

        Assert.Equal(PestMark.Seen, pests.Items[seen.Id].Mark);
        Assert.Equal([item], pests.Items[seen.Id].Cases);
        Assert.Equal(PestMark.None, pests.Items[other.Id].Mark);
        Assert.Equal([item], pests.OpenCases);
        Assert.Empty(pests.Unmarked);
    }

    [Fact]
    public void On_a_case_of_picked_plants_with_nothing_found_every_picked_plant_is_seen()
    {
        var picked = Plant("Picked", sill);
        var notPicked = Plant("Not picked", sill);
        var item = Case(PestScope.PickedPlants);
        item.PlantIds.Add(picked.Id);
        cases.Add(item);

        var pests = PestsOf([ItemOf(picked), ItemOf(notPicked)]);

        Assert.Equal(PestMark.Seen, pests.Items[picked.Id].Mark);
        Assert.Equal(PestMark.ToCheck, pests.Items[notPicked.Id].Mark);
    }

    [Fact]
    public void A_plant_on_the_same_spot_as_a_seen_one_is_to_check()
    {
        var seen = Plant("Seen", sill);
        var neighbour = Plant("Neighbour", sill);
        var item = Case(PestScope.Everywhere);
        item.FoundOnPlantIds.Add(seen.Id);
        cases.Add(item);

        var pests = PestsOf([ItemOf(seen), ItemOf(neighbour)]);

        Assert.Equal(PestMark.ToCheck, pests.Items[neighbour.Id].Mark);
        Assert.Equal([item], pests.Items[neighbour.Id].Cases);
    }

    [Fact]
    public void A_plant_on_another_spot_is_nothing()
    {
        var seen = Plant("Seen", sill);
        var elsewhere = Plant("Elsewhere", shelf);
        var item = Case(PestScope.Everywhere);
        item.FoundOnPlantIds.Add(seen.Id);
        cases.Add(item);

        Assert.Equal(PestMark.None, PestsOf([ItemOf(seen), ItemOf(elsewhere)]).Items[elsewhere.Id].Mark);
    }

    [Fact]
    public void A_plant_on_no_spot_is_nothing()
    {
        var seen = Plant("Seen", sill);
        var onTheRoom = Plant("On the room", room);
        var item = Case(PestScope.Everywhere);
        item.FoundOnPlantIds.Add(seen.Id);
        cases.Add(item);

        Assert.Equal(PestMark.None, PestsOf([ItemOf(seen), ItemOf(onTheRoom)]).Items[onTheRoom.Id].Mark);
    }

    [Fact]
    public void A_neighbour_checked_today_counts_as_checked()
    {
        var seen = Plant("Seen", sill);
        var neighbour = Plant("Neighbour", sill);
        var item = Case(PestScope.Everywhere);
        item.FoundOnPlantIds.Add(seen.Id);
        cases.Add(item);
        treatments.Add(Check(item, neighbour, 0));

        var pests = PestsOf([ItemOf(seen), ItemOf(neighbour)]);

        Assert.Equal(PestMark.Checked, pests.Items[neighbour.Id].Mark);
        Assert.Equal(Today, pests.Items[neighbour.Id].LastChecked);
    }

    [Theory]
    [InlineData(6, PestMark.Checked)]
    [InlineData(7, PestMark.ToCheck)]
    public void A_neighbour_checked_within_the_check_week_counts_as_checked(int daysAgo, PestMark mark)
    {
        var seen = Plant("Seen", sill);
        var neighbour = Plant("Neighbour", sill);
        var item = Case(PestScope.Everywhere);
        item.FoundOnPlantIds.Add(seen.Id);
        cases.Add(item);
        treatments.Add(Check(item, neighbour, daysAgo));

        Assert.Equal(mark, PestsOf([ItemOf(seen), ItemOf(neighbour)]).Items[neighbour.Id].Mark);
    }

    [Fact]
    public void A_neighbour_checked_before_the_case_started_is_to_check()
    {
        var seen = Plant("Seen", sill);
        var neighbour = Plant("Neighbour", sill);
        var item = Case(PestScope.Everywhere, startedDaysAgo: 3);
        item.FoundOnPlantIds.Add(seen.Id);
        cases.Add(item);
        treatments.Add(Check(item, neighbour, 5));

        Assert.Equal(PestMark.ToCheck, PestsOf([ItemOf(seen), ItemOf(neighbour)]).Items[neighbour.Id].Mark);
    }

    [Fact]
    public void A_case_started_again_counts_from_when_it_started_again()
    {
        var seen = Plant("Seen", sill);
        var neighbour = Plant("Neighbour", sill);
        var item = Case(PestScope.Everywhere, startedDaysAgo: 10);
        item.TreatingAgainOn = Today.AddDays(-2);
        item.FoundOnPlantIds.Add(seen.Id);
        cases.Add(item);
        treatments.Add(Check(item, neighbour, 3));

        var pests = PestsOf([ItemOf(seen), ItemOf(neighbour)]);

        Assert.Equal(PestMark.ToCheck, pests.Items[neighbour.Id].Mark);
        treatments.Add(Check(item, neighbour, 1));
        Assert.Equal(PestMark.Checked, PestsOf([ItemOf(seen), ItemOf(neighbour)]).Items[neighbour.Id].Mark);
    }

    [Fact]
    public void With_two_cases_the_neighbour_must_be_checked_since_the_later_start()
    {
        var seen = Plant("Seen", sill);
        var alsoSeen = Plant("Also seen", sill);
        var neighbour = Plant("Neighbour", sill);
        var older = Case(PestScope.Everywhere, startedDaysAgo: 10);
        older.FoundOnPlantIds.Add(seen.Id);
        var newer = Case(PestScope.Room, room, startedDaysAgo: 2);
        newer.FoundOnPlantIds.Add(alsoSeen.Id);
        cases.Add(older);
        cases.Add(newer);
        treatments.Add(Check(older, neighbour, 5));

        var items = new[] { ItemOf(seen), ItemOf(alsoSeen), ItemOf(neighbour) };
        Assert.Equal(PestMark.ToCheck, PestsOf(items).Items[neighbour.Id].Mark);
        treatments.Add(Check(newer, neighbour, 1));
        Assert.Equal(PestMark.Checked, PestsOf(items).Items[neighbour.Id].Mark);
    }

    [Fact]
    public void A_resolved_or_deleted_case_gives_no_marks()
    {
        var plant = Plant("Aloe", sill);
        var resolved = Case(PestScope.Everywhere);
        resolved.Status = PestCaseStatus.Resolved;
        resolved.FoundOnPlantIds.Add(plant.Id);
        var deleted = Case(PestScope.Everywhere);
        deleted.DeletedAt = DateTimeOffset.UnixEpoch;
        deleted.FoundOnPlantIds.Add(plant.Id);
        cases.Add(resolved);
        cases.Add(deleted);

        var pests = PestsOf([ItemOf(plant)]);

        Assert.Equal(PestMark.None, pests.Items[plant.Id].Mark);
        Assert.Empty(pests.OpenCases);
    }

    [Fact]
    public void A_room_case_with_marks_lights_the_seen_plant_and_is_open()
    {
        var plant = Plant("Aloe", sill);
        var item = Case(PestScope.Room, room);
        item.FoundOnPlantIds.Add(plant.Id);
        cases.Add(item);

        var pests = PestsOf([ItemOf(plant)]);

        Assert.Equal(PestMark.Seen, pests.Items[plant.Id].Mark);
        Assert.Equal([item], pests.OpenCases);
        Assert.Empty(pests.Unmarked);
    }

    [Fact]
    public void A_room_case_without_marks_is_open_but_unmarked_and_lights_nothing()
    {
        var plant = Plant("Aloe", sill);
        var item = Case(PestScope.Room, room);
        cases.Add(item);

        var pests = PestsOf([ItemOf(plant)]);

        Assert.Equal(PestMark.None, pests.Items[plant.Id].Mark);
        Assert.Equal([item], pests.OpenCases);
        Assert.Equal([item], pests.Unmarked);
    }

    [Fact]
    public void An_everywhere_case_without_marks_is_unmarked_too()
    {
        var plant = Plant("Aloe", sill);
        var item = Case(PestScope.Everywhere);
        cases.Add(item);

        var pests = PestsOf([ItemOf(plant)]);

        Assert.Equal([item], pests.OpenCases);
        Assert.Equal([item], pests.Unmarked);
    }

    [Fact]
    public void An_older_case_of_picked_plants_with_no_plants_in_the_room_is_not_open_here()
    {
        var kitchen = places.Add("Kitchen");
        var there = Plant("There", kitchen);
        var here = Plant("Here", sill);
        var item = Case(PestScope.PickedPlants);
        item.PlantIds.Add(there.Id);
        item.FoundOnPlantIds.Add(there.Id);
        cases.Add(item);

        var pests = PestsOf([ItemOf(here)]);

        Assert.Equal(PestMark.None, pests.Items[here.Id].Mark);
        Assert.Empty(pests.OpenCases);
        Assert.Empty(pests.Unmarked);
    }

    [Fact]
    public void A_plant_covered_by_a_case_of_picked_plants_with_another_plant_found_is_in_case()
    {
        var found = Plant("Found on", shelf);
        var covered = Plant("Covered", sill);
        var item = Case(PestScope.PickedPlants);
        item.PlantIds.Add(found.Id);
        item.PlantIds.Add(covered.Id);
        item.FoundOnPlantIds.Add(found.Id);
        cases.Add(item);

        var pests = PestsOf([ItemOf(found), ItemOf(covered)]);

        Assert.Equal(PestMark.Seen, pests.Items[found.Id].Mark);
        Assert.Equal(PestMark.InCase, pests.Items[covered.Id].Mark);
        Assert.Equal([item], pests.Items[covered.Id].Cases);
    }

    [Fact]
    public void A_cutting_is_never_to_check_seen_or_in_case()
    {
        var seen = Plant("Seen", sill);
        var cutting = Cutting("Basil", sill);
        var elsewhere = Cutting("Mint", shelf);
        var item = Case(PestScope.Everywhere);
        item.FoundOnPlantIds.Add(seen.Id);
        cases.Add(item);

        var pests = PestsOf([ItemOf(seen), ItemOf(cutting), ItemOf(elsewhere)]);

        // A cutting can't be looked over for pests, so it would stay to check for as long as the case is open
        Assert.Equal(PestMark.None, pests.Items[cutting.Id].Mark);
        Assert.Equal(PestMark.None, pests.Items[elsewhere.Id].Mark);
    }

    [Fact]
    public void A_plant_no_longer_in_the_collection_is_left_out()
    {
        var gone = Plant("Gone", sill);
        gone.Status = PlantStatus.Died;
        var deleted = Plant("Deleted", sill);
        deleted.DeletedAt = DateTimeOffset.UnixEpoch;
        var here = Plant("Here", sill);
        var item = Case(PestScope.Everywhere);
        item.FoundOnPlantIds.Add(gone.Id);
        cases.Add(item);

        var pests = PestsOf([ItemOf(gone), ItemOf(deleted), ItemOf(here)]);

        Assert.False(pests.Items.ContainsKey(gone.Id));
        Assert.False(pests.Items.ContainsKey(deleted.Id));
        Assert.Equal(PestMark.None, pests.Items[here.Id].Mark);
        Assert.Equal([item], pests.OpenCases);
        Assert.Equal([item], pests.Unmarked);
    }
}
