using Stikling.Core.Models;
using Stikling.Core.Pots;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

/// <summary>How a room is drawn on its map: where its spots are and where its plants stand.</summary>
public class RoomMapTests
{
    private readonly FakePlaceRepository places = new();
    private readonly List<Plant> plants = [];
    private readonly List<Propagation> cuttings = [];
    private readonly ContainerList containers = new([]);
    private readonly Place room;

    public RoomMapTests() => room = places.Add("Living room");

    private IEnumerable<MapItem> Items() =>
        plants.Select(MapItem.Of).Concat(cuttings.Select(c => MapItem.Of(c, containers)));

    private RoomScene Build(IReadOnlyDictionary<Guid, PlaceMap>? drafts = null) =>
        RoomMap.Build(room, places.Current, Items(), drafts);

    private Place AddSpot(string name, int plantCount = 0)
    {
        var spot = places.Add(name, room);
        for (var i = 0; i < plantCount; i++)
            AddPlant($"{name} {i:00}", spot);
        return spot;
    }

    private Plant AddPlant(string name, Place? place)
    {
        var plant = new Plant { Nickname = name, PlaceId = place?.Id };
        plants.Add(plant);
        return plant;
    }

    private Propagation AddCutting(string name, Place? place)
    {
        var cutting = new Propagation { Nickname = name, PlaceId = place?.Id };
        cuttings.Add(cutting);
        return cutting;
    }

    private SceneSpot SpotOf(Place place) => Build().Spots.Single(s => s.Id == place.Id);

    private static string[] NamesOf(IEnumerable<MapItem> items) => [.. items.Select(i => i.Name)];

    private static string[] NamesOf(IEnumerable<SceneItem> shown) => NamesOf(shown.Select(i => i.Item));

    private static bool Overlap(SceneSpot a, SceneSpot b) =>
        a.X < b.X + b.W - 0.001 && b.X < a.X + a.W - 0.001 && a.Y < b.Y + b.D - 0.001 && b.Y < a.Y + a.D - 0.001;

    private static void AssertNoOverlaps(RoomScene scene)
    {
        foreach (var (a, i) in scene.Spots.Select((s, i) => (s, i)))
            foreach (var b in scene.Spots.Skip(i + 1))
                Assert.False(Overlap(a, b), $"{a.Name} and {b.Name} overlap");
    }

    private static void AssertInside(RoomScene scene)
    {
        foreach (var spot in scene.Elsewhere is { } rest ? scene.Spots.Append(rest) : scene.Spots)
        {
            Assert.True(spot.W > 0 && spot.D > 0, spot.Name);
            Assert.InRange(spot.X, -0.0005, scene.Width - spot.W + 0.0005);
            Assert.InRange(spot.Y, -0.0005, scene.Depth - spot.D + 0.0005);
            Assert.InRange(spot.Z0, 0, scene.Height);
            Assert.InRange(spot.Z1, spot.Z0, scene.Height);
            Assert.InRange(spot.PlantScale, 0.45, 1);
            Assert.NotEmpty(spot.Levels);
            foreach (var plant in spot.Shown)
            {
                Assert.InRange(plant.X, spot.X - 0.0005, spot.X + spot.W + 0.0005);
                Assert.InRange(plant.Y, spot.Y - 0.0005, spot.Y + spot.D + 0.0005);
                Assert.Contains(plant.Z, spot.Levels);
            }
        }
    }

    private static void AssertSameBox(SceneSpot expected, SceneSpot actual)
    {
        Assert.Equal((expected.Kind, expected.Wall), (actual.Kind, actual.Wall));
        foreach (var (a, b) in new[]
                 {
                     (expected.X, actual.X), (expected.Y, actual.Y), (expected.W, actual.W),
                     (expected.D, actual.D), (expected.Z0, actual.Z0), (expected.Z1, actual.Z1)
                 })
            Assert.InRange(b, a - 0.001, a + 0.001);
        Assert.Equal(expected.Levels.Count, actual.Levels.Count);
    }

    public static TheoryData<SpotKind, MapWall> EveryKindOnEveryWall()
    {
        var data = new TheoryData<SpotKind, MapWall>();
        foreach (var kind in Enum.GetValues<SpotKind>())
            foreach (var wall in Enum.GetValues<MapWall>())
                data.Add(kind, wall);
        return data;
    }

    // The layout of a room nobody has arranged

