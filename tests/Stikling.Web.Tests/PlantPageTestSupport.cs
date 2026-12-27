using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Away;
using Stikling.Core.Files;
using Stikling.Core.Care;
using Stikling.Core.Crosses;
using Stikling.Core.Feeds;
using Stikling.Core.Fields;
using Stikling.Core.Flowering;
using Stikling.Core.Leaves;
using Stikling.Core.Lights;
using Stikling.Core.Measurements;
using Stikling.Core.Moving;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.People;
using Stikling.Core.Pests;
using Stikling.Core.Photos;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Products;
using Stikling.Core.Promises;
using Stikling.Core.Problems;
using Stikling.Core.Propagations;
using Stikling.Core.Readings;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Sharing;
using Stikling.Core.Shelves;
using Stikling.Core.Settings;
using Stikling.Core.SoilMixes;
using Stikling.Core.Stock;
using Stikling.Core.Stocktake;
using Stikling.Core.Timeline;
using Stikling.Core.Wishlist;
using Stikling.Web.Services;
using PlantPage = Stikling.Web.Pages.PlantDetail;

namespace Stikling.Web.Tests;

/// <summary>
/// What a plant's page and its history need to be drawn without a browser: one plant in a room, the
/// repositories it reads, and the services the page and the components on it ask for. Everything
/// else answers with nothing, since a test checks what the page builds from what it was given.
/// </summary>
public abstract class PlantPageTestSupport : BunitContext, IAsyncLifetime
{
    private readonly InMemoryPlaces placeStore = new();
    private readonly InMemoryPlants plantStore = new();
    private readonly InMemoryPropagations propagationStore = new();
    private readonly InMemoryTimeline timelineStore = new() { Clock = Clock };
    private readonly InMemoryCareLogs careLogStore = new();
    private readonly InMemoryPestCases pestCaseStore = new();
    private readonly InMemoryPestTreatments pestTreatmentStore = new();
    private readonly InMemoryStocktakeEntries stocktakeStore = new();
    private readonly InMemorySeedLots seedLotStore = new();
    private readonly InMemoryGerminationTests germinationTestStore = new();
    private readonly InMemoryPromises promiseStore = new();
    private readonly InMemoryNameChecks nameCheckStore = new();
    private readonly InMemoryPhotos photoStore = new() { Clock = Clock };

    /// <summary>The clock the page gets: one fixed day, so "today" and "3 days ago" don't move between runs.</summary>
    protected static readonly TimeProvider Clock = new FixedTimeProvider(new DateTimeOffset(2026, 6, 15, 12, 0, 0, TimeSpan.Zero));

    protected static DateOnly Today => Clock.Today();

    protected PlantPageTestSupport()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;

        var pageScripts = JSInterop.SetupModule("./js/page.js");
        pageScripts.Mode = JSRuntimeMode.Loose;

        var photos = (IPhotoRepository)photoStore;
        var files = new DeviceFiles(JSInterop.JSRuntime);
        Services.AddSingleton(files);
        var settings = new SettingsService(EmptyRepository.Of<ISettingsRepository>());
        var photoService = new PhotoService(JSInterop.JSRuntime, photos, Clock);
        var names = new PlantNameService(new EmptyNameSource(), plantStore, propagationStore, settings,
            new EmptyDeviceLanguages());
        // The sync runner is only asked whether it is running, so what it is built from is never touched
        var sync = new SyncRunner(null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!,
            null!, null!, null!, null!, null!, null!, null!, Clock);
        var plantService = new PlantService(plantStore, timelineStore, Clock);
        var timelineService = new TimelineService(timelineStore, photos, EmptyRepository.Of<IMeasurementRepository>(), Clock);

