using System.Globalization;
using Microsoft.AspNetCore.Components.Web;
using Microsoft.AspNetCore.Components.WebAssembly.Hosting;
using Microsoft.Extensions.Logging;
using Microsoft.JSInterop;
using Stikling.Core.Away;
using Stikling.Core.Crosses;
using Stikling.Core.Care;
using Stikling.Core.Compare;
using Stikling.Core.Examples;
using Stikling.Core.Feeds;
using Stikling.Core.Files;
using Stikling.Core.Fields;
using Stikling.Core.Flowering;
using Stikling.Core.Wishlist;
using Stikling.Core.Import;
using Stikling.Core.Lights;
using Stikling.Core.Measurements;
using Stikling.Core.Readings;
using Stikling.Core.Names;
using Stikling.Core.Photos;
using Stikling.Core.Pests;
using Stikling.Core.Problems;
using Stikling.Core.Promises;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Products;
using Stikling.Core.SoilMixes;
using Stikling.Core.Stock;
using Stikling.Core.Stocktake;
using Stikling.Core.Propagations;
using Stikling.Core.Moving;
using Stikling.Core.Rooms;
using Stikling.Core.Search;
using Stikling.Core.Shelves;
using Stikling.Core.Leaves;
using Stikling.Core.Orders;
using Stikling.Core.Sellers;
using Stikling.Core.Settings;
using Stikling.Core.Sharing;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;
using Stikling.Core.Today;
using Stikling.Web;
using Stikling.Web.Services;

// English until the language is worked out below, once the host exists. English keeps en-GB, so dates
// read the way they always have and not the way the browser's language writes them
SetCulture(AppLanguages.English);

var builder = WebAssemblyHostBuilder.CreateDefault(args);
builder.RootComponents.Add<App>("#app");
builder.RootComponents.Add<HeadOutlet>("head::after");

