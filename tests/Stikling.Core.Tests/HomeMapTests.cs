using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

/// <summary>Where the rooms of a home stand on one map, and how one of them can be moved about.</summary>
public class HomeMapTests
{
    private readonly FakePlaceRepository places = new();
    private readonly List<Plant> plants = [];
    private readonly List<Propagation> propagations = [];

    private HomeScene Build(IReadOnlyList<HomePlace>? draft = null) =>
        HomeMap.Build(places.Current, plants, propagations, draft);

    // Rooms the tests are about

    private Place AddRoom(string name, PlaceMap? map = null, bool outdoors = false)
    {
        var room = places.Add(name);
        room.Map = map;
        room.Outdoors = outdoors;
        return room;
    }

    private static PlaceMap Sized(double width, double depth) => new() { Width = width, Depth = depth };

    private static PlaceMap SizedIn(double width, double depth, int row, int column, int? turn = null) =>
        new() { Width = width, Depth = depth, HomeRow = row, HomeColumn = column, HomeTurn = turn };

    private static PlaceMap InHome(int? row, int? column, int? turn = null) =>
        new() { HomeRow = row, HomeColumn = column, HomeTurn = turn };

    private static HomeRoom RoomOf(HomeScene scene, Place room) => scene.Rooms.Single(r => r.Room.Id == room.Id);

    private static (int Row, int Column, int Turn) WhereOf(HomeScene scene, Place room) => WhereAt(RoomOf(scene, room));

    private static (int Row, int Column, int Turn) WhereAt(HomeRoom room) => (room.At.Row, room.At.Column, room.At.Turn);

    private static Guid[] IdsInRow(HomeScene scene, int row) =>
        [.. scene.Rooms.Where(r => r.At.Row == row).Select(r => r.Room.Id)];

    private static int[] RoomsInEachRow(HomeScene scene) =>
        [.. scene.Rooms.GroupBy(r => r.At.Row).OrderBy(row => row.Key).Select(row => row.Count())];

    private Plant AddPlant(string name, Place? place)
    {
        var plant = new Plant { Nickname = name, PlaceId = place?.Id };
        plants.Add(plant);
        return plant;
    }

    private Propagation AddCutting(string name, Place? place, PropagationStage stage = PropagationStage.Started)
    {
        var cutting = new Propagation { Nickname = name, PlaceId = place?.Id, Stage = stage };
        propagations.Add(cutting);
        return cutting;
    }

    // What has been arranged

    [Fact]
    public void A_rooms_row_and_its_place_in_it_are_read_from_the_stored_map()
    {
        var living = AddRoom("Living room", InHome(0, 0));
        var kitchen = AddRoom("Kitchen", InHome(1, 2, turn: 1));

        var scene = Build();

        Assert.Equal((0, 0, 0), WhereOf(scene, living));
        Assert.Equal((1, 0, 1), WhereOf(scene, kitchen));
        Assert.False(scene.Guessed);
        Assert.False(scene.SomeGuessed);
    }

    [Fact]
    public void Rows_and_places_with_holes_come_out_without_holes()
    {
        var far = AddRoom("Far", InHome(6, 9));
        var near = AddRoom("Near", InHome(4, 3));
        var start = AddRoom("Start", InHome(0, 7));

        var scene = Build();

        Assert.Equal((0, 0, 0), WhereOf(scene, start));
        Assert.Equal((1, 0, 0), WhereOf(scene, near));
        Assert.Equal((2, 0, 0), WhereOf(scene, far));
    }

    [Fact]
    public void Two_rooms_on_the_same_row_and_place_come_out_oldest_first()
    {
        var older = AddRoom("Older", InHome(2, 2));
        var newer = AddRoom("Newer", InHome(2, 2));

        var scene = Build();

        Assert.Equal((0, 0, 0), WhereOf(scene, older));
        Assert.Equal((0, 1, 0), WhereOf(scene, newer));
    }

    [Fact]
    public void Negative_and_huge_numbers_are_brought_inside_the_limits()
    {
        var low = AddRoom("Low", InHome(-5, -3, turn: -1));
        var high = AddRoom("High", InHome(int.MaxValue, int.MaxValue, turn: 9));

        var scene = Build();

        Assert.Equal((0, 0, 3), WhereOf(scene, low));
        Assert.Equal((1, 0, 1), WhereOf(scene, high));
    }

    [Fact]
    public void A_room_with_only_a_row_is_a_guess()
    {
        var room = AddRoom("Living room", InHome(2, null, turn: 3));

        var scene = Build();

        Assert.Equal((0, 0, 0), WhereOf(scene, room));
        Assert.True(scene.Guessed);
        Assert.False(scene.SomeGuessed);
    }

