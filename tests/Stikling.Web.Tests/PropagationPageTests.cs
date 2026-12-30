using Bunit;
using Microsoft.AspNetCore.Components.Web;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Propagations;
using PropagationPage = Stikling.Web.Pages.PropagationDetail;

namespace Stikling.Web.Tests;

public class PropagationPageTests : PropagationPageTestSupport
{
    private static MouseEventArgs Click => new();

    private sealed class Estimates : IFirstRootSource
    {
        public Task<IReadOnlyList<FirstRootEstimate>> LoadAsync() =>
            Task.FromResult<IReadOnlyList<FirstRootEstimate>>(
            [
                new("Monstera", "deliciosa", GrowingMedium.Water, 14, 21, "Grower", "https://example.org/roots")
            ]);
    }

    [Fact]
    public async Task The_first_root_estimate_links_to_its_source()
    {
        Services.AddSingleton<IFirstRootSource>(new Estimates());
        var cutting = await AddCuttingAsync("Swiss cheese plant", change: p =>
        {
            p.Genus = "Monstera";
            p.Species = "deliciosa";
        });

        var page = PropagationPage(cutting.Id);

        Assert.Contains("First roots usually show after 14 to 21 days.", page.Markup);
        Assert.Contains("Grower", page.Find("a[href='https://example.org/roots']").TextContent);
        Assert.Empty(page.FindAll(".rooting-band"));
        Assert.NotEmpty(page.FindAll("a[href='https://example.org/roots'] svg"));
    }

    private sealed class DelayedSource : IFirstRootSource
    {
        public TaskCompletionSource<IReadOnlyList<FirstRootEstimate>> Pending { get; } = new();
        public Task<IReadOnlyList<FirstRootEstimate>> LoadAsync() => Pending.Task;
    }

    [Fact]
    public async Task A_late_estimate_cannot_replace_the_personal_range_after_sync()
    {
        var source = new DelayedSource();
        Services.AddSingleton<IFirstRootSource>(source);
        var cutting = await AddCuttingAsync("Swiss cheese plant", change: p =>
        {
            p.Genus = "Monstera";
            p.Species = "deliciosa";
        });
        var page = PropagationPage(cutting.Id);
        for (var i = 0; i < 3; i++)
            await AddCuttingAsync("Earlier", PropagationStage.Rooted, change: p => p.RootedOn = p.StartedOn.AddDays(5));
        await page.InvokeAsync(page.FindComponents<Components.ReloadOnSync>()[0].Instance.Reload.InvokeAsync);
        Assert.NotEmpty(page.FindAll(".rooting-band"));
        var estimates = await new Estimates().LoadAsync();
        await page.InvokeAsync(() => source.Pending.SetResult(estimates));
        Assert.NotEmpty(page.FindAll(".rooting-band"));
        Assert.DoesNotContain("Grower", page.Markup);
    }

    private sealed class PageClock : TimeProvider
    {
        public int Days { get; set; }
        public override DateTimeOffset GetUtcNow() => Clock.GetUtcNow().AddDays(Days);
        public override TimeZoneInfo LocalTimeZone => Clock.LocalTimeZone;
    }

    [Fact]
    public async Task A_new_day_updates_the_comparison_without_a_reload()
    {
        var clock = new PageClock();
        Services.AddSingleton<TimeProvider>(clock);
        for (var i = 0; i < 3; i++)
            await AddCuttingAsync("Earlier", PropagationStage.Rooted, change: p => p.RootedOn = p.StartedOn.AddDays(10));
        var cutting = await AddCuttingAsync("Coleus");
        var page = PropagationPage(cutting.Id);
        Assert.Empty(page.FindAll(".pace-slow"));
        clock.Days++;
        await page.Find(".plant-about-row").ClickAsync(Click);
        Assert.NotEmpty(page.FindAll(".pace-slow"));
    }

