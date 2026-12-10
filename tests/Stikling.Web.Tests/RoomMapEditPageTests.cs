using AngleSharp.Dom;
using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Stikling.Core.Text;
using Stikling.Web.Components;
using Stikling.Web.Services;
using CoreMap = Stikling.Core.Rooms.RoomMap;
using RoomMapEditPage = Stikling.Web.Pages.RoomMapEdit;

namespace Stikling.Web.Tests;

public class RoomMapEditPageTests : RoomMapTestSupport
{
    [Fact]
    public async Task The_room_shows_its_size_and_measures_and_Large_is_saved()
    {
        var room = await AddRoomAsync("Living room");

        var page = ArrangePage(room.Id);

        Assert.Equal(["Small", "Medium", "Large"], page.FindAll(".detail-card label.btn").Select(label => label.TextContent));
        Assert.Equal("4.2 m by 3.4 m, 2.4 m to the ceiling", page.Find(".form-section-summary").TextContent);

        page.Find("#room-size-Large").Change(true);
        await Save(page);

        var measures = CoreMap.RoomMeasures(MapSize.Large);
        var stored = PlaceStore.Places[room.Id].Map!;
        Assert.Equal(measures.Width, stored.Width!.Value, 3);
        Assert.Equal(measures.Depth, stored.Depth!.Value, 3);
    }

    [Fact]
    public async Task The_measures_are_in_metres_and_the_labels_say_feet_when_lengths_are_in_inches()
    {
        var room = await AddRoomAsync("Living room");

        // The unit changes what is shown and typed app-wide, so it is put back afterwards
        Lengths.Unit = LengthUnit.Inches;
        try
        {
            var page = ArrangePage(room.Id);

            Assert.Equal("Width (ft)", page.Find("label[for='room-width']").TextContent);
            Assert.Contains("13.78 ft by 11.15 ft", page.Find(".form-section-summary").TextContent);

            page.Find("#room-width").Change("12");
            await Save(page);

            // 12 says feet, and a foot is 0.3048 m. The room is kept to the millimetre, so 3.6576 is stored as 3.658.
            Assert.Equal(3.6576, PlaceStore.Places[room.Id].Map!.Width!.Value, 3);
        }
        finally
        {
            Lengths.Unit = LengthUnit.Centimetres;
        }
    }

    [Fact]
    public async Task Picking_a_spot_shows_what_it_is_where_it_is_and_how_big()
    {
        var room = await AddRoomAsync("Living room");
        await AddSpotAsync(room, "Shelf", new PlaceMap { Kind = SpotKind.Windowsill, Wall = MapWall.Back, X = 0.5 });

        var page = ArrangePage(room.Id);
        await Chip(page, "Shelf").ClickAsync();

        Assert.Equal("Windowsill", page.Find("#spot-kind").GetAttribute("value"));
        Assert.Equal("true", Chip(page, "Back wall").GetAttribute("aria-pressed"));
        Assert.True(page.Find("#spot-size-Small").HasAttribute("checked"));

        page.Find("#spot-kind").Change("StandingShelf");
        Assert.Single(page.FindAll("#spot-levels"));
        Assert.Empty(page.FindAll("#spot-high"));

        page.Find("#spot-kind").Change("WallShelf");
        Assert.Single(page.FindAll("#spot-high"));
        Assert.Empty(page.FindAll("#spot-levels"));

        page.Find("#spot-kind").Change("Floor");
        Assert.Empty(page.FindAll("#spot-high"));
        Assert.Empty(page.FindAll("#spot-levels"));
    }

    [Fact]
    public async Task Choosing_the_left_wall_is_drawn_as_the_left_wall_and_saved()
    {
        var room = await AddRoomAsync("Living room");
        var shelf = await AddSpotAsync(room, "Shelf", new PlaceMap { Kind = SpotKind.Table, Wall = MapWall.Back, X = 0.5 });

        var page = ArrangePage(room.Id);
        await Chip(page, "Shelf").ClickAsync();
        await Chip(page, "Left wall").ClickAsync();

        Assert.Equal(MapWall.Left, page.FindComponent<RoomDrawing>().Instance.Wall);
        var shown = Drawing.Invocations.Last(invocation => invocation.Identifier == "show");
        Assert.Equal("left", ((RoomMapView.State)shown.Arguments[^1]!).Wall);

        await Save(page);

        Assert.Equal(MapWall.Left, PlaceStore.Places[shelf.Id].Map!.Wall);
    }