    [Theory]
    [InlineData(5, 1)]
    [InlineData(-1, 3)]
    [InlineData(-6, 2)]
    [InlineData(8, 0)]
    public void A_turn_outside_the_four_comes_back_inside_them(int stored, int expected)
    {
        var room = AddRoom("Living room", InHome(0, 0, turn: stored));

        Assert.Equal(expected, WhereOf(Build(), room).Turn);
    }

    [Fact]
    public void Building_the_home_changes_no_stored_map()
    {
        var room = AddRoom("Living room", SizedIn(3, 2, 140, -2, 9));
        room.Map!.Height = 2;

        Build();

        Assert.Equal((140, -2, 9), (room.Map.HomeRow, room.Map.HomeColumn, room.Map.HomeTurn));
        Assert.Equal((3d, 2d, 2d), (room.Map.Width, room.Map.Depth, room.Map.Height));
    }

    // What is worked out

    [Fact]
    public void The_home_is_the_same_whatever_order_the_rooms_come_in()
    {
        AddRoom("Living room", SizedIn(3, 3, 0, 1));
        AddRoom("Kitchen", Sized(3, 2));
        AddRoom("Hall", SizedIn(2, 2, 1, 0, 1));
        AddRoom("Balcony", SizedIn(2, 2, 0, 2), outdoors: true);
        AddRoom("Bedroom", SizedIn(4, 3, 0, 0, 3));
        AddRoom("Bathroom", Sized(2, 2));

        var straight = Build();
        var shuffled = HomeMap.Build(new Places(places.Places.Values.Reverse()), [], []);

        Assert.Equal(Said(straight), Said(shuffled));
        Assert.Equal(6, straight.Rooms.Count);
        Assert.Equal([3, 1, 2], RoomsInEachRow(straight));
    }

    [Fact]
    public void Rooms_nobody_arranged_go_oldest_first()
    {
        var living = AddRoom("Living room", Sized(1, 3));
        var kitchen = AddRoom("Kitchen", Sized(1, 3));
        var hall = AddRoom("Hall", Sized(1, 3));

        var scene = Build();

        Assert.Equal([living.Id, kitchen.Id, hall.Id], scene.Rooms.Select(r => r.Room.Id));
        Assert.Equal((0, 0, 0), WhereOf(scene, living));
        Assert.Equal((0, 1, 0), WhereOf(scene, kitchen));
        Assert.Equal((0, 2, 0), WhereOf(scene, hall));
        Assert.True(scene.Guessed);
    }

    [Fact]
    public void Outdoor_rooms_go_in_rows_of_their_own_in_front_of_the_rest()
    {
        var garden = AddRoom("Garden", Sized(1, 3), outdoors: true);
        var living = AddRoom("Living room", Sized(1, 3));
        var balcony = AddRoom("Balcony", Sized(1, 3), outdoors: true);
        var kitchen = AddRoom("Kitchen", Sized(1, 3));

        var scene = Build();

        Assert.Equal([living.Id, kitchen.Id], IdsInRow(scene, 0));
        Assert.Equal([garden.Id, balcony.Id], IdsInRow(scene, 1));
    }

    [Fact]
    public void At_most_four_rooms_go_in_a_row()
    {
        for (var i = 0; i < 13; i++)
            AddRoom($"Room {i}", Sized(1, 1));

        Assert.Equal([4, 4, 4, 1], RoomsInEachRow(Build()));
    }

    [Fact]
    public void A_row_breaks_before_it_grows_wider_than_the_width_limit()
    {
        // Three rooms of 20 square metres are allowed a row of 1.25 times the square root of 60
        // metres, which is 9.68, and two of them with the gap between are 10.15
        for (var i = 0; i < 3; i++)
            AddRoom($"Room {i}", Sized(5, 4));

        Assert.Equal([1, 1, 1], RoomsInEachRow(Build()));
    }

    [Fact]
    public void A_new_room_does_not_move_the_rooms_that_were_arranged()
    {
        var living = AddRoom("Living room", SizedIn(3, 3, 0, 0));
        var kitchen = AddRoom("Kitchen", SizedIn(3, 3, 0, 1));
        var before = Build();

        var hall = AddRoom("Hall", Sized(3, 3));
        var after = Build();

        Assert.Equal((0, 0, 0), WhereOf(after, living));
        Assert.Equal((0, 1, 0), WhereOf(after, kitchen));
        Assert.Equal((RoomOf(before, living).X, RoomOf(before, living).Y), (RoomOf(after, living).X, RoomOf(after, living).Y));
        Assert.Equal((RoomOf(before, kitchen).X, RoomOf(before, kitchen).Y), (RoomOf(after, kitchen).X, RoomOf(after, kitchen).Y));
        Assert.Equal(1, WhereOf(after, hall).Row);
        Assert.False(after.Guessed);
        Assert.True(after.SomeGuessed);
    }

