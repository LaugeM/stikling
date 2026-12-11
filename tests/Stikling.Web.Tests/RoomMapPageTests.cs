using Bunit;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Web.Components;
using CoreMap = Stikling.Core.Rooms.RoomMap;

namespace Stikling.Web.Tests;

public class RoomMapPageTests : RoomMapTestSupport
{
    [Fact]
    public async Task The_list_has_every_spot_and_how_many_plants_stand_there()
    {
        var room = await AddRoomAsync("Living room");
        var shelf = await AddSpotAsync(room, "Shelf");
        var sill = await AddSpotAsync(room, "Windowsill");
        await AddSpotAsync(room, "Table");
        await AddPlantAsync(sill, "Fern");
        await AddPlantAsync(sill, "Palm");
        await AddPlantAsync(shelf, "Ivy");
        await AddPlantAsync(room, "Monstera");

        var page = MapPage(room.Id);

        var rows = page.FindAll(".map-row");
        Assert.Equal(
            ["Shelf", "Table", "Windowsill", "Elsewhere in the room"],
            rows.Select(row => row.QuerySelector(".item-name")!.TextContent));
        Assert.Equal(
            ["1 plant", "empty", "2 plants", "1 plant"],
            rows.Select(row => row.QuerySelector(".map-row-count")!.TextContent));
    }

    [Fact]
    public async Task No_elsewhere_row_when_every_plant_stands_on_a_spot()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        await AddPlantAsync(sill, "Fern");

        var page = MapPage(room.Id);