builder.Services.AddSingleton(TimeProvider.System);
builder.Services.AddScoped(_ => new HttpClient { BaseAddress = new Uri(builder.HostEnvironment.BaseAddress) });
builder.Services.AddScoped<ThemeService>();
builder.Services.AddScoped<LookService>();
builder.Services.AddScoped<ScreenAwake>();
builder.Services.AddScoped<Announcer>();
builder.Services.AddScoped<LanguageService>();
builder.Services.AddScoped<DisplayPreferences>();
builder.Services.AddScoped<IAppLanguage>(services => services.GetRequiredService<LanguageService>());
builder.Services.AddScoped<IndexedDbReadCache>();
builder.Services.AddScoped<IndexedDb>();
builder.Services.AddScoped<Stikling.Core.Sync.IRecordStore>(sp => sp.GetRequiredService<IndexedDb>());
builder.Services.AddScoped<IPlantRepository, IndexedDbPlantRepository>();
builder.Services.AddScoped<IPropagationRepository, IndexedDbPropagationRepository>();
builder.Services.AddScoped<ICareLogRepository, IndexedDbCareLogRepository>();
builder.Services.AddScoped<IPropagationCareLogRepository, IndexedDbPropagationCareLogRepository>();
builder.Services.AddScoped<IPestCaseRepository, IndexedDbPestCaseRepository>();
builder.Services.AddScoped<IPestTreatmentRepository, IndexedDbPestTreatmentRepository>();
builder.Services.AddScoped<ITreatmentRecipeRepository, IndexedDbTreatmentRecipeRepository>();
builder.Services.AddScoped<ITreatmentPlanRepository, IndexedDbTreatmentPlanRepository>();
builder.Services.AddScoped<IPotRepository, IndexedDbPotRepository>();
builder.Services.AddScoped<IPlaceRepository, IndexedDbPlaceRepository>();
builder.Services.AddScoped<ISoilMixRepository, IndexedDbSoilMixRepository>();
builder.Services.AddScoped<IProductRepository, IndexedDbProductRepository>();
builder.Services.AddScoped<IFeedRepository, IndexedDbFeedRepository>();
builder.Services.AddScoped<ISettingsRepository, IndexedDbSettingsRepository>();
builder.Services.AddScoped<IPutOffRepository, IndexedDbPutOffRepository>();
builder.Services.AddScoped<IGrowLightRepository, IndexedDbGrowLightRepository>();
builder.Services.AddScoped<IAwayStretchRepository, IndexedDbAwayStretchRepository>();
builder.Services.AddScoped<ISitterSheetRepository, IndexedDbSitterSheetRepository>();
builder.Services.AddScoped<IFloweringMarkRepository, IndexedDbFloweringMarkRepository>();
builder.Services.AddScoped<IProblemRepository, IndexedDbProblemRepository>();
builder.Services.AddScoped<IWishRepository, IndexedDbWishRepository>();
builder.Services.AddScoped<ISellerRepository, IndexedDbSellerRepository>();
builder.Services.AddScoped<IOwnCareKindRepository, IndexedDbOwnCareKindRepository>();
builder.Services.AddScoped<IOwnFieldRepository, IndexedDbOwnFieldRepository>();
builder.Services.AddScoped<IOrderRepository, IndexedDbOrderRepository>();
builder.Services.AddScoped<IOrderItemRepository, IndexedDbOrderItemRepository>();
builder.Services.AddScoped<ILeafRepository, IndexedDbLeafRepository>();
builder.Services.AddScoped<IPhotoMarkRepository, IndexedDbPhotoMarkRepository>();
builder.Services.AddScoped<IPhotoMarkupRepository, IndexedDbPhotoMarkupRepository>();
builder.Services.AddScoped<IPlaceReadingRepository, IndexedDbPlaceReadingRepository>();
builder.Services.AddScoped<INameNoteRepository, IndexedDbNameNoteRepository>();
builder.Services.AddScoped<ICrossRepository, IndexedDbCrossRepository>();
builder.Services.AddScoped<ISeedLotRepository, IndexedDbSeedLotRepository>();
builder.Services.AddScoped<IPollenRepository, IndexedDbPollenRepository>();
builder.Services.AddScoped<ISoilBatchRepository, IndexedDbSoilBatchRepository>();
builder.Services.AddScoped<IBatchMixingRepository, IndexedDbBatchMixingRepository>();
builder.Services.AddScoped<IFeedMixingRepository, IndexedDbFeedMixingRepository>();
builder.Services.AddScoped<ISavedViewRepository, IndexedDbSavedViewRepository>();
builder.Services.AddScoped<IStocktakeRepository, IndexedDbStocktakeRepository>();
builder.Services.AddScoped<IGerminationTestRepository, IndexedDbGerminationTestRepository>();
builder.Services.AddScoped<IPromiseRepository, IndexedDbPromiseRepository>();
builder.Services.AddScoped<INameCheckRepository, IndexedDbNameCheckRepository>();
builder.Services.AddScoped<IFileRepository, IndexedDbFileRepository>();
builder.Services.AddScoped<ISupplyRepository, IndexedDbSupplyRepository>();
builder.Services.AddScoped<ISupplyEntryRepository, IndexedDbSupplyEntryRepository>();
builder.Services.AddScoped<IShoppingItemRepository, IndexedDbShoppingItemRepository>();
builder.Services.AddScoped<IMeasurementRepository, IndexedDbMeasurementRepository>();
builder.Services.AddScoped<IOwnMeasureKindRepository, IndexedDbOwnMeasureKindRepository>();
builder.Services.AddScoped<ICareIntervalRepository, IndexedDbCareIntervalRepository>();
builder.Services.AddScoped<IProblemUpdateRepository, IndexedDbProblemUpdateRepository>();
builder.Services.AddScoped<IReceivedHistoryRepository, IndexedDbReceivedHistoryRepository>();
builder.Services.AddScoped<ITimelineRepository, IndexedDbTimelineRepository>();
builder.Services.AddScoped<IPhotoRepository, IndexedDbPhotoRepository>();
builder.Services.AddScoped<IPlantNameSource, BundledPlantNames>();
builder.Services.AddScoped<IFirstRootSource, BundledFirstRoots>();
builder.Services.AddScoped<IPlantCareSource, BundledPlantCare>();
builder.Services.AddScoped<IPlantRegionSource, BundledPlantRegions>();
builder.Services.AddScoped<IDeviceLanguages, BrowserLanguages>();
builder.Services.AddScoped<TimelineService>();
builder.Services.AddScoped<EntryEdits>();
builder.Services.AddScoped<PlantService>();
builder.Services.AddScoped<RecordNames>();
builder.Services.AddScoped<PlantForms>();
builder.Services.AddScoped<PropagationForms>();
builder.Services.AddScoped<UnitForms>();
builder.Services.AddScoped<CollectionNumberService>();
builder.Services.AddScoped<PropagationService>();
builder.Services.AddScoped<PlantNameService>();
builder.Services.AddScoped<PlantCareService>();
builder.Services.AddScoped<PlantRegionService>();
builder.Services.AddScoped<DictionaryService>();
builder.Services.AddScoped<RoomService>();
builder.Services.AddScoped<PlaceMoves>();
builder.Services.AddScoped<MovingService>();
builder.Services.AddScoped<SpotHistoryService>();
builder.Services.AddScoped<SellerService>();
builder.Services.AddScoped<OwnCareKindService>();
builder.Services.AddScoped<MeasurementService>();
builder.Services.AddScoped<OwnFieldService>();
builder.Services.AddScoped<OrderService>();
builder.Services.AddScoped<LeafService>();
builder.Services.AddScoped<StockService>();
builder.Services.AddScoped<UseUpSoonService>();
builder.Services.AddScoped<ShelfService>();
builder.Services.AddScoped<PhotoMarkupService>();
builder.Services.AddScoped<PlaceReadingService>();
builder.Services.AddScoped<NameNoteService>();
builder.Services.AddScoped<NameCheckService>();
builder.Services.AddScoped<CrossService>();
builder.Services.AddScoped<PromiseService>();
builder.Services.AddScoped<PollenService>();
builder.Services.AddScoped<FileService>();
builder.Services.AddScoped<ShelfPage>();
builder.Services.AddScoped<RoomMapView>();
builder.Services.AddScoped<HomeMapView>();
builder.Services.AddScoped<LightMapView>();
builder.Services.AddScoped<CabinetView>();
builder.Services.AddScoped<ListFilterMemory>();
builder.Services.AddScoped<CareIntervalService>();
builder.Services.AddScoped<PotService>();
builder.Services.AddScoped<SoilMixService>();
builder.Services.AddScoped<SoilBatchService>();
builder.Services.AddScoped<ProductService>();
builder.Services.AddScoped<FeedService>();
builder.Services.AddScoped<FeedMixingService>();
builder.Services.AddScoped<SettingsService>();
builder.Services.AddScoped<PutOffService>();
builder.Services.AddScoped<Stikling.Core.Tidy.TidyService>();
builder.Services.AddScoped<PropagationImportService>();
builder.Services.AddScoped<Stikling.Core.Timeline.MentionService>();
builder.Services.AddScoped<WateringAnswers>();
builder.Services.AddScoped<TodayService>();
builder.Services.AddScoped<WeekAheadService>();
builder.Services.AddScoped<SubjectPhotos>();
builder.Services.AddScoped<GrowLightService>();
builder.Services.AddScoped<AwayService>();
builder.Services.AddScoped<SitterSheetService>();
builder.Services.AddScoped<FloweringService>();
builder.Services.AddScoped<ProblemService>();
builder.Services.AddScoped<PestCount>();
builder.Services.AddScoped<SymptomCheckService>();
builder.Services.AddScoped<PestFoundService>();
builder.Services.AddScoped<PestPhotoService>();
builder.Services.AddScoped<WishService>();
builder.Services.AddScoped<SavedViewService>();
builder.Services.AddScoped<StocktakeService>();
builder.Services.AddScoped<CareService>();
builder.Services.AddScoped<SearchService>();
builder.Services.AddScoped<SpreadsheetImportService>();
builder.Services.AddScoped<PropagationCareService>();
builder.Services.AddScoped<PhotoService>();
builder.Services.AddScoped<PhotoMetadataCache>();
builder.Services.AddScoped<Stikling.Core.Tidy.IRemovedPhotoImages>(sp => sp.GetRequiredService<PhotoService>());
builder.Services.AddScoped<Stikling.Core.Tidy.RecentlyRemovedService>();
builder.Services.AddScoped<AttachmentService>();
builder.Services.AddScoped<AttachmentActions>();
builder.Services.AddScoped<ShareInbox>();
builder.Services.AddScoped<CameraService>();
builder.Services.AddScoped<IExamplePhotos, ExamplePhotos>();
builder.Services.AddScoped<ExampleService>();
builder.Services.AddScoped<TourService>();
builder.Services.AddScoped<CoverPhotos>();
builder.Services.AddSingleton(GoogleSettings.From(builder.Configuration));
builder.Services.AddScoped<GooglePhotosService>();
builder.Services.AddScoped<ShareCardService>();
builder.Services.AddScoped<LabelPrinter>();
builder.Services.AddScoped<LabelScanner>();
builder.Services.AddScoped<YearCardService>();
builder.Services.AddScoped<SwapCardService>();
builder.Services.AddScoped<ExperimentCardService>();
builder.Services.AddScoped<TimelapseService>();
builder.Services.AddScoped<DeviceFiles>();
builder.Services.AddScoped<PageScripts>();
builder.Services.AddScoped<IdentificationService>();
builder.Services.AddScoped<AppBadge>();
builder.Services.AddScoped<SitterSheetActions>();
builder.Services.AddScoped<PlantStoryActions>();
builder.Services.AddScoped<BackupFolder>();
builder.Services.AddScoped<BackupService>();
builder.Services.AddSingleton(AccountSettings.From(builder.Configuration, builder.HostEnvironment.IsDevelopment()));
builder.Services.AddScoped<AccountService>();
builder.Services.AddScoped<CollectionsService>();
builder.Services.AddScoped<StiklingApi>();
builder.Services.AddScoped<IShareLinkServer>(services => services.GetRequiredService<StiklingApi>());
builder.Services.AddScoped<ShareLinkService>();
builder.Services.AddScoped<IPublicPageServer>(services => services.GetRequiredService<StiklingApi>());
builder.Services.AddScoped<IFriendPageServer>(services => services.GetRequiredService<StiklingApi>());
builder.Services.AddScoped<IPendingTagRenames, PendingTagRenames>();
builder.Services.AddScoped<PublicPageService>();
builder.Services.AddScoped<SharedCopies>();
builder.Services.AddScoped<IShareCopySource>(services => services.GetRequiredService<SharedCopies>());
builder.Services.AddScoped<IReceivedPhotos>(services => services.GetRequiredService<SharedCopies>());
builder.Services.AddScoped<ReceivingService>();
builder.Services.AddScoped<IndexedDbSyncStore>();
builder.Services.AddScoped<INotificationServer>(services => services.GetRequiredService<StiklingApi>());
builder.Services.AddScoped<NotificationService>();
builder.Services.AddScoped<CalendarFeedService>();
builder.Services.AddScoped(services => AdoptionSteps.Create(
    services.GetRequiredService<SellerService>(), services.GetRequiredService<PotService>(),
    services.GetRequiredService<PropagationService>(), services.GetRequiredService<DeviceFiles>(),
    services.GetRequiredService<ILogger<Adoption>>()));
