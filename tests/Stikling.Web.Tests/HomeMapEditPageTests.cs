using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;

namespace Stikling.Web.Tests;

public class HomeMapEditPageTests : RoomMapTestSupport
{
    // Three small rooms nobody arranged: the first two share the back row and the third has the row in front
    private async Task<(Place Living, Place Kitchen, Place Bedroom)> ThreeRoomsAsync()
    {
        var living = await AddSizedRoomAsync("Living room");
        var kitchen = await AddSizedRoomAsync("Kitchen");
        var bedroom = await AddSizedRoomAsync("Bedroom");
        return (living, kitchen, bedroom);
    }

    [Fact]
    public async Task The_first_room_is_picked_and_its_place_is_said()
    {
        await ThreeRoomsAsync();

        var page = ArrangeHomePage();

        var chips = page.FindAll(".arrange-chips .chip");
        Assert.Equal(["Living room", "Kitchen", "Bedroom"], chips.Select(chip => chip.TextContent));
        Assert.Equal(["true", "false", "false"], chips.Select(chip => chip.GetAttribute("aria-pressed")));
        Assert.Contains("picked", chips[0].ClassList);
        Assert.Equal("Living room", page.Find("h2#home-room-name").TextContent);
        Assert.Equal("Row 1 of 2 from the back, number 1 of 2 from the left.", page.Find("p.arrange-where").TextContent);
    }

    [Fact]
    public async Task Changing_a_size_with_rooms_moved_asks_first_and_Cancel_stays()
    {
        var (living, _, _) = await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        // Nothing moved yet: a plain link
        Assert.Equal($"rooms/{living.Id}/map/edit", page.Find("a.arrange-size").GetAttribute("href"));

        await page.Find("#home-move-Right").ClickAsync();
        await page.Find("button.arrange-size").ClickAsync();

        var ask = page.Find(".arrange-ask");
        Assert.Equal("The rooms you moved here aren't saved yet.", ask.QuerySelector("p")!.TextContent);
        Assert.Equal($"rooms/{living.Id}/map/edit", ask.QuerySelector("a")!.GetAttribute("href"));

        await ask.QuerySelectorAll("button").Single(b => b.TextContent.Trim() == "Cancel").ClickAsync();

        Assert.Empty(page.FindAll(".arrange-ask"));
        Assert.Equal("Row 1 of 2 from the back, number 2 of 2 from the left.", page.Find("p.arrange-where").TextContent);
    }

    [Fact]
    public async Task Picking_another_chip_shows_that_room()
    {
        await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        await page.FindAll(".arrange-chips .chip")[2].ClickAsync();

        Assert.Equal("Bedroom", page.Find("h2#home-room-name").TextContent);
        Assert.Equal("Row 2 of 2 from the back, number 1 of 1 from the left.", page.Find("p.arrange-where").TextContent);
        Assert.Equal("true", page.FindAll(".arrange-chips .chip")[2].GetAttribute("aria-pressed"));
    }

    [Fact]
    public async Task Left_is_off_for_the_first_in_a_row_and_Right_moves_it_along()
    {
        await ThreeRoomsAsync();

        var page = ArrangeHomePage();

        Assert.True(page.Find("#home-move-Left").HasAttribute("disabled"));
        Assert.False(page.Find("#home-move-Right").HasAttribute("disabled"));

        await page.Find("#home-move-Right").ClickAsync();

        Assert.Equal("Row 1 of 2 from the back, number 2 of 2 from the left.", page.Find("p.arrange-where").TextContent);
        Assert.Equal("Living room: row 1 of 2 from the back, number 2 of 2 from the left.", page.Find("p[role=status]").TextContent);
        Assert.False(page.Find("#home-move-Left").HasAttribute("disabled"));
        Assert.True(page.Find("#home-move-Right").HasAttribute("disabled"));
    }

