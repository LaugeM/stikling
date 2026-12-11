using System.Text.RegularExpressions;

using Bunit;

using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;

using Stikling.Core.Models;
using Stikling.Core.People;

namespace Stikling.Web.Tests;

public class RoomMapActionsTests : RoomMapTestSupport
{
    [Fact]
    public async Task An_active_cutting_on_a_spot_is_in_its_list_row_and_its_card_links_to_its_page()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        var cutting = await AddCuttingAsync(sill, "Fern cutting");

        var page = MapPage(room.Id);

        var row = page.Find(".map-row");
        Assert.Equal("Windowsill", row.QuerySelector(".item-name")!.TextContent);
        Assert.Equal("1 propagation", row.QuerySelector(".map-row-count")!.TextContent);

        await row.ClickAsync();

        var item = page.Find(".map-plant");
        Assert.Equal("Fern cutting", item.QuerySelector(".map-plant-name")!.TextContent);
        Assert.Equal("Rooting", item.QuerySelector(".map-row-count")!.TextContent);

        await item.ClickAsync();

        var card = page.Find(".map-card");
        Assert.Equal("Fern cutting", card.QuerySelector("#map-card-name")!.TextContent.Trim());
        Assert.Contains(card.QuerySelectorAll(".map-card-text p"), p => p.TextContent == "Rooting");
        Assert.Contains(card.QuerySelectorAll(".map-card-text p"), p => p.TextContent == "Windowsill");
        var link = card.QuerySelector(".map-card-actions a")!;
        Assert.Equal($"propagations/{cutting.Id}", link.GetAttribute("href"));
        Assert.Equal("Open cutting", link.TextContent.Trim());
    }

    [Fact]
    public async Task Without_edit_access_the_card_has_no_Move_button()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        var fern = await AddPlantAsync(sill, "Fern");
        await AddPlantAsync(sill, "Palm");
        var viewer = new MemberAccess(Guid.NewGuid(), CollectionRole.Viewer, ManagesPeople: false, IsOwner: false);

        var page = MapPage(room.Id, viewer);
        await page.Find(".map-row").ClickAsync();
        await page.Find(".map-plant").ClickAsync();

        var actions = page.Find(".map-card-actions");
        Assert.Equal($"plants/{fern.Id}", actions.QuerySelector("a")!.GetAttribute("href"));
        // The All on spot button is still there, so it isn't every button that is missing
        Assert.Contains(actions.QuerySelectorAll("button"), button => button.TextContent.Trim() == "All on Windowsill");
        Assert.DoesNotContain(actions.QuerySelectorAll("button"), button => button.TextContent.Trim() == "Move");
    }

    [Fact]
    public async Task In_a_room_left_behind_there_is_no_Move_button()
    {
        var room = await AddRoomAsync("Old room", leftOn: new DateOnly(2026, 3, 1));
        var sill = await AddSpotAsync(room, "Windowsill");
        await AddPlantAsync(sill, "Fern");

        var page = MapPage(room.Id);
        await page.Find(".map-row").ClickAsync();
        await page.Find(".map-plant").ClickAsync();

        Assert.DoesNotContain(page.FindAll(".map-card-actions button"), button => button.TextContent.Trim() == "Move");
    }

    [Fact]
    public async Task Pressing_Move_shows_the_panel_and_Cancel_closes_it()
    {
        var room = await AddRoomAsync("Living room");
        var shelf = await AddSpotAsync(room, "Shelf");
        await AddSpotAsync(room, "Windowsill");
        await AddPlantAsync(shelf, "Fern");

        var page = MapPage(room.Id);
        await page.FindAll(".map-row")[0].ClickAsync();
        await page.Find(".map-plant").ClickAsync();
        await page.FindAll(".map-card-actions button").Single(b => b.TextContent.Trim() == "Move").ClickAsync();

        // The panel takes the card's place while moving
        Assert.Empty(page.FindAll(".map-card"));
        Assert.Equal("Where does Fern go?", page.Find("#map-move-title").TextContent);

        // The spot it stands on now is a span, not a button
        var here = page.Find(".map-move-here");
        Assert.Equal("SPAN", here.TagName);
        Assert.Empty(page.FindAll("button.map-move-here"));
        Assert.Equal("Shelf", here.QuerySelector(".map-move-name")!.TextContent);
        Assert.Equal("Here now", here.QuerySelector(".map-move-now")!.TextContent);

        Assert.Equal(
            ["Windowsill", "In the room, on no spot", "Another room"],
            page.FindAll(".map-move-to").Select(button => button.TextContent.Trim()));

        await page.Find(".map-move-cancel").ClickAsync();

        Assert.Empty(page.FindAll(".map-move"));
        Assert.Contains("Fern", page.Find(".map-card").TextContent);
    }

    [Fact]
    public async Task Moving_to_another_spot_through_the_panel_saves_it_and_Undo_puts_it_back()
    {
        var room = await AddRoomAsync("Living room");
        var shelf = await AddSpotAsync(room, "Shelf");
        var sill = await AddSpotAsync(room, "Windowsill");
        var fern = await AddPlantAsync(shelf, "Fern");

        var page = MapPage(room.Id);
        await page.FindAll(".map-row")[0].ClickAsync();
        await page.Find(".map-plant").ClickAsync();
        await page.FindAll(".map-card-actions button").Single(b => b.TextContent.Trim() == "Move").ClickAsync();
        await page.FindAll(".map-move-to").Single(b => b.TextContent.Trim() == "Windowsill").ClickAsync();

        Assert.Equal(sill.Id, PlantStore.Plants[fern.Id].PlaceId);
        var moved = page.Find(".map-moved");
        Assert.Contains("Moved Fern to Living room / Windowsill.", moved.TextContent);
        Assert.Contains(moved.QuerySelectorAll(".map-moved-actions button"), b => b.TextContent.Trim() == "Undo");
        var entry = Assert.Single(TimelineStore.Entries,
            e => !e.IsDeleted && e.SubjectId == fern.Id && e.Kind == TimelineKind.Change);
        Assert.Equal(SubjectType.Plant, entry.SubjectType);

        await moved.QuerySelectorAll(".map-moved-actions button").Single(b => b.TextContent.Trim() == "Undo").ClickAsync();

        Assert.Equal(shelf.Id, PlantStore.Plants[fern.Id].PlaceId);
        Assert.Contains("Fern is back where it was.", page.Find(".map-moved").TextContent);
        Assert.DoesNotContain(TimelineStore.Entries, e => !e.IsDeleted && e.SubjectId == fern.Id);
    }

    [Fact]
    public async Task A_plant_moved_in_from_outside_is_asked_the_came_in_question_and_the_answer_is_saved()
    {
        var balcony = await AddOutdoorRoomAsync("Balcony");
        var rail = await AddSpotAsync(balcony, "Rail");
        var fern = await AddPlantAsync(rail, "Fern");
        var living = await AddRoomAsync("Living room");
        await AddSpotAsync(living, "Shelf");

        var page = MapPage(balcony.Id);
        await page.Find(".map-row").ClickAsync();
        await page.Find(".map-plant").ClickAsync();
        await page.FindAll(".map-card-actions button").Single(b => b.TextContent.Trim() == "Move").ClickAsync();
        await page.FindAll(".map-move-to").Single(b => b.TextContent.Trim() == "Another room").ClickAsync();
        await page.FindAll(".room-chip").Single(chip => chip.TextContent.Trim() == "Living room").ClickAsync();
        await page.Find(".sheet-actions .btn-primary").ClickAsync();

        Assert.Contains("Moved Fern to Living room.", page.Find(".map-moved").TextContent);
        var cameIn = page.Find(".map-came-in");
        Assert.Contains("Fern came in from outside.", cameIn.TextContent);

        await cameIn.QuerySelectorAll("button").Single(b => b.TextContent.Trim() == "Checked, no signs").ClickAsync();

        var saved = Assert.Single(PestTreatmentStore.Records.Values, t => !t.IsDeleted);
        Assert.Equal(fern.Id, saved.PlantId);
        Assert.Equal(PestTreatmentKind.Checked, saved.Kind);
        Assert.Equal(Today, saved.OccurredOn);
        Assert.Contains("Checked 1 plant for pests.", page.Find(".map-moved").TextContent);
        Assert.Empty(page.FindAll(".map-came-in"));
    }

    [Fact]
    public async Task Undo_of_a_move_to_a_new_room_takes_the_new_room_away_too()
    {
        var room = await AddRoomAsync("Living room");
        var shelf = await AddSpotAsync(room, "Shelf");
        var fern = await AddPlantAsync(shelf, "Fern");

        var page = MapPage(room.Id);
        await page.Find(".map-row").ClickAsync();
        await page.Find(".map-plant").ClickAsync();
        await page.FindAll(".map-card-actions button").Single(b => b.TextContent.Trim() == "Move").ClickAsync();
        await page.FindAll(".map-move-to").Single(b => b.TextContent.Trim() == "Another room").ClickAsync();
        await page.Find(".room-chip.new").ClickAsync();
        page.Find("input.form-control").Input("Bedroom");
        await page.Find(".sheet-actions .btn-primary").ClickAsync();

        var bedroom = Assert.Single(PlaceStore.Places.Values, p => !p.IsDeleted && p.Name == "Bedroom");
        Assert.Equal(bedroom.Id, PlantStore.Plants[fern.Id].PlaceId);

        await page.FindAll(".map-moved-actions button").Single(b => b.TextContent.Trim() == "Undo").ClickAsync();

        Assert.Equal(shelf.Id, PlantStore.Plants[fern.Id].PlaceId);
        Assert.True(PlaceStore.Places[bedroom.Id].IsDeleted);
        Assert.False(PlaceStore.Places[room.Id].IsDeleted);
    }

    [Fact]
    public async Task The_last_move_is_not_offered_on_another_rooms_map()
    {
        var room = await AddRoomAsync("Living room");
        var shelf = await AddSpotAsync(room, "Shelf");
        await AddPlantAsync(shelf, "Fern");
        var bedroom = await AddRoomAsync("Bedroom");

        var page = MapPage(room.Id);
        await page.Find(".map-row").ClickAsync();
        await page.Find(".map-plant").ClickAsync();
        await page.FindAll(".map-card-actions button").Single(b => b.TextContent.Trim() == "Move").ClickAsync();
        await page.FindAll(".map-move-to").Single(b => b.TextContent.Trim() == "Another room").ClickAsync();
        await page.FindAll(".room-chip").Single(chip => chip.TextContent.Trim() == "Bedroom").ClickAsync();
        await page.Find(".sheet-actions .btn-primary").ClickAsync();
        Assert.NotEmpty(page.FindAll(".map-moved"));

        // As Show it there does: the same page, opened on the other room
        page.Render(p => p.Add(m => m.Id, bedroom.Id));

        Assert.Empty(page.FindAll(".map-moved"));
    }

    [Fact]
    public async Task Each_colour_can_be_picked_and_with_no_data_the_key_says_so()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        await AddPlantAsync(sill, "Fern");

        var page = MapPage(room.Id);
        var nav = Services.GetRequiredService<NavigationManager>();

        Assert.True(page.Find("#map-colour-Plants").HasAttribute("checked"));
        Assert.Empty(page.FindAll(".map-key"));

        page.Find("#map-colour-Watered").Change(true);
        Assert.Contains("colour=watered", nav.Uri);
        page.WaitForAssertion(() => Assert.True(page.Find("#map-colour-Watered").HasAttribute("checked")));
        page.WaitForAssertion(() => Assert.Contains(
            "No watering is logged for anything in this room.", page.Find(".map-key").TextContent));

        page.Find("#map-colour-Light").Change(true);
        Assert.Contains("colour=light", nav.Uri);
        page.WaitForAssertion(() => Assert.True(page.Find("#map-colour-Light").HasAttribute("checked")));
        page.WaitForAssertion(() => Assert.Contains(
            "No light is measured in this room yet.", page.Find(".map-key").TextContent));

        page.Find("#map-colour-Pests").Change(true);
        Assert.Contains("colour=pests", nav.Uri);
        page.WaitForAssertion(() => Assert.True(page.Find("#map-colour-Pests").HasAttribute("checked")));
        page.WaitForAssertion(() => Assert.Contains(
            "No open pest cases for anything in this room.", page.Find(".map-key").TextContent));

        page.Find("#map-colour-Plants").Change(true);
        Assert.DoesNotContain("colour=", nav.Uri);
        page.WaitForAssertion(() => Assert.True(page.Find("#map-colour-Plants").HasAttribute("checked")));
        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".map-key")));
    }

    [Fact]
    public async Task Last_watered_lists_when_each_was_watered_without_any_word_of_what_is_due()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        var fern = await AddPlantAsync(sill, "Fern");
        var palm = await AddPlantAsync(sill, "Palm");
        await AddWateringAsync(fern, Today.AddDays(-3));

        Navigate($"rooms/{room.Id}/map?colour=watered");
        var page = MapPage(room.Id);

        await page.Find(".map-row").ClickAsync();

        var items = page.FindAll(".map-plant");
        Assert.Contains(items, item => item.TextContent.Contains("Fern") && item.TextContent.Contains("Watered 3 days ago"));
        Assert.Contains(items, item => item.TextContent.Contains("Palm") && item.TextContent.Contains("Not logged"));

        var key = page.Find(".map-key").TextContent;
        Assert.Contains("Within a week", key);
        Assert.Contains("Not logged", key);

        // The key's one disclaimer is the only place those words may appear
        const string note = "When it was last logged, nothing more. It doesn't say what needs water.";
        var text = string.Concat(page.Nodes.Select(node => node.TextContent)).Replace(note, "");
        Assert.Empty(Regex.Matches(text, @"\b(need|due|late|dry|thirsty|overdue)\b", RegexOptions.IgnoreCase));
    }

    [Fact]
    public async Task Light_lists_each_spots_reading_and_no_reading_for_one_without()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        var shelf = await AddSpotAsync(room, "Shelf");
        await AddPlantAsync(sill, "Fern");
        await AddReadingAsync(sill, 1200);

        Navigate($"rooms/{room.Id}/map?colour=light");
        var page = MapPage(room.Id);

        var rows = page.FindAll(".map-row");
        var sillRow = rows.Single(row => row.QuerySelector(".item-name")!.TextContent == "Windowsill");
        var shelfRow = rows.Single(row => row.QuerySelector(".item-name")!.TextContent == "Shelf");
        Assert.Contains("1,200 lux", sillRow.TextContent);
        Assert.Contains("No reading", shelfRow.TextContent);
        Assert.DoesNotContain("lux", shelfRow.TextContent);

        var key = page.Find(".map-key").TextContent;
        Assert.Contains("Low, under 2,153 lux", key);
        Assert.Contains("No reading", key);
    }

    [Fact]
    public async Task Pests_lists_the_seen_plant_and_the_one_to_check_and_checking_it_saves_a_check()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        var fern = await AddPlantAsync(sill, "Fern");
        var palm = await AddPlantAsync(sill, "Palm");
        var pestCase = await AddPestCaseAsync(Pest.SpiderMites, Today.AddDays(-2), PestScope.PickedPlants,
            plants: [fern.Id], foundOn: [fern.Id]);

        Navigate($"rooms/{room.Id}/map?colour=pests");
        var page = MapPage(room.Id);

        await page.Find(".map-row").ClickAsync();

        var pests = page.Find(".map-pests");
        Assert.Equal($"pests/{pestCase.Id}", pests.QuerySelector("a")!.GetAttribute("href"));
        Assert.Contains("Spider mites seen on Fern.", pests.TextContent);
        Assert.Contains("Check these too, they stand on the same spot.", pests.TextContent);

        var check = Assert.Single(page.FindAll(".map-checks li"));
        Assert.Equal("Palm", check.QuerySelector(".map-plant-name")!.TextContent);
        Assert.Equal("Never checked", check.QuerySelector(".map-row-count")!.TextContent);
        var button = check.QuerySelector("button")!;
        Assert.Equal("Checked, no signs", button.TextContent.Trim());

        var items = page.FindAll(".map-plant");
        Assert.Contains(items, item => item.TextContent.Contains("Pests seen"));
        Assert.Contains(items, item => item.TextContent.Contains("On the same spot, to check"));

        await button.ClickAsync();

        var saved = Assert.Single(PestTreatmentStore.Records.Values, t => !t.IsDeleted);
        Assert.Equal(palm.Id, saved.PlantId);
        Assert.Equal(PestTreatmentKind.Checked, saved.Kind);
        Assert.Equal(Today, saved.OccurredOn);
        Assert.Empty(page.FindAll(".map-checks button"));
        var updated = Assert.Single(page.FindAll(".map-checks li"));
        Assert.Equal("Checked today", updated.QuerySelector(".map-row-count")!.TextContent);
    }

    [Fact]
    public async Task Without_edit_access_the_Checked_no_signs_button_is_not_there()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        var fern = await AddPlantAsync(sill, "Fern");
        await AddPlantAsync(sill, "Palm");
        await AddPestCaseAsync(Pest.SpiderMites, Today.AddDays(-2), PestScope.PickedPlants,
            plants: [fern.Id], foundOn: [fern.Id]);
        var viewer = new MemberAccess(Guid.NewGuid(), CollectionRole.Viewer, ManagesPeople: false, IsOwner: false);

        Navigate($"rooms/{room.Id}/map?colour=pests");
        var page = MapPage(room.Id, viewer);

        await page.Find(".map-row").ClickAsync();

        Assert.NotEmpty(page.FindAll(".map-checks li"));
        Assert.Empty(page.FindAll(".map-checks button"));
    }

    [Fact]
    public async Task The_colour_picked_is_kept_in_the_address_and_the_page_opens_on_it()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        await AddPlantAsync(sill, "Fern");
        await AddReadingAsync(sill, 1200);

        Navigate($"rooms/{room.Id}/map?colour=light");
        var page = MapPage(room.Id);
        var nav = Services.GetRequiredService<NavigationManager>();

        Assert.Contains("colour=light", nav.Uri);
        Assert.True(page.Find("#map-colour-Light").HasAttribute("checked"));
        Assert.Contains("Low, under 2,153 lux", page.Find(".map-key").TextContent);

        page.Find("#map-colour-Pests").Change(true);

        Assert.Contains("colour=pests", nav.Uri);
        page.WaitForAssertion(() => Assert.True(page.Find("#map-colour-Pests").HasAttribute("checked")));
    }

    [Fact]
    public async Task An_open_spot_with_plants_has_a_go_round_from_here_link()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        await AddPlantAsync(sill, "Fern");

        var page = MapPage(room.Id);
        await page.Find(".map-row").ClickAsync();

        var link = page.Find(".map-round");
        Assert.Equal($"round/{room.Id}?start={sill.Id}&from=map", link.GetAttribute("href"));
        Assert.Equal("Go round from here", link.TextContent.Trim());
    }

    [Fact]
    public async Task There_is_no_go_round_link_without_log_access_in_a_left_behind_room_or_on_an_empty_spot()
    {
        var room = await AddRoomAsync("Living room");
        var sill = await AddSpotAsync(room, "Windowsill");
        await AddPlantAsync(sill, "Fern");
        var viewer = new MemberAccess(Guid.NewGuid(), CollectionRole.Viewer, ManagesPeople: false, IsOwner: false);

        var readOnly = MapPage(room.Id, viewer);
        await readOnly.Find(".map-row").ClickAsync();
        Assert.Empty(readOnly.FindAll(".map-round"));

        var old = await AddRoomAsync("Old room", leftOn: new DateOnly(2026, 3, 1));
        var oldSill = await AddSpotAsync(old, "Shelf");
        await AddPlantAsync(oldSill, "Ivy");

        var leftBehind = MapPage(old.Id);
        await leftBehind.Find(".map-row").ClickAsync();
        Assert.Empty(leftBehind.FindAll(".map-round"));

        var kitchen = await AddRoomAsync("Kitchen");
        var counter = await AddSpotAsync(kitchen, "Counter");
        var table = await AddSpotAsync(kitchen, "Table");
        await AddPlantAsync(counter, "Basil");

        var page = MapPage(kitchen.Id);
        var rows = page.FindAll(".map-row");
        await rows.Single(row => row.QuerySelector(".item-name")!.TextContent == "Table").ClickAsync();
        Assert.Contains("No plants stand here.", page.Find(".map-none").TextContent);
        Assert.Empty(page.FindAll(".map-round"));

        await page.FindAll(".map-row").Single(row => row.QuerySelector(".item-name")!.TextContent == "Counter").ClickAsync();
        Assert.Single(page.FindAll(".map-round"));
    }
}
