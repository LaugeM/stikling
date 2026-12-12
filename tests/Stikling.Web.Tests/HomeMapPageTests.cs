using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.People;

namespace Stikling.Web.Tests;

public class HomeMapPageTests : RoomMapTestSupport
{
    private static readonly MemberAccess Viewer = new(Guid.NewGuid(), CollectionRole.Viewer, ManagesPeople: false, IsOwner: false);

    [Fact]
    public async Task Every_room_has_a_row_with_its_link_and_what_stands_in_it()
    {
        var living = await AddRoomAsync("Living room");
        var kitchen = await AddRoomAsync("Kitchen");
        var sill = await AddSpotAsync(living, "Windowsill");
        await AddPlantAsync(sill, "Fern");
        await AddPlantAsync(living, "Palm");
        await AddCuttingAsync(living, "Ivy cutting");

        var page = HomePage();

        var rows = page.FindAll("ul.map-list a.map-row");
        Assert.Equal(["Living room", "Kitchen"], rows.Select(row => row.QuerySelector(".item-name")!.TextContent));
        Assert.Equal([$"rooms/{living.Id}/map", $"rooms/{kitchen.Id}/map"], rows.Select(row => row.GetAttribute("href")));
        Assert.Equal("2 plants, 1 propagation", rows[0].QuerySelector(".map-row-count")!.TextContent.Trim());
        Assert.Equal("empty", rows[1].QuerySelector(".map-row-count")!.TextContent.Trim());
        Assert.Equal("Map of the home", page.Find("h1").TextContent);
        Assert.Empty(page.FindAll(".map-here"));
    }

    [Fact]
    public async Task Here_is_shown_on_the_room_the_map_was_opened_from()
    {
        var living = await AddRoomAsync("Living room");
        var kitchen = await AddRoomAsync("Kitchen");

        Navigate($"map?room={kitchen.Id}");
        var page = HomePage();

        var here = Assert.Single(page.FindAll(".map-here"));
        Assert.Equal("Here", here.TextContent);
        var rows = page.FindAll("a.map-row");
        Assert.DoesNotContain(".map-here", rows[0].InnerHtml);
        Assert.NotNull(rows[1].QuerySelector(".map-here"));
        Assert.Contains("here", rows[1].ClassList);
        Assert.Equal($"rooms/{living.Id}/map", rows[0].GetAttribute("href"));
    }

    [Fact]
    public async Task With_no_room_arranged_the_layout_is_called_a_guess()
    {
        await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");

        var page = HomePage();

        Assert.Contains("This layout is a guess.", page.Find("p.map-guess").TextContent);
    }

    [Fact]
    public async Task With_some_rooms_arranged_it_says_some_are_not()
    {
        var living = await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");
        living.Map = new PlaceMap { HomeRow = 0, HomeColumn = 0 };

        var page = HomePage();

        var guess = page.Find("p.map-guess").TextContent;
        Assert.Contains("Some rooms aren't arranged yet.", guess);
        Assert.DoesNotContain("This layout is a guess.", guess);
    }

    [Fact]
    public async Task With_every_room_arranged_there_is_no_guess_line()
    {
        var living = await AddRoomAsync("Living room");
        var kitchen = await AddRoomAsync("Kitchen");
        living.Map = new PlaceMap { HomeRow = 0, HomeColumn = 0 };
        kitchen.Map = new PlaceMap { HomeRow = 0, HomeColumn = 1 };

        var page = HomePage();

        var guess = page.Find("p.map-guess").TextContent;
        Assert.DoesNotContain("guess", guess);
        Assert.DoesNotContain("arranged yet", guess);
        Assert.NotNull(page.Find("p.map-guess a[href='map/edit']"));
    }

    [Fact]
    public async Task Arrange_leads_to_the_arranging_page_for_someone_who_can_edit()
    {
        await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");

        var page = HomePage();

        var arrange = page.Find("a[href='map/edit']");
        Assert.Equal("Arrange", arrange.TextContent.Trim());
    }

    [Fact]
    public async Task Arrange_is_hidden_for_a_viewer()
    {
        await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");

        var page = HomePage(Viewer);

        Assert.Empty(page.FindAll("a[href='map/edit']"));
        Assert.Contains("This layout is a guess.", page.Find("p.map-guess").TextContent);
    }

    [Fact]
    public async Task One_room_goes_straight_to_the_map_of_that_room()
    {
        var living = await AddRoomAsync("Living room");

        HomePage();

        Assert.EndsWith($"rooms/{living.Id}/map", Services.GetRequiredService<NavigationManager>().Uri);
    }