        Services.AddScoped<ListFilterMemory>();
        Services.AddSingleton<IPlaceRepository>(placeStore);
        Services.AddSingleton<IPlantRepository>(plantStore);
        Services.AddSingleton<IPropagationRepository>(propagationStore);
        Services.AddSingleton<ITimelineRepository>(timelineStore);
        Services.AddSingleton<ICareLogRepository>(careLogStore);
        Services.AddSingleton<IPestCaseRepository>(pestCaseStore);
        Services.AddSingleton<IPestTreatmentRepository>(pestTreatmentStore);
        Services.AddSingleton(EmptyRepository.Of<IFeedRepository>());
        Services.AddSingleton(EmptyRepository.Of<IOwnCareKindRepository>());
        Services.AddSingleton(EmptyRepository.Of<ICareIntervalRepository>());
        Services.AddSingleton(EmptyRepository.Of<IPotRepository>());
        Services.AddSingleton(EmptyRepository.Of<ISoilMixRepository>());
        Services.AddSingleton(EmptyRepository.Of<IReceivedHistoryRepository>());
        Services.AddSingleton(EmptyRepository.Of<IFileRepository>());
        Services.AddSingleton(photos);
        Services.AddSingleton(settings);
        Services.AddSingleton(photoService);
        Services.AddSingleton(names);
        Services.AddSingleton(sync);
        Services.AddSingleton(plantService);
        Services.AddSingleton(timelineService);
        Services.AddSingleton(provider => new EntryEdits(timelineStore, timelineService, provider.GetRequiredService<MeasurementService>(), Clock));
        Services.AddSingleton(Clock);

        // These ask the provider for the address and for each other, so they are made when they are first
        // wanted, after everything is registered
        Services.AddSingleton(provider => new AccountService(JSInterop.JSRuntime,
            provider.GetRequiredService<NavigationManager>(), new DeviceFiles(JSInterop.JSRuntime),
            new AccountSettings(null, null, null)));
        Services.AddSingleton(provider => new CollectionsService(new DeviceFiles(JSInterop.JSRuntime),
            provider.GetRequiredService<AccountService>(), provider,
            new IndexedDbSyncStore(JSInterop.JSRuntime), provider.GetRequiredService<NavigationManager>(),
            JSInterop.JSRuntime));
        Services.AddSingleton(provider => new IdentificationService(JSInterop.JSRuntime,
            new DeviceFiles(JSInterop.JSRuntime), provider.GetRequiredService<AccountService>(),
            new AccountSettings(null, null, null), photoService, sync, names));
        Services.AddSingleton(provider => new SubjectPhotos(photoService, timelineService, plantStore, propagationStore,
            provider.GetRequiredService<CollectionsService>()));

        Services.AddSingleton(new RoomService(placeStore, plantStore, propagationStore));

