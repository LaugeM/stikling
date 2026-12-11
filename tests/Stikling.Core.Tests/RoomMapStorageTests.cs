using System.Text.Json;
using Stikling.Core.Backup;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

/// <summary>What is stored about the map of a room: reading it, saving it and merging it.</summary>
public class RoomMapStorageTests
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    private readonly FakePlaceRepository places = new();
    private readonly FakePlantRepository plants = new();

    private RoomService Service => new(places, plants, new FakePropagationRepository());

    private static Place Read(string json) => JsonSerializer.Deserialize<Place>(json, Json)!;

    private static PlaceMap MapWith(string key, string value) =>
        JsonSerializer.Deserialize<PlaceMap>($$"""{"{{key}}":"{{value}}"}""", Json)!;

    private RoomScene Draw(Place room) => RoomMap.Build(room, places.Current, []);

    // Reading and writing

    [Fact]
    public void A_place_from_before_the_map_reads_and_is_valid()
    {
        var place = Read("""{"id":"7a0e1a5e-0000-0000-0000-000000000001","name":"Living room"}""");

        Assert.Null(place.Map);
        Assert.Empty(place.Validate());
    }

    [Fact]
    public void A_map_comes_back_as_it_was_written()
    {
        var place = new Place
        {
            Name = "Shelf", RoomId = Guid.NewGuid(),
            Map = new PlaceMap
            {
                Width = 1.2, Depth = 0.4, Height = 1.75, Kind = SpotKind.StandingShelf, Wall = MapWall.Front,
                X = 0.25, Y = 1, Raised = 0.5, Levels = 4
            }
        };

        var json = JsonSerializer.Serialize(place, Json);
        var map = Read(json).Map!;

        Assert.Contains("\"kind\":\"StandingShelf\"", json);
        Assert.Contains("\"wall\":\"Front\"", json);
        Assert.Equal((1.2, 0.4, 1.75), (map.Width, map.Depth, map.Height));
        Assert.Equal((SpotKind.StandingShelf, MapWall.Front, 4), (map.Kind, map.Wall, map.Levels));
        Assert.Equal((0.25, 1, 0.5), (map.X, map.Y, map.Raised));
    }

    [Fact]
    public void What_a_newer_version_wrote_in_a_map_is_kept()
    {
        var place = Read("""{"name":"Shelf","map":{"width":2,"turned":45,"lamp":{"on":true}},"later":1}""");

        var again = Read(JsonSerializer.Serialize(place, Json));

        Assert.Equal(2, again.Map!.Width);
        Assert.Equal(45, again.Map.ExtensionData!["turned"].GetInt32());
        Assert.True(again.Map.ExtensionData["lamp"].GetProperty("on").GetBoolean());
        Assert.Equal(1, again.ExtensionData!["later"].GetInt32());
    }

    [Theory]
    [InlineData("\"Terrarium\"", "\"Ceiling\"")]
    [InlineData("null", "null")]
    [InlineData("99", "7")]
    [InlineData("{\"a\":1}", "[1]")]
    public void A_kind_or_wall_this_version_does_not_know_is_worked_out(string kind, string wall)
    {
        var spot = places.Add("Windowsill", places.Add("Living room"));
        spot.Map = Read($$"""{"name":"Windowsill","map":{"kind":{{kind}},"wall":{{wall}},"width":1.1} }""").Map;

        var drawn = Draw(places.Current.Rooms.Single()).Spots.Single();

        Assert.Null(spot.Map!.Kind);
        Assert.Null(spot.Map.Wall);
        Assert.Equal((SpotKind.Windowsill, MapWall.Back), (drawn.Kind, drawn.Wall));
        Assert.Equal(1.1, drawn.W, 6);
    }

    [Fact]
    public void A_map_goes_through_a_backup()
    {
        var place = Read("""{"name":"Shelf","map":{"kind":"Hanging","wall":"Ceiling","x":0.5,"turned":45}}""");
        var old = new Place { Name = "Kitchen" };

        var json = JsonSerializer.Serialize(new BackupData { Places = [place, old] }, Json);
        var back = JsonSerializer.Deserialize<BackupData>(json, Json)!.Places;

        Assert.Equal((SpotKind.Hanging, 0.5), (back[0].Map!.Kind, back[0].Map!.X));
        Assert.Null(back[0].Map!.Wall);
        Assert.Equal(45, back[0].Map!.ExtensionData!["turned"].GetInt32());
        Assert.Null(back[1].Map);
    }

    [Fact]
    public void A_map_does_not_make_a_place_invalid()
    {
        var place = new Place { Name = "Shelf", Map = new PlaceMap { Width = -5, Levels = 900 } };

        Assert.Empty(place.Validate());
    }

    [Fact]
    public void A_copy_can_change_without_the_first_one_changing()
    {
        var map = MapWith("turned", "45");
        map.Kind = SpotKind.Table;

        var copy = map.Copy();
        copy.Kind = SpotKind.Floor;
        copy.ExtensionData!.Clear();

        Assert.Equal(SpotKind.Table, map.Kind);
        Assert.Single(map.ExtensionData!);
    }

    // A room is arranged when its width or depth is stored

    [Theory]
    [InlineData("""{"corner":"b2"}""")]
    [InlineData("""{"height":3}""")]
    [InlineData("""{"x":0.5,"y":0.5}""")]
    [InlineData("{}")]
    public void A_room_whose_map_says_nothing_about_its_layout_is_not_arranged(string map)
    {
        var room = places.Add("Living room");
        places.Add("Shelf", room);
        room.Map = JsonSerializer.Deserialize<PlaceMap>(map, Json);

        var scene = Draw(room);

        Assert.True(scene.Guessed);
        Assert.Equal(MapSize.Medium, scene.Size);
        Assert.Equal(room.Map!.Height ?? RoomMap.StandardHeight, scene.Height);
    }

    [Fact]
    public void A_spot_with_only_unknown_fields_is_a_guess()
    {
        var room = places.Add("Living room");
        places.Add("Shelf", room).Map = MapWith("turned", "45");

        var scene = Draw(room);

        Assert.True(scene.Guessed);
        Assert.True(scene.Spots.Single().Guessed);
    }

    [Fact]
    public void An_arranged_room_or_spot_is_not_a_guess()
    {
        var room = places.Add("Living room");
        var spot = places.Add("Shelf", room);

        room.Map = new PlaceMap { Width = 5 };
        Assert.False(Draw(room).Guessed);

        room.Map = null;
        spot.Map = new PlaceMap { Kind = SpotKind.Table };
        Assert.False(Draw(room).Guessed);
    }

    [Fact]
    public void The_map_to_store_keeps_what_this_version_does_not_know()
    {
        var room = places.Add("Living room");
        places.Add("Shelf", room);
        var scene = Draw(room);
        var stored = MapWith("corner", "b2");
        stored.X = 0.3;

        var ofRoom = RoomMap.MapOf(scene, stored);
        var ofSpot = RoomMap.MapOf(scene.Spots[0], MapWith("turned", "45"));

        Assert.Equal("b2", ofRoom.ExtensionData!["corner"].GetString());
        Assert.Equal((0.3, scene.Width, scene.Height), (ofRoom.X, ofRoom.Width, ofRoom.Height));
        Assert.Equal("45", ofSpot.ExtensionData!["turned"].GetString());
        Assert.Null(stored.Width);
    }

    // Getting a map

    [Fact]
    public async Task A_rooms_map_has_its_spots_and_plants()
    {
        var room = places.Add("Living room");
        var spot = places.Add("Shelf", room);
        var here = new Plant { Nickname = "Monstera", PlaceId = spot.Id };
        var away = new Plant { Nickname = "Basil", PlaceId = places.Add("Kitchen").Id };
        plants.Plants[here.Id] = here;
        plants.Plants[away.Id] = away;

        var data = (await Service.GetMapAsync(room.Id))!;

        Assert.Equal(room, data.Room);
        Assert.Null(data.Spot);
        Assert.Same(here, Assert.Single(data.Items).Subject);
        Assert.Same(here, Assert.Single(data.Scene.Spots.Single().Items).Subject);
    }

    [Fact]
    public async Task A_spot_leads_to_the_map_of_its_room()
    {
        var room = places.Add("Living room");
        var spot = places.Add("Shelf", room);

        var data = (await Service.GetMapAsync(spot.Id))!;

        Assert.Equal((room, spot), (data.Room, data.Spot));
    }

    [Fact]
    public async Task A_merged_room_or_spot_leads_to_where_it_went()
    {
        var stue = places.Add("Stue");
        var living = places.Add("Living room");
        var old = places.Add("Shelf", stue);
        var spot = places.Add("Shelf", living);
        await Service.RenameAsync(stue.Id, "Living room");

        Assert.Equal(living, (await Service.GetMapAsync(stue.Id))!.Room);
        Assert.Equal((living, spot), ((await Service.GetMapAsync(old.Id))!.Room, (await Service.GetMapAsync(old.Id))!.Spot));
    }

    [Fact]
    public async Task A_place_that_is_not_there_has_no_map()
    {
        var room = places.Add("Living room");
        await places.DeleteAsync(room.Id);

        Assert.Null(await Service.GetMapAsync(room.Id));
        Assert.Null(await Service.GetMapAsync(Guid.NewGuid()));
    }

    [Fact]
    public async Task A_spot_whose_room_is_gone_is_a_room_of_its_own()
    {
        var room = places.Add("Living room");
        var spot = places.Add("Shelf", room);
        await places.DeleteAsync(room.Id);
        var plant = new Plant { Nickname = "Monstera", PlaceId = spot.Id };
        plants.Plants[plant.Id] = plant;

        var data = (await Service.GetMapAsync(spot.Id))!;

        Assert.Equal(spot, data.Room);
        Assert.Null(data.Spot);
        Assert.Same(plant, Assert.Single(data.Scene.Elsewhere!.Items).Subject);
    }

    [Fact]
    public async Task A_room_left_behind_still_has_a_map_but_cannot_be_arranged()
    {
        var room = places.Add("Old living room");
        var spot = places.Add("Shelf", room);
        room.LeftOn = spot.LeftOn = new DateOnly(2026, 11, 1);

        Assert.Single((await Service.GetMapAsync(room.Id))!.Scene.Spots);
        await Assert.ThrowsAsync<ArgumentException>(() => Service.SaveMapAsync(room.Id, Maps((spot, new PlaceMap { Width = 1 }))));
        Assert.Null(spot.Map);
    }

    // Saving a map

    private static Dictionary<Guid, PlaceMap> Maps(params (Place Place, PlaceMap Map)[] maps) =>
        maps.ToDictionary(m => m.Place.Id, m => m.Map);

    [Fact]
    public async Task Saving_sets_the_map_of_the_room_and_its_spots()
    {
        var room = places.Add("Living room");
        var spot = places.Add("Shelf", room);
        spot.Notes = "By the radiator";

        await Service.SaveMapAsync(room.Id, Maps(
            (room, new PlaceMap { Width = 0.2, Depth = 4, Height = 2.5 }),
            (spot, new PlaceMap { Kind = SpotKind.WallShelf, Wall = MapWall.Left, Y = 3, Width = 0.2 })));

        Assert.Equal((1, 4, 2.5), (room.Map!.Width, room.Map.Depth, room.Map.Height));
        Assert.Equal((SpotKind.WallShelf, MapWall.Left, 1, 0.2), (spot.Map!.Kind, spot.Map.Wall, spot.Map.Y, spot.Map.Width));
        Assert.Equal("By the radiator", spot.Notes);
    }

    [Fact]
    public async Task Saving_what_is_drawn_again_changes_nothing()
    {
        var counting = new CountingPlaces(places);
        var service = new RoomService(counting, plants, new FakePropagationRepository());
        var room = places.Add("Living room");
        for (var i = 0; i < 6; i++)
            places.Add($"Shelf {i}", room);

        async Task SaveAllAsync()
        {
            var data = (await service.GetMapAsync(room.Id))!;
            var maps = data.Scene.Spots.ToDictionary(s => s.Id, s => RoomMap.MapOf(s, data.Places.Find(s.Id)!.Map));
            maps[room.Id] = RoomMap.MapOf(data.Scene, data.Room.Map);
            await service.SaveMapAsync(room.Id, maps);
        }

        await SaveAllAsync();
        Assert.Equal(7, counting.Saves);
        await SaveAllAsync();
        Assert.Equal(7, counting.Saves);
    }

    [Fact]
    public async Task Only_what_changed_is_saved()
    {
        var counting = new CountingPlaces(places);
        var room = places.Add("Living room");
        var first = places.Add("Shelf", room);
        var second = places.Add("Table", room);
        first.Map = new PlaceMap { Kind = SpotKind.StandingShelf, X = 0.5 };
        second.Map = new PlaceMap { Kind = SpotKind.Table, X = 0.5 };

        await new RoomService(counting, plants, new FakePropagationRepository()).SaveMapAsync(room.Id, Maps(
            (first, first.Map.Copy()), (second, new PlaceMap { Kind = SpotKind.Table, X = 0.6 })));

        Assert.Equal(1, counting.Saves);
        Assert.Equal(0.6, second.Map.X);
    }

    [Fact]
    public async Task Saving_keeps_what_this_version_does_not_know()
    {
        var room = places.Add("Living room");
        room.Map = MapWith("corner", "b2");
        room.ExtensionData = new() { ["later"] = JsonSerializer.SerializeToElement(1) };

        // Without what is stored, as when another device added it after arranging began
        await Service.SaveMapAsync(room.Id, Maps((room, new PlaceMap { Width = 5, Depth = 4 })));

        Assert.Equal(5, room.Map!.Width);
        Assert.Equal("b2", room.Map.ExtensionData!["corner"].GetString());
        Assert.Equal(1, room.ExtensionData["later"].GetInt32());
    }

    [Fact]
    public async Task Saving_takes_what_this_version_does_not_know_as_stored_now()
    {
        var room = places.Add("Living room");
        var draft = MapWith("corner", "a1");
        draft.Width = 5;
        draft.Depth = 4;
        // Another device changed the field while this one was arranging
        room.Map = MapWith("corner", "b2");

        await Service.SaveMapAsync(room.Id, Maps((room, draft)));

        Assert.Equal("b2", room.Map!.ExtensionData!["corner"].GetString());
    }

    [Fact]
    public async Task A_spot_left_alone_while_arranging_keeps_a_change_from_another_device()
    {
        var room = places.Add("Living room");
        var spot = places.Add("Shelf", room);
        spot.Map = new PlaceMap { Kind = SpotKind.StandingShelf, Wall = MapWall.Back, X = 0.2 };
        var start = new Dictionary<Guid, MapAtStart>
        {
            [room.Id] = new(new PlaceMap { Width = 5, Depth = 4 }, null),
            [spot.Id] = new(spot.Map.Copy(), spot.Map.Copy())
        };
        var drafts = Maps((room, new PlaceMap { Width = 6, Depth = 4 }), (spot, spot.Map.Copy()));
        // Moved on another device meanwhile
        spot.Map = new PlaceMap { Kind = SpotKind.StandingShelf, Wall = MapWall.Back, X = 0.8 };

        await Service.SaveMapAsync(room.Id, drafts, start);

        Assert.Equal(0.8, spot.Map!.X);
        Assert.Equal(6, room.Map!.Width);
    }

    [Fact]
    public async Task A_guessed_spot_left_alone_is_still_saved()
    {
        var room = places.Add("Living room");
        var spot = places.Add("Shelf", room);
        var guessed = new PlaceMap { Kind = SpotKind.StandingShelf, Wall = MapWall.Back, X = 0.2 };
        var start = new Dictionary<Guid, MapAtStart> { [spot.Id] = new(guessed.Copy(), null) };

        await Service.SaveMapAsync(room.Id, Maps((spot, guessed)), start);

        Assert.Equal(0.2, spot.Map!.X);
    }

    [Fact]
    public async Task A_spot_left_alone_gets_what_was_missing_from_its_map()
    {
        var room = places.Add("Living room");
        var spot = places.Add("Shelf", room);
        spot.Map = new PlaceMap { Kind = SpotKind.Table, Wall = MapWall.Back, X = 0.25 };
        var drawn = new PlaceMap { Kind = SpotKind.Table, Wall = MapWall.Back, X = 0.25, Y = 0 };
        var start = new Dictionary<Guid, MapAtStart> { [spot.Id] = new(drawn.Copy(), spot.Map.Copy()) };

        await Service.SaveMapAsync(room.Id, Maps((spot, drawn)), start);

        Assert.Equal(0, spot.Map!.Y);
    }

    [Fact]
    public async Task Saving_skips_places_that_are_not_in_the_room_any_more()
    {
        var room = places.Add("Living room");
        var elsewhere = places.Add("Shelf", places.Add("Kitchen"));
        var gone = places.Add("Table", room);
        await places.DeleteAsync(gone.Id);

        var maps = Maps((elsewhere, new PlaceMap { Width = 1 }), (gone, new PlaceMap { Width = 1 }));
        maps[Guid.NewGuid()] = new PlaceMap { Width = 1 };
        await Service.SaveMapAsync(room.Id, maps);

        Assert.Null(elsewhere.Map);
        Assert.Null(gone.Map);
    }

    [Fact]
    public async Task Saving_the_map_of_a_room_that_is_gone_fails() =>
        await Assert.ThrowsAsync<ArgumentException>(() => Service.SaveMapAsync(Guid.NewGuid(), new Dictionary<Guid, PlaceMap>()));

    // Merging

    private async Task<PlaceMap?> MergedMapAsync(PlaceMap? from, PlaceMap? into)
    {
        var stue = places.Add("Stue");
        var living = places.Add("Living room");
        (stue.Map, living.Map) = (from, into);
        await Service.RenameAsync(stue.Id, "Living room");
        return living.Map;
    }

    [Fact]
    public async Task The_room_that_stays_takes_the_others_map_when_it_has_none()
    {
        var map = await MergedMapAsync(from: new PlaceMap { Width = 5, Depth = 4 }, into: null);

        Assert.Equal((5, 4), (map!.Width, map.Depth));
    }

    [Fact]
    public async Task The_room_that_stays_keeps_its_own_map()
    {
        Assert.Equal(3, (await MergedMapAsync(from: new PlaceMap { Width = 5 }, into: new PlaceMap { Width = 3 }))!.Width);
    }

    [Fact]
    public async Task A_room_that_was_not_arranged_takes_the_others_layout_and_keeps_the_rest_of_its_own()
    {
        var own = MapWith("corner", "b2");
        own.Height = 3;
        var other = MapWith("corner", "a1");
        (other.Width, other.Depth, other.Height) = (5, 4, 2.2);
        other.ExtensionData!["lamp"] = JsonSerializer.SerializeToElement(true);

        var map = (await MergedMapAsync(from: other, into: own))!;

        Assert.Equal((5, 4, 3), (map.Width, map.Depth, map.Height));
        Assert.Equal("b2", map.ExtensionData!["corner"].GetString());
        Assert.True(map.ExtensionData["lamp"].GetBoolean());
    }

    [Fact]
    public async Task A_room_keeps_its_map_when_neither_was_arranged()
    {
        var map = await MergedMapAsync(from: MapWith("corner", "a1"), into: MapWith("corner", "b2"));

        Assert.Equal("b2", map!.ExtensionData!["corner"].GetString());
    }

    [Fact]
    public async Task A_room_that_keeps_its_map_gets_what_a_newer_version_added_to_the_other()
    {
        var other = MapWith("corner", "a1");
        other.ExtensionData!["lamp"] = JsonSerializer.SerializeToElement(true);

        var map = await MergedMapAsync(from: other, into: MapWith("corner", "b2"));

        Assert.Equal("b2", map!.ExtensionData!["corner"].GetString());
        Assert.True(map.ExtensionData["lamp"].GetBoolean());
    }

    [Fact]
    public async Task A_spot_both_rooms_have_takes_the_map_too()
    {
        var stue = places.Add("Stue");
        var living = places.Add("Living room");
        places.Add("Shelf", stue).Map = new PlaceMap { Kind = SpotKind.WallShelf };
        var stays = places.Add("Shelf", living);
        stays.Map = MapWith("turned", "45");

        await Service.RenameAsync(stue.Id, "Living room");

        Assert.Equal(SpotKind.WallShelf, stays.Map!.Kind);
        Assert.Equal("45", stays.Map.ExtensionData!["turned"].GetString());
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
