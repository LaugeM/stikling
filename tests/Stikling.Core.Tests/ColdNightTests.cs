using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

public class ColdNightTests
{
    private readonly Place living = new() { Name = "Living room" };
    private readonly Place bedroom = new() { Name = "bedroom" };
    private readonly Place balcony = new() { Name = "Balcony", Outdoors = true };

    private Places Known() => new([living, bedroom, balcony]);

    private static Plant P(string name, decimal? lowest, Guid? place = null) =>
        new() { Nickname = name, LowestTemperature = lowest, PlaceId = place };

    [Fact]
    public void Plants_are_grouped_outdoors_then_rooms_by_name_then_no_place()
    {
        var spot = new Place { Name = "Shelf", RoomId = living.Id };
        var places = new Places([living, bedroom, balcony, spot]);
        var plants = new[]
        {
            P("Lemon", 8, balcony.Id), P("Basil", 12, balcony.Id),
            P("Fern", 6, spot.Id), P("Ficus", 9, living.Id),
            P("Aloe", 7, bedroom.Id), P("Loose", 10),
        };

        var groups = ColdNight.Mind(plants, places, 5);

        Assert.Equal([ColdNightGroupKind.Outdoors, ColdNightGroupKind.Room, ColdNightGroupKind.Room, ColdNightGroupKind.NoPlace],
            groups.Select(g => g.Kind));
        Assert.Equal(["Basil", "Lemon"], groups[0].Plants.Select(p => p.DisplayName));
        Assert.Equal("bedroom", groups[1].Room!.Name);
        Assert.Equal(["Ficus", "Fern"], groups[2].Plants.Select(p => p.DisplayName));
        Assert.Equal(["Loose"], groups[3].Plants.Select(p => p.DisplayName));
    }

    [Fact]
    public void A_plant_that_takes_exactly_the_night_is_fine_and_ties_go_by_name()
    {
        var plants = new[] { P("Exact", 5, living.Id), P("Zed", 8, living.Id), P("Abe", 8, living.Id) };

        var groups = ColdNight.Mind(plants, Known(), 5);

        Assert.Equal(["Abe", "Zed"], groups.Single().Plants.Select(p => p.DisplayName));
    }

    [Fact]
    public void Deleted_and_gone_plants_and_plants_without_a_value_are_left_out()
    {
        var deleted = P("Deleted", 10, living.Id);
        deleted.DeletedAt = DateTimeOffset.UtcNow;
        var died = P("Died", 10, living.Id);
        died.Status = PlantStatus.Died;
        var plants = new[] { deleted, died, P("Unknown", null, living.Id), P("Unknown too", null), P("Here", 10, living.Id) };

        Assert.Equal(["Here"], ColdNight.Mind(plants, Known(), 5).Single().Plants.Select(p => p.DisplayName));
        Assert.Equal(2, ColdNight.Unknown(plants));
        Assert.True(ColdNight.AnyKnown(plants));
        Assert.False(ColdNight.AnyKnown([P("Unknown", null)]));
    }

    [Fact]
    public void A_spot_in_an_outdoors_room_counts_as_outdoors()
    {
        var spot = new Place { Name = "Table", RoomId = balcony.Id };
        var groups = ColdNight.Mind([P("Out", 10, spot.Id)], new Places([balcony, spot]), 5);

        Assert.Equal(ColdNightGroupKind.Outdoors, groups.Single().Kind);
    }
}
