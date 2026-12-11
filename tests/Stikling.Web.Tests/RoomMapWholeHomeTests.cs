using Bunit;

namespace Stikling.Web.Tests;

/// <summary>The way out of a room's map to the map of the whole home.</summary>
public class RoomMapWholeHomeTests : RoomMapTestSupport
{
    [Fact]
    public async Task With_two_rooms_Whole_home_leads_to_the_map_with_this_room_marked()
    {
        var living = await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");
        var sill = await AddSpotAsync(living, "Windowsill");
        await AddPlantAsync(sill, "Fern");

        var page = MapPage(living.Id);

        var link = page.Find("a.map-out");
        Assert.Equal("Whole home", link.TextContent.Trim());
        Assert.Equal($"map?room={living.Id}", link.GetAttribute("href"));
    }

    [Fact]
    public async Task With_one_room_there_is_no_way_out_to_the_home()
    {
        var living = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(living, "Windowsill");
        await AddPlantAsync(sill, "Fern");

        var page = MapPage(living.Id);

        Assert.Empty(page.FindAll(".map-out"));
    }

    [Fact]
    public async Task Zoomed_in_on_a_spot_the_way_out_is_to_the_whole_room_instead()
    {
        var living = await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");
        var sill = await AddSpotAsync(living, "Windowsill");
        await AddPlantAsync(sill, "Fern");

        var page = MapPage(living.Id);
        await page.Find(".map-row").ClickAsync();

        var out_ = Assert.Single(page.FindAll(".map-out"));
        Assert.Equal("Whole room", out_.TextContent.Trim());
        Assert.Empty(page.FindAll("a.map-out"));

        await page.Find(".map-out").ClickAsync();

        Assert.Equal($"map?room={living.Id}", page.Find("a.map-out").GetAttribute("href"));
    }

    [Fact]
    public async Task A_room_left_behind_in_a_move_has_no_way_out_to_the_home()
    {
        var old = await AddRoomAsync("Old flat", leftOn: new DateOnly(2026, 3, 1));
        await AddRoomAsync("Kitchen");
        await AddRoomAsync("Living room");
        await AddSpotAsync(old, "Windowsill");

        var page = MapPage(old.Id);

        Assert.Empty(page.FindAll(".map-out"));
    }

    [Fact]
    public async Task Opened_for_a_plant_the_link_keeps_the_plant()
    {
        var living = await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");
        var sill = await AddSpotAsync(living, "Windowsill");
        var fern = await AddPlantAsync(sill, "Fern");

        Navigate($"rooms/{living.Id}/map?plant={fern.Id}");
        var page = MapPage(living.Id);

        // The plant's spot is open, so the page starts zoomed in. Zooming out brings the link back
        await page.Find(".map-out").ClickAsync();

        Assert.Equal($"map?room={living.Id}&plant={fern.Id}", page.Find("a.map-out").GetAttribute("href"));
    }

    [Fact]
    public async Task Opened_for_a_cutting_the_link_keeps_the_cutting()
    {
        var living = await AddRoomAsync("Living room");
        await AddRoomAsync("Kitchen");
        var sill = await AddSpotAsync(living, "Windowsill");
        var cutting = await AddCuttingAsync(sill, "Ivy cutting");

        Navigate($"rooms/{living.Id}/map?propagation={cutting.Id}");
        var page = MapPage(living.Id);

        await page.Find(".map-out").ClickAsync();

        Assert.Equal($"map?room={living.Id}&propagation={cutting.Id}", page.Find("a.map-out").GetAttribute("href"));
    }
}
