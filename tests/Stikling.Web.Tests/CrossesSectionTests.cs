using Bunit;
using Stikling.Core.Crosses;
using Stikling.Core.Models;
using Stikling.Web.Components;

namespace Stikling.Web.Tests;

/// <summary>The line a phone gets above the propagations, in place of the whole Crosses section.</summary>
public class CrossesSectionTests : PropagationPageTestSupport
{
    private static Cross ACross(string pod) => new() { PodParentName = pod, PollenParentName = "Beta", PollinatedOn = new(2026, 12, 20) };

    private IRenderedComponent<CrossesSection> Section(Cross[] crosses, SeedLot[] lots, int pollen) =>
        Render<CrossesSection>(parameters => parameters
            .Add(section => section.Book, new CrossBook(crosses, lots, [], []))
            .Add(section => section.PollenCount, pollen));

    [Fact]
    public void The_line_opens_the_cross_log_and_counts_what_there_is_some_of()
    {
        var usedUp = new SeedLot { Genus = "Hoya", UsedUpOn = new(2026, 12, 1) };

        var line = Section([ACross("Alfa"), ACross("Gamma")], [usedUp], pollen: 1).Find(".crosses-line");

        Assert.Equal("crosses?from=propagations", line.GetAttribute("href"));
        Assert.Equal("Crosses and seeds", line.QuerySelector(".item-name")!.TextContent);
        Assert.Equal("2 crosses · 1 pollen kept", line.QuerySelector(".item-meta")!.TextContent);
    }

    [Fact]
    public void Nothing_shows_before_there_is_a_cross_a_seed_lot_or_pollen()
    {
        Assert.Empty(Section([], [], pollen: 0).FindAll("a"));
    }
}