        var row = Assert.Single(page.FindAll(".map-row"));
        Assert.Equal("Windowsill", row.QuerySelector(".item-name")!.TextContent);
        Assert.DoesNotContain("Elsewhere", page.Markup);
    }

    [Fact]
    public async Task A_spot_with_fifteen_plants_counts_them_all_and_lists_them_all()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        for (var number = 1; number <= 15; number++)
            await AddPlantAsync(sill, $"Plant {number:00}");

        var page = MapPage(room.Id);
        Assert.Equal("15 plants", page.Find(".map-row-count").TextContent);

        await page.Find(".map-row").ClickAsync();

        Assert.Equal(15, page.FindAll(".map-plant").Count);
    }

    [Fact]
    public async Task Clicking_a_row_opens_it_and_whole_room_closes_it()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        await AddPlantAsync(sill, "Fern");

        var page = MapPage(room.Id);
        Assert.Empty(page.FindAll(".map-out"));

        await page.Find(".map-row").ClickAsync();

        Assert.Equal("true", page.Find(".map-row").GetAttribute("aria-expanded"));
        Assert.Single(page.FindAll(".map-out"));

        await page.Find(".map-out").ClickAsync();

        Assert.Equal("false", page.Find(".map-row").GetAttribute("aria-expanded"));
        Assert.Empty(page.FindAll(".map-out"));
    }

    [Fact]
    public async Task Clicking_a_plant_in_the_list_shows_the_card()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        var fern = await AddPlantAsync(sill, "Fern");

        var page = MapPage(room.Id);
        await page.Find(".map-row").ClickAsync();
        await page.Find(".map-plant").ClickAsync();

        var card = page.Find(".map-card");
        Assert.Contains("Fern", card.TextContent);
        Assert.Equal("Windowsill", page.Find(".map-card-text p").TextContent);
        Assert.Equal($"plants/{fern.Id}", card.QuerySelector(".map-card-actions a")!.GetAttribute("href"));
    }

    [Fact]
    public async Task A_plant_with_no_nickname_is_named_on_the_card_through_BotanicalName()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        await AddPlantAsync(sill, nickname: null, genus: "Ficus", species: "elastica");

        var page = MapPage(room.Id);
        await page.Find(".map-row").ClickAsync();
        await page.Find(".map-plant").ClickAsync();

        // The card's heading is the only botanical name on the page for a plant with no nickname
        Assert.Contains("Ficus elastica", page.FindComponent<BotanicalName>().Markup);
    }

    [Fact]
    public async Task The_card_of_a_spot_with_several_plants_offers_all_on_the_spot()
    {
        var room = await AddRoomAsync("Living room");
        var shelf = await AddSpotAsync(room, "Shelf");
        await AddPlantAsync(shelf, "Fern");
        await AddPlantAsync(shelf, "Palm");
        var table = await AddSpotAsync(room, "Table");
        await AddPlantAsync(table, "Ivy");

        var page = MapPage(room.Id);

        // Shelf comes first, then Table
        await page.FindAll(".map-row")[0].ClickAsync();
        await page.FindAll(".map-plant")[0].ClickAsync();
        await page.FindAll(".map-card-actions button").Single(button => button.TextContent.Trim() == "All on Shelf").ClickAsync();

        Assert.Empty(page.FindAll(".map-card"));
        Assert.Equal("true", page.FindAll(".map-row")[0].GetAttribute("aria-expanded"));

        await page.FindAll(".map-row")[1].ClickAsync();
        await page.FindAll(".map-plant")[0].ClickAsync();

        Assert.Contains("Ivy", page.Find(".map-card").TextContent);
        Assert.DoesNotContain(page.FindAll(".map-card-actions button"), button => button.TextContent.Trim().StartsWith("All on"));
    }

    [Fact]
    public async Task Opened_at_a_plant_it_shows_that_plants_card_and_opens_its_spot()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        var plants = new List<Plant>();
        for (var number = 1; number <= 15; number++)
            plants.Add(await AddPlantAsync(sill, $"Plant {number:00}"));

        Navigate($"rooms/{room.Id}/map?plant={plants[13].Id}");
        var page = MapPage(room.Id);

        Assert.Contains("Plant 14", page.Find(".map-card").TextContent);
        Assert.Equal("true", page.Find(".map-row").GetAttribute("aria-expanded"));
    }

    [Fact]
    public async Task Opened_at_a_spot_it_is_the_rooms_map_with_that_spot_open()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        await AddSpotAsync(room, "Shelf");

        var page = MapPage(sill.Id);

        // The page's title says the same, but only a head outlet shows it
        Assert.Equal("Map of Living room", page.Find("h1").TextContent);
        var open = page.FindAll(".map-row").Single(row => row.GetAttribute("aria-expanded") == "true");
        Assert.Equal("Windowsill", open.QuerySelector(".item-name")!.TextContent);
    }

    [Fact]
    public async Task Picking_a_plant_in_the_drawing_shows_its_card()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        var fern = await AddPlantAsync(sill, "Fern");

        var page = MapPage(room.Id);
        Assert.Empty(page.FindAll(".map-card"));

        await page.InvokeAsync(() => page.FindComponent<RoomDrawing>().Instance.OnPicked(sill.Id, fern.Id));

        page.WaitForAssertion(() => Assert.Contains("Fern", page.Find(".map-card").TextContent));
    }

    [Fact]
    public async Task A_room_with_nothing_in_it_says_so_and_a_room_with_no_spots_says_to_add_some()
    {
        var empty = await AddRoomAsync("Cellar");

        var page = MapPage(empty.Id);

        Assert.Empty(page.FindAll(".map-row"));
        Assert.Contains("There are no plants or spots in Cellar yet.", page.Find(".empty-state").TextContent);

        var attic = await AddRoomAsync("Attic");
        await AddPlantAsync(attic, "Aloe");
        var withPlant = MapPage(attic.Id);

        Assert.Equal("In the room", withPlant.Find(".map-row .item-name").TextContent);
        Assert.Contains("Add spots to the room", withPlant.Find(".settings-hint").TextContent);
    }

    [Fact]
    public async Task Arrange_shows_for_someone_who_can_edit_and_not_for_someone_who_cannot()
    {
        var room = await AddRoomAsync("Living room");
        await AddSpotAsync(room, "Windowsill");
        var viewer = new MemberAccess(Guid.NewGuid(), CollectionRole.Viewer, ManagesPeople: false, IsOwner: false);

        var editor = MapPage(room.Id);
        Assert.Equal($"rooms/{room.Id}/map/edit", editor.Find(".map-guess a").GetAttribute("href"));

        var readOnly = MapPage(room.Id, viewer);
        Assert.Empty(readOnly.FindAll(".map-guess a"));
    }

    [Fact]
    public async Task A_room_left_behind_in_a_move_says_so_and_cannot_be_arranged()
    {
        var room = await AddRoomAsync("Living room", leftOn: new DateOnly(2026, 3, 1));
        await AddSpotAsync(room, "Windowsill");

        var page = MapPage(room.Id);

        Assert.Contains("From before the move", page.Find(".map-guess").TextContent);
        Assert.Empty(page.FindAll(".map-guess a"));
    }

    [Fact]
    public async Task A_room_that_was_never_arranged_says_the_layout_is_a_guess_until_it_is_saved()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        await AddPlantAsync(sill, "Fern");

        var before = MapPage(room.Id);
        Assert.Contains("This layout is a guess.", before.Find(".map-guess").TextContent);

        // What the arranging page saves: the room and every spot, as they are drawn now
        var data = await Rooms.GetMapAsync(room.Id);
        var drafts = data!.Scene.Spots.ToDictionary(spot => spot.Id, spot => CoreMap.MapOf(spot, data.Places.Find(spot.Id)?.Map));
        drafts[room.Id] = CoreMap.MapOf(data.Scene, data.Room.Map);
        await Rooms.SaveMapAsync(room.Id, drafts);

        var after = MapPage(room.Id);
        Assert.DoesNotContain("This layout is a guess.", after.Find(".map-guess").TextContent);
    }

    [Fact]
    public async Task A_plant_that_has_left_the_collection_is_not_in_the_list()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        await AddPlantAsync(sill, "Fern");
        await PlantStore.SaveAsync(new Plant { Nickname = "Gift", PlaceId = sill.Id, LivesElsewhere = true });

        var page = MapPage(room.Id);
        Assert.Equal("1 plant", page.Find(".map-row-count").TextContent);

        await page.Find(".map-row").ClickAsync();

        Assert.Equal(["Fern"], page.FindAll(".map-plant").Select(plant => plant.TextContent.Trim()));
    }

    [Fact]
    public async Task An_id_that_does_not_exist_says_the_room_is_gone()
    {
        var page = MapPage(Guid.NewGuid());

        Assert.Contains("This room or spot is gone.", page.Find(".empty-state").TextContent);
        Assert.Equal("rooms-and-tags", page.Find(".empty-state a").GetAttribute("href"));
    }
}