builder.Services.AddScoped<SyncRunner>();
builder.Services.AddScoped<ISyncNow>(sp => sp.GetRequiredService<SyncRunner>());

var host = builder.Build();
var jsRuntime = (IJSInProcessRuntime)host.Services.GetRequiredService<IJSRuntime>();

// The language is chosen before the app runs, since its text is looked up as it renders. It comes from the
// copy of the saved choice in localStorage, or else the browser. Languages still being translated are only
// offered in development builds.
try
{
    var chosen = jsRuntime.Invoke<string?>("stiklingLanguage.get");
    var browser = jsRuntime.Invoke<string[]>("stiklingLanguage.browser");
    var language = AppLanguages.Resolve(chosen, browser, builder.HostEnvironment.IsDevelopment());
    SetCulture(language);
    LanguageService.WasChosen = chosen == language;
    jsRuntime.InvokeVoid("stiklingLanguage.show", language);
}
catch (Exception)
{
    // Without it the app is in English
}

// Which collection's database is open is known before anything reads one, and is the main one when nobody is signed in
try
{
    await host.Services.GetRequiredService<CollectionsService>().LoadAsync();
}
catch (Exception)
{
    // Without it the main database is the one that opens
}

// What is read is held in memory from here on. It has to hear of every change before the pages do, so it listens first
try
{
    var cache = host.Services.GetRequiredService<IndexedDbReadCache>();
    cache.Listen(
        host.Services.GetRequiredService<IndexedDbSyncStore>(), host.Services.GetRequiredService<SyncRunner>(),
        host.Services.GetRequiredService<BackupService>(), host.Services.GetRequiredService<CollectionsService>());
    await cache.StartAsync();
}
catch (Exception)
{
    // Without it every read goes to the database
}

// Lengths, dates and the clock come from the saved settings, so the first screen is written the right way
try
{
    await host.Services.GetRequiredService<DisplayPreferences>().ApplySavedAsync();
}
catch (Exception)
{
    // Without it everything is shown the default way
}

await host.RunAsync();

static void SetCulture(string language)
{
    var culture = new CultureInfo(AppLanguages.CultureOf(language));
    CultureInfo.DefaultThreadCurrentCulture = culture;
    CultureInfo.DefaultThreadCurrentUICulture = culture;
    CultureInfo.CurrentCulture = culture;
    CultureInfo.CurrentUICulture = culture;
}
