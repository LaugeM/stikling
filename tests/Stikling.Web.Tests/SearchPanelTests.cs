using Bunit;

using Microsoft.Extensions.DependencyInjection;

using Stikling.Core.Measurements;
using Stikling.Core.Care;

using Stikling.Core.Fields;

using Stikling.Core.Feeds;

using Stikling.Core.Names;

using Stikling.Core.People;

using Stikling.Core.Pests;

using Stikling.Core.Plants;

using Stikling.Core.Pots;

using Stikling.Core.Products;

using Stikling.Core.Problems;

using Stikling.Core.Propagations;

using Stikling.Core.Rooms;

using Stikling.Core.Search;

using Stikling.Core.Settings;

using Stikling.Core.SoilMixes;
using Stikling.Core.Sync;

using Stikling.Core.Wishlist;

using Stikling.Web.Components;

using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>The search box and its results, with the services it asks for: the stores in memory, and the
/// name files and device languages answered with nothing.</summary>
public class SearchPanelTests : RoomMapTestSupport
{
    public SearchPanelTests()
    {
        var searchJs = JSInterop.SetupModule("./js/search.js");
        searchJs.Mode = JSRuntimeMode.Loose;
        searchJs.SetupModule("attach", _ => true).Mode = JSRuntimeMode.Loose;

        // Registered as factories, since the base class has already built part of the provider
        Services.AddSingleton(sp => new PlantNameService(new EmptyNameSource(), PlantStore, PropagationStore,
            sp.GetRequiredService<SettingsService>(), new EnglishDeviceLanguages()));
        Services.AddSingleton(sp => new SearchService(PlantStore, PropagationStore, TimelineStore, CareLogStore,
            CuttingLogStore, EmptyRepository.Of<IProblemRepository>(), EmptyRepository.Of<IProblemUpdateRepository>(),
            PestCaseStore, PestTreatmentStore, EmptyRepository.Of<ITreatmentRecipeRepository>(),
            EmptyRepository.Of<IWishRepository>(), EmptyRepository.Of<IPotRepository>(),
            EmptyRepository.Of<ISoilMixRepository>(), EmptyRepository.Of<IFeedRepository>(),
            EmptyRepository.Of<IProductRepository>(), PlaceStore, EmptyRepository.Of<IOwnCareKindRepository>(),
            EmptyRepository.Of<IOwnFieldRepository>(),
            EmptyRepository.Of<IMeasurementRepository>(), EmptyRepository.Of<IOwnMeasureKindRepository>(), Clock));
        Services.AddSingleton(sp => new NameNoteService(EmptyRepository.Of<INameNoteRepository>(),
            sp.GetRequiredService<PlantNameService>()));
        Services.AddSingleton(sp => new DictionaryService(sp.GetRequiredService<PlantNameService>(), PlantStore,
            PropagationStore, EmptyRepository.Of<IWishRepository>(), sp.GetRequiredService<NameNoteService>()));
        Services.AddScoped(_ => new DeviceFiles(JSInterop.JSRuntime));
        Services.AddSingleton(new AccountSettings(null, null, null));
        Services.AddScoped<AccountService>();
    }

    [Fact]
    public void The_apps_own_pages_come_first_and_backup_finds_the_backup_page()
    {
        var panel = Render<SearchPanel>(parameters => parameters
            .Add(page => page.InitialQuery, "backup")
            .AddCascadingValue(MemberAccess.Full(Guid.Empty)));

        panel.WaitForAssertion(() =>
        {
            Assert.Contains("In the app", panel.Find("#group-pages").TextContent);
            var section = panel.Find("section[aria-labelledby='group-pages']");
            var row = section.QuerySelectorAll("a.search-page").Single(link => link.GetAttribute("href") == "backup");
            Assert.Contains("Backup and storage", row.TextContent);
        });
    }

    [Fact]
    public void An_empty_box_lists_everything_in_the_app()
    {
        var panel = Render<SearchPanel>(parameters => parameters
            .AddCascadingValue(MemberAccess.Full(Guid.Empty)));

        panel.WaitForAssertion(() =>
        {
            Assert.Contains("Everything in the app", panel.Find("#all-pages-title").TextContent);
            Assert.NotNull(panel.Find("#all-pages-title ~ ul a[href='backup']"));
        });
    }

