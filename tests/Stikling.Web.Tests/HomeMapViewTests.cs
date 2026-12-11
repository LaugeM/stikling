using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Stikling.Web.Services;
using CoreHome = Stikling.Core.Rooms.HomeMap;

namespace Stikling.Web.Tests;

/// <summary>What the map of the home hands the script that draws it.</summary>
public class HomeMapViewTests
{
    private static List<SceneItem> Items(int count) =>
        [.. Enumerable.Range(0, count).Select(i => new SceneItem(MapItem.Of(new Plant { Nickname = $"Plant {i}" }), i, 0, 0))];

    private static int[] IndexesOf(IReadOnlyList<SceneItem> picked, IReadOnlyList<SceneItem> all) =>
        [.. picked.Select(item => all.ToList().IndexOf(item))];

    [Fact]
    public void Five_or_fewer_are_all_kept()
    {
        foreach (var count in new[] { 0, 1, 4, 5 })
        {
            var all = Items(count);

            Assert.Equal(all, HomeMapView.Fewer(all));
        }
    }

    [Fact]
    public void Twelve_are_cut_to_five_spread_from_the_first_to_the_last()
    {
        var all = Items(12);

        var shown = HomeMapView.Fewer(all);

        Assert.Equal(HomeMapView.MostShown, shown.Count);
        var indexes = IndexesOf(shown, all);
        Assert.Equal(0, indexes[0]);
        Assert.Equal(11, indexes[^1]);
        Assert.Equal(indexes.Order(), indexes);
        Assert.Equal(5, indexes.Distinct().Count());
        // No stretch of the spot is left bare: the plants shown are never more than three places apart
        Assert.All(indexes.Zip(indexes.Skip(1)), pair => Assert.InRange(pair.Second - pair.First, 1, 3));
    }

    [Fact]
    public void A_plant_asked_for_that_was_not_among_them_is_swapped_in_and_the_order_is_kept()
    {
        var all = Items(12);
        var without = IndexesOf(HomeMapView.Fewer(all), all);
        // Somewhere in the middle, so the first and the last stay
        var asked = Enumerable.Range(2, 8).First(i => !without.Contains(i));

        var shown = HomeMapView.Fewer(all, all[asked].Item.Id);

        Assert.Equal(HomeMapView.MostShown, shown.Count);
        var indexes = IndexesOf(shown, all);
        Assert.Contains(asked, indexes);
        Assert.Equal(indexes.Order(), indexes);
        Assert.Equal(5, indexes.Distinct().Count());
        Assert.Equal(0, indexes[0]);
        Assert.Equal(11, indexes[^1]);
    }

    [Fact]
    public void A_plant_asked_for_that_is_already_among_them_changes_nothing()
    {
        var all = Items(12);
        var without = HomeMapView.Fewer(all);

        var shown = HomeMapView.Fewer(all, without[2].Item.Id);

        Assert.Equal(without, shown);
    }

    [Fact]
    public void A_plant_asked_for_that_is_not_there_changes_nothing()
    {
        var all = Items(12);

        Assert.Equal(HomeMapView.Fewer(all), HomeMapView.Fewer(all, Guid.NewGuid()));
    }

    // A home of rooms with a plant on a spot and one on none, built the way the page builds it
    private static (HomeScene Home, Place Living, Place Sill, Place Kitchen) Home(int turn = 0)
    {
        var clock = new DateTimeOffset(2026, 1, 1, 12, 0, 0, TimeSpan.Zero);
        var living = new Place
        {
            Name = "Living room", CreatedAt = clock,
            Map = new PlaceMap { Width = 4, Depth = 2, HomeRow = 0, HomeColumn = 0, HomeTurn = turn }
        };
        var sill = new Place { Name = "Windowsill", RoomId = living.Id, CreatedAt = clock.AddSeconds(1) };
        var table = new Place { Name = "Table", RoomId = living.Id, CreatedAt = clock.AddSeconds(2) };
        var kitchen = new Place { Name = "Kitchen", CreatedAt = clock.AddSeconds(3) };
        var plants = new[]
        {
            new Plant { Nickname = "Fern", PlaceId = sill.Id },
            new Plant { Nickname = "Palm", PlaceId = living.Id }
        };

        var home = CoreHome.Build(new Places([living, sill, table, kitchen]), plants, []);
        return (home, living, sill, kitchen);
    }

    [Fact]
    public void Every_room_is_drawn_with_a_spot_for_each_of_its_spots_and_one_for_the_plants_on_none()
    {
        var (home, living, _, kitchen) = Home();

        var drawing = HomeMapView.DrawingOf(home);

        Assert.Equal(home.Rooms.Count, drawing.Rooms.Count);
        Assert.Equal(home.Width, drawing.Width);
        Assert.Equal(home.Depth, drawing.Depth);
        var drawnLiving = drawing.Rooms.Single(room => room.Id == living.Id);
        Assert.Equal("Living room", drawnLiving.Name);
        Assert.Equal(["Windowsill", "Table"], home.Rooms.Single(r => r.Room.Id == living.Id).Scene.Spots.Select(s => s.Name));
        Assert.Equal(3, drawnLiving.Spots.Count);
        Assert.Equal("elsewhere", drawnLiving.Spots[^1].Kind);
        Assert.Single(drawnLiving.Spots[^1].Plants);

        // Nothing stands in the kitchen, and it has no spots, so nothing is drawn in it
        Assert.Empty(drawing.Rooms.Single(room => room.Id == kitchen.Id).Spots);
    }

    [Fact]
    public void A_room_with_no_plants_off_a_spot_has_no_elsewhere_spot()
    {
        var clock = new DateTimeOffset(2026, 1, 1, 12, 0, 0, TimeSpan.Zero);
        var living = new Place { Name = "Living room", CreatedAt = clock };
        var sill = new Place { Name = "Windowsill", RoomId = living.Id, CreatedAt = clock.AddSeconds(1) };
        var home = CoreHome.Build(new Places([living, sill]), [new Plant { Nickname = "Fern", PlaceId = sill.Id }], []);

        var drawing = HomeMapView.DrawingOf(home);

        var spot = Assert.Single(drawing.Rooms.Single().Spots);
        Assert.NotEqual("elsewhere", spot.Kind);
        Assert.Equal(sill.Id, spot.Id);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(1)]
    [InlineData(2)]
    [InlineData(3)]
    public void However_a_room_is_turned_its_spots_stay_inside_its_box(int turn)
    {
        var (home, living, _, _) = Home(turn);

        var drawing = HomeMapView.DrawingOf(home);

        var room = drawing.Rooms.Single(r => r.Id == living.Id);
        // A turned room is as wide as it was deep
        Assert.Equal(turn % 2 == 0 ? 4 : 2, room.W, 6);
        Assert.Equal(turn % 2 == 0 ? 2 : 4, room.D, 6);
        const double slack = 1e-6;
        foreach (var spot in room.Spots)
        {
            Assert.InRange(spot.X, room.X - slack, room.X + room.W + slack);
            Assert.InRange(spot.Y, room.Y - slack, room.Y + room.D + slack);
            Assert.InRange(spot.X + spot.W, room.X - slack, room.X + room.W + slack);
            Assert.InRange(spot.Y + spot.D, room.Y - slack, room.Y + room.D + slack);
            foreach (var plant in spot.Plants)
            {
                Assert.InRange(plant.X, room.X - slack, room.X + room.W + slack);
                Assert.InRange(plant.Y, room.Y - slack, room.Y + room.D + slack);
            }
        }
    }
}