    [Fact]
    public void A_room_with_no_spots_has_a_map()
    {
        var scene = Build();

        Assert.Empty(scene.Spots);
        Assert.Null(scene.Elsewhere);
        Assert.True(scene.Guessed);
        Assert.Equal(MapSize.Medium, scene.Size);
        Assert.Equal((4.2, 3.4, RoomMap.StandardHeight), (scene.Width, scene.Depth, scene.Height));
    }

    [Fact]
    public void A_room_with_many_spots_starts_out_large()
    {
        for (var i = 0; i < 8; i++)
            AddSpot($"Shelf {i}");
        Assert.Equal(MapSize.Medium, Build().Size);

        AddSpot("One more");
        Assert.Equal(MapSize.Large, Build().Size);
    }

    [Fact]
    public void Spots_go_along_the_walls_oldest_first()
    {
        for (var i = 0; i < 7; i++)
            AddSpot($"Table {i}");

        var scene = Build();

        Assert.Equal(Enumerable.Range(0, 7).Select(i => $"Table {i}"), scene.Spots.Select(s => s.Name));
        Assert.Equal(scene.Spots.Select(s => s.Wall).Order(), scene.Spots.Select(s => s.Wall));
        Assert.Equal(MapWall.Back, scene.Spots[0].Wall);
        var back = scene.Spots.Where(s => s.Wall == MapWall.Back).ToList();
        Assert.True(back.Count > 1);
        Assert.Equal(back.OrderBy(s => s.X), back);
        Assert.Contains(scene.Spots, s => s.Wall == MapWall.Left);
        AssertNoOverlaps(scene);
        AssertInside(scene);
    }

    [Theory]
    [InlineData(1)]
    [InlineData(3)]
    [InlineData(8)]
    [InlineData(12)]
    [InlineData(16)]
    public void Spots_stay_apart_and_inside_the_room(int count)
    {
        string[] names = ["Windowsill", "Shelf", "Wall shelf", "Hanging", "Table", "Floor", "Raised bed"];
        for (var i = 0; i < count; i++)
            AddSpot($"{names[i % names.Length]} {i}", plantCount: i * 3 % 14);

        var scene = Build();

        Assert.Equal(count, scene.Spots.Count);
        AssertNoOverlaps(scene);
        AssertInside(scene);
    }

    [Fact]
    public void A_spot_on_a_wall_is_flush_against_it()
    {
        for (var i = 0; i < 12; i++)
            AddSpot($"Table {i}");

        var scene = Build();

        Assert.Equal(
            [MapWall.Back, MapWall.Left, MapWall.Right, MapWall.Front],
            scene.Spots.Select(s => s.Wall).Where(w => w != MapWall.Middle).Distinct().Order());
        foreach (var spot in scene.Spots)
        {
            var off = spot.Wall switch
            {
                MapWall.Back => spot.Y,
                MapWall.Front => scene.Depth - spot.Y - spot.D,
                MapWall.Left => spot.X,
                MapWall.Right => scene.Width - spot.X - spot.W,
                _ => 0
            };
            Assert.Equal(0, off, 6);
            if (spot.Wall is MapWall.Left or MapWall.Right)
                Assert.True(spot.D > spot.W, "It runs along the wall");
        }
    }

    [Fact]
    public void A_spot_with_more_plants_is_bigger()
    {
        var few = AddSpot("Shelf one", 2);
        var some = AddSpot("Shelf two", 5);
        var many = AddSpot("Shelf three", 10);

        double Along(SceneSpot spot) => Math.Max(spot.W, spot.D);
        Assert.True(Along(SpotOf(few)) < Along(SpotOf(some)));
        Assert.True(Along(SpotOf(some)) < Along(SpotOf(many)));
        Assert.Equal([3, 4, 5], new[] { few, some, many }.Select(s => SpotOf(s).Levels.Count));
        Assert.Equal([MapSize.Small, MapSize.Medium, MapSize.Large], new[] { few, some, many }.Select(s => SpotOf(s).Size!.Value));
    }

    [Theory]
    [InlineData(4.2, 3.4)]
    [InlineData(6, 4.6)]
    [InlineData(1, 1)]
    [InlineData(20, 1)]
    public void Sixty_spots_fit_in_any_room(double width, double depth)
    {
        for (var i = 0; i < 60; i++)
            AddSpot($"Shelf {i}", plantCount: 10);
        room.Map = new PlaceMap { Width = width, Depth = depth };

        var scene = Build();

        Assert.Equal(60, scene.Spots.Count);
        AssertInside(scene);
    }