    [Fact]
    public async Task Farther_gives_the_room_a_row_of_its_own_behind_and_Closer_one_in_front()
    {
        await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        await page.Find("#home-move-Closer").ClickAsync();

        // The living room has a row of its own in front of the one it was in, so the kitchen is alone behind it
        Assert.Equal("Row 2 of 3 from the back, number 1 of 1 from the left.", page.Find("p.arrange-where").TextContent);
        Assert.Equal("Living room: row 2 of 3 from the back, number 1 of 1 from the left.", page.Find("p[role=status]").TextContent);

        await page.Find("#home-move-Back").ClickAsync();

        // Back in the row it came from, now at the end, since it can't have its own row where it is alone
        Assert.Equal("Row 1 of 2 from the back, number 2 of 2 from the left.", page.Find("p.arrange-where").TextContent);
    }

    [Fact]
    public async Task Farther_from_the_back_row_makes_a_new_row_at_the_back()
    {
        await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        await page.Find("#home-move-Back").ClickAsync();

        Assert.Equal("Living room: row 1 of 3 from the back, number 1 of 1 from the left.", page.Find("p[role=status]").TextContent);
        Assert.True(page.Find("#home-move-Back").HasAttribute("disabled"));
    }

    [Fact]
    public async Task A_room_alone_in_the_front_row_cannot_go_closer()
    {
        await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        await page.FindAll(".arrange-chips .chip")[2].ClickAsync();

        Assert.True(page.Find("#home-move-Closer").HasAttribute("disabled"));
        Assert.False(page.Find("#home-move-Back").HasAttribute("disabled"));
        Assert.True(page.Find("#home-move-Left").HasAttribute("disabled"));
        Assert.True(page.Find("#home-move-Right").HasAttribute("disabled"));
        Assert.False(page.Find("#home-move-Turn").HasAttribute("disabled"));
    }

    [Fact]
    public async Task Turn_says_where_the_back_wall_is_after_each_press()
    {
        await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        var said = new List<string>();
        for (var press = 0; press < 4; press++)
        {
            await page.Find("#home-move-Turn").ClickAsync();
            said.Add(page.Find("p[role=status]").TextContent);
        }

        Assert.Equal(
            [
                "Living room is turned. Its back wall is now on the right.",
                "Living room is turned. Its back wall is now at the front.",
                "Living room is turned. Its back wall is now on the left.",
                "Living room is turned. Its back wall is now at the back."
            ],
            said);
        Assert.False(page.Find("#home-move-Turn").HasAttribute("disabled"));
    }

    [Fact]
    public async Task A_press_that_leaves_its_button_off_moves_the_focus_to_the_heading()
    {
        await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        // Right ends at the end of the row, so the button that was pressed can't hold the focus
        await page.Find("#home-move-Right").ClickAsync();

        Assert.True(page.Find("#home-move-Right").HasAttribute("disabled"));
        JSInterop.VerifyFocusAsyncInvoke();
    }

    [Fact]
    public async Task A_press_that_leaves_its_button_on_does_not_move_the_focus()
    {
        await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        await page.Find("#home-move-Turn").ClickAsync();

        Assert.DoesNotContain(JSInterop.Invocations, invocation => invocation.Identifier == "Blazor._internal.domWrapper.focus");
    }

    [Fact]
    public async Task Save_stores_where_every_room_is_the_first_time()
    {
        var (living, kitchen, bedroom) = await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        await page.Find(".form-bar .btn-primary").ClickAsync();

        Assert.Equal((0, 0), (PlaceStore.Places[living.Id].Map!.HomeRow, PlaceStore.Places[living.Id].Map!.HomeColumn));
        Assert.Equal((0, 1), (PlaceStore.Places[kitchen.Id].Map!.HomeRow, PlaceStore.Places[kitchen.Id].Map!.HomeColumn));
        Assert.Equal((1, 0), (PlaceStore.Places[bedroom.Id].Map!.HomeRow, PlaceStore.Places[bedroom.Id].Map!.HomeColumn));
        // The size the room already had is kept
        Assert.Equal(2, PlaceStore.Places[living.Id].Map!.Width);
        Assert.EndsWith("map", Services.GetRequiredService<NavigationManager>().Uri);
    }

