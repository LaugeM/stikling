using System.Reflection;
using System.Text.Json;
using Stikling.Core.Backup;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

/// <summary>What is stored about where rooms are on the map of the home: reading it, saving it and merging it.</summary>
public class HomeMapStorageTests
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    private readonly FakePlaceRepository places = new();
    private readonly CountingPlaces counting;
    private readonly RoomService service;

    public HomeMapStorageTests()
    {
        counting = new CountingPlaces(places);
        service = new RoomService(counting, new FakePlantRepository(), new FakePropagationRepository());
    }

    private static (int? Row, int? Column, int? Turn) At(Place place) =>
        (place.Map?.HomeRow, place.Map?.HomeColumn, place.Map?.HomeTurn);

    private static PlaceMap InHome(int? row, int? column, int? turn = null) =>
        new() { HomeRow = row, HomeColumn = column, HomeTurn = turn };

    private static PlaceMap Unknown(PlaceMap map, string key)
    {
        map.ExtensionData = new() { [key] = JsonSerializer.SerializeToElement("new") };
        return map;
    }

    // Reading and writing

    [Fact]
    public void A_copy_has_every_field()
    {
        var map = new PlaceMap();
        var properties = typeof(PlaceMap).GetProperties(BindingFlags.Public | BindingFlags.Instance);
        foreach (var property in properties)
            property.SetValue(map, ValueFor(Nullable.GetUnderlyingType(property.PropertyType) ?? property.PropertyType));

        var copy = map.Copy();

        Assert.NotEmpty(properties);
        foreach (var property in properties)
        {
            Assert.True(property.GetValue(map) is not null, property.Name);
            Assert.Equal(property.GetValue(map), property.GetValue(copy));
        }

        // A field of a type that isn't here makes this fail, so that it is added
        static object ValueFor(Type type) =>
            type == typeof(double) ? 1.5
            : type == typeof(int) ? 3
            : type.IsEnum ? Enum.GetValues(type).GetValue(1)!
            : type == typeof(Dictionary<string, JsonElement>)
                ? new Dictionary<string, JsonElement> { ["later"] = JsonSerializer.SerializeToElement(1) }
            : throw new NotSupportedException($"Add a value for {type}");
    }

    [Fact]
    public void A_place_in_the_home_goes_through_a_backup_with_what_this_version_does_not_know()
    {
        var room = new Place { Name = "Living room", Map = Unknown(InHome(1, 2, 3), "floor") };

        var json = JsonSerializer.Serialize(new BackupData { Places = [room] }, Json);
        var back = JsonSerializer.Deserialize<BackupData>(json, Json)!.Places.Single();

        Assert.Contains("\"homeRow\":1,\"homeColumn\":2,\"homeTurn\":3", json);
        Assert.Equal((1, 2, 3), At(back));
        Assert.Equal("new", back.Map!.ExtensionData!["floor"].GetString());
    }

    [Fact]
    public void A_room_with_only_a_place_in_the_home_is_still_a_guess()
    {
        var room = places.Add("Living room");
        places.Add("Shelf", room);
        room.Map = JsonSerializer.Deserialize<PlaceMap>("""{"homeRow":0,"homeColumn":1,"homeTurn":2}""", Json);

        var scene = RoomMap.Build(room, places.Current, []);

        Assert.Equal((0, 1, 2), At(room));
        Assert.True(scene.Guessed);
        Assert.Equal(MapSize.Medium, scene.Size);
    }

    // Saving

    [Fact]
    public async Task The_home_has_every_room_in_use()
    {
        var living = places.Add("Living room");
        var kitchen = places.Add("Kitchen");
        places.Add("Old flat").LeftOn = new DateOnly(2026, 11, 1);

        var home = await service.GetHomeAsync();

        Assert.Equal([living.Id, kitchen.Id], home.Rooms.Select(r => r.Room.Id));
        Assert.Equal(0, counting.Saves);
    }

    [Fact]
    public async Task Saving_the_home_writes_every_room_at_first_and_only_the_changed_ones_after()
    {
        var living = places.Add("Living room");
        var kitchen = places.Add("Kitchen");
        var guessed = (await service.GetHomeAsync()).Rooms.Select(r => r.At).ToList();

        await service.SaveHomeAsync(guessed);
        Assert.Equal(2, counting.Saves);
        Assert.Equal((0, 0, 0), At(living));
        Assert.Equal((1, 0, 0), At(kitchen));
        Assert.False((await service.GetHomeAsync()).Guessed);

        await service.SaveHomeAsync(guessed);
        Assert.Equal(2, counting.Saves);

        await service.SaveHomeAsync(HomeMap.Move(guessed, kitchen.Id, HomeMove.Turn));
        Assert.Equal(3, counting.Saves);
        Assert.Equal((1, 0, 1), At(kitchen));
    }

    [Fact]
    public async Task A_room_not_moved_here_keeps_the_place_another_device_gave_it_meanwhile()
    {
        var living = places.Add("Living room");
        var kitchen = places.Add("Kitchen");
        var started = (await service.GetHomeAsync()).Rooms.Select(r => r.At).ToList();
        // While the home is being arranged here, another device places the kitchen
        kitchen.Map = InHome(0, 1, 2);

        await service.SaveHomeAsync(HomeMap.Move(started, living.Id, HomeMove.Turn), started);

        Assert.Equal((0, 0, 1), At(living));
        Assert.Equal((0, 1, 2), At(kitchen));
    }

    [Fact]
    public async Task A_room_not_moved_here_is_still_saved_when_it_had_no_place_of_its_own()
    {
        places.Add("Living room");
        var kitchen = places.Add("Kitchen");
        var started = (await service.GetHomeAsync()).Rooms.Select(r => r.At).ToList();

        await service.SaveHomeAsync(started, started);

        // Its worked-out place is kept, so it doesn't move by itself later
        Assert.Equal((1, 0, 0), At(kitchen));
    }

    [Fact]
    public async Task A_turn_that_is_missing_is_the_same_as_none()
    {
        var room = places.Add("Living room");
        room.Map = InHome(0, 0);

        await service.SaveHomeAsync([new HomePlace(room.Id, 0, 0, 0)]);

        Assert.Equal(0, counting.Saves);
    }

    [Fact]
    public async Task Saving_the_home_keeps_the_rest_of_a_rooms_map_and_makes_up_no_size()
    {
        var sized = places.Add("Living room");
        sized.Map = Unknown(new PlaceMap { Width = 5, Depth = 4, Height = 3 }, "corner");
        var guessed = places.Add("Kitchen");

        await service.SaveHomeAsync([new HomePlace(sized.Id, 0, 0, 0), new HomePlace(guessed.Id, 1, 0, 2)]);

        Assert.Equal((5, 4, 3), (sized.Map!.Width, sized.Map.Depth, sized.Map.Height));
        Assert.Equal("new", sized.Map.ExtensionData!["corner"].GetString());
        Assert.Equal((null, null, null), (guessed.Map!.Width, guessed.Map.Depth, guessed.Map.Height));
        Assert.Equal((1, 0, 2), At(guessed));
        Assert.True((await service.GetMapAsync(guessed.Id))!.Scene.Guessed);
    }

    [Fact]
    public async Task Saving_the_home_skips_rooms_that_are_gone_merged_or_left_behind()
    {
        var gone = places.Add("Hall");
        var left = places.Add("Old flat");
        var merged = places.Add("Stue");
        var living = places.Add("Living room");
        var spot = places.Add("Shelf", living);
        await service.RenameAsync(merged.Id, "Living room");
        await places.DeleteAsync(gone.Id);
        left.LeftOn = new DateOnly(2026, 11, 1);
        left.Map = InHome(4, 2, 1);

        await service.SaveHomeAsync([.. new[] { gone, left, merged, spot }.Select(p => new HomePlace(p.Id, 0, 0, 0)), new(Guid.NewGuid(), 0, 1, 0)]);

        Assert.All([gone, merged, spot, living], p => Assert.Null(p.Map));
        Assert.Equal((4, 2, 1), At(left));
    }

    [Fact]
    public async Task Arranging_a_room_keeps_a_place_in_the_home_that_came_in_meanwhile()
    {
        var room = places.Add("Living room");
        var start = new PlaceMap { Width = 5, Depth = 4, HomeRow = 0, HomeColumn = 0 };
        var draft = new PlaceMap { Width = 6, Depth = 4, HomeRow = 0, HomeColumn = 0 };
        room.Map = new PlaceMap { Width = 5, Depth = 4, HomeRow = 2, HomeColumn = 1, HomeTurn = 3 };

        await service.SaveMapAsync(room.Id, new Dictionary<Guid, PlaceMap> { [room.Id] = draft },
            new Dictionary<Guid, MapAtStart> { [room.Id] = new(start, start.Copy()) });

        Assert.Equal(6, room.Map!.Width);
        Assert.Equal((2, 1, 3), At(room));
    }

    // Merging

    private async Task<Place> MergeAsync(PlaceMap? from, PlaceMap? into)
    {
        var stue = places.Add("Stue");
        var living = places.Add("Living room");
        (stue.Map, living.Map) = (from, into);
        await service.RenameAsync(stue.Id, "Living room");
        return living;
    }

    [Fact]
    public async Task The_room_that_stays_keeps_its_place_in_the_home()
    {
        var room = await MergeAsync(
            from: new PlaceMap { Width = 5, Depth = 4, HomeRow = 1, HomeColumn = 1, HomeTurn = 1 },
            into: InHome(2, 0));

        Assert.Equal((2, 0, null), At(room));
        Assert.Equal((5, 4), (room.Map!.Width, room.Map.Depth));
    }

    [Fact]
    public async Task A_room_without_a_place_in_the_home_takes_the_others_and_keeps_its_size()
    {
        var room = await MergeAsync(
            from: new PlaceMap { Width = 5, Depth = 4, HomeRow = 1, HomeColumn = 2, HomeTurn = 3 },
            into: new PlaceMap { Width = 3, HomeTurn = 1 });

        Assert.Equal((1, 2, 3), At(room));
        Assert.Equal((3, null), (room.Map!.Width, room.Map.Depth));
    }

    [Fact]
    public async Task A_room_that_was_never_arranged_takes_the_others_place_in_the_home()
    {
        Assert.Equal((1, 2, null), At(await MergeAsync(from: InHome(1, 2), into: null)));
    }

    [Fact]
    public async Task Half_a_place_in_the_home_gives_way_to_a_whole_one_and_is_never_mixed_with_it()
    {
        // Half a place draws the room as never arranged, so the other room's whole place is taken, all of it
        Assert.Equal((1, 1, 1), At(await MergeAsync(from: InHome(1, 1, 1), into: InHome(2, null))));
        Assert.Equal((2, null, null), At(await MergeAsync(from: InHome(1, null), into: InHome(2, null))));
    }

    private sealed class CountingPlaces(FakePlaceRepository inner) : IPlaceRepository
    {
        public int Saves { get; private set; }

        public Task<Places> GetPlacesAsync() => inner.GetPlacesAsync();

        public Task SaveAsync(Place place)
        {
            Saves++;
            return inner.SaveAsync(place);
        }

        public Task DeleteAsync(Guid id) => inner.DeleteAsync(id);
    }
}