    [Fact]
    public async Task With_a_bad_record_the_dictionary_and_everyday_names_stay_and_only_pages_that_open_are_links()
    {
        var plant = Guid.NewGuid();
        var browser = new UnreadableRecordTests.Browser();
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{plant}}","genus":"Hoya","species":"carnosa"}""",
            $$"""{"id":"{{Guid.NewGuid()}}","createdAt":"some day"}""");
        browser.Store(RecordKinds.Wishes.Name, $$"""{"id":"{{Guid.NewGuid()}}","genus":"Hoya","species":"kerrii"}""");
        browser.Store(RecordKinds.Pots.Name, $$"""{"id":"{{Guid.NewGuid()}}","name":"Hoya pot"}""");
        Services.AddScoped(_ => new IndexedDb(browser));
        Services.AddScoped<IPlantRepository, IndexedDbPlantRepository>();
        Services.AddScoped(sp => new PlantNameService(new HoyaNames(), sp.GetRequiredService<IPlantRepository>(), PropagationStore,
            new SettingsService(EmptyRepository.Of<ISettingsRepository>()), new EnglishDeviceLanguages()));
        Services.AddScoped(sp =>
        {
            var db = sp.GetRequiredService<IndexedDb>();
            return new SearchService(sp.GetRequiredService<IPlantRepository>(), PropagationStore, TimelineStore, CareLogStore,
                CuttingLogStore, EmptyRepository.Of<IProblemRepository>(), EmptyRepository.Of<IProblemUpdateRepository>(),
                PestCaseStore, PestTreatmentStore, EmptyRepository.Of<ITreatmentRecipeRepository>(),
                new IndexedDbWishRepository(db, Clock), new IndexedDbPotRepository(db, Clock),
                EmptyRepository.Of<ISoilMixRepository>(), EmptyRepository.Of<IFeedRepository>(),
                EmptyRepository.Of<IProductRepository>(), PlaceStore, EmptyRepository.Of<IOwnCareKindRepository>(),
                EmptyRepository.Of<IOwnFieldRepository>(),
                EmptyRepository.Of<IMeasurementRepository>(), EmptyRepository.Of<IOwnMeasureKindRepository>(), Clock);
        });
        Services.AddScoped(sp => new NameNoteService(EmptyRepository.Of<INameNoteRepository>(), sp.GetRequiredService<PlantNameService>()));
        Services.AddScoped(sp => new DictionaryService(sp.GetRequiredService<PlantNameService>(), sp.GetRequiredService<IPlantRepository>(),
            PropagationStore, EmptyRepository.Of<IWishRepository>(), sp.GetRequiredService<NameNoteService>()));

        var panel = Render<SearchPanel>(parameters => parameters
            .Add(page => page.InitialQuery, "waxflower")
            .AddCascadingValue(MemberAccess.Full(Guid.Empty)));
        // Found by its everyday name, which only the names file knows
        panel.WaitForAssertion(() => Assert.NotEmpty(panel.FindAll($"a[href='plants/{plant}']")));

        await panel.Find("input").InputAsync(new Microsoft.AspNetCore.Components.ChangeEventArgs { Value = "Hoya" });
        panel.WaitForAssertion(() =>
        {
            Assert.Contains("Some records are missing", panel.Markup);
            Assert.Contains("Results without a link", panel.Markup);
            Assert.NotEmpty(panel.FindAll($"a[href='plants/{plant}']"));
            Assert.Contains(panel.FindAll("div.item-card"), row => row.TextContent.Contains("Hoya kerrii"));
            Assert.Contains(panel.FindAll("div.item-card"), row => row.TextContent.Contains("Hoya pot"));
            Assert.NotEmpty(panel.FindAll("#group-dictionary"));
        });
        Assert.Empty(browser.Written);
    }

    private sealed class HoyaNames : IPlantNameSource
    {
        public Task<PlantNameData> LoadAsync() => Task.FromResult(PlantNameData.Empty with { Genera = [new GenusNames { Name = "Hoya", Species = ["carnosa", "kerrii"] }] });

        public Task<EverydayNameData> LoadEverydayAsync(string language) => Task.FromResult(EverydayNameData.Empty with { Plants = [new("Hoya", "carnosa", null, ["Waxflower"])] });
    }

    private sealed class EmptyNameSource : IPlantNameSource
    {
        public Task<PlantNameData> LoadAsync() => Task.FromResult(PlantNameData.Empty);

        public Task<EverydayNameData> LoadEverydayAsync(string language) => Task.FromResult(EverydayNameData.Empty);
    }

    private sealed class EnglishDeviceLanguages : IDeviceLanguages
    {
        public Task<IReadOnlyList<string>> GetAsync() => Task.FromResult<IReadOnlyList<string>>(["en-GB"]);
    }
}