    [Fact]
    public void Sixty_spots_in_a_room_nobody_arranged_stay_apart()
    {
        for (var i = 0; i < 60; i++)
            AddSpot($"Shelf {i}", plantCount: 2);

        AssertNoOverlaps(Build());
    }

    [Fact]
    public void A_map_is_worked_out_the_same_way_every_time_and_changes_nothing()
    {
        for (var i = 0; i < 9; i++)
            AddSpot($"Table {i}", plantCount: i);

        var first = Build();
        var again = Build();

        for (var i = 0; i < first.Spots.Count; i++)
            AssertSameBox(first.Spots[i], again.Spots[i]);
        Assert.All(places.Places.Values, p => Assert.Null(p.Map));
    }

    // What has been arranged

    [Fact]
    public void Something_arranged_stays_put_and_the_rest_go_around_it()
    {
        var first = AddSpot("Table one");
        var placed = AddSpot("Table two");
        placed.Map = new PlaceMap { Kind = SpotKind.Table, Wall = MapWall.Back, X = 0.1, Width = 1.5, Depth = 0.7 };

        var scene = Build();

        var kept = scene.Spots.Single(s => s.Id == placed.Id);
        Assert.Equal((MapWall.Back, 0.1), (kept.Wall, kept.ShareX));
        Assert.Equal(0.1 * (scene.Width - 1.5), kept.X, 6);
        Assert.False(kept.Guessed);
        Assert.True(scene.Spots.Single(s => s.Id == first.Id).Guessed);
        Assert.False(scene.Guessed);
        AssertNoOverlaps(scene);
    }

    [Fact]
    public void Only_what_is_missing_is_worked_out()
    {
        var spot = AddSpot("Windowsill", plantCount: 5);
        spot.Map = new PlaceMap { Width = 2 };

        var drawn = SpotOf(spot);

        Assert.Equal(SpotKind.Windowsill, drawn.Kind);
        Assert.Equal(2, Math.Max(drawn.W, drawn.D), 6);
        Assert.Equal(0.28, Math.Min(drawn.W, drawn.D), 6);
        Assert.False(drawn.Guessed);
    }

    [Fact]
    public void A_spot_whose_wall_is_unknown_stays_where_it_is_in_the_room()
    {
        var spot = AddSpot("Table");
        spot.Map = new PlaceMap { X = 0.3, Y = 0.6 };

        var drawn = SpotOf(spot);

        Assert.Equal((MapWall.Middle, 0.3, 0.6), (drawn.Wall, drawn.ShareX, drawn.ShareY));
    }

    [Fact]
    public void A_wall_without_a_place_on_it_is_kept()
    {
        var placed = AddSpot("Table one");
        placed.Map = new PlaceMap { Wall = MapWall.Right, Y = 0 };
        var spot = AddSpot("Table two");
        spot.Map = new PlaceMap { Wall = MapWall.Right };

        var scene = Build();

        Assert.All(scene.Spots, s => Assert.Equal(MapWall.Right, s.Wall));
        AssertNoOverlaps(scene);
    }

    [Fact]
    public void A_spot_bigger_than_the_room_is_as_big_as_the_room()
    {
        var spot = AddSpot("Table");
        spot.Map = new PlaceMap { Kind = SpotKind.Table, Wall = MapWall.Left, Y = 0.7, Width = 15, Depth = 15 };

        var scene = Build();

        AssertInside(scene);
        Assert.Equal((scene.Width, scene.Depth), (scene.Spots[0].W, scene.Spots[0].D));
    }

    [Theory]
    [MemberData(nameof(EveryKindOnEveryWall))]
    public void A_spot_stored_as_it_is_drawn_is_drawn_the_same_again(SpotKind kind, MapWall wall)
    {
        var spot = AddSpot("Somewhere", plantCount: 5);
        spot.Map = new PlaceMap { Kind = kind, X = 0.37, Y = 0.81 };
        RoomMap.PutAlong(spot.Map, wall, 0.237);
        var before = SpotOf(spot);

        spot.Map = RoomMap.MapOf(before, spot.Map);

        AssertSameBox(before, SpotOf(spot));
        Assert.Equal(before.Size, SpotOf(spot).Size);
    }