        Services.AddSingleton<IStocktakeRepository>(stocktakeStore);
        Services.AddSingleton(provider => new StocktakeService(stocktakeStore, plantStore, photos,
            provider.GetRequiredService<RoomService>(), Clock));
        Services.AddSingleton(new MovingService(placeStore, plantStore, propagationStore, timelineStore, Clock));
        Services.AddSingleton(new CoverPhotos(photos));
        Services.AddSingleton(new CrossService(EmptyRepository.Of<ICrossRepository>(), seedLotStore,
            germinationTestStore, plantStore, propagationStore));
        // Promises are handed over through the same Gave some away and plant status the pages use, so the
        // service gets the stores a test saves in and the count it writes is the one the page reads
        Services.AddSingleton<IPromiseRepository>(promiseStore);
        Services.AddSingleton(new PromiseService(promiseStore, propagationStore, plantStore, seedLotStore,
            EmptyRepository.Of<IPollenRepository>(), timelineStore,
            EmptyRepository.Of<IPropagationCareLogRepository>(), careLogStore, photos, settings, Clock));
        Services.AddSingleton(new FloweringService(EmptyRepository.Of<IFloweringMarkRepository>(), timelineStore, Clock));
        Services.AddSingleton(new LeafService(EmptyRepository.Of<ILeafRepository>(), timelineStore, Clock));
        var problems = new ProblemService(EmptyRepository.Of<IProblemRepository>(),
            EmptyRepository.Of<IProblemUpdateRepository>(), timelineStore, Clock);
        Services.AddSingleton(problems);
        Services.AddSingleton(new PestFoundService(pestCaseStore, timelineStore, Clock));
        Services.AddSingleton(new PotService(EmptyRepository.Of<IPotRepository>(), plantStore, photos, propagationStore));
        Services.AddSingleton(new SoilBatchService(EmptyRepository.Of<ISoilBatchRepository>(),
            EmptyRepository.Of<IBatchMixingRepository>(), EmptyRepository.Of<ISoilMixRepository>(),
            EmptyRepository.Of<ISupplyRepository>(), StockService(), Clock));
        Services.AddSingleton(new SellerService(new EmptySellers(), plantStore, propagationStore));
        Services.AddSingleton(new OwnFieldService(EmptyRepository.Of<IOwnFieldRepository>(), plantStore));
        Services.AddSingleton(new NameNoteService(EmptyRepository.Of<INameNoteRepository>(), names));
        Services.AddSingleton<INameCheckRepository>(nameCheckStore);
        Services.AddSingleton(new NameCheckService(nameCheckStore, plantStore, photos, Clock));
        Services.AddSingleton(provider => new DictionaryService(names, plantStore, propagationStore,
            EmptyRepository.Of<IWishRepository>(),
            provider.GetRequiredService<NameNoteService>()));
        Services.AddSingleton(EmptyRepository.Of<IFirstRootSource>());
        Services.AddSingleton(new PlantCareService(EmptyRepository.Of<IPlantCareSource>()));
        Services.AddSingleton(new PlantRegionService(EmptyRepository.Of<IPlantRegionSource>()));
        Services.AddSingleton(new GrowLightService(EmptyRepository.Of<IGrowLightRepository>()));
        Services.AddSingleton(new AwayService(EmptyRepository.Of<IAwayStretchRepository>()));
        Services.AddSingleton(new PlaceReadingService(EmptyRepository.Of<IPlaceReadingRepository>(), placeStore));
        Services.AddSingleton(new GooglePhotosService(JSInterop.JSRuntime, new GoogleSettings(null), settings));
        Services.AddSingleton(new CameraService(JSInterop.JSRuntime, photoService));
        Services.AddSingleton(new PageScripts(JSInterop.JSRuntime));
        Services.AddSingleton(new TimelapseService(JSInterop.JSRuntime, files));
        Services.AddSingleton(new ShareCardService(JSInterop.JSRuntime, files));
        Services.AddSingleton(new BackupFolder(JSInterop.JSRuntime));
        Services.AddSingleton(new PhotoMarkupService(EmptyRepository.Of<IPhotoMarkupRepository>()));
        Services.AddSingleton(new ShareLinkService(EmptyRepository.Of<IShareLinkServer>()));
        Services.AddSingleton(provider => new PublicPageService(EmptyRepository.Of<IPublicPageServer>(), plantService,
            provider.GetRequiredService<PropagationService>(), timelineService));
        Services.AddSingleton(provider => new PhotoMetadataCache(photos, sync,
            new BackupService(new IndexedDb(JSInterop.JSRuntime), photoService,
                provider.GetRequiredService<AttachmentService>(), sync, files, new BackupFolder(JSInterop.JSRuntime),
                provider.GetRequiredService<CollectionsService>(), Clock),
            new IndexedDb(JSInterop.JSRuntime)));
        Services.AddSingleton(new AttachmentService(JSInterop.JSRuntime, new FileService(EmptyRepository.Of<IFileRepository>(), Clock)));
        Services.AddSingleton(new FileService(EmptyRepository.Of<IFileRepository>(), Clock));
        Services.AddSingleton(provider => new AttachmentActions(provider.GetRequiredService<AttachmentService>(), sync));
        Services.AddSingleton(new MeasurementService(EmptyRepository.Of<IMeasurementRepository>(),
            EmptyRepository.Of<IOwnMeasureKindRepository>(), timelineStore, Clock));
        Services.AddSingleton(new ShelfService(EmptyRepository.Of<IPhotoMarkRepository>(), photos, plantStore,
            propagationStore, placeStore));
        Services.AddSingleton(new MentionService(timelineStore, plantStore, propagationStore, pestCaseStore,
            pestTreatmentStore, EmptyRepository.Of<IPotRepository>(), Clock));
        Services.AddSingleton(new PropagationService(propagationStore, plantStore, timelineStore,
            EmptyRepository.Of<IPropagationCareLogRepository>(), careLogStore, photos, Clock));
        Services.AddSingleton(new PestCount(pestCaseStore, plantStore, problems));
        Services.AddSingleton(new RecordNames(plantStore, propagationStore, placeStore, new EmptySellers(),
            EmptyRepository.Of<IPotRepository>(), EmptyRepository.Of<ISoilMixRepository>(), EmptyRepository.Of<ISoilBatchRepository>(),
            EmptyRepository.Of<IFeedRepository>(), EmptyRepository.Of<ITreatmentRecipeRepository>(), EmptyRepository.Of<IProductRepository>(),
            EmptyRepository.Of<IPollenRepository>(), EmptyRepository.Of<ICrossRepository>(), EmptyRepository.Of<IOwnCareKindRepository>(),
            EmptyRepository.Of<IOwnFieldRepository>(), EmptyRepository.Of<IOwnMeasureKindRepository>()));

