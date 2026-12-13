using Bunit;
using Microsoft.AspNetCore.Components.Web;
using Stikling.Core.Models;
using CrossLogPage = Stikling.Web.Pages.CrossLog;
using PollenPage = Stikling.Web.Pages.PollenList;
using PropagationsPage = Stikling.Web.Pages.Propagations;
using SeedLotsPage = Stikling.Web.Pages.SeedLots;

namespace Stikling.Web.Tests;

/// <summary>The three pages of breeding share one strip of tabs, so all three are checked the same way.</summary>
public class BreedingTabsTests : PropagationPageTestSupport
{
    [Fact]
    public void The_cross_log_marks_itself_as_the_open_tab()
    {
        var page = Render<CrossLogPage>();

        var tabs = page.FindAll(".breeding-tabs .breeding-tab");
        Assert.Equal(["Cross log", "Seed lots", "Pollen"], tabs.Select(TabName));
        Assert.Equal(["crosses", "seedlots", "pollen"], tabs.Select(tab => tab.GetAttribute("href")));
        Assert.Equal("page", tabs[0].GetAttribute("aria-current"));
        Assert.Null(tabs[1].GetAttribute("aria-current"));
    }

    [Fact]
    public void The_seed_lots_page_marks_itself_as_the_open_tab()
    {
        var page = Render<SeedLotsPage>();

        var tabs = page.FindAll(".breeding-tabs .breeding-tab");
        Assert.Equal(3, tabs.Count);
        Assert.Equal("seedlots", OpenTabHref(tabs));
    }

    [Fact]
    public void The_pollen_page_marks_itself_as_the_open_tab()
    {
        var page = Render<PollenPage>();

        var tabs = page.FindAll(".breeding-tabs .breeding-tab");
        Assert.Equal(3, tabs.Count);
        Assert.Equal("pollen", OpenTabHref(tabs));
    }

    [Fact]
    public void A_count_shows_once_the_page_has_read_what_it_lists()
    {
        var page = Render<CrossLogPage>();

        // The cross log has nothing in it, so each tab counts none
        var counts = page.FindAll(".breeding-tabs .breeding-tab-count");
        Assert.Equal(3, counts.Count);
        Assert.All(counts, count => Assert.Equal("0", count.TextContent.Trim()));
    }

    private static string TabName(AngleSharp.Dom.IElement tab) => tab.QuerySelector(".breeding-tab-label")!.TextContent.Trim();

    private static string? OpenTabHref(IEnumerable<AngleSharp.Dom.IElement> tabs) =>
        tabs.SingleOrDefault(tab => tab.GetAttribute("aria-current") == "page")?.GetAttribute("href");
}

/// <summary>The Propagations page on a phone: one line in the heading, and the rest behind More.</summary>
public class PropagationListTests : PropagationPageTestSupport
{
    private static MouseEventArgs Click => new();

    [Fact]
    public async Task The_heading_keeps_its_links_in_one_More_button()
    {
        await AddCuttingAsync("Coleus");

        var page = Render<PropagationsPage>();

        var more = page.FindAll(".page-heading button").Single(button => button.TextContent.Trim() == "More");
        Assert.Equal("dialog", more.GetAttribute("aria-haspopup"));

        // The links the sheet holds are out of the heading, so the count and the title stay on one line
        Assert.Empty(page.FindAll(".page-heading a.link-action"));
        Assert.Empty(page.FindAll(".results-link"));
    }

    [Fact]
    public async Task More_holds_the_swap_results_and_breeding_links()
    {
        await AddCuttingAsync("Coleus");

        var page = Render<PropagationsPage>();
        await page.FindAll(".page-heading button").Single(button => button.TextContent.Trim() == "More").ClickAsync(Click);

        var rows = page.FindAll(".sheet-actions > li a").Select(row => row.GetAttribute("href")).ToList();
        Assert.Contains("swap", rows);
        Assert.Contains("propagations/results", rows);
        Assert.Contains("crosses", rows);
    }

    [Fact]
    public async Task A_batch_in_an_experiment_says_what_sets_it_apart()
    {
        await AddCuttingAsync("One", change: p => { p.Experiment = "Corm test"; p.Nickname = "Perlite batch"; p.Medium = GrowingMedium.Perlite; });
        await AddCuttingAsync("Two", change: p => { p.Experiment = "Corm test"; p.Nickname = "Sphagnum batch"; p.Medium = GrowingMedium.Sphagnum; });

        var page = Render<PropagationsPage>();

        var mediums = page.FindAll(".experiment-row .experiment-medium").Select(m => m.TextContent.Trim()).ToList();
        Assert.Equal(["Perlite", "Sphagnum moss"], mediums);
    }
}