    [Theory]
    [MemberData(nameof(EveryKindOnEveryWall))]
    public void A_spot_stays_inside_when_the_room_is_resized(SpotKind kind, MapWall wall)
    {
        var spot = AddSpot("Somewhere", plantCount: 12);
        spot.Map = new PlaceMap { Kind = kind, Wall = wall, X = 1, Y = 1, Width = 3, Raised = 5 };

        foreach (var (width, depth, height) in new[] { (1d, 1d, 1.8), (2.8, 2.4, 2.4), (20, 1, 6), (1, 20, 2), (6, 4.6, 2.6) })
            AssertInside(Build(new Dictionary<Guid, PlaceMap>
            {
                [room.Id] = new() { Width = width, Depth = depth, Height = height }
            }));
    }

    [Fact]
    public void Saving_everything_and_adding_a_spot_moves_nothing()
    {
        for (var i = 0; i < 8; i++)
            AddSpot($"Shelf {i}", plantCount: i);
        var before = Build();
        room.Map = RoomMap.MapOf(before, null);
        foreach (var spot in before.Spots)
            places.Places[spot.Id].Map = RoomMap.MapOf(spot, null);

        AddSpot("A new table", plantCount: 4);
        AddPlant("One more", places.Places[before.Spots[0].Id]);
        var after = Build();

        Assert.Equal(9, after.Spots.Count);
        Assert.Equal((before.Width, before.Depth, before.Height), (after.Width, after.Depth, after.Height));
        foreach (var (old, now) in before.Spots.Zip(after.Spots))
            AssertSameBox(old, now);
        AssertNoOverlaps(after);
    }

    [Fact]
    public void A_draft_is_drawn_instead_of_what_is_stored()
    {
        var spot = AddSpot("Table");
        spot.Map = new PlaceMap { Kind = SpotKind.Table, Wall = MapWall.Back, X = 0 };

        var scene = Build(new Dictionary<Guid, PlaceMap>
        {
            [spot.Id] = new() { Kind = SpotKind.Floor, Wall = MapWall.Front, X = 1 },
            [room.Id] = new() { Width = 5, Depth = 4 }
        });

        Assert.Equal((SpotKind.Floor, MapWall.Front), (scene.Spots[0].Kind, scene.Spots[0].Wall));
        Assert.Equal((5, 4), (scene.Width, scene.Depth));
        Assert.Equal(MapWall.Back, spot.Map.Wall);
    }

    [Fact]
    public void The_size_of_a_room_goes_by_its_width_and_depth()
    {
        room.Map = new PlaceMap { Width = 2.8, Depth = 2.4, Height = 3.1 };
        Assert.Equal(MapSize.Small, Build().Size);
        Assert.Equal(3.1, Build().Height);

        room.Map.Width = 2.9;
        Assert.Null(Build().Size);
    }

    // Limits

    [Theory]
    [InlineData(double.NaN)]
    [InlineData(double.PositiveInfinity)]
    [InlineData(double.NegativeInfinity)]
    [InlineData(0)]
    [InlineData(-3)]
    [InlineData(1e300)]
    public void A_wild_number_never_breaks_the_map(double wild)
    {
        PlaceMap Wild(SpotKind kind, MapWall wall) => new()
        {
            Kind = kind, Wall = wall, Width = wild, Depth = wild, Height = wild, X = wild, Y = wild, Raised = wild,
            Levels = wild > 0 ? int.MaxValue : int.MinValue
        };
        room.Map = new PlaceMap { Width = wild, Depth = wild, Height = wild };
        foreach (var kind in Enum.GetValues<SpotKind>())
            foreach (var wall in Enum.GetValues<MapWall>())
                AddSpot($"{kind} {wall}", plantCount: 3).Map = Wild(kind, wall);
        AddPlant("On no spot", room);

        var scene = Build();

        AssertInside(scene);
        Assert.InRange(scene.Width, 1, 20);
        Assert.InRange(scene.Depth, 1, 20);
        Assert.InRange(scene.Height, 1.8, 6);
        Assert.All(scene.Spots, s => Assert.InRange(s.Levels.Count, RoomMap.LeastLevels, RoomMap.MostLevels));
    }