    [Fact]
    public void One_room_is_the_whole_home()
    {
        var room = AddRoom("Living room", Sized(4, 3));

        var scene = Build();
        var home = scene.Rooms.Single();

        Assert.Equal(new HomePlace(room.Id, 0, 0, 0), home.At);
        Assert.Equal((0d, 0d), (home.X, home.Y));
        Assert.Equal((4d, 3d), (home.W, home.D));
        Assert.Equal((4d, 3d), (scene.Width, scene.Depth));
        Assert.True(scene.Guessed);
    }

    [Fact]
    public void A_turned_room_is_as_wide_as_it_is_deep()
    {
        AddRoom("Living room", SizedIn(4, 3, 0, 0, 3));

        var scene = Build();
        var home = scene.Rooms.Single();

        Assert.Equal((3d, 4d), (home.W, home.D));
        Assert.Equal((3d, 4d), (scene.Width, scene.Depth));
    }

    [Fact]
    public void A_home_with_no_rooms_is_empty()
    {
        var scene = Build();

        Assert.Empty(scene.Rooms);
        Assert.Equal((0d, 0d), (scene.Width, scene.Depth));
        Assert.False(scene.Guessed);
        Assert.False(scene.SomeGuessed);
    }

    [Fact]
    public void Guessed_says_nobody_arranged_anything_and_SomeGuessed_says_some_of_it_was()
    {
        var living = AddRoom("Living room", Sized(2, 2));
        var kitchen = AddRoom("Kitchen", Sized(2, 2));
        Assert.Equal((true, false), (Build().Guessed, Build().SomeGuessed));

        kitchen.Map = SizedIn(2, 2, 0, 1);
        Assert.Equal((false, true), (Build().Guessed, Build().SomeGuessed));

        living.Map = SizedIn(2, 2, 0, 0);
        Assert.Equal((false, false), (Build().Guessed, Build().SomeGuessed));
    }

    // Which rooms are on the home

    [Fact]
    public void Every_room_in_use_is_on_the_home_also_an_empty_one_and_one_outside()
    {
        var living = AddRoom("Living room", Sized(1, 3));
        var spare = AddRoom("Spare room", Sized(1, 3));
        var balcony = AddRoom("Balcony", Sized(1, 3), outdoors: true);

        var scene = Build();

        Assert.Equal([living.Id, spare.Id, balcony.Id], scene.Rooms.Select(r => r.Room.Id));
        Assert.Equal([false, false, true], scene.Rooms.Select(r => r.Outdoors));
    }

    [Fact]
    public void A_room_left_behind_in_a_move_house_is_not_on_the_home()
    {
        AddRoom("Old flat", Sized(1, 3)).LeftOn = new DateOnly(2026, 11, 1);
        var kitchen = AddRoom("Kitchen", Sized(1, 3));

        Assert.Equal([kitchen.Id], Build().Rooms.Select(r => r.Room.Id));
    }

    [Fact]
    public async Task A_spot_whose_room_was_deleted_is_a_room_of_its_own()
    {
        var room = AddRoom("Living room", Sized(1, 3));
        var shelf = places.Add("Shelf", room);
        await places.DeleteAsync(room.Id);

        var scene = Build();

        Assert.Equal(shelf.Id, scene.Rooms.Single().Room.Id);
        Assert.True(scene.Guessed);
    }

    [Fact]
    public async Task A_merged_room_is_not_on_the_home_and_its_plants_count_in_the_room_it_went_into()
    {
        var stue = AddRoom("Stue", Sized(1, 3));
        var living = AddRoom("Living room", Sized(1, 3));
        AddPlant("In the old room", stue);
        AddPlant("In the room it went into", living);
        await new RoomService(places, new FakePlantRepository(), new FakePropagationRepository())
            .RenameAsync(stue.Id, "Living room");

        var scene = Build();

        Assert.Equal(living.Id, scene.Rooms.Single().Room.Id);
        Assert.Equal(2, scene.Rooms.Single().Plants);
    }

