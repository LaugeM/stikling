using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.Moving;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Web.Services;
using RoomPage = Stikling.Web.Pages.RoomPage;

namespace Stikling.Web.Tests;

/// <summary>
/// The page of a room or spot: the plants under the spot they stand in, the menu behind the dots, and the
/// question before two places are put together. The repositories and services come from
/// <see cref="PlantPageTestSupport"/>, with the move service the page asks for added here.
/// </summary>
public class RoomPageTests : PlantPageTestSupport
{
    private static readonly MemberAccess Viewer = new(Guid.NewGuid(), CollectionRole.Viewer, ManagesPeople: false, IsOwner: false);

    private IPlaceRepository Places => Services.GetRequiredService<IPlaceRepository>();

    private IPlantRepository Plants => Services.GetRequiredService<IPlantRepository>();

    private IPropagationRepository Propagations => Services.GetRequiredService<IPropagationRepository>();

    private RoomService Rooms => Services.GetRequiredService<RoomService>();

    private IRenderedComponent<RoomPage> Page(Guid id, MemberAccess? access = null) =>
        Render<RoomPage>(parameters =>
        {
            parameters.Add(page => page.Id, id);
            parameters.AddCascadingValue(access ?? Editor);
        });

    private async Task<Place> AddRoomAsync(string name)
    {
        var room = new Place { Name = name };
        await Places.SaveAsync(room);
        return room;
    }

    private async Task<Place> AddSpotAsync(Place room, string name)
    {
        var spot = new Place { Name = name, RoomId = room.Id };
        await Places.SaveAsync(spot);
        return spot;
    }

    private async Task<Plant> AddPlantInAsync(Place place, string nickname)
    {
        var plant = new Plant { Nickname = nickname, PlaceId = place.Id };
        await Plants.SaveAsync(plant);
        return plant;
    }

    private async Task<Propagation> AddCuttingInAsync(Place place, string name)
    {
        var cutting = new Propagation
        {
            Nickname = name,
            Type = PropagationType.Cutting,
            Stage = PropagationStage.Rooting,
            PlaceId = place.Id,
            StartedOn = Today.AddDays(-10)
        };
        await Propagations.SaveAsync(cutting);
        return cutting;
    }

    /// <summary>One group of the page: its heading, when it has one, and what stands under it.</summary>
    private static (string? Heading, string Text) Group(AngleSharp.Dom.IElement section) =>
        (section.QuerySelector("h2")?.TextContent.Trim(), section.TextContent);

    [Theory]
    [InlineData(false, "plants?room=")] // opened straight from an address, so the list has nothing to go back to
    [InlineData(true, "plants")] // the list has its own filters, which a room in the address would replace
    public async Task Back_to_plants_goes_to_the_list_as_it_was_left(bool listWasOpen, string expected)
    {
        var room = await AddRoomAsync("Kitchen");
        var navigation = Services.GetRequiredService<NavigationManager>();
        navigation.NavigateTo("plants");
        if (listWasOpen)
            Services.GetRequiredService<ListFilterMemory>().Keep("plants", "hoya");
        navigation.NavigateTo($"rooms/{room.Id}?from=plants");

        var page = Page(room.Id);

        var link = page.WaitForElement("a.back-link").GetAttribute("href");
        Assert.Equal(listWasOpen ? expected : expected + room.Id, link);
    }

    [Fact]
    public async Task The_room_page_groups_its_plants_under_the_spot_they_stand_in()
    {
        var living = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(living, "Windowsill");
        var shelf = await AddSpotAsync(living, "Shelf");
        await AddPlantInAsync(living, "Palm");
        await AddPlantInAsync(sill, "Fern");
        await AddCuttingInAsync(sill, "Ivy cutting");

        var page = Page(living.Id);

        // A room shows what stands in the room itself, and every spot has a heading of its own, in the order
        // the spots are kept in
        var groups = page.FindAll("section.room-group").Select(Group).ToList();
        Assert.Equal(["In the room", "Shelf", "Windowsill"], groups.Select(group => group.Heading));
        Assert.Contains("Palm", groups[0].Text);
        Assert.DoesNotContain("Fern", groups[0].Text);
        Assert.Contains("Fern", groups[2].Text);
        Assert.Contains("Ivy cutting", groups[2].Text);
        // A spot with nothing in it still says where it is
        Assert.Contains("Nothing here yet", groups[1].Text);

        // The heading of a spot opens the spot's own page
        var heading = page.FindAll("section.room-group")[2].QuerySelector("h2 a")!;
        Assert.Equal($"rooms/{sill.Id}", heading.GetAttribute("href"));
        Assert.Equal("Windowsill", heading.TextContent);
        Assert.NotEmpty(page.FindAll($"a[href='rooms/{shelf.Id}']"));
    }

