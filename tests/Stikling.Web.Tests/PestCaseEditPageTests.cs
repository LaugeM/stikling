using Bunit;

namespace Stikling.Web.Tests;

/// <summary>The form for opening a pest case or changing one.</summary>
public class PestCaseEditPageTests : FormPageTestSupport
{
    [Fact]
    public async Task The_plants_grow_with_the_page_instead_of_scrolling_in_a_box()
    {
        await AddPlantAsync("Monstera");

        var page = NewPestCaseForm();

        var list = page.Find("ul.item-list");
        Assert.DoesNotContain("pick-list", list.ClassList);
        Assert.Single(page.FindAll("ul.item-list"));
    }

    [Fact]
    public async Task The_search_stays_above_a_long_list_of_plants()
    {
        for (var i = 0; i < 12; i++)
            await AddPlantAsync($"Plant {i}");

        var page = NewPestCaseForm();

        // The box comes above the list in the markup, so it is still there after the list has grown
        Assert.NotEmpty(page.FindAll("input[type=search]"));
        Assert.True(page.Markup.IndexOf("type=\"search\"", StringComparison.Ordinal)
            < page.Markup.IndexOf("item-list", StringComparison.Ordinal));
    }

    [Fact]
    public void Open_case_and_Cancel_sit_in_the_pinned_bar()
    {
        var page = NewPestCaseForm();

        var bar = page.Find(".form-actions.form-bar");
        Assert.Equal("Open case", bar.QuerySelector("button[type=submit]")!.TextContent.Trim());
        Assert.Equal("Cancel", bar.QuerySelector("a")!.TextContent.Trim());
    }
}