    [Fact]
    public void Tidying_keeps_numbers_inside_the_limits_and_clears_the_rest()
    {
        var map = new PlaceMap { Width = 500, Depth = -1, Height = double.NaN, X = 1.5, Y = -0.5, Raised = double.PositiveInfinity, Levels = 40 };

        RoomMap.Tidy(map);

        Assert.Equal((20, 0.15, null), (map.Width!.Value, map.Depth!.Value, map.Height));
        Assert.Equal((1, 0, null), (map.X!.Value, map.Y!.Value, map.Raised));
        Assert.Equal(RoomMap.MostLevels, map.Levels);

        map.Levels = -2;
        RoomMap.Tidy(map);
        Assert.Equal(RoomMap.LeastLevels, map.Levels);
    }

    [Theory]
    [InlineData(SpotKind.WallShelf)]
    [InlineData(SpotKind.Windowsill)]
    [InlineData(SpotKind.Hanging)]
    public void A_spot_above_the_ceiling_comes_down_below_it(SpotKind kind)
    {
        var spot = AddSpot("Up high");
        spot.Map = new PlaceMap { Kind = kind, Wall = MapWall.Back, X = 0.5, Raised = 5 };

        Assert.True(SpotOf(spot).Z1 < RoomMap.StandardHeight);
    }

    [Theory]
    [InlineData(SpotKind.WallShelf, 1.8)]
    [InlineData(SpotKind.WallShelf, 2.4)]
    [InlineData(SpotKind.WallShelf, 6)]
    [InlineData(SpotKind.Hanging, 1.8)]
    [InlineData(SpotKind.Hanging, 2.4)]
    [InlineData(SpotKind.Hanging, 6)]
    public void A_spot_on_a_wall_goes_no_higher_than_the_room_leaves_under_the_ceiling(SpotKind kind, double ceiling)
    {
        var spot = AddSpot("Up high");
        spot.Map = new PlaceMap { Kind = kind, Wall = MapWall.Back, X = 0.5 };
        room.Map = new PlaceMap { Height = ceiling };
        var (least, most) = RoomMap.RaisedLimits(SpotOf(spot), ceiling);

        Assert.Equal(0.1, least);

        spot.Map.Raised = most;
        Assert.Equal(most, SpotOf(spot).Z0, 3);

        // Asking for more of the room than there is puts it no higher
        spot.Map.Raised = most + 0.5;
        Assert.Equal(most, SpotOf(spot).Z0, 3);
    }

    [Fact]
    public void The_levels_of_a_shelf_are_evenly_spaced_and_below_its_top()
    {
        var spot = AddSpot("Shelf");
        spot.Map = new PlaceMap { Kind = SpotKind.StandingShelf, Height = 1.6, Levels = 5 };

        var drawn = SpotOf(spot);

        Assert.Equal((0, 1.6), (drawn.Z0, drawn.Z1));
        Assert.Equal(5, drawn.Levels.Count);
        Assert.InRange(drawn.Levels[0], 0.01, 0.15);
        Assert.True(drawn.Levels[^1] < 1.6);
        var between = drawn.Levels.Zip(drawn.Levels.Skip(1), (a, b) => b - a).ToList();
        Assert.All(between, b => Assert.Equal(between[0], b, 2));
        Assert.Equal(between[0], 1.6 - drawn.Levels[^1], 2);
    }

    // Along a wall

    [Theory]
    [InlineData(MapWall.Back)]
    [InlineData(MapWall.Left)]
    [InlineData(MapWall.Right)]
    [InlineData(MapWall.Front)]
    [InlineData(MapWall.Middle)]
    public void Putting_a_spot_along_a_wall_and_reading_it_back_agree(MapWall wall)
    {
        var spot = AddSpot("Table");
        foreach (var along in new[] { 0, 0.25, 0.5, 1 })
        {
            spot.Map = new PlaceMap { X = 0.9, Y = 0.9 };
            RoomMap.PutAlong(spot.Map, wall, along);

            var drawn = SpotOf(spot);
            Assert.Equal(wall, drawn.Wall);
            Assert.Equal(along, RoomMap.Along(drawn), 6);
        }
    }

    [Theory]
    [InlineData(MapWall.Back, 0.25, 0)]
    [InlineData(MapWall.Front, 0.75, 1)]
    [InlineData(MapWall.Left, 0, 0.75)]
    [InlineData(MapWall.Right, 1, 0.25)]
    [InlineData(MapWall.Middle, 0.25, 0.18)]
    public void A_spot_put_along_a_wall_is_stored_across_from_it(MapWall wall, double x, double y)
    {
        var map = new PlaceMap { X = 0.14, Y = 0.18 };

        RoomMap.PutAlong(map, wall, 0.25);

        Assert.Equal(x, map.X!.Value, 6);
        Assert.Equal(y, map.Y!.Value, 6);
    }