    [Fact]
    public async Task The_page_of_a_spot_is_one_list_without_headings()
    {
        var living = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(living, "Windowsill");
        await AddPlantInAsync(sill, "Fern");

        var page = Page(sill.Id);

        var group = Assert.Single(page.FindAll("section.room-group").Select(Group));
        Assert.Null(group.Heading);
        Assert.Contains("Fern", group.Text);
        // The room it is in comes first, above the plants that stand there
        Assert.Equal("Living room", page.Find(".room-meta a").TextContent);
    }

    [Fact]
    public async Task The_menu_of_a_viewer_offers_what_they_can_open_and_no_rename()
    {
        var living = await AddRoomAsync("Living room");
        await AddSpotAsync(living, "Windowsill");
        await AddPlantInAsync(living, "Palm");

        var page = Page(living.Id, Viewer);

        page.Find("button.room-head-more").Click();

        var rows = page.FindAll(".sheet-action b").Select(row => row.TextContent).ToList();
        Assert.Equal(["What has lived here", "Show in Plants", "Print a catalogue of this room"], rows);
        Assert.DoesNotContain("Rename", rows);
        Assert.DoesNotContain("Remove the room", rows);
    }

    [Fact]
    public async Task Renaming_to_a_name_in_use_asks_first_and_only_merges_on_its_own_button()
    {
        var stue = await AddRoomAsync("Stue");
        var living = await AddRoomAsync("Living room");
        var palm = await AddPlantInAsync(stue, "Palm");

        var page = Page(stue.Id);

        page.Find("button.room-head-more").Click();
        page.FindAll(".sheet-action").Single(row => row.TextContent.Contains("Rename")).Click();
        page.Find(".sheet input").Input("Living room");
        page.Find(".sheet .btn-primary").Click();

        // The question stands in place of the box, and nothing has moved yet
        var ask = page.Find(".room-merge-ask").TextContent;
        Assert.Contains("There is already a place called Living room.", ask);
        Assert.Contains("Everything in Stue will then stand in Living room.", ask);
        Assert.Equal(2, (await Rooms.GetAllAsync()).Count);
        Assert.Equal(stue.Id, palm.PlaceId);

        // The question's buttons can be used: the check before it must not leave the page busy
        var merge = page.FindAll(".sheet .btn-primary").Single(button => button.TextContent.Trim() == "Merge");
        Assert.False(merge.HasAttribute("disabled"));
        merge.Click();

        var places = await Rooms.GetPlacesAsync();
        // The name Stue now leads to the room it was put together with, and only one room is left
        Assert.Equal(living.Id, places.Find(stue.Id)?.Id);
        Assert.Equal([living.Id], (await Rooms.GetAllAsync()).Select(room => room.Id));
        Assert.Equal(living.Id, places.Find(palm.PlaceId)?.Id);
        Assert.EndsWith($"rooms/{living.Id}", Services.GetRequiredService<NavigationManager>().Uri);
    }

    [Fact]
    public async Task Renaming_to_a_free_name_needs_no_question()
    {
        var stue = await AddRoomAsync("Stue");
        await AddPlantInAsync(stue, "Palm");

        var page = Page(stue.Id);

        page.Find("button.room-head-more").Click();
        page.FindAll(".sheet-action").Single(row => row.TextContent.Contains("Rename")).Click();
        page.Find(".sheet input").Input("Bedroom");
        page.Find(".sheet .btn-primary").Click();

        Assert.Empty(page.FindAll(".room-merge-ask"));
        Assert.Equal("Bedroom", (await Rooms.GetPlacesAsync()).NameOf(stue.Id));
    }
}