    [Fact]
    public async Task Save_stores_what_was_moved()
    {
        var (living, kitchen, _) = await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        await page.Find("#home-move-Right").ClickAsync();
        await page.Find("#home-move-Turn").ClickAsync();
        await page.Find(".form-bar .btn-primary").ClickAsync();

        var stored = PlaceStore.Places[living.Id].Map!;
        Assert.Equal((0, 1, 1), (stored.HomeRow, stored.HomeColumn, stored.HomeTurn));
        Assert.Equal(0, PlaceStore.Places[kitchen.Id].Map!.HomeColumn);
    }

    [Fact]
    public async Task Cancel_leads_to_the_map_and_nothing_is_saved()
    {
        var (living, _, _) = await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        await page.Find("#home-move-Right").ClickAsync();

        var cancel = page.Find(".form-bar a");
        Assert.Equal("map", cancel.GetAttribute("href"));
        Assert.Equal("Cancel", cancel.TextContent);
        Assert.Null(PlaceStore.Places[living.Id].Map!.HomeRow);
    }

    [Fact]
    public async Task Change_the_size_is_a_link_to_the_rooms_arranging_page_until_something_is_changed()
    {
        var (living, _, _) = await ThreeRoomsAsync();

        var page = ArrangeHomePage();

        var link = page.Find("a.arrange-size");
        Assert.Equal("Change the size of Living room", link.TextContent);
        Assert.Equal($"rooms/{living.Id}/map/edit", link.GetAttribute("href"));
        Assert.Empty(page.FindAll("button.arrange-size"));
    }

    [Fact]
    public async Task After_a_change_changing_the_size_asks_to_save_first()
    {
        var (living, _, _) = await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        await page.Find("#home-move-Right").ClickAsync();

        Assert.Empty(page.FindAll("a.arrange-size"));
        Assert.Empty(page.FindAll(".arrange-ask"));
        await page.Find("button.arrange-size").ClickAsync();

        Assert.Equal("The rooms you moved here aren't saved yet.", page.Find("#home-unsaved").TextContent);
        var actions = page.Find(".arrange-ask-actions");
        Assert.Equal("Save and go on", actions.QuerySelector("button")!.TextContent);
        var without = actions.QuerySelector("a")!;
        Assert.Equal("Go on without saving", without.TextContent);
        Assert.Equal($"rooms/{living.Id}/map/edit", without.GetAttribute("href"));
    }

    [Fact]
    public async Task Save_and_go_on_saves_and_goes_to_the_rooms_arranging_page()
    {
        var (living, _, _) = await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        await page.Find("#home-move-Right").ClickAsync();
        await page.Find("button.arrange-size").ClickAsync();
        await page.Find(".arrange-ask-actions button").ClickAsync();

        Assert.Equal((0, 1), (PlaceStore.Places[living.Id].Map!.HomeRow, PlaceStore.Places[living.Id].Map!.HomeColumn));
        Assert.EndsWith($"rooms/{living.Id}/map/edit", Services.GetRequiredService<NavigationManager>().Uri);
    }

    [Fact]
    public async Task Moving_again_closes_the_question()
    {
        await ThreeRoomsAsync();

        var page = ArrangeHomePage();
        await page.Find("#home-move-Right").ClickAsync();
        await page.Find("button.arrange-size").ClickAsync();
        Assert.Single(page.FindAll(".arrange-ask"));

        await page.Find("#home-move-Turn").ClickAsync();

        Assert.Empty(page.FindAll(".arrange-ask"));
        Assert.Single(page.FindAll("button.arrange-size"));
    }

    [Fact]
    public void With_no_rooms_there_is_nothing_to_arrange()
    {
        var page = ArrangeHomePage();

        Assert.Contains("There are no rooms yet.", page.Find(".empty-state").TextContent);
        Assert.Empty(page.FindAll(".form-bar"));
    }
}