    [Fact]
    public void A_wall_shelf_on_the_front_wall_is_drawn_against_it()
    {
        var shelf = AddSpot("Wall shelf");
        shelf.Map = new PlaceMap { Kind = SpotKind.WallShelf, X = 0.14, Y = 0.18 };
        RoomMap.PutAlong(shelf.Map, MapWall.Front, 0.5);

        var scene = Build();
        var drawn = scene.Spots.Single();

        Assert.Equal(MapWall.Front, drawn.Wall);
        Assert.Equal(scene.Depth, drawn.Y + drawn.D, 6);
    }

    [Fact]
    public void The_left_end_of_a_wall_is_the_left_end_seen_from_inside_the_room()
    {
        var spot = AddSpot("Table");
        (double X, double Y) LeftEndOf(MapWall wall)
        {
            spot.Map = new PlaceMap();
            RoomMap.PutAlong(spot.Map, wall, 0);
            var drawn = SpotOf(spot);
            return (drawn.X, drawn.Y);
        }

        Assert.Equal(0, LeftEndOf(MapWall.Back).X, 6);
        Assert.Equal(0, LeftEndOf(MapWall.Right).Y, 6);
        Assert.True(LeftEndOf(MapWall.Front).X > 2);
        Assert.True(LeftEndOf(MapWall.Left).Y > 2);
    }

    [Fact]
    public void Something_that_is_not_a_number_goes_to_the_middle_of_the_wall()
    {
        var map = new PlaceMap();

        RoomMap.PutAlong(map, MapWall.Back, double.NaN);

        Assert.Equal(0.5, map.X);
    }

    // Plants

    [Fact]
    public void Plants_stand_in_the_usual_order_when_the_room_has_none_of_its_own()
    {
        var shelf = AddSpot("Shelf");
        AddPlant("Pilea", shelf);
        AddPlant("aloe", shelf);
        AddPlant("Monstera", shelf);

        Assert.Equal(["aloe", "Monstera", "Pilea"], NamesOf(SpotOf(shelf).Items));
    }

    [Fact]
    public void Plants_stand_in_the_walking_order_of_the_room()
    {
        var sill = AddSpot("Windowsill");
        var shelf = AddSpot("Shelf");
        var aloe = AddPlant("Aloe", sill);
        var basil = AddPlant("Basil", shelf);
        var coleus = AddPlant("Coleus", sill);
        AddPlant("Dracaena", sill);
        room.RoundOrder = [coleus.Id, Guid.NewGuid(), basil.Id, aloe.Id];

        Assert.Equal(["Coleus", "Aloe", "Dracaena"], NamesOf(SpotOf(sill).Items));
    }

    [Theory]
    [InlineData(MapWall.Back)]
    [InlineData(MapWall.Left)]
    [InlineData(MapWall.Right)]
    [InlineData(MapWall.Front)]
    public void Plants_stand_from_left_to_right_seen_from_inside_the_room(MapWall wall)
    {
        var sill = AddSpot("Windowsill", plantCount: 5);
        sill.Map = new PlaceMap();
        RoomMap.PutAlong(sill.Map, wall, 0.4);

        var shown = SpotOf(sill).Shown;

        IEnumerable<double> along = wall switch
        {
            MapWall.Back => shown.Select(p => p.X),
            MapWall.Right => shown.Select(p => p.Y),
            MapWall.Front => shown.Select(p => -p.X),
            _ => shown.Select(p => -p.Y)
        };
        Assert.Equal(along.Order(), along);
        Assert.Equal(5, along.Distinct().Count());
    }

    [Fact]
    public void Hanging_plants_hang_in_a_line()
    {
        var hanging = AddSpot("Hanging", plantCount: 9);

        var shown = SpotOf(hanging).Shown;

        Assert.Equal(9, shown.Count);
        Assert.Single(shown.Select(p => Math.Round(p.Y, 4)).Distinct());
        Assert.Single(shown.Select(p => p.Z).Distinct());
    }