    [Fact]
    public void Plants_are_counted_where_they_stand_and_the_ones_that_left_are_not()
    {
        var room = AddRoom("Living room", Sized(1, 3));
        var shelf = places.Add("Shelf", room);
        var kitchen = AddRoom("Kitchen", Sized(1, 3));

        AddPlant("In the room", room);
        AddPlant("On the shelf", shelf);
        AddPlant("Deleted", room).DeletedAt = DateTimeOffset.UnixEpoch;
        AddPlant("Died", room).Status = PlantStatus.Died;
        AddPlant("In another pot", room).PottedWithPlantId = Guid.NewGuid();
        AddPlant("Living elsewhere", room).LivesElsewhere = true;
        AddPlant("In the kitchen", kitchen);
        AddPlant("Nowhere", null);

        var scene = Build();

        Assert.Equal(2, RoomOf(scene, room).Plants);
        Assert.Equal(1, RoomOf(scene, kitchen).Plants);
    }

    [Fact]
    public void Cuttings_are_counted_while_they_are_going_and_the_finished_ones_are_not()
    {
        var room = AddRoom("Living room", Sized(1, 3));
        var shelf = places.Add("Shelf", room);

        AddCutting("On the shelf", shelf, PropagationStage.Rooting);
        AddCutting("Done", room, PropagationStage.Done);
        AddCutting("Failed", room, PropagationStage.Failed);
        AddCutting("Deleted", room).DeletedAt = DateTimeOffset.UnixEpoch;

        Assert.Equal(1, RoomOf(Build(), room).Propagations);
    }

    // While the home is being arranged

    [Fact]
    public void A_draft_is_drawn_instead_of_what_is_stored()
    {
        var living = AddRoom("Living room", InHome(0, 0));
        var kitchen = AddRoom("Kitchen", SizedIn(3, 4, 0, 1, 1));

        var scene = Build([new HomePlace(living.Id, 0, 1, 0), new HomePlace(kitchen.Id, 0, 0, 2)]);

        Assert.Equal((0, 1, 0), WhereOf(scene, living));
        Assert.Equal((0, 0, 2), WhereOf(scene, kitchen));
        Assert.Equal((3d, 4d), (kitchen.Map!.Width, kitchen.Map.Depth));
        Assert.Equal((0, 1, 1), (kitchen.Map.HomeRow, kitchen.Map.HomeColumn, kitchen.Map.HomeTurn));
    }

    [Fact]
    public void A_place_in_the_draft_is_brought_inside_the_limits_too()
    {
        var living = AddRoom("Living room", InHome(0, 0));
        var kitchen = AddRoom("Kitchen", InHome(0, 0));

        var scene = Build([new HomePlace(living.Id, 500, -3, 9), new HomePlace(kitchen.Id, 2, int.MaxValue, -1)]);

        Assert.Equal((1, 0, 1), WhereOf(scene, living));
        Assert.Equal((0, 0, 3), WhereOf(scene, kitchen));
    }

    [Fact]
    public void A_room_without_a_place_in_the_draft_is_a_guess()
    {
        var living = AddRoom("Living room", InHome(0, 0));
        var kitchen = AddRoom("Kitchen", InHome(0, 1));

        var scene = Build([new HomePlace(living.Id, 0, 0, 0)]);

        Assert.True(RoomOf(scene, living).Arranged);
        Assert.False(RoomOf(scene, kitchen).Arranged);
        Assert.False(scene.Guessed);
        Assert.True(scene.SomeGuessed);
    }

    [Fact]
    public void A_place_in_the_draft_for_a_room_that_is_not_in_use_is_ignored()
    {
        var living = AddRoom("Living room", InHome(3, 3));
        var left = AddRoom("Old flat", InHome(3, 3));
        left.LeftOn = new DateOnly(2026, 11, 1);

        var scene = Build([new HomePlace(Guid.NewGuid(), 2, 2, 0), new HomePlace(left.Id, 0, 0, 0), new HomePlace(living.Id, 0, 0, 0)]);

        Assert.Equal(living.Id, scene.Rooms.Single().Room.Id);
        Assert.Equal((0, 0, 0), WhereOf(scene, living));
        Assert.False(scene.Guessed);
    }

    // Where the rooms stand

    [Fact]
    public void Rooms_in_a_row_are_the_gap_apart_with_their_backs_in_line_and_the_next_row_in_front()
    {
        var first = AddRoom("First", Sized(1, 3));
        var second = AddRoom("Second", Sized(1, 3));
        var third = AddRoom("Third", Sized(1, 3));
        var fourth = AddRoom("Fourth", Sized(1, 3));

        var scene = Build();

        AssertAt(scene, first, 0, 0);
        AssertAt(scene, second, 1.15, 0);
        AssertAt(scene, third, 2.3, 0);
        AssertAt(scene, fourth, 0, 3.15);
        Assert.Equal(3.3, scene.Width, 9);
        Assert.Equal(6.15, scene.Depth, 9);
        Assert.Equal([3, 1], RoomsInEachRow(scene));
    }