    [Fact]
    public async Task A_single_day_band_counts_every_batch_on_that_day()
    {
        foreach (var days in new[] { 1, 5, 5, 5, 9 })
            await AddCuttingAsync("Earlier", PropagationStage.Rooted, change: p => p.RootedOn = p.StartedOn.AddDays(days));
        var cutting = await AddCuttingAsync("Coleus");

        var page = PropagationPage(cutting.Id);

        Assert.Equal("Day 5", page.Find(".rooting-band").TextContent);
        Assert.Contains("3 of your 5 earlier batches", page.Markup);
        Assert.NotEmpty(page.FindAll(".pace-slow"));
    }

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

    [Theory]
    [InlineData(PropagationType.Cutting, "Cutting")]
    [InlineData(PropagationType.Seed, "Seeds")]
    public async Task Opening_share_on_a_given_away_batch_uses_its_handover(PropagationType type, string origin)
    {
        var batch = await AddCuttingAsync("Mint", type: type, change: p => p.RecordGivenAway(1, p.StartedOn.AddDays(3)));
        var page = PropagationPage(batch.Id);
        await page.Find(".dock-more").ClickAsync(Click);
        var share = page.FindAll("button.sheet-action").Single(b => b.QuerySelector("b")?.TextContent.Trim() == "Share");
        await share.ClickAsync(Click);

        var sheet = page.FindComponent<Components.ShareSheet>().Instance;
        Assert.True(sheet.Open);
        Assert.Equal(origin + ", passed on after 3 days.", sheet.Text.Line);
        Assert.Equal(new Core.Sharing.ShareFigure(1, "passed on"), sheet.Text.Figure);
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

    [Fact]
    public async Task Marking_units_failed_closes_the_sheet_before_reloading()
    {
        var cutting = await AddCuttingAsync("Coleus", PropagationStage.Rooted, change: p => p.InitialCount = 2);
        var page = PropagationPage(cutting.Id);
        var repository = (InMemoryPropagations)PropagationStore;
        await page.Find(".dock-stage").ClickAsync(Click);
        await page.Find(".sheet .text-danger").ClickAsync(Click);

        var (readStarted, releaseRead) = HoldNextReadAfterSaving(repository, cutting.Id);
        var save = page.Find(".sheet .btn-danger").ClickAsync(Click);
        try
        {
            await readStarted.WaitAsync(TimeSpan.FromSeconds(5));
            Assert.Empty(page.FindAll(".sheet #failed-note"));
            Assert.Empty(page.FindAll(".sheet .btn-danger"));
            Assert.Equal(1, (await PropagationStore.GetAsync(cutting.Id))!.FailedCount);
        }
        finally
        {
            releaseRead.TrySetResult();
        }
        await save;
    }

    [Fact]
    public async Task Giving_units_away_closes_the_sheet_before_reloading()
    {
        var cutting = await AddCuttingAsync("Coleus", PropagationStage.Rooted, change: p => p.InitialCount = 2);
        var page = PropagationPage(cutting.Id);
        var repository = (InMemoryPropagations)PropagationStore;
        await page.Find(".dock-stage").ClickAsync(Click);
        await page.FindAll(".sheet .btn-outline-secondary")
            .Single(button => button.TextContent.Trim() == "Gave some away")
            .ClickAsync(Click);

        var (readStarted, releaseRead) = HoldNextReadAfterSaving(repository, cutting.Id);
        var save = page.Find(".sheet .btn-primary").ClickAsync(Click);
        try
        {
            await readStarted.WaitAsync(TimeSpan.FromSeconds(5));
            Assert.Empty(page.FindAll(".sheet #gave-to"));
            Assert.Empty(page.FindAll(".sheet .btn-primary"));
            Assert.Equal(1, (await PropagationStore.GetAsync(cutting.Id))!.GivenAwayCount);
        }
        finally
        {
            releaseRead.TrySetResult();
        }
        await save;
    }

    private static (Task ReadStarted, TaskCompletionSource ReleaseRead) HoldNextReadAfterSaving(InMemoryPropagations repository, Guid id)
    {
        var readStarted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseRead = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        // The save reads the newest version first, and writes a copy of it
        var before = repository.Records[id];
        repository.BeforeGetAsync = async _ =>
        {
            if (ReferenceEquals(repository.Records[id], before))
                return;
            repository.BeforeGetAsync = null;
            readStarted.TrySetResult();
            await releaseRead.Task;
        };
        return (readStarted.Task, releaseRead);
    }
}
