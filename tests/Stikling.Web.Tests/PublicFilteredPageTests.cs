using Bunit;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Sharing;
using Stikling.Core.Timeline;
using Stikling.Web.Components;
using Stikling.Web.Pages;

namespace Stikling.Web.Tests;

/// <summary>What the app shows of pages for part of the collection.</summary>
public class PublicFilteredPageTests : BunitContext
{
    private static readonly PublicPageInfo HoyaPage = new(
        Guid.NewGuid(), "https://share.example/abc", null, null, null, null, PublicPageLayout.Shelves, PublicPageOrder.Newest,
        true, false, false, false, false, "en", DateTimeOffset.UnixEpoch, Filter: new PublicPageFilter(PublicPageFilterKind.Genus, "Hoya"));

    private async Task<PublicPageService> PagesAsync(PublicPageInfo? whole, params PublicPageInfo[] parts)
    {
        var service = new PublicPageService(new OnlyGets(whole, parts), null!, null!, null!);
        await service.RefreshAsync(Guid.NewGuid());
        Services.AddSingleton(service);
        return service;
    }

    [Fact]
    public async Task The_switch_in_a_plants_details_shows_while_only_a_page_for_part_of_the_collection_is_on()
    {
        await PagesAsync(null, HoyaPage);

        var row = Render<PublicPageHideRow>(p => p.Add(r => r.Subject, new Plant { Nickname = "Carnosa", Genus = "Hoya" }));

        Assert.NotNull(row.Find("input[role=switch]"));
    }

    [Fact]
    public async Task The_switch_is_not_there_while_no_public_page_is_on()
    {
        await PagesAsync(null);

        var row = Render<PublicPageHideRow>(p => p.Add(r => r.Subject, new Plant { Nickname = "Carnosa" }));

        Assert.Empty(row.FindAll("input"));
    }

    [Fact]
    public void What_a_page_shows_now_is_counted_from_the_plants_on_the_device()
    {
        var plants = new[] { new Plant { Genus = "Hoya" }, new Plant { Genus = "hoya" }, new Plant { Genus = "Monstera" } };
        var cuttings = new[] { new Propagation { Genus = "Hoya", StartedOn = new DateOnly(2026, 12, 1) } };
        var filter = HoyaPage.Filter!;

        Assert.Equal("Shows 2 plants and 1 cutting now.", PublicFilteredPage.ShowsNow(filter, plants, cuttings));
        Assert.Equal("Shows 2 plants now.", PublicFilteredPage.ShowsNow(filter, plants, cuttings, HoyaPage with { ShowPropagations = false }));
        Assert.Equal("Shows 1 cutting now.", PublicFilteredPage.ShowsNow(filter, [], cuttings));
        Assert.StartsWith("Nothing in your collection fits it", PublicFilteredPage.ShowsNow(new PublicPageFilter(PublicPageFilterKind.Swap), plants, cuttings));
    }

    [Fact]
    public void A_page_is_called_by_what_it_shows()
    {
        Assert.Equal("Genus Hoya", PublicFilteredPage.FilterName(new PublicPageFilter(PublicPageFilterKind.Genus, "Hoya")));
        Assert.Equal("Tag Rare", PublicFilteredPage.FilterName(new PublicPageFilter(PublicPageFilterKind.Tag, "Rare")));
        Assert.Equal("Up for swap", PublicFilteredPage.FilterName(new PublicPageFilter(PublicPageFilterKind.Swap)));
    }

    [Fact]
    public async Task Renaming_a_tag_with_a_filtered_page_shows_the_rename_hint()
    {
        var rarePage = HoyaPage with { Id = Guid.NewGuid(), Filter = new PublicPageFilter(PublicPageFilterKind.Tag, "Rare") };
        await PagesAsync(null, rarePage);

        var plants = new FakePlants([new Plant { Nickname = "Carnosa", Tags = ["Rare", "Variegated"] }]);
        Services.AddSingleton<IPlantRepository>(plants);
        Services.AddSingleton(new PlantService(plants, EmptyRepository.Of<ITimelineRepository>(), TimeProvider.System));
        ComponentFactories.AddStub<ReloadOnSync>();

        var page = Render<Tags>();
        var rows = page.FindAll("li");
        Assert.Equal(2, rows.Count);

        // Clicking Rename on "Rare" shows the hint
        rows[0].QuerySelector("button")!.Click();
        Assert.Contains("Pages for this tag will follow the new name.", page.Markup);

        // Clicking Rename on "Variegated" does not show the hint
        page.FindAll("li")[1].QuerySelector("button")!.Click();
        Assert.DoesNotContain("Pages for this tag will follow the new name.", page.Markup);
    }

    private sealed class FakePlants(IReadOnlyList<Plant> items) : IPlantRepository
    {
        public Task<IReadOnlyList<Plant>> GetAllAsync() => Task.FromResult(items);
        public Task<Plant?> GetAsync(Guid id) => Task.FromResult(items.FirstOrDefault(p => p.Id == id));
        public Task SaveAsync(Plant item) => Task.CompletedTask;
        public Task DeleteAsync(Guid id) => Task.CompletedTask;
        public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(false);
    }

    // A server that only answers which pages are on
    private sealed class OnlyGets(PublicPageInfo? whole, IReadOnlyList<PublicPageInfo> parts) : IPublicPageServer
    {
        public Task<ShareOutcome<PublicPageInfo?>> GetAsync(Guid collectionId) => Task.FromResult(ShareOutcome<PublicPageInfo?>.Success(whole));

        public Task<ShareOutcome<IReadOnlyList<PublicPageInfo>>> GetFilteredAsync(Guid collectionId) =>
            Task.FromResult(ShareOutcome<IReadOnlyList<PublicPageInfo>>.Success(parts));

        public Task<ShareOutcome<PublicPageInfo>> TurnOnAsync(Guid collectionId, TurnOnPublicPageRequest request) => throw new NotSupportedException();
        public Task<ShareOutcome<PublicPageInfo>> UpdateAsync(Guid collectionId, UpdatePublicPageRequest request) => throw new NotSupportedException();
        public Task<ShareOutcome<PublicPageInfo>> SetNameAsync(Guid collectionId, SetPublicPageNameRequest request) => throw new NotSupportedException();
        public Task<ShareOutcome<bool>> TurnOffAsync(Guid collectionId) => throw new NotSupportedException();
        public Task<ShareOutcome<PublicPageInfo>> TurnOnFilteredAsync(Guid collectionId, TurnOnFilteredPageRequest request) => throw new NotSupportedException();
        public Task<ShareOutcome<PublicPageInfo>> UpdateFilteredAsync(Guid collectionId, Guid pageId, UpdatePublicPageRequest request) => throw new NotSupportedException();
        public Task<ShareOutcome<bool>> TurnOffFilteredAsync(Guid collectionId, Guid pageId) => throw new NotSupportedException();
        public Task<ShareOutcome<int>> RenameTagAsync(Guid collectionId, RenamePageTagRequest request) => throw new NotSupportedException();
    }
}