    [Fact]
    public void No_two_rooms_overlap_and_every_room_is_inside_the_home()
    {
        var random = new Random(1);
        for (var home = 0; home < 300; home++)
        {
            foreach (var id in places.Places.Keys.ToList())
                places.Places.Remove(id);

            var rooms = new List<Place>();
            for (var i = 0; i < random.Next(1, 13); i++)
            {
                var map = Sized(Math.Round(1 + random.NextDouble() * 5, 2), Math.Round(1 + random.NextDouble() * 5, 2));
                if (random.Next(3) > 0)
                    (map.HomeRow, map.HomeColumn, map.HomeTurn) = (random.Next(4), random.Next(4), random.Next(4));
                rooms.Add(AddRoom($"Room {home} {i}", map, outdoors: random.Next(4) == 0));
            }

            var scene = Build();
            AssertRoomsKeepApart(scene);
            AssertRoomsInside(scene);

            // Again, with one of the rooms twice as wide
            rooms[random.Next(rooms.Count)].Map!.Width = 8;
            var wider = Build();
            AssertRoomsKeepApart(wider);
            AssertRoomsInside(wider);
        }
    }

    [Theory]
    [InlineData(0)]
    [InlineData(1)]
    [InlineData(2)]
    [InlineData(3)]
    public void A_box_in_a_room_stays_in_it_however_the_room_is_turned(int turn)
    {
        AddRoom("Living room", SizedIn(4, 3, 0, 0, turn));
        var home = Build().Rooms.Single();

        foreach (var (x, y, w, d) in new[] { (0d, 0d, 1d, 0.5), (1.5, 1, 2, 1), (2.9, 2.5, 1, 0.5) })
        {
            var (left, back, width, depth) = HomeMap.Placed(home, x, y, w, d);

            Assert.InRange(left, home.X - 0.0005, home.X + home.W - width + 0.0005);
            Assert.InRange(back, home.Y - 0.0005, home.Y + home.D - depth + 0.0005);
        }
    }

    [Theory]
    [InlineData(0)]
    [InlineData(1)]
    [InlineData(2)]
    [InlineData(3)]
    public void A_box_along_the_back_wall_is_at_the_back_right_front_and_left(int turn)
    {
        AddRoom("Living room", SizedIn(4, 3, 0, 0, turn));
        var home = Build().Rooms.Single();

        var (x, y, w, d) = HomeMap.Placed(home, 1, 0, 2, 0.5);

        var off = turn switch
        {
            1 => home.X + home.W - x - w,
            2 => home.Y + home.D - y - d,
            3 => x - home.X,
            _ => y - home.Y
        };
        Assert.Equal(0, off, 6);
    }

    // Moving a room about

    private static IReadOnlyList<HomePlace> Home(params (Guid Room, int Row, int Column)[] places) =>
        [.. places.Select(at => new HomePlace(at.Room, at.Row, at.Column, 0))];

    private string Layout(IReadOnlyList<HomePlace> home) =>
        string.Join(" / ", home
            .GroupBy(at => at.Row).OrderBy(row => row.Key)
            .Select(row => string.Join(" ", row.OrderBy(at => at.Column).Select(at => places.Places[at.RoomId].Name))));

    private (Place A, Place B, Place C) ThreeRooms() =>
        (AddRoom("A"), AddRoom("B"), AddRoom("C"));

    private static string[] Said(HomeScene scene) =>
        [.. scene.Rooms.Select(r => $"{r.Room.Name} {r.At.Row} {r.At.Column} {r.At.Turn} {r.X:0.000} {r.Y:0.000}")];