        this.AddTileServices();

        // The tile services register an empty photo repository after the test's own, so the photos of the
        // test are put back for the page, which asks for them by their interface
        Services.AddSingleton<IPhotoRepository>(photoStore);
    }

    public Task InitializeAsync() => Task.CompletedTask;

    Task IAsyncLifetime.DisposeAsync() => DisposeAsync().AsTask();

    /// <summary>Every plant, as the page saves them.</summary>
    protected InMemoryPlants PlantStore => plantStore;

    /// <summary>The history of the test.</summary>
    protected InMemoryTimeline TimelineStore => timelineStore;

    /// <summary>The pest cases of the test.</summary>
    protected InMemoryPestCases PestCaseStore => pestCaseStore;

    /// <summary>The stocktake answers of the test.</summary>
    protected InMemoryStocktakeEntries StocktakeStore => stocktakeStore;

    /// <summary>The seed lots of the test.</summary>
    protected InMemorySeedLots SeedLotStore => seedLotStore;

    /// <summary>The germination tests of the test's seed lots.</summary>
    protected InMemoryGerminationTests GerminationTestStore => germinationTestStore;

    /// <summary>The promises of the test.</summary>
    protected InMemoryPromises PromiseStore => promiseStore;

    /// <summary>The checks of a plant's unsure name, as the page adds them.</summary>
    protected InMemoryNameChecks NameCheckStore => nameCheckStore;

    /// <summary>The photos of the test, which are the evidence a name check can keep.</summary>
    protected InMemoryPhotos PhotoStore => photoStore;

    /// <summary>A player with full rights, so every action on the page shows.</summary>
    protected static MemberAccess Editor => MemberAccess.Full(Guid.NewGuid());

    /// <summary>The page of a plant, as someone with this role sees it.</summary>
    protected IRenderedComponent<PlantPage> PlantPage(Guid id, MemberAccess? access = null) =>
        Render<PlantPage>(parameters =>
        {
            parameters.Add(page => page.Id, id);
            parameters.AddCascadingValue(access ?? Editor);
        });

    /// <summary>A room with a plant in it, which is all a page needs to draw.</summary>
    protected async Task<Plant> AddPlantAsync(string nickname, NameQualifier? qualifier = null)
    {
        var room = new Place { Name = "Living room" };
        await placeStore.SaveAsync(room);
        var plant = new Plant
        {
            Nickname = nickname,
            Genus = "Monstera",
            Species = "deliciosa",
            NameQualifier = qualifier,
            PlaceId = room.Id
        };
        await plantStore.SaveAsync(plant);
        return plant;
    }

    /// <summary>A plant that died, so it is no longer in the collection.</summary>
    protected async Task<Plant> AddGonePlantAsync(string nickname)
    {
        var plant = await AddPlantAsync(nickname);
        plant.Status = PlantStatus.Died;
        await plantStore.SaveAsync(plant);
        return plant;
    }

    /// <summary>An open pest case on the plant, started a few days ago.</summary>
    protected async Task<PestCase> AddPestCaseAsync(Plant plant, Pest pest = Pest.SpiderMites, int startedDaysAgo = 3)
    {
        var pestCase = new PestCase
        {
            Pest = pest,
            StartedOn = Today.AddDays(-startedDaysAgo),
            Status = PestCaseStatus.Active,
            Scope = PestScope.PickedPlants,
            PlantIds = [plant.Id],
            FoundOnPlantIds = [plant.Id]
        };
        await pestCaseStore.SaveAsync(pestCase);
        return pestCase;
    }

    /// <summary>A line the app wrote itself, of the kind a move or a pot change leaves behind.</summary>
    protected async Task<TimelineEntry> AddChangeAsync(Plant plant, string text, int daysAgo = 1)
    {
        var entry = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            Kind = TimelineKind.Change,
            OccurredAt = new DateTimeOffset(Today.AddDays(-daysAgo).ToDateTime(TimeOnly.MinValue), TimeSpan.Zero),
            Text = text
        };
        await timelineStore.AddAsync(entry);
        return entry;
    }

    /// <summary>A note someone wrote, which can still be changed.</summary>
    protected async Task<TimelineEntry> AddNoteAsync(Plant plant, string text, int daysAgo = 1)
    {
        var entry = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            Kind = TimelineKind.Note,
            OccurredAt = new DateTimeOffset(Today.AddDays(-daysAgo).ToDateTime(TimeOnly.MinValue), TimeSpan.Zero),
            Text = text
        };
        await timelineStore.AddAsync(entry);
        return entry;
    }

    private StockService StockService() =>
        new(EmptyRepository.Of<ISupplyRepository>(), EmptyRepository.Of<ISupplyEntryRepository>(),
            EmptyRepository.Of<IShoppingItemRepository>(), EmptyRepository.Of<IProductRepository>(),
            EmptyRepository.Of<IPotRepository>(), Clock);

    /// <summary>The names file with nothing in it, so no lookup finds anything to show.</summary>
    private sealed class EmptyNameSource : IPlantNameSource
    {
        public Task<PlantNameData> LoadAsync() => Task.FromResult(PlantNameData.Empty);

        public Task<EverydayNameData> LoadEverydayAsync(string language) => Task.FromResult(EverydayNameData.Empty);
    }

    /// <summary>A device that reads English only.</summary>
    private sealed class EmptyDeviceLanguages : IDeviceLanguages
    {
        public Task<IReadOnlyList<string>> GetAsync() => Task.FromResult<IReadOnlyList<string>>(["en-GB"]);
    }

    /// <summary>A collection with no sellers in it, which the page reads as an empty list rather than nothing at all.</summary>
    private sealed class EmptySellers : ISellerRepository
    {
        public Task<bool> AddAdoptedAsync(Seller item) => throw new NotSupportedException();

        public Task<SellerList> GetSellersAsync() => Task.FromResult(SellerList.None);

        public Task SaveAsync(Seller seller) => Task.CompletedTask;

        public Task DeleteAsync(Guid id) => Task.CompletedTask;
    }
}

