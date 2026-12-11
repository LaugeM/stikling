using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.People;

namespace Stikling.Web.Tests;

public class RoomsPageTests : RoomMapTestSupport
{
    private static readonly MemberAccess Viewer = new(Guid.NewGuid(), CollectionRole.Viewer, ManagesPeople: false, IsOwner: false);

    [Fact]
    public async Task Every_room_has_a_row_that_opens_the_page_of_the_room()
    {
        var living = await AddRoomAsync("Living room");
        var kitchen = await AddRoomAsync("Kitchen");
        var sill = await AddSpotAsync(kitchen, "Windowsill");
        await AddPlantAsync(sill, "Fern");
        await AddPlantAsync(kitchen, "Palm");
        await AddCuttingAsync(kitchen, "Ivy cutting");

        var page = RoomsPage();

        Assert.Equal("Rooms", page.Find("h1").TextContent);
        var rows = page.FindAll("ul.map-list a.map-row");
        Assert.Equal(["Living room", "Kitchen"], rows.Select(row => row.QuerySelector(".item-name")!.TextContent));
        Assert.Equal([$"rooms/{living.Id}", $"rooms/{kitchen.Id}"], rows.Select(row => row.GetAttribute("href")));
        Assert.Equal("2 plants, 1 propagation", rows[1].QuerySelector(".map-row-count")!.TextContent.Trim());
        Assert.Equal("empty", rows[0].QuerySelector(".map-row-count")!.TextContent.Trim());

        // Rooms is a row of the menu itself, so there is nothing above it to go back to
        Assert.Empty(page.FindAll("a.back-link"));
    }

    [Fact]
    public async Task An_editor_gets_the_ways_to_add_to_and_arrange_the_rooms()
    {
        await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");

        var page = RoomsPage();

        Assert.Equal("Rooms and tags", page.Find("a[href='rooms-and-tags?from=rooms']").TextContent);
        Assert.Equal("map/edit", page.Find("a[href='map/edit']").GetAttribute("href"));
        Assert.NotEmpty(page.FindAll("a[href='moving-house?from=rooms']"));
    }

    [Fact]
    public async Task A_viewer_gets_no_link_that_changes_the_rooms()
    {
        await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");

        var page = RoomsPage(Viewer);

        Assert.Empty(page.FindAll("a[href^='rooms-and-tags']"));
        Assert.Empty(page.FindAll("a[href='map/edit']"));
        Assert.Empty(page.FindAll("a[href^='moving-house']"));
        Assert.Equal(2, page.FindAll("a.map-row").Count);
    }

    [Fact]
    public void No_rooms_says_so_and_offers_to_add_some_to_an_editor()
    {
        var page = RoomsPage();

        Assert.Contains("No rooms yet.", page.Find(".empty-state").TextContent);
        Assert.Equal("rooms-and-tags", page.Find(".empty-state a").GetAttribute("href"));
        Assert.Equal("Add rooms", page.Find(".empty-state a").TextContent);
        Assert.Empty(page.FindAll("ul.map-list"));
    }

    [Fact]
    public void No_rooms_offers_nothing_to_a_viewer()
    {
        var page = RoomsPage(Viewer);

        Assert.Contains("No rooms yet.", page.Find(".empty-state").TextContent);
        Assert.Empty(page.FindAll(".empty-state a"));
    }

    [Fact]
    public async Task With_one_room_it_goes_straight_to_the_page_of_that_room()
    {
        var kitchen = await AddRoomAsync("Kitchen");

        var page = RoomsPage();

        var navigation = Services.GetRequiredService<NavigationManager>();
        Assert.EndsWith($"rooms/{kitchen.Id}", navigation.Uri);
        Assert.Empty(page.FindAll("ul.map-list"));
    }
}
