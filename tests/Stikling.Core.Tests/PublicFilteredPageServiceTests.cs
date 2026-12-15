using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Sharing;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests;

/// <summary>What the app does with pages for part of the collection, and how a renamed tag reaches them.</summary>
public class PublicFilteredPageServiceTests
{
    private static readonly Guid Collection = Guid.NewGuid();
    private static readonly DateTimeOffset Now = new(2026, 12, 15, 12, 0, 0, TimeSpan.Zero);

    private readonly FakePublicPageServer server = new();
    private readonly FakePendingTagRenames renames = new();
    private readonly PublicPageService service;

    public PublicFilteredPageServiceTests()
    {
        var time = new FixedTime(Now);
        var timeline = new FakeTimelineRepository();
        var plants = new FakePlantRepository();
        var photos = new FakePhotoRepository();
        service = new PublicPageService(
            server,
            new PlantService(plants, timeline, time),
            new PropagationService(new FakePropagationRepository(), plants, timeline, new FakePropagationCareLogRepository(), new FakeCareLogRepository(), photos, time),
            new TimelineService(timeline, photos, new FakeMeasurementRepository(), time),
            renames,
            time);
    }

    [Fact]
    public async Task A_refresh_picks_up_the_pages_for_part_of_the_collection_while_the_whole_page_is_off()
    {
        await service.RefreshAsync(Collection);
        await service.TurnOnFilteredAsync(PublicPageFilterKind.Swap, null, "Europe/Copenhagen", "da");

        await service.RefreshAsync(Collection);

        Assert.True(service.Known);
        Assert.Null(service.Page);
        var page = Assert.Single(service.FilteredPages);
        Assert.Equal(PublicPageFilterKind.Swap, page.Filter!.Kind);
        Assert.True(service.AnyOn);
    }

    [Fact]
    public async Task Turning_one_on_tidies_the_name_and_a_page_with_no_name_is_not_sent()
    {
        await service.RefreshAsync(Collection);

        var empty = await service.TurnOnFilteredAsync(PublicPageFilterKind.Tag, "  ", null, "en");
        var made = await service.TurnOnFilteredAsync(PublicPageFilterKind.Genus, " hoya ", null, "en");

        Assert.False(empty.Ok);
        Assert.Equal(400, empty.Status);
        Assert.True(made.Ok);
        Assert.Equal("Hoya", made.Value!.Filter!.Value);
        Assert.Equal([made.Value], service.FilteredPages);
    }

    [Fact]
    public async Task Saving_one_leaves_the_others_and_the_whole_page_alone_and_never_asks_for_swap_or_wishlist()
    {
        server.Add();
        await service.RefreshAsync(Collection);
        var hoya = (await service.TurnOnFilteredAsync(PublicPageFilterKind.Genus, "Hoya", null, "en")).Value!;
        var swap = (await service.TurnOnFilteredAsync(PublicPageFilterKind.Swap, null, null, "en")).Value!;

        var saved = await service.UpdateFilteredAsync(hoya with { Title = "  My hoyas ", ShowSwap = true, ShowWishlist = true }, null, "en");

        Assert.True(saved.Ok);
        var sent = server.Updates.Single();
        Assert.Equal("My hoyas", sent.Title);
        Assert.False(sent.ShowSwap);
        Assert.False(sent.ShowWishlist);
        Assert.Equal(["My hoyas", null], service.FilteredPages.Select(p => p.Title));
        Assert.Equal(swap, service.FilteredPages[1]);
        Assert.NotNull(service.Page);
    }

    [Fact]
    public async Task Turning_one_off_leaves_the_others()
    {
        await service.RefreshAsync(Collection);
        var hoya = (await service.TurnOnFilteredAsync(PublicPageFilterKind.Genus, "Hoya", null, "en")).Value!;
        var swap = (await service.TurnOnFilteredAsync(PublicPageFilterKind.Swap, null, null, "en")).Value!;

        var off = await service.TurnOffFilteredAsync(hoya.Id);

        Assert.True(off.Ok);
        Assert.Equal([swap], service.FilteredPages);
    }

    [Fact]
    public async Task A_renamed_tag_reaches_its_page_at_once_when_the_server_answers()
    {
        await service.RefreshAsync(Collection);
        await service.TurnOnFilteredAsync(PublicPageFilterKind.Tag, "Rare", null, "en");

        await service.TagRenamedAsync("Rare", "Very rare");

        Assert.Equal("Very rare", service.FilteredPages.Single().Filter!.Value);
        Assert.Empty(renames.Kept);
    }

    [Fact]
    public async Task A_rename_made_offline_is_kept_and_sent_at_the_next_sync_in_order()
    {
        await service.RefreshAsync(Collection);
        await service.TurnOnFilteredAsync(PublicPageFilterKind.Tag, "Rare", null, "en");
        server.RenameFailsWith = 503;

        await service.TagRenamedAsync("Rare", "Very rare");
        await service.TagRenamedAsync("Very rare", "Treasure");

        Assert.Equal(2, renames.Kept.Count);
        Assert.Equal("Rare", service.FilteredPages.Single().Filter!.Value);

        server.RenameFailsWith = null;
        await service.RefreshAsync(Collection);

        Assert.Empty(renames.Kept);
        Assert.Equal([("Rare", "Very rare"), ("Very rare", "Treasure")], server.Renames.Select(r => (r.From, r.To)));
        Assert.Equal("Treasure", service.FilteredPages.Single().Filter!.Value);
    }

    [Fact]
    public async Task A_rename_the_server_turns_away_for_good_is_dropped()
    {
        await service.RefreshAsync(Collection);
        server.RenameFailsWith = 403;

        await service.TagRenamedAsync("Rare", "Very rare");

        Assert.Empty(renames.Kept);
    }

    [Fact]
    public async Task A_rename_before_the_collection_is_known_waits_for_the_first_sync()
    {
        await service.TagRenamedAsync("Rare", "Very rare");
        await service.TagRenamedAsync("Same", "Same");

        Assert.Equal([new RenamePageTagRequest("Rare", "Very rare", Now)], renames.Kept);
        Assert.Empty(server.Renames);

        await service.RefreshAsync(Collection);

        Assert.Single(server.Renames);
        Assert.Empty(renames.Kept);
    }
}