/// <summary>The stocktake answers of a test, kept in memory like the other stores.</summary>
public sealed class InMemoryStocktakeEntries : IStocktakeRepository
{
    public Dictionary<Guid, StocktakeEntry> Entries { get; } = [];

    public Task<IReadOnlyList<StocktakeEntry>> GetAllAsync() =>
        Task.FromResult<IReadOnlyList<StocktakeEntry>>(Entries.Values.Where(e => !e.IsDeleted).ToList());

    public Task<StocktakeEntry?> GetAsync(Guid id) =>
        Task.FromResult(Entries.TryGetValue(id, out var entry) && !entry.IsDeleted ? entry : null);

    public Task SaveAsync(StocktakeEntry entry)
    {
        if (entry.Validate(new DateOnly(2100, 1, 1)).Count > 0)
            throw new InvalidOperationException("Invalid stocktake entry");
        if (entry.CreatedAt == default)
            entry.CreatedAt = DateTimeOffset.UtcNow;
        entry.UpdatedAt = DateTimeOffset.UtcNow;
        Entries[entry.Id] = entry;
        return Task.CompletedTask;
    }

    public Task DeleteAsync(Guid id)
    {
        if (Entries.TryGetValue(id, out var entry))
            entry.DeletedAt = DateTimeOffset.UtcNow;
        return Task.CompletedTask;
    }
}

