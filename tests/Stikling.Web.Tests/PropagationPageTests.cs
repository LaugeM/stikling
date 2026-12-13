using Bunit;
using Microsoft.AspNetCore.Components.Web;
using Stikling.Core.Models;
using Stikling.Core.People;

namespace Stikling.Web.Tests;

public class PropagationPageTests : PropagationPageTestSupport
{
    private static MouseEventArgs Click => new();

    [Theory]
    [InlineData(PropagationStage.Started, PropagationType.Cutting, "Rooting?")]
    [InlineData(PropagationStage.Rooting, PropagationType.Cutting, "Rooted?")]
    [InlineData(PropagationStage.Rooted, PropagationType.Cutting, "Pot up")]
    [InlineData(PropagationStage.Started, PropagationType.Seed, "Sprouting?")]
    [InlineData(PropagationStage.Rooting, PropagationType.Seed, "Ready?")]
    public async Task The_stage_button_says_the_next_step(PropagationStage stage, PropagationType type, string expected)
    {
        var cutting = await AddCuttingAsync("Coleus", stage, type);

        var page = PropagationPage(cutting.Id);

        Assert.Equal(expected, page.Find(".dock-stage").TextContent.Trim());
    }

    [Fact]
    public async Task The_header_badge_says_the_stage_it_is_in_now()
    {
        var cutting = await AddCuttingAsync("Coleus", PropagationStage.Rooting);

        var page = PropagationPage(cutting.Id);

        Assert.Equal("Rooting", page.Find(".profile-badges .badge").TextContent.Trim());
    }

    [Fact]
    public async Task The_dots_menu_offers_edit_share_and_delete_on_a_finished_cutting()
    {
        var cutting = await AddCuttingAsync("Coleus", PropagationStage.Done);

        var page = PropagationPage(cutting.Id);
        await page.Find(".dock-more").ClickAsync(Click);

        var rows = page.FindAll(".sheet-actions > li").Select(row => row.QuerySelector("b")!.TextContent.Trim()).ToList();
        Assert.Equal("Edit", rows[0]);
        Assert.Contains("Share", rows);
        Assert.Equal("Delete propagation", rows[^1]);
    }

    [Fact]
    public async Task A_cutting_that_is_done_still_offers_its_dates_in_the_dots_menu_only()
    {
        var cutting = await AddCuttingAsync("Coleus", PropagationStage.Done);

        var page = PropagationPage(cutting.Id);

        Assert.Empty(page.FindAll(".dock-stage"));
        Assert.Empty(page.FindAll(".dock-care"));
        Assert.Single(page.FindAll(".dock-more"));
    }

    [Fact]
    public async Task The_details_open_from_one_row_on_a_phone()
    {
        var cutting = await AddCuttingAsync("Coleus", PropagationStage.Started);

        var page = PropagationPage(cutting.Id);

        var row = page.Find(".plant-about-row");
        Assert.Equal("About this cutting", row.QuerySelector(".plant-about-name")!.TextContent.Trim());
        Assert.Equal("false", row.GetAttribute("aria-expanded"));
        Assert.Equal("propagation-details", row.GetAttribute("aria-controls"));

        await row.ClickAsync(Click);

        Assert.Equal("true", page.Find(".plant-about-row").GetAttribute("aria-expanded"));
    }

    [Fact]
    public async Task A_viewer_still_finds_share_in_the_dots_menu()
    {
        var cutting = await AddCuttingAsync("Coleus", PropagationStage.Started);
        var viewer = new MemberAccess(Guid.NewGuid(), CollectionRole.Viewer, ManagesPeople: false, IsOwner: false);

        var page = PropagationPage(cutting.Id, viewer);

        Assert.Empty(page.FindAll(".dock-stage"));
        await page.Find(".dock-more").ClickAsync(Click);

        var rows = page.FindAll(".sheet-actions > li").Select(row => row.QuerySelector("b")!.TextContent.Trim()).ToList();
        Assert.Equal(["Share", "Print a label"], rows);
    }

    [Fact]
    public async Task The_stage_sheet_heads_with_potting_up_and_keeps_the_other_outcomes_quieter()
    {
        var cutting = await AddCuttingAsync("Coleus", PropagationStage.Rooted, change: p => p.InitialCount = 3);

        var page = PropagationPage(cutting.Id);
        await page.Find(".dock-stage").ClickAsync(Click);

        var primary = page.Find(".sheet-section > .btn-primary");
        Assert.Equal("Pot up", primary.TextContent.Trim());
        Assert.Contains("btn-sm", page.Find(".sheet-section .text-danger").ClassList);

        var others = page.FindAll(".sheet-section .btn-outline-secondary").Select(button => button.TextContent.Trim()).ToList();
        Assert.Contains("Gave some away", others);
        Assert.Contains("Move some to a new batch", others);
    }

    [Fact]
    public async Task A_milestone_date_opens_its_own_field_in_the_stage_sheet()
    {
        var cutting = await AddCuttingAsync("Coleus", PropagationStage.Rooting, change: p => p.FirstRootOn = Today.AddDays(-4));

        var page = PropagationPage(cutting.Id);
        await page.Find(".dock-stage").ClickAsync(Click);

        var dates = page.FindAll("dl.detail-list button.btn-link");
        Assert.NotEmpty(dates);

        await dates[0].ClickAsync(Click);

        Assert.Single(page.FindAll("dl.detail-list input[type=date]"));
    }
}