    [Fact]
    public void Plants_on_a_shelf_fill_it_from_the_top()
    {
        var shelf = AddSpot("Shelf", plantCount: 6);

        var drawn = SpotOf(shelf);

        Assert.Equal(4, drawn.Levels.Count);
        var perLevel = drawn.Levels.Reverse().Select(z => drawn.Shown.Count(p => p.Z == z));
        Assert.Equal([2, 2, 1, 1], perLevel);
        Assert.Equal(drawn.Levels[^1], drawn.Shown[0].Z);
        Assert.Equal(NamesOf(drawn.Items), NamesOf(drawn.Shown));
    }

    [Fact]
    public void The_first_twelve_plants_are_drawn_and_the_rest_counted()
    {
        var sill = AddSpot("Windowsill", plantCount: 15);

        var drawn = SpotOf(sill);

        Assert.Equal(15, drawn.Items.Count);
        Assert.Equal(12, drawn.Shown.Count);
        Assert.Equal(3, drawn.More);
        Assert.Equal(NamesOf(drawn.Items).Take(12), NamesOf(drawn.Shown));
        AssertInside(Build());
    }

    [Fact]
    public void Plants_that_stand_close_are_drawn_smaller()
    {
        var one = AddSpot("Table one", plantCount: 1);
        var many = AddSpot("Windowsill", plantCount: 12);
        var low = AddSpot("Shelf", plantCount: 4);
        low.Map = new PlaceMap { Kind = SpotKind.StandingShelf, Levels = 8 };

        Assert.Equal(1, SpotOf(one).PlantScale);
        Assert.InRange(SpotOf(many).PlantScale, 0.45, 0.9);
        Assert.InRange(SpotOf(low).PlantScale, 0.45, 0.6);
    }

    [Fact]
    public void Only_plants_in_the_collection_and_the_room_are_on_the_map()
    {
        var shelf = AddSpot("Shelf");
        var other = places.Add("Kitchen");
        AddPlant("Here", shelf);
        AddPlant("Kitchen plant", other);
        AddPlant("Nowhere", null);
        AddPlant("Gone", shelf).Status = PlantStatus.Died;
        AddPlant("Deleted", shelf).DeletedAt = DateTimeOffset.UnixEpoch;
        AddPlant("Potted in", shelf).PottedWithPlantId = Guid.NewGuid();

        Assert.Equal(["Here"], NamesOf(SpotOf(shelf).Items));
        Assert.Null(Build().Elsewhere);
    }

    [Fact]
    public async Task Plants_in_a_place_that_was_merged_stand_where_it_went()
    {
        var kitchen = places.Add("Kitchen");
        var theirs = places.Add("Shelf", kitchen);
        var mine = AddSpot("Shelf");
        AddPlant("On the old shelf", theirs);
        AddPlant("In the old room", kitchen);
        await new RoomService(places, new FakePlantRepository(), new FakePropagationRepository())
            .RenameAsync(kitchen.Id, "Living room");

        var scene = Build();

        Assert.Equal(["On the old shelf"], NamesOf(scene.Spots.Single(s => s.Id == mine.Id).Items));
        Assert.Equal(["In the old room"], NamesOf(scene.Elsewhere!.Items));
    }

    // Plants on no spot

    [Fact]
    public void Plants_on_no_spot_stand_on_the_floor_in_the_middle()
    {
        AddSpot("Shelf", plantCount: 2);
        AddPlant("Second", room);
        AddPlant("First", room);

        var scene = Build();
        var rest = scene.Elsewhere!;

        Assert.Equal(room.Id, rest.Id);
        Assert.Equal((SpotKind.Floor, MapWall.Middle), (rest.Kind, rest.Wall));
        Assert.Equal(["First", "Second"], NamesOf(rest.Shown));
        Assert.Equal((scene.Width / 2, scene.Depth / 2), (rest.Shown[0].X, rest.Shown[0].Y));
        Assert.All(rest.Shown, p => Assert.Equal(0, p.Z));
        Assert.Equal(0.5, Math.Abs(rest.Shown[1].X - rest.Shown[0].X) + Math.Abs(rest.Shown[1].Y - rest.Shown[0].Y), 6);
        AssertInside(scene);
    }

