using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>The page for adding several plants from a list of names.</summary>
public class QuickAddPageTests : FormPageTestSupport
{
    [Fact]
    public void The_add_button_is_there_and_off_before_anything_is_typed()
    {
        var page = QuickAddForm();

        var add = page.Find(".form-actions .btn-primary");
        Assert.Equal("Add plants", add.TextContent.Trim());
        Assert.True(add.HasAttribute("disabled"));

        // One room for the whole list, and Cancel beside it, from the first screen
        Assert.Single(page.FindAll(".room-picker"));
        Assert.Contains("Optional. Sets the room for every plant you add here.", page.Markup);
        Assert.Equal("Cancel", page.Find(".form-actions a").TextContent.Trim());
    }

    [Fact]
    public void Typing_a_list_says_how_many_it_will_add()
    {
        var page = QuickAddForm();

        page.Find("#names").Input("Alocasia zebrina, Basil");

        var add = page.Find(".form-actions .btn-primary");
        Assert.Equal("Add 2 plants", add.TextContent.Trim());
        Assert.False(add.HasAttribute("disabled"));
    }

    [Fact]
    public async Task Saving_puts_every_plant_in_the_room_that_was_picked()
    {
        var kitchen = await AddRoomAsync("Kitchen");
        var page = QuickAddForm();

        page.Find("#names").Input("Alocasia zebrina, Basil");
        await page.FindAll(".room-chip").Single(chip => chip.TextContent.Trim() == "Kitchen").ClickAsync();
        await page.Find(".form-actions .btn-primary").ClickAsync();

        Assert.Equal(2, PlantStore.Plants.Count);
        Assert.All(PlantStore.Plants.Values, plant => Assert.Equal(kitchen.Id, plant.PlaceId));
    }

    [Fact]
    public async Task The_list_that_opens_afterwards_has_no_filter_hiding_the_new_plants()
    {
        Services.GetRequiredService<NavigationManager>().NavigateTo("plants");
        var memory = Services.GetRequiredService<ListFilterMemory>();
        memory.Keep("plants", "hoya");
        var page = QuickAddForm();

        page.Find("#names").Input("Basil");
        await page.Find(".form-actions .btn-primary").ClickAsync();

        Assert.False(memory.Has("plants"));
    }

    [Fact]
    public async Task With_no_room_picked_the_plants_are_left_without_one()
    {
        await AddRoomAsync("Kitchen");
        var page = QuickAddForm();

        page.Find("#names").Input("Basil");
        await page.Find(".form-actions .btn-primary").ClickAsync();

        var plant = Assert.Single(PlantStore.Plants.Values);
        Assert.Null(plant.PlaceId);
    }
}