    [Fact]
    public async Task Opened_for_a_plant_in_a_home_of_one_room_it_goes_to_that_room_at_the_plant()
    {
        var living = await AddRoomAsync("Living room");
        var fern = await AddPlantAsync(living, "Fern");

        Navigate($"map?plant={fern.Id}");
        HomePage();

        Assert.EndsWith($"rooms/{living.Id}/map?plant={fern.Id}", Services.GetRequiredService<NavigationManager>().Uri);
    }

    [Fact]
    public async Task A_room_left_behind_in_a_move_is_not_on_the_map()
    {
        await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");
        await AddRoomAsync("Old flat", leftOn: new DateOnly(2026, 3, 1));

        var page = HomePage();

        Assert.Equal(["Living room", "Kitchen"], page.FindAll("a.map-row .item-name").Select(name => name.TextContent));
    }

    [Fact]
    public void No_rooms_says_so_and_offers_to_add_some_to_an_editor()
    {
        var page = HomePage();

        Assert.Contains("There are no rooms yet.", page.Find(".empty-state").TextContent);
        Assert.Equal("rooms", page.Find(".empty-state a").GetAttribute("href"));
        Assert.Equal("Add rooms", page.Find(".empty-state a").TextContent);
        Assert.Empty(page.FindAll("ul.map-list"));
    }

    [Fact]
    public void No_rooms_offers_nothing_to_a_viewer()
    {
        var page = HomePage(Viewer);

        Assert.Contains("There are no rooms yet.", page.Find(".empty-state").TextContent);
        Assert.Empty(page.FindAll(".empty-state a"));
    }

    [Fact]
    public async Task Opened_for_a_plant_it_says_where_it_is_and_links_to_it_in_its_room()
    {
        var living = await AddRoomAsync("Living room");
        var kitchen = await AddRoomAsync("Kitchen");
        var sill = await AddSpotAsync(kitchen, "Windowsill");
        var fern = await AddPlantAsync(sill, "Fern");

        Navigate($"map?plant={fern.Id}");
        var page = HomePage();

        var found = page.Find("div.map-found");
        Assert.Equal("Fern is in Kitchen / Windowsill.", found.QuerySelector("p")!.TextContent);
        Assert.Equal($"rooms/{kitchen.Id}/map?plant={fern.Id}", found.QuerySelector("a")!.GetAttribute("href"));
        Assert.Equal("Show it in the room", found.QuerySelector("a")!.TextContent);

        var rows = page.FindAll("a.map-row");
        Assert.Equal($"rooms/{living.Id}/map", rows[0].GetAttribute("href"));
        Assert.Equal($"rooms/{kitchen.Id}/map?plant={fern.Id}", rows[1].GetAttribute("href"));
        var here = Assert.Single(page.FindAll(".map-here"));
        Assert.Same(rows[1], here.Closest("a.map-row"));
    }

    [Fact]
    public async Task A_plant_on_no_spot_is_said_to_be_in_the_room()
    {
        await AddRoomAsync("Living room");
        var kitchen = await AddRoomAsync("Kitchen");
        var fern = await AddPlantAsync(kitchen, "Fern");

        Navigate($"map?plant={fern.Id}");
        var page = HomePage();

        Assert.Equal("Fern is in Kitchen.", page.Find("div.map-found p").TextContent);
    }

    [Fact]
    public async Task Opened_for_a_cutting_the_row_link_carries_the_cutting()
    {
        await AddRoomAsync("Living room");
        var kitchen = await AddRoomAsync("Kitchen");
        var cutting = await AddCuttingAsync(kitchen, "Ivy cutting");

        Navigate($"map?propagation={cutting.Id}");
        var page = HomePage();

        Assert.Contains("is in Kitchen.", page.Find("div.map-found p").TextContent);
        var row = page.FindAll("a.map-row").Single(link => link.QuerySelector(".item-name")!.TextContent == "Kitchen");
        Assert.Equal($"rooms/{kitchen.Id}/map?propagation={cutting.Id}", row.GetAttribute("href"));
    }