    [Fact]
    public void Plants_on_no_spot_keep_off_the_furniture_but_not_off_what_hangs()
    {
        for (var i = 0; i < 15; i++)
            AddPlant($"Plant {i:00}", room);
        var table = AddSpot("Table");
        table.Map = new PlaceMap { Kind = SpotKind.Table, Wall = MapWall.Middle, X = 0.5, Y = 0.5, Width = 1, Depth = 1 };
        Build();

        var rest = Build().Elsewhere!;
        var box = SpotOf(table);
        Assert.Equal((12, 3), (rest.Shown.Count, rest.More));
        Assert.DoesNotContain(rest.Shown, p => p.X > box.X && p.X < box.X + box.W && p.Y > box.Y && p.Y < box.Y + box.D);
        Assert.Equal(12, rest.Shown.Select(p => (p.X, p.Y)).Distinct().Count());

        table.Map.Kind = SpotKind.Hanging;
        Assert.Equal((2.1, 1.7), (Build().Elsewhere!.Shown[0].X, Build().Elsewhere!.Shown[0].Y));
    }

    [Fact]
    public void Plants_on_no_spot_stay_in_the_room_when_there_is_no_free_floor()
    {
        for (var i = 0; i < 20; i++)
            AddPlant($"Plant {i:00}", room);
        room.Map = new PlaceMap { Width = 1, Depth = 1 };
        AddSpot("Floor").Map = new PlaceMap { Kind = SpotKind.Floor, Width = 20, Depth = 20 };

        var scene = Build();

        Assert.Equal(12, scene.Elsewhere!.Shown.Count);
        AssertInside(scene);
        Assert.All(scene.Elsewhere.Shown, p => Assert.True(p.X is > 0 and < 1 && p.Y is > 0 and < 1));
    }

    // Cuttings

    [Fact]
    public void Cuttings_stand_with_the_plants_in_the_walking_order()
    {
        var sill = AddSpot("Windowsill");
        var shelf = AddSpot("Shelf");
        AddPlant("Pilea", sill);
        AddPlant("Aloe", sill);
        AddCutting("Zulu", sill);
        AddCutting("Basil", sill);
        AddPlant("Coleus", shelf);

        var drawn = SpotOf(sill);

        Assert.Equal(["Aloe", "Pilea", "Basil", "Zulu"], NamesOf(drawn.Items));
        Assert.Equal(NamesOf(drawn.Items), NamesOf(drawn.Shown));
        Assert.Equal(["Coleus"], NamesOf(SpotOf(shelf).Items));
    }

    [Fact]
    public void The_rooms_walking_order_runs_over_plants_and_cuttings_together()
    {
        var sill = AddSpot("Windowsill");
        var aloe = AddPlant("Aloe", sill);
        var basil = AddCutting("Basil", sill);
        var coleus = AddPlant("Coleus", sill);
        room.RoundOrder = [basil.Id, coleus.Id, aloe.Id];

        Assert.Equal(["Basil", "Coleus", "Aloe"], NamesOf(SpotOf(sill).Items));
    }

    [Fact]
    public void Plants_and_cuttings_share_the_twelve_places_on_a_spot()
    {
        var sill = AddSpot("Windowsill");
        for (var i = 0; i < 8; i++)
            AddPlant($"Plant {i:00}", sill);
        for (var i = 0; i < 8; i++)
            AddCutting($"Cutting {i:00}", sill);

        var drawn = SpotOf(sill);

        Assert.Equal(16, drawn.Items.Count);
        Assert.Equal(12, drawn.Shown.Count);
        Assert.Equal(4, drawn.More);
        Assert.Equal(NamesOf(drawn.Items).Take(12), NamesOf(drawn.Shown));
        AssertInside(Build());
    }

    [Fact]
    public void Finished_and_deleted_cuttings_are_not_drawn()
    {
        var sill = AddSpot("Windowsill");
        AddCutting("Active", sill);
        var done = AddCutting("Done", sill);
        done.Stage = PropagationStage.Done;
        var deleted = AddCutting("Deleted", sill);
        deleted.DeletedAt = DateTimeOffset.UnixEpoch;

        Assert.Equal(["Active"], NamesOf(SpotOf(sill).Items));
    }

    [Fact]
    public void Cuttings_on_no_spot_stand_with_the_plants_elsewhere_in_the_room()
    {
        AddSpot("Shelf", plantCount: 1);
        AddPlant("Plant B", room);
        AddCutting("Cutting A", room);
        AddPlant("Plant C", room);

        var rest = Build().Elsewhere!;

        Assert.Equal(["Plant B", "Plant C", "Cutting A"], NamesOf(rest.Items));
    }
}
