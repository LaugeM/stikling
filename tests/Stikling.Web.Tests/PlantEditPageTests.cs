using Bunit;
using Stikling.Core.Models;

namespace Stikling.Web.Tests;

/// <summary>The form for adding a plant or changing one.</summary>
public class PlantEditPageTests : FormPageTestSupport
{
    [Fact]
    public async Task The_room_is_picked_in_the_main_column_without_opening_More_details()
    {
        var plant = await AddPlantAsync("Monstera");

        var page = EditPlantForm(plant.Id);

        // Right after the name, where the plant is, and not behind a fold
        Assert.Single(page.FindAll(".form-split-main .room-picker"));
        Assert.Empty(page.FindAll(".form-split-more .room-picker"));

        var legends = page.FindAll(".form-split-main fieldset > legend").Select(legend => legend.TextContent.Trim()).ToList();
        Assert.Equal(["Name", "Where it lives", "Where it came from"], legends.Take(3));
    }

    [Fact]
    public async Task The_light_where_it_stands_is_folded_away_under_More_details()
    {
        var plant = await AddPlantAsync("Monstera");

        var page = EditPlantForm(plant.Id);

        var light = page.FindAll(".form-section")
            .Single(section => section.QuerySelector(".form-section-title")!.TextContent.Trim() == "Light where it stands");
        Assert.False(light.HasAttribute("open"));
        Assert.Empty(page.FindAll(".form-split-main #light"));
    }

    [Fact]
    public async Task What_it_likes_holds_the_suggestion_for_it()
    {
        var plant = await AddPlantAsync("Monstera");

        var page = EditPlantForm(plant.Id);

        var likes = page.FindAll(".form-section")
            .Single(section => section.QuerySelector(".form-section-title")!.TextContent.Trim() == "What it likes");
        Assert.NotNull(likes.QuerySelector(".care-offer"));
        // Nothing floats loose between two sections
        Assert.Empty(page.FindAll(".more-details > .care-offer"));
        // The offer is inside the fold, so the closed section says one is there
        Assert.Contains("Suggestion available", likes.QuerySelector(".form-section-summary")!.TextContent);
    }

    [Fact]
    public async Task What_the_humidity_levels_mean_shows_when_the_small_i_is_tapped()
    {
        var plant = await AddPlantAsync("Monstera");
        var page = EditPlantForm(plant.Id);
        var field = page.Find("#likes-humidity").ParentElement!;
        Assert.True(field.QuerySelector(".info-text")!.HasAttribute("hidden"));
        Assert.Equal("Humidity", field.QuerySelector("label[for=likes-humidity]")!.TextContent.Trim());

        await field.QuerySelector(".info-button")!.ClickAsync();

        var text = page.Find("#likes-humidity").ParentElement!.QuerySelector(".info-text")!;
        Assert.False(text.HasAttribute("hidden"));
        Assert.Contains("60%", text.TextContent);
    }

    [Fact]
    public async Task The_number_and_the_arrival_come_last_in_More_details()
    {
        var plant = await AddPlantAsync("Monstera");
        // A gift, so the form asks how it stood the day it arrived
        plant.Origin = PlantOrigin.Gift;
        plant.ArrivedIn = ArrivalRating.Good;
        await PlantStore.SaveAsync(plant);

        var page = EditPlantForm(plant.Id);

        var titles = page.FindAll(".more-details .form-section-title").Select(title => title.TextContent.Trim()).ToList();
        Assert.Equal(["Collection number", "Condition on arrival"], titles.TakeLast(2));
    }
}
