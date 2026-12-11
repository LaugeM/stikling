using Bunit;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Navigation;
using Stikling.Web.Components;

namespace Stikling.Web.Tests;

/// <summary>Which of a row's two lit states it takes, since the bottom bar and the side menu light different rows.</summary>
public class NavRowTests : BunitContext
{
    [Fact]
    public void The_row_of_the_page_lights_in_the_side_menu()
    {
        Open("plants");

        var row = Row(MenuSection.Plants, "plants");

        Assert.Contains("active", row.ClassList);
        Assert.Contains("active-tab", row.ClassList);
        Assert.Equal("page", row.GetAttribute("aria-current"));
    }

    [Fact]
    public void A_page_only_under_a_row_as_a_tab_lights_the_tab_and_not_the_side_menu_row()
    {
        Open("water");

        var water = Row(MenuSection.Water, "water");
        var today = Row(MenuSection.Today, "");

        Assert.Contains("active", water.ClassList);
        Assert.DoesNotContain("active-tab", water.ClassList);
        Assert.Equal("page", water.GetAttribute("aria-current"));

        Assert.DoesNotContain("active", today.ClassList);
        Assert.Contains("active-tab", today.ClassList);
        Assert.Equal("true", today.GetAttribute("aria-current"));
    }

    [Fact]
    public void A_page_nowhere_near_a_row_leaves_it_quiet_and_a_button_away()
    {
        Open("help");

        var row = Row(MenuSection.Water, "water");

        Assert.DoesNotContain("active", row.ClassList);
        Assert.DoesNotContain("active-tab", row.ClassList);
        Assert.Null(row.GetAttribute("aria-current"));
    }

    [Fact]
    public void Search_lights_no_tab_since_it_works_from_anywhere()
    {
        Open("search");

        var more = Row(MenuSection.More, "more");

        Assert.DoesNotContain("active", more.ClassList);
        Assert.DoesNotContain("active-tab", more.ClassList);
    }

    // The bar and the menu light up as the address changes, not only when the page is first drawn
    [Fact]
    public async Task The_row_moves_with_every_navigation()
    {
        Open("plants");

        var cut = Render<NavRow>(parameters => parameters
            .Add(row => row.Href, "plants")
            .Add(row => row.Section, MenuSection.Plants)
            .Add(row => row.Text, "Plants"));

        Assert.Contains("active", cut.Find("a").ClassList);

        await cut.InvokeAsync(() => Open("water"));

        Assert.DoesNotContain("active", cut.Find("a").ClassList);
        Assert.DoesNotContain("active-tab", cut.Find("a").ClassList);
    }

    private void Open(string address) =>
        Services.GetRequiredService<Microsoft.AspNetCore.Components.NavigationManager>()
            .NavigateTo(address);

    private AngleSharp.Dom.IElement Row(MenuSection section, string href)
    {
        var cut = Render<NavRow>(parameters => parameters
            .Add(row => row.Href, href)
            .Add(row => row.Section, section)
            .Add(row => row.Text, section.ToString()));

        return cut.Find("a");
    }
}