    [Fact]
    public void Left_swaps_a_room_with_the_one_before_it()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 0, 1), (c.Id, 0, 2));

        Assert.True(HomeMap.CanMove(home, b.Id, HomeMove.Left));
        Assert.Equal("B A C", Layout(HomeMap.Move(home, b.Id, HomeMove.Left)));
    }

    [Fact]
    public void Left_is_not_possible_at_the_start_of_a_row()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 0, 1), (c.Id, 0, 2));

        Assert.False(HomeMap.CanMove(home, a.Id, HomeMove.Left));
        Assert.Equal("A B C", Layout(HomeMap.Move(home, a.Id, HomeMove.Left)));
    }

    [Fact]
    public void Right_swaps_a_room_with_the_one_after_it()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 0, 1), (c.Id, 0, 2));

        Assert.True(HomeMap.CanMove(home, b.Id, HomeMove.Right));
        Assert.Equal("A C B", Layout(HomeMap.Move(home, b.Id, HomeMove.Right)));
    }

    [Fact]
    public void Right_is_not_possible_at_the_end_of_a_row()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 0, 1), (c.Id, 0, 2));

        Assert.False(HomeMap.CanMove(home, c.Id, HomeMove.Right));
        Assert.Equal("A B C", Layout(HomeMap.Move(home, c.Id, HomeMove.Right)));
    }

    [Fact]
    public void Back_gives_a_room_a_row_of_its_own_behind_the_one_it_was_in()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 0, 1), (c.Id, 0, 2));

        Assert.True(HomeMap.CanMove(home, b.Id, HomeMove.Back));
        Assert.Equal("B / A C", Layout(HomeMap.Move(home, b.Id, HomeMove.Back)));
    }

    [Fact]
    public void Back_takes_a_room_alone_in_its_row_to_the_right_end_of_the_row_behind()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 0, 1), (c.Id, 1, 0));

        Assert.True(HomeMap.CanMove(home, c.Id, HomeMove.Back));
        Assert.Equal("A B C", Layout(HomeMap.Move(home, c.Id, HomeMove.Back)));
    }

    [Fact]
    public void Back_is_not_possible_for_a_room_alone_in_the_back_row()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 1, 0), (c.Id, 1, 1));

        Assert.False(HomeMap.CanMove(home, a.Id, HomeMove.Back));
        Assert.Equal("A / B C", Layout(HomeMap.Move(home, a.Id, HomeMove.Back)));
    }

    [Fact]
    public void Closer_gives_a_room_a_row_of_its_own_in_front_of_the_one_it_was_in()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 0, 1), (c.Id, 0, 2));

        Assert.True(HomeMap.CanMove(home, b.Id, HomeMove.Closer));
        Assert.Equal("A C / B", Layout(HomeMap.Move(home, b.Id, HomeMove.Closer)));
    }

    [Fact]
    public void Closer_takes_a_room_alone_in_its_row_to_the_right_end_of_the_row_in_front()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 1, 0), (c.Id, 1, 1));

        Assert.True(HomeMap.CanMove(home, a.Id, HomeMove.Closer));
        Assert.Equal("B C A", Layout(HomeMap.Move(home, a.Id, HomeMove.Closer)));
    }

    [Fact]
    public void Closer_is_not_possible_for_a_room_alone_in_the_front_row()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 0, 1), (c.Id, 1, 0));

        Assert.False(HomeMap.CanMove(home, c.Id, HomeMove.Closer));
        Assert.Equal("A B / C", Layout(HomeMap.Move(home, c.Id, HomeMove.Closer)));
    }

    [Fact]
    public void Turning_takes_a_room_from_three_back_to_none_and_moves_no_other_room()
    {
        var (a, b, c) = ThreeRooms();
        HomePlace[] home = [new(a.Id, 0, 0, 0), new(b.Id, 0, 1, 3), new(c.Id, 0, 2, 0)];

        Assert.True(HomeMap.CanMove(home, b.Id, HomeMove.Turn));
        var moved = HomeMap.Move(home, b.Id, HomeMove.Turn);

        Assert.Equal([0, 0, 0], moved.Select(at => at.Turn));
        Assert.Equal("A B C", Layout(moved));
    }

    [Fact]
    public void A_row_that_is_emptied_disappears()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 1, 0), (c.Id, 1, 1));

        var moved = HomeMap.Move(home, a.Id, HomeMove.Closer);

        Assert.Equal("B C A", Layout(moved));
        Assert.All(moved, at => Assert.Equal(0, at.Row));
    }

    [Fact]
    public void A_room_that_is_not_on_the_home_cannot_move_and_changes_nothing()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 0, 1));

        Assert.All(Enum.GetValues<HomeMove>(), move => Assert.False(HomeMap.CanMove(home, c.Id, move)));
        Assert.All(Enum.GetValues<HomeMove>(), move => Assert.False(HomeMap.CanMove(home, Guid.NewGuid(), move)));
        Assert.Equal("A B", Layout(HomeMap.Move(home, c.Id, HomeMove.Right)));
    }

    [Fact]
    public void Moving_hands_the_home_back_in_order_with_no_holes_and_the_turns_inside_four()
    {
        var (a, b, c) = ThreeRooms();
        HomePlace[] home = [new(a.Id, 7, 1, 7), new(b.Id, 2, 4, -1), new(c.Id, 7, 1, 2)];
        HomePlace[] expected = [new(b.Id, 0, 0, 3), new(a.Id, 1, 0, 0), new(c.Id, 1, 1, 2)];

        Assert.Equal(expected, HomeMap.Move(home, a.Id, HomeMove.Turn));
    }

    [Fact]
    public void Left_and_then_right_brings_a_room_back_where_it_was()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 0, 1), (c.Id, 0, 2));

        var there = HomeMap.Move(home, b.Id, HomeMove.Left);
        var back = HomeMap.Move(there, b.Id, HomeMove.Right);

        Assert.Equal("B A C", Layout(there));
        Assert.Equal(home, back);
    }

    [Fact]
    public void Back_and_then_closer_brings_a_room_back_that_was_alone_in_its_row()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 0, 1), (c.Id, 1, 0));

        var joined = HomeMap.Move(home, c.Id, HomeMove.Back);
        Assert.Equal("A B C", Layout(joined));

        Assert.Equal(home, HomeMap.Move(joined, c.Id, HomeMove.Closer));
    }

    [Fact]
    public void Back_and_then_closer_brings_back_the_last_room_in_a_row_of_others()
    {
        var (a, b, c) = ThreeRooms();
        var home = Home((a.Id, 0, 0), (b.Id, 0, 1), (c.Id, 0, 2));

        var alone = HomeMap.Move(home, c.Id, HomeMove.Back);
        Assert.Equal("C / A B", Layout(alone));

        Assert.Equal(home, HomeMap.Move(alone, c.Id, HomeMove.Closer));
    }

    [Fact]
    public void Every_layout_of_three_rooms_can_be_reached_from_one_row_of_three()
    {
        var (a, b, c) = ThreeRooms();
        var start = Home((a.Id, 0, 0), (b.Id, 0, 1), (c.Id, 0, 2));

        var seen = new HashSet<string> { Layout(start) };
        var queue = new Queue<IReadOnlyList<HomePlace>>();
        queue.Enqueue(start);
        while (queue.Count > 0)
        {
            var home = queue.Dequeue();
            foreach (var room in new[] { a.Id, b.Id, c.Id })
            {
                foreach (var move in new[] { HomeMove.Left, HomeMove.Right, HomeMove.Back, HomeMove.Closer })
                {
                    if (!HomeMap.CanMove(home, room, move))
                        continue;

                    var moved = HomeMap.Move(home, room, move);
                    if (seen.Add(Layout(moved)))
                        queue.Enqueue(moved);
                }
            }
        }

        Assert.Equal(24, seen.Count);
    }

    // Tidying what is stored

    [Fact]
    public void Tidying_brings_a_place_in_the_home_inside_the_limits()
    {
        var map = new PlaceMap { HomeRow = 500, HomeColumn = -3, HomeTurn = 9 };

        HomeMap.Tidy(map);

        Assert.Equal((99, 0, 1), (map.HomeRow, map.HomeColumn, map.HomeTurn));
    }

    [Theory]
    [InlineData(-1, 3)]
    [InlineData(0, 0)]
    [InlineData(3, 3)]
    [InlineData(4, 0)]
    [InlineData(7, 3)]
    public void Tidying_brings_a_turn_into_the_first_four(int stored, int expected)
    {
        var map = InHome(0, 0, turn: stored);

        HomeMap.Tidy(map);

        Assert.Equal(expected, map.HomeTurn);
    }

    [Fact]
    public void Tidying_leaves_a_number_that_is_not_there_alone()
    {
        var map = new PlaceMap();

        HomeMap.Tidy(map);

        Assert.Equal((null, null, null), (map.HomeRow, map.HomeColumn, map.HomeTurn));
    }

    [Fact]
    public void Tidying_touches_nothing_else_on_the_map()
    {
        var map = new PlaceMap
        {
            Width = 5, Depth = 4, Height = 3, X = 0.5, Y = 0.25, Raised = 1, Levels = 4,
            Kind = SpotKind.Table, Wall = MapWall.Back, HomeRow = 200, HomeColumn = 200, HomeTurn = 5
        };

        HomeMap.Tidy(map);

        Assert.Equal((5d, 4d, 3d), (map.Width, map.Depth, map.Height));
        Assert.Equal((0.5, 0.25, 1d), (map.X, map.Y, map.Raised));
        Assert.Equal((4, SpotKind.Table, MapWall.Back), (map.Levels, map.Kind, map.Wall));
        Assert.Equal((99, 99, 1), (map.HomeRow, map.HomeColumn, map.HomeTurn));
    }

    // Arranged: the same home laid out again where a draft puts the rooms

    private static string Layout(HomeScene scene) =>
        string.Join("; ", scene.Rooms.Select(r =>
            $"{r.Room.Id} {r.At} {r.Arranged} {r.X:0.000},{r.Y:0.000} {r.W:0.000}x{r.D:0.000}")
        + $"; {scene.Width:0.000}x{scene.Depth:0.000} {scene.Guessed} {scene.SomeGuessed}");

    [Fact]
    public void Arranged_with_a_draft_gives_the_same_rooms_places_and_sizes_as_building_with_it()
    {
        var living = AddRoom("Living room", Sized(5, 4));
        var kitchen = AddRoom("Kitchen", Sized(3, 3));
        var bedroom = AddRoom("Bedroom", Sized(4, 3));
        var balcony = AddRoom("Balcony", Sized(2, 1), outdoors: true);
        var start = Build();
        IReadOnlyList<HomePlace> draft =
        [
            new(bedroom.Id, 0, 0, 1),
            new(living.Id, 0, 1, 0),
            new(kitchen.Id, 1, 0, 3)
        ];

        var arranged = HomeMap.Arranged(start, draft);

        Assert.Equal(Layout(Build(draft)), Layout(arranged));
        // The balcony has no entry, so it is worked out
        Assert.False(RoomOf(arranged, balcony).Arranged);
        Assert.True(RoomOf(arranged, kitchen).Arranged);
        Assert.Equal((1, 0, 3), WhereOf(arranged, kitchen));
    }

    [Fact]
    public void Arranged_keeps_each_rooms_scene_and_counts()
    {
        var living = AddRoom("Living room");
        var kitchen = AddRoom("Kitchen");
        var sill = places.Add("Windowsill", living);
        AddPlant("Fern", sill);
        AddPlant("Palm", kitchen);
        AddPlant("Ivy", kitchen);
        AddCutting("Pothos", living);
        var start = Build();

        var arranged = HomeMap.Arranged(start, [new(kitchen.Id, 0, 0, 0), new(living.Id, 0, 1, 2)]);

        foreach (var room in start.Rooms)
        {
            var again = RoomOf(arranged, room.Room);
            Assert.Same(room.Scene, again.Scene);
            Assert.Same(room.Room, again.Room);
            Assert.Equal((room.Plants, room.Propagations), (again.Plants, again.Propagations));
        }
        Assert.Equal((1, 1), (RoomOf(arranged, living).Plants, RoomOf(arranged, living).Propagations));
        Assert.Equal(2, RoomOf(arranged, kitchen).Plants);
    }

    [Fact]
    public void Arranged_with_an_empty_draft_gives_the_same_as_building_with_no_draft()
    {
        AddRoom("Living room", Sized(5, 4));
        AddRoom("Kitchen", Sized(3, 3));
        AddRoom("Balcony", Sized(2, 1), outdoors: true);
        var start = Build();

        var arranged = HomeMap.Arranged(start, []);

        Assert.Equal(Layout(Build()), Layout(arranged));
        Assert.True(arranged.Guessed);
    }

    [Fact]
    public void Arranged_leaves_the_home_it_was_given_alone()
    {
        var living = AddRoom("Living room", Sized(5, 4));
        var kitchen = AddRoom("Kitchen", Sized(3, 3));
        var start = Build();
        var before = Layout(start);

        HomeMap.Arranged(start, [new(kitchen.Id, 0, 0, 1), new(living.Id, 1, 0, 0)]);

        Assert.Equal(before, Layout(start));
    }

    // Checks the tests above lean on

    private static void AssertAt(HomeScene scene, Place room, double x, double y)
    {
        var home = RoomOf(scene, room);
        Assert.Equal(x, home.X, 9);
        Assert.Equal(y, home.Y, 9);
    }

    private static bool Overlap(HomeRoom a, HomeRoom b) =>
        a.X < b.X + b.W - 0.001 && b.X < a.X + a.W - 0.001
        && a.Y < b.Y + b.D - 0.001 && b.Y < a.Y + a.D - 0.001;

    private static void AssertRoomsKeepApart(HomeScene scene)
    {
        foreach (var (room, index) in scene.Rooms.Select((room, index) => (room, index)))
        {
            foreach (var other in scene.Rooms.Skip(index + 1))
                Assert.False(Overlap(room, other), $"{room.Room.Name} and {other.Room.Name} overlap");
        }
    }

    private static void AssertRoomsInside(HomeScene scene)
    {
        foreach (var room in scene.Rooms)
        {
            Assert.True(room.W > 0 && room.D > 0, room.Room.Name);
            Assert.InRange(room.X, -0.0005, scene.Width - room.W + 0.0005);
            Assert.InRange(room.Y, -0.0005, scene.Depth - room.D + 0.0005);
        }
    }
}