/// <summary>The seed lots of a test.</summary>
public sealed class InMemorySeedLots : InMemoryRecords<SeedLot>, ISeedLotRepository;

/// <summary>The promises of a test.</summary>
public sealed class InMemoryPromises : InMemoryRecords<Promise>, IPromiseRepository;

/// <summary>The germination tests of a test, checked and dated on save like the app does.</summary>
public sealed class InMemoryGerminationTests : IGerminationTestRepository
{
    private DateTimeOffset clock = new(2026, 1, 1, 12, 0, 0, TimeSpan.Zero);

    public Dictionary<Guid, GerminationTest> Tests { get; } = [];

    /// <summary>When set, the next save or delete fails with this message, like a storage error would.</summary>
    public string? FailNextWith { get; set; }

    private void FailIfAsked()
    {
        if (FailNextWith is { } message)
        {
            FailNextWith = null;
            throw new InvalidOperationException(message);
        }
    }

    public Task<IReadOnlyList<GerminationTest>> GetAllAsync() =>
        Task.FromResult<IReadOnlyList<GerminationTest>>(Tests.Values.Where(t => !t.IsDeleted).ToList());

    public Task<GerminationTest?> GetAsync(Guid id) =>
        Task.FromResult(Tests.TryGetValue(id, out var test) && !test.IsDeleted ? test : null);

    public Task SaveAsync(GerminationTest test)
    {
        FailIfAsked();
        if (test.Validate(new DateOnly(2100, 1, 1)).Count > 0)
            throw new InvalidOperationException("Invalid germination test");
        // Each save a second after the last, so tests of the same day keep the order they were made in
        clock = clock.AddSeconds(1);
        if (test.CreatedAt == default)
            test.CreatedAt = clock;
        test.UpdatedAt = clock;
        Tests[test.Id] = test;
        return Task.CompletedTask;
    }

    public Task DeleteAsync(Guid id)
    {
        FailIfAsked();
        if (Tests.TryGetValue(id, out var test))
            test.DeletedAt = DateTimeOffset.UtcNow;
        return Task.CompletedTask;
    }
}

/// <summary>The checks of a plant's unsure name, stamped and checked on save like the app does.</summary>
public sealed class InMemoryNameChecks : INameCheckRepository
{
    private DateTimeOffset clock = new(2026, 1, 1, 12, 0, 0, TimeSpan.Zero);

    public Dictionary<Guid, NameCheck> Checks { get; } = [];

    /// <summary>When set, the next save fails with this message, like a storage error would.</summary>
    public string? FailNextWith { get; set; }

    /// <summary>How many times the checks were read, so a test can wait for a panel that draws nothing to finish loading.</summary>
    public int Reads { get; private set; }

    public Task<IReadOnlyList<NameCheck>> GetAllAsync()
    {
        Reads++;
        return Task.FromResult<IReadOnlyList<NameCheck>>([.. Checks.Values.Where(check => !check.IsDeleted)]);
    }

    public Task<NameCheck?> GetAsync(Guid id) =>
        Task.FromResult(Checks.TryGetValue(id, out var check) && !check.IsDeleted ? check : null);

    public Task SaveAsync(NameCheck check)
    {
        if (FailNextWith is { } message)
        {
            FailNextWith = null;
            throw new InvalidOperationException(message);
        }
        if (check.Validate(new DateOnly(2100, 1, 1)).Count > 0)
            throw new InvalidOperationException("Invalid name check");
        // Each save a second after the last, so two checks of the same day keep the order they were made in
        clock = clock.AddSeconds(1);
        if (check.CreatedAt == default)
            check.CreatedAt = clock;
        check.UpdatedAt = clock;
        Checks[check.Id] = check;
        return Task.CompletedTask;
    }

    public Task DeleteAsync(Guid id)
    {
        if (Checks.TryGetValue(id, out var check))
            check.DeletedAt = DateTimeOffset.UtcNow;
        return Task.CompletedTask;
    }
}