    [Fact]
    public async Task In_the_middle_of_the_room_the_spot_is_nudged_instead_of_moved_along_a_wall()
    {
        var room = await AddRoomAsync("Living room");
        await AddSpotAsync(room, "Shelf", new PlaceMap { Kind = SpotKind.Table, Wall = MapWall.Back, X = 0.5 });

        var page = ArrangePage(room.Id);
        await Chip(page, "Shelf").ClickAsync();
        await Chip(page, "Middle of the room").ClickAsync();

        Assert.Equal(4, page.FindAll(".arrange-nudges button").Count);
        Assert.Empty(page.FindAll("#spot-along"));
        Assert.Null(page.FindComponent<RoomDrawing>().Instance.Wall);
    }

    [Fact]
    public async Task Save_stores_where_every_spot_is_and_goes_back_to_the_map()
    {
        var room = await AddRoomAsync("Living room");
        var shelf = await AddSpotAsync(room, "Shelf", new PlaceMap { Kind = SpotKind.Table, Wall = MapWall.Back, X = 0.25 });
        var sill = await AddSpotAsync(room, "Windowsill");

        var page = ArrangePage(room.Id);
        await Save(page);

        foreach (var id in new[] { shelf.Id, sill.Id })
        {
            var stored = PlaceStore.Places[id].Map;
            Assert.NotNull(stored);
            Assert.NotNull(stored.X);
            Assert.NotNull(stored.Y);
        }

        var navigation = Services.GetRequiredService<NavigationManager>();
        Assert.EndsWith($"rooms/{room.Id}/map", navigation.Uri);
    }

    [Fact]
    public async Task Cancel_leads_to_the_map_and_nothing_is_stored_before_saving()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");

        var page = ArrangePage(room.Id);

        var cancel = page.Find(".form-actions a");
        Assert.Equal($"rooms/{room.Id}/map", cancel.GetAttribute("href"));
        Assert.Equal("Cancel", cancel.TextContent);

        Assert.Null(PlaceStore.Places[room.Id].Map);
        Assert.Null(PlaceStore.Places[sill.Id].Map);
    }

    [Fact]
    public async Task More_and_fewer_change_how_many_levels_the_shelf_has()
    {
        var room = await AddRoomAsync("Living room");
        await AddSpotAsync(room, "Shelf", new PlaceMap { Kind = SpotKind.StandingShelf, Wall = MapWall.Back, X = 0.5, Levels = 4 });

        var page = ArrangePage(room.Id);
        await Chip(page, "Shelf").ClickAsync();
        Assert.Equal("4", page.Find(".arrange-count").TextContent);

        await Levels(page, more: true);
        Assert.Equal("5", page.Find(".arrange-count").TextContent);

        for (var level = 0; level < 4; level++)
            await Levels(page, more: false);

        Assert.Equal("1", page.Find(".arrange-count").TextContent);
        Assert.True(page.FindAll(".arrange-levels button")[0].HasAttribute("disabled"));
    }

    [Fact]
    public async Task A_room_left_behind_in_a_move_cannot_be_arranged()
    {
        var room = await AddRoomAsync("Living room", leftOn: new DateOnly(2026, 3, 1));

        var page = ArrangePage(room.Id);

        Assert.Contains("A room from before a move can't be arranged.", page.Find(".empty-state").TextContent);
        Assert.Empty(page.FindAll(".form-actions"));
    }

    [Fact]
    public async Task A_room_with_no_spots_says_to_add_some_on_its_page()
    {
        var room = await AddRoomAsync("Living room");

        var page = ArrangePage(room.Id);

        var hint = page.Find(".settings-hint");
        Assert.Contains("Add spots to the room", hint.TextContent);
        Assert.Equal($"rooms/{room.Id}", hint.QuerySelector("a")!.GetAttribute("href"));
    }

    [Fact]
    public async Task Opened_with_a_spot_in_the_query_that_spot_is_the_one_picked()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        var shelf = await AddSpotAsync(room, "Shelf");

        Navigate($"rooms/{room.Id}/map/edit?spot={sill.Id}");
        var page = ArrangePage(room.Id);

        Assert.Equal("true", Chip(page, "Windowsill").GetAttribute("aria-pressed"));
        Assert.Equal("false", Chip(page, "Shelf").GetAttribute("aria-pressed"));
        Assert.Equal("false", Chip(page, "The room").GetAttribute("aria-pressed"));
    }

    /// <summary>The chip with this label, of the room or a spot, or of the wall a spot is on.</summary>
    private static IElement Chip(IRenderedComponent<RoomMapEditPage> page, string label) =>
        page.FindAll("button.chip").Single(chip => chip.TextContent.Trim() == label);

    /// <summary>The button that gives the shelf one level more or one fewer.</summary>
    private static Task Levels(IRenderedComponent<RoomMapEditPage> page, bool more) =>
        page.FindAll(".arrange-levels button")[more ? 1 : 0].ClickAsync();

    private static Task Save(IRenderedComponent<RoomMapEditPage> page) =>
        page.Find(".form-actions button.btn-primary").ClickAsync();
}