    [Fact]
    public async Task A_plant_with_no_place_is_said_to_be_in_none_of_the_rooms()
    {
        await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");
        var plant = new Plant { Nickname = "Fern" };
        await PlantStore.SaveAsync(plant);

        Navigate($"map?plant={plant.Id}");
        var page = HomePage();

        var found = page.Find("div.map-found");
        Assert.Equal("Fern isn't in any of these rooms.", found.TextContent.Trim());
        Assert.Empty(found.QuerySelectorAll("a"));
        Assert.Empty(page.FindAll(".map-here"));
    }

    [Fact]
    public async Task A_plant_in_a_room_left_behind_is_said_to_be_in_none_of_the_rooms()
    {
        await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");
        var old = await AddRoomAsync("Old flat", leftOn: new DateOnly(2026, 3, 1));
        var fern = await AddPlantAsync(old, "Fern");

        Navigate($"map?plant={fern.Id}");
        var page = HomePage();

        Assert.Equal("Fern isn't in any of these rooms.", page.Find("div.map-found").TextContent.Trim());
        Assert.Empty(page.FindAll(".map-here"));
    }

    [Fact]
    public async Task A_plant_that_left_the_collection_is_said_to_be_in_none_of_the_rooms()
    {
        await AddRoomAsync("Living room");
        var kitchen = await AddRoomAsync("Kitchen");
        var plant = new Plant { Nickname = "Gift", PlaceId = kitchen.Id, LivesElsewhere = true };
        await PlantStore.SaveAsync(plant);

        Navigate($"map?plant={plant.Id}");
        var page = HomePage();

        Assert.Equal("Gift isn't in any of these rooms.", page.Find("div.map-found").TextContent.Trim());
    }

    [Fact]
    public async Task A_deleted_or_unknown_plant_gives_no_line()
    {
        await AddRoomAsync("Living room");
        var kitchen = await AddRoomAsync("Kitchen");
        var fern = await AddPlantAsync(kitchen, "Fern");
        await PlantStore.DeleteAsync(fern.Id);

        Navigate($"map?plant={fern.Id}");
        var deleted = HomePage();
        Assert.Empty(deleted.FindAll("div.map-found"));
        Assert.Empty(deleted.FindAll(".map-here"));

        Navigate($"map?plant={Guid.NewGuid()}");
        var unknown = HomePage();
        Assert.Empty(unknown.FindAll("div.map-found"));
    }

    [Fact]
    public async Task The_back_link_goes_to_the_plant_the_map_was_opened_for()
    {
        await AddRoomAsync("Living room");
        var kitchen = await AddRoomAsync("Kitchen");
        var fern = await AddPlantAsync(kitchen, "Fern");

        Navigate($"map?plant={fern.Id}&room={kitchen.Id}");
        var page = HomePage();

        var back = page.Find("a.back-link");
        Assert.Equal($"plants/{fern.Id}", back.GetAttribute("href"));
        Assert.Equal("Fern", back.TextContent);
    }

    [Fact]
    public async Task The_back_link_goes_to_the_cutting_the_map_was_opened_for()
    {
        await AddRoomAsync("Living room");
        var kitchen = await AddRoomAsync("Kitchen");
        var cutting = await AddCuttingAsync(kitchen, "Ivy cutting");

        Navigate($"map?propagation={cutting.Id}");
        var page = HomePage();

        var back = page.Find("a.back-link");
        Assert.Equal($"propagations/{cutting.Id}", back.GetAttribute("href"));
        Assert.Contains("Ivy cutting", back.TextContent);
    }

    [Fact]
    public async Task The_back_link_goes_to_the_map_of_the_room_it_was_opened_from()
    {
        await AddRoomAsync("Living room");
        var kitchen = await AddRoomAsync("Kitchen");

        Navigate($"map?room={kitchen.Id}");
        var page = HomePage();

        var back = page.Find("a.back-link");
        Assert.Equal($"rooms/{kitchen.Id}/map", back.GetAttribute("href"));
        Assert.Equal("Map of Kitchen", back.TextContent);
    }

    [Fact]
    public async Task With_nothing_else_the_back_link_goes_to_rooms_for_an_editor()
    {
        await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");

        var page = HomePage();

        var back = page.Find("a.back-link");
        Assert.Equal("rooms", back.GetAttribute("href"));
        Assert.Equal("Rooms", back.TextContent);
    }

    [Fact]
    public async Task With_nothing_else_the_back_link_goes_to_rooms_for_a_viewer()
    {
        await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");

        var page = HomePage(Viewer);

        var back = page.Find("a.back-link");
        Assert.Equal("rooms", back.GetAttribute("href"));
        Assert.Equal("Rooms", back.TextContent);
    }
}
