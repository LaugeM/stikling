using Bunit;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Pests;

namespace Stikling.Web.Tests;

public class MorePageTests : RoomMapTestSupport
{
    private static readonly MemberAccess Viewer = new(Guid.NewGuid(), CollectionRole.Viewer, ManagesPeople: false, IsOwner: false);

    [Fact]
    public void Every_group_of_pages_has_its_heading()
    {
        var page = MorePage();

        Assert.Equal("More", page.Find("h1").TextContent);
        Assert.Equal(["Care", "Collection", "Rooms", "Supplies", "Look up", "Settings"],
            page.FindAll("h2.section-label").Select(heading => heading.TextContent));
    }

    [Fact]
    public void Settings_and_help_stand_above_the_groups_with_an_icon_each()
    {
        var page = MorePage();

        var top = page.FindAll(".more-top a.more-big");
        Assert.Equal(["settings", "help"], top.Select(link => link.GetAttribute("href")));
        Assert.Equal(["Settings", "Help"], top.Select(link => link.TextContent.Trim()));
        Assert.All(top, link => Assert.NotNull(link.QuerySelector("svg")));
    }

    [Fact]
    public void A_tile_says_what_the_page_it_opens_says()
    {
        var page = MorePage();

        Assert.Equal("Treatment plans", page.Find("a[href='treatment-plans']").TextContent.Trim());
        Assert.Equal("Propagation results", page.Find("a[href='propagations/results']").TextContent.Trim());
        Assert.Equal("Your year", page.Find("a[href='year']").TextContent.Trim());
        Assert.Equal("All supplies", page.Find("a[href='supplies']").TextContent.Trim());
        Assert.Equal("Shopping list", page.Find("a[href='shopping-list']").TextContent.Trim());
        Assert.Equal("Guides", page.Find("a[href='guides']").TextContent.Trim());
        Assert.Equal("Tags", page.Find("a[href='tags']").TextContent.Trim());
    }

    [Fact]
    public void A_page_the_reader_cannot_open_is_left_out()
    {
        var page = MorePage(Viewer);

        // Nothing a viewer could not do is offered, while what they can open stays
        Assert.Empty(page.FindAll("a[href='away']"));
        Assert.Empty(page.FindAll("a[href='water']"));
        Assert.Empty(page.FindAll("a[href='week']"));
        Assert.Empty(page.FindAll("a[href='add-photos']"));
        Assert.Empty(page.FindAll("a[href='tags']"));
        Assert.Empty(page.FindAll("a[href='moving-house']"));
        Assert.Empty(page.FindAll("a[href='pots']"));
        Assert.Empty(page.FindAll("a[href='kinds-of-care']"));
        Assert.NotNull(page.Find("a[href='pests']"));
        Assert.NotNull(page.Find("a[href='rooms']"));
        Assert.NotNull(page.Find("a[href='supplies']"));
        Assert.NotNull(page.Find("a[href='settings']"));
    }

    [Fact]
    public async Task The_pests_tile_says_how_many_are_open()
    {
        var kitchen = await AddRoomAsync("Kitchen");
        var fern = await AddPlantAsync(kitchen, "Fern");
        await AddPestCaseAsync(Pest.SpiderMites, Today.AddDays(-2), PestScope.PickedPlants, plants: [fern.Id]);

        var page = MorePage();

        Assert.Equal("1 open", page.Find("a[href='pests'] .more-count").TextContent.Trim());
    }

    [Fact]
    public void With_nothing_open_the_pests_tile_has_no_count()
    {
        var page = MorePage();

        Assert.Empty(page.FindAll(".more-count"));
    }

    [Fact]
    public void The_stocktake_tile_is_listed_for_an_editor()
    {
        var page = MorePage();

        var tile = page.Find("a[href='stocktake']");
        Assert.Equal("Stocktake", tile.TextContent.Trim());
    }

    [Fact]
    public void A_viewer_gets_no_stocktake_tile()
    {
        var page = MorePage(Viewer);

        Assert.Empty(page.FindAll("a[href='stocktake']"));
    }
}
