using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Crosses;
using Stikling.Core.Care;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Moving;
using Stikling.Core.People;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Problems;
using Stikling.Core.Promises;
using Stikling.Core.Propagations;
using Stikling.Core.Readings;
using Stikling.Core.Rooms;
using Stikling.Core.Settings;
using Stikling.Core.Timeline;
using Stikling.Web.Services;
using HomeMapEditPage = Stikling.Web.Pages.HomeMapEdit;
using HomeMapPage = Stikling.Web.Pages.HomeMap;
using MorePage = Stikling.Web.Pages.More;
using RoomMapEditPage =Stikling.Web.Pages.RoomMapEdit;
using RoomMapPage = Stikling.Web.Pages.RoomMap;
using RoomsPage = Stikling.Web.Pages.Rooms;

namespace Stikling.Web.Tests;

/// <summary>
/// What the map pages, the Rooms page and the More page need to be drawn without a browser: rooms, spots and
/// plants in memory, the services they ask for, and the script the drawing talks to.
/// </summary>
public abstract class RoomMapTestSupport : BunitContext, IAsyncLifetime
{
    private readonly InMemoryPlaces placeStore = new();
    private readonly InMemoryPlants plantStore = new();
    private readonly InMemoryPropagations propagationStore = new();
    private readonly InMemoryTimeline timelineStore = new();
    private readonly InMemoryCareLogs careLogStore = new();
    private readonly InMemoryCuttingLogs cuttingLogStore = new();
    private readonly InMemoryReadings readingStore = new();
    private readonly InMemoryGrowLights growLightStore = new();
    private readonly InMemoryPestCases pestCaseStore = new();
    private readonly InMemoryPestTreatments pestTreatmentStore = new();

    /// <summary>The clock the pages get: one fixed day, so "today" and "3 days ago" don't move between runs.</summary>
    protected static readonly TimeProvider Clock = new FixedTimeProvider(new DateTimeOffset(2026, 6, 15, 12, 0, 0, TimeSpan.Zero));

    /// <summary>Today, as the pages see it.</summary>
    protected static DateOnly Today => Clock.Today();

    protected RoomMapTestSupport()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;

        // attach hands back the object the drawing moves the room with. In loose mode bUnit gives one back
        // that takes update, show, turn and dispose and records what it was told.
        var homemap = JSInterop.SetupModule("./js/homemap.js");
        homemap.Mode = JSRuntimeMode.Loose;
        Drawing = homemap.SetupModule("attach", _ => true);
        Drawing.Mode = JSRuntimeMode.Loose;

        // The map of the whole home talks to its own module the same way
        var homeview = JSInterop.SetupModule("./js/homeview.js");
        homeview.Mode = JSRuntimeMode.Loose;
        HomeDrawingScript = homeview.SetupModule("attach", _ => true);
        HomeDrawingScript.Mode = JSRuntimeMode.Loose;

        var pageScripts = JSInterop.SetupModule("./js/page.js");
        pageScripts.Mode = JSRuntimeMode.Loose;

        Rooms = new RoomService(placeStore, plantStore, propagationStore);

        Services.AddSingleton<IPlaceRepository>(placeStore);
        Services.AddSingleton<IPlantRepository>(plantStore);
        Services.AddSingleton<IPropagationRepository>(propagationStore);
        Services.AddSingleton(Rooms);

        // The map page reads the colours and can move a plant, so it asks for the logs, readings,
        // lights, pest cases and the move service too. They keep what a test saves in them
        Services.AddSingleton<ITimelineRepository>(timelineStore);
        Services.AddSingleton<ICareLogRepository>(careLogStore);
        Services.AddSingleton<IPropagationCareLogRepository>(cuttingLogStore);
        Services.AddSingleton<IPlaceReadingRepository>(readingStore);
        Services.AddSingleton<IGrowLightRepository>(growLightStore);
        Services.AddSingleton<IPestCaseRepository>(pestCaseStore);
        Services.AddSingleton<IPestTreatmentRepository>(pestTreatmentStore);
        Services.AddSingleton(new SettingsService(EmptyRepository.Of<ISettingsRepository>()));
        // A promise store answers with nothing here, since none of these pages show a promise
        var promises = new InMemoryPromises();
        Services.AddSingleton<IPromiseRepository>(promises);
        Services.AddSingleton(new PromiseService(promises, propagationStore, plantStore,
            EmptyRepository.Of<ISeedLotRepository>(), EmptyRepository.Of<IPollenRepository>(), timelineStore,
            cuttingLogStore, careLogStore, EmptyRepository.Of<IPhotoRepository>(),
            new SettingsService(EmptyRepository.Of<ISettingsRepository>()), Clock));
        Services.AddSingleton(new Announcer());
        var plantService = new PlantService(plantStore, timelineStore, Clock);
        Services.AddSingleton(plantService);
        var propagationService = new PropagationService(propagationStore, plantStore, timelineStore,
            cuttingLogStore, careLogStore, EmptyRepository.Of<IPhotoRepository>(), Clock);
        Services.AddSingleton(propagationService);
        var lightService = new GrowLightService(growLightStore, places: placeStore);
        Services.AddSingleton(lightService);
        Services.AddSingleton(new PlaceMoves(placeStore, plantStore, propagationStore, timelineStore,
            plantService, propagationService, lightService));
        // The Rooms page shows what still waits for a room after a move
        Services.AddSingleton(new MovingService(placeStore, plantStore, propagationStore, timelineStore, Clock));
        Services.AddScoped(_ => new RoomMapView(JSInterop.JSRuntime));
        Services.AddScoped(_ => new HomeMapView(JSInterop.JSRuntime));
        Services.AddScoped(_ => new PageScripts(JSInterop.JSRuntime));
        Services.AddSingleton(new ProblemService(EmptyRepository.Of<IProblemRepository>(),
            EmptyRepository.Of<IProblemUpdateRepository>(), timelineStore, Clock));
        Services.AddSingleton<PestCount>();
        Services.AddSingleton(Sync());

        this.AddTileServices();
        // After the tile services, so the pages' own clock is the fixed one
        Services.AddSingleton(Clock);
    }

    public Task InitializeAsync() => Task.CompletedTask;

    // The pages hold a JavaScript module each, which is let go of asynchronously, as it is in the app
    Task IAsyncLifetime.DisposeAsync() => DisposeAsync().AsTask();

    /// <summary>Every room and spot, as the pages save them.</summary>
    protected InMemoryPlaces PlaceStore => placeStore;

    /// <summary>Every plant, as the pages save them.</summary>
    protected InMemoryPlants PlantStore => plantStore;

    /// <summary>Every cutting, as the pages save them.</summary>
    protected InMemoryPropagations PropagationStore => propagationStore;

    /// <summary>The history entries of a test.</summary>
    protected InMemoryTimeline TimelineStore => timelineStore;

    /// <summary>The plant care log entries of a test.</summary>
    protected InMemoryCareLogs CareLogStore => careLogStore;

    /// <summary>The cutting care log entries of a test.</summary>
    protected InMemoryCuttingLogs CuttingLogStore => cuttingLogStore;

    /// <summary>The light readings of a test.</summary>
    protected InMemoryReadings ReadingStore => readingStore;

    /// <summary>The grow lights of a test.</summary>
    protected InMemoryGrowLights GrowLightStore => growLightStore;

    /// <summary>The pest cases of a test.</summary>
    protected InMemoryPestCases PestCaseStore => pestCaseStore;

    /// <summary>The pest treatments of a test.</summary>
    protected InMemoryPestTreatments PestTreatmentStore => pestTreatmentStore;

    /// <summary>The rooms service over the places and plants in memory.</summary>
    protected RoomService Rooms { get; }

    /// <summary>What the drawing was told, which is what the script would have been told.</summary>
    protected BunitJSModuleInterop Drawing { get; }

    /// <summary>What the drawing of the whole home was told.</summary>
    protected BunitJSModuleInterop HomeDrawingScript { get; }

    /// <summary>The map of the whole home, as someone with this role sees it. A query is set with <see cref="Navigate"/>.</summary>
    protected IRenderedComponent<HomeMapPage> HomePage(MemberAccess? access = null) =>
        Render<HomeMapPage>(parameters =>
        {
            if (access is not null)
                parameters.AddCascadingValue(access!);
        });

    /// <summary>The page of the rooms, as someone with this role sees it.</summary>
    protected IRenderedComponent<RoomsPage> RoomsPage(MemberAccess? access = null) =>
        Render<RoomsPage>(parameters =>
        {
            if (access is not null)
                parameters.AddCascadingValue(access!);
        });

    /// <summary>The page that lists every page, as someone with this role sees it.</summary>
    protected IRenderedComponent<MorePage> MorePage(MemberAccess? access = null) =>
        Render<MorePage>(parameters =>
        {
            if (access is not null)
                parameters.AddCascadingValue(access!);
        });

    /// <summary>The page for arranging the rooms of the home.</summary>
    protected IRenderedComponent<HomeMapEditPage> ArrangeHomePage() => Render<HomeMapEditPage>();

    /// <summary>A room with a size, so a few of them fit side by side in a row nobody arranged.</summary>
    protected async Task<Place> AddSizedRoomAsync(string name, double width = 2, double depth = 2)
    {
        var room = await AddRoomAsync(name);
        room.Map = new PlaceMap { Width = width, Depth = depth };
        return room;
    }

    /// <summary>The map of a room, or of a spot in one, as someone with this role sees it.</summary>
    protected IRenderedComponent<RoomMapPage> MapPage(Guid id, MemberAccess? access = null) =>
        Render<RoomMapPage>(parameters =>
        {
            parameters.Add(page => page.Id, id);
            if (access is not null)
                parameters.AddCascadingValue(access!);
        });

    /// <summary>The page for arranging the map of a room.</summary>
    protected IRenderedComponent<RoomMapEditPage> ArrangePage(Guid id) =>
        Render<RoomMapEditPage>(parameters => parameters.Add(page => page.Id, id));

    /// <summary>Points the address at a place, with a query the page reads when it opens.</summary>
    protected void Navigate(string url) => Services.GetRequiredService<NavigationManager>().NavigateTo(url);

    /// <summary>A room: a place with no room of its own.</summary>
    protected async Task<Place> AddRoomAsync(string name, DateOnly? leftOn = null)
    {
        var room = new Place { Name = name, LeftOn = leftOn };
        await placeStore.SaveAsync(room);
        return room;
    }

    /// <summary>A spot in a room, drawn as its map says when one is given.</summary>
    protected async Task<Place> AddSpotAsync(Place room, string name, PlaceMap? map = null)
    {
        var spot = new Place { Name = name, RoomId = room.Id, Map = map };
        await placeStore.SaveAsync(spot);
        return spot;
    }

    /// <summary>A plant standing in a place, named by a nickname or by its genus and species.</summary>
    protected async Task<Plant> AddPlantAsync(Place place, string? nickname = null, string? genus = null, string? species = null)
    {
        var plant = new Plant { Nickname = nickname, Genus = genus, Species = species, PlaceId = place.Id };
        await plantStore.SaveAsync(plant);
        return plant;
    }

    /// <summary>An active cutting standing in a place, at a stage of its own.</summary>
    protected async Task<Propagation> AddCuttingAsync(Place place, string name,
        PropagationType type = PropagationType.Cutting, PropagationStage stage = PropagationStage.Rooting)
    {
        var cutting = new Propagation
        {
            Nickname = name,
            Type = type,
            Stage = stage,
            PlaceId = place.Id,
            StartedOn = Today.AddDays(-10)
        };
        await propagationStore.SaveAsync(cutting);
        return cutting;
    }

    /// <summary>A watering of a plant, logged on a day.</summary>
    protected async Task<CareLog> AddWateringAsync(Plant plant, DateOnly day)
    {
        var log = new CareLog { PlantId = plant.Id, OccurredOn = day, Kind = CareKind.Watered };
        await careLogStore.SaveAsync(log);
        return log;
    }

    /// <summary>A light reading taken at a place, in whole lux.</summary>
    protected async Task<PlaceReading> AddReadingAsync(Place spot, int lux, DateOnly? day = null)
    {
        var reading = new PlaceReading { PlaceId = spot.Id, Day = day ?? Today, Lux = lux };
        await readingStore.SaveAsync(reading);
        return reading;
    }

    /// <summary>An open pest case, over picked plants or a room, with the plants it was seen on.</summary>
    protected async Task<PestCase> AddPestCaseAsync(Pest pest, DateOnly startedOn, PestScope scope,
        IReadOnlyList<Guid>? plants = null, IReadOnlyList<Guid>? foundOn = null, Guid? placeId = null)
    {
        var pestCase = new PestCase
        {
            Pest = pest,
            StartedOn = startedOn,
            Status = PestCaseStatus.Active,
            Scope = scope,
            PlantIds = [.. plants ?? []],
            FoundOnPlantIds = [.. foundOn ?? []],
            PlaceId = placeId
        };
        await pestCaseStore.SaveAsync(pestCase);
        return pestCase;
    }

    /// <summary>A room the app counts as outside, like a balcony.</summary>
    protected async Task<Place> AddOutdoorRoomAsync(string name)
    {
        var room = new Place { Name = name, Outdoors = true };
        await placeStore.SaveAsync(room);
        return room;
    }

    // The runner only has its Received event used, so nothing it is built from is touched
    private static SyncRunner Sync() =>
        new(null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, Clock);
}

/// <summary>The rooms and spots of a test, kept the way the app keeps them.</summary>
public sealed class InMemoryPlaces : IPlaceRepository
{
    // Each new place is a second newer than the last, so the spots of a room come out in the order they were added
    private DateTimeOffset clock = new(2026, 1, 1, 12, 0, 0, TimeSpan.Zero);

    public Dictionary<Guid, Place> Places { get; } = [];

    public Task<Places> GetPlacesAsync() =>
        Task.FromResult(new Places(Places.Values.Where(p => !p.IsDeleted || p.MergedIntoId is not null)));

    public Task SaveAsync(Place place)
    {
        if (place.CreatedAt == default)
            place.CreatedAt = clock = clock.AddSeconds(1);
        Places[place.Id] = place;
        return Task.CompletedTask;
    }

    public Task DeleteAsync(Guid id)
    {
        if (Places.TryGetValue(id, out var place))
            place.DeletedAt = DateTimeOffset.UtcNow;
        return Task.CompletedTask;
    }
}

/// <summary>The plants of a test, kept the way the app keeps them.</summary>
public sealed class InMemoryPlants : IPlantRepository
{
    public Dictionary<Guid, Plant> Plants { get; } = [];

    public Task<IReadOnlyList<Plant>> GetAllAsync() =>
        Task.FromResult<IReadOnlyList<Plant>>([.. Plants.Values.Where(p => !p.IsDeleted)]);

    public Task<Plant?> GetAsync(Guid id) =>
        Task.FromResult(Plants.TryGetValue(id, out var plant) && !plant.IsDeleted ? plant : null);

    public Task SaveAsync(Plant plant)
    {
        Plants[plant.Id] = plant;
        return Task.CompletedTask;
    }

    public Task DeleteAsync(Guid id)
    {
        if (Plants.TryGetValue(id, out var plant))
            plant.DeletedAt = DateTimeOffset.UtcNow;
        return Task.CompletedTask;
    }

    public Task<bool> IsDeletedAsync(Guid id) =>
        Task.FromResult(Plants.TryGetValue(id, out var plant) && plant.IsDeleted);
}

/// <summary>A clock that always says the same moment, so the pages' "today" is stable in tests.</summary>
public sealed class FixedTimeProvider(DateTimeOffset now) : TimeProvider
{
    public override DateTimeOffset GetUtcNow() => now;

    public override TimeZoneInfo LocalTimeZone => TimeZoneInfo.Utc;
}

/// <summary>The four methods every kind of stored record shares, kept in memory in a dictionary.</summary>
public abstract class InMemoryRecords<T> : IRepository<T> where T : Entity
{
    public Dictionary<Guid, T> Records { get; } = [];

    public Func<Guid, Task>? BeforeGetAsync { get; set; }

    /// <summary>When set, the next save throws with this message and keeps nothing, like a full disk.</summary>
    public string? FailNextSaveWith { get; set; }

    public Task<IReadOnlyList<T>> GetAllAsync() =>
        Task.FromResult<IReadOnlyList<T>>([.. Records.Values.Where(r => !r.IsDeleted)]);

    public async Task<T?> GetAsync(Guid id)
    {
        if (BeforeGetAsync is { } beforeGet)
            await beforeGet(id);
        return Records.TryGetValue(id, out var record) && !record.IsDeleted ? record : null;
    }

    public Task SaveAsync(T item)
    {
        if (FailNextSaveWith is { } message)
        {
            FailNextSaveWith = null;
            throw new InvalidOperationException(message);
        }
        Records[item.Id] = item;
        return Task.CompletedTask;
    }

    public Task DeleteAsync(Guid id)
    {
        if (Records.TryGetValue(id, out var record))
            record.DeletedAt = DateTimeOffset.UtcNow;
        return Task.CompletedTask;
    }
}

/// <summary>The cuttings of a test, kept the way the app keeps them.</summary>
public sealed class InMemoryPropagations : InMemoryRecords<Propagation>, IPropagationRepository
{
    public Task<bool> IsDeletedAsync(Guid id) =>
        Task.FromResult(Records.TryGetValue(id, out var propagation) && propagation.IsDeleted);
}

/// <summary>The plant care log of a test.</summary>
public sealed class InMemoryCareLogs : InMemoryRecords<CareLog>, ICareLogRepository;

/// <summary>The cutting care log of a test.</summary>
public sealed class InMemoryCuttingLogs : InMemoryRecords<PropagationCareLog>, IPropagationCareLogRepository;

/// <summary>The light readings of a test.</summary>
public sealed class InMemoryReadings : InMemoryRecords<PlaceReading>, IPlaceReadingRepository;

/// <summary>The grow lights of a test.</summary>
public sealed class InMemoryGrowLights : InMemoryRecords<GrowLight>, IGrowLightRepository;

/// <summary>The pest cases of a test.</summary>
public sealed class InMemoryPestCases : InMemoryRecords<PestCase>, IPestCaseRepository;

/// <summary>The pest treatments of a test.</summary>
public sealed class InMemoryPestTreatments : InMemoryRecords<PestTreatment>, IPestTreatmentRepository;

/// <summary>The history of a test, kept the way the app keeps it.</summary>
public sealed class InMemoryTimeline : ITimelineRepository
{
    /// <summary>When set, a save and a deletion are dated by this clock, as the browser's store does.</summary>
    public TimeProvider? Clock { get; init; }

    public List<TimelineEntry> Entries { get; } = [];

    public Task<TimelineEntry?> GetWithDeletedAsync(Guid id) => Task.FromResult(Entries.FirstOrDefault(e => e.Id == id));

    /// <summary>How many times the store was read.</summary>
    public int Reads { get; private set; }

    private IReadOnlyList<TimelineEntry> Live => [.. Entries.Where(e => !e.IsDeleted)];

    public Task<IReadOnlyList<TimelineEntry>> GetAllAsync()
    {
        Reads++;
        return Task.FromResult(Live);
    }

    public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid subjectId)
    {
        Reads++;
        return Task.FromResult<IReadOnlyList<TimelineEntry>>([.. Live.Where(e => e.SubjectId == subjectId).OrderByDescending(e => e.OccurredAt)]);
    }

    public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync()
    {
        Reads++;
        return Task.FromResult<IReadOnlyDictionary<Guid, TimelineEntry>>(
            Live.GroupBy(e => e.SubjectId).ToDictionary(g => g.Key, g => g.OrderByDescending(e => e.OccurredAt).First()));
    }

    public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(
        int count, IReadOnlySet<Guid> subjectIds, DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null)
    {
        Reads++;
        return Task.FromResult<IReadOnlyList<TimelineEntry>>(
            [.. Live.Where(e => e.OccurredAt >= since && subjectIds.Contains(e.SubjectId)).OrderByDescending(e => e.OccurredAt).Take(count)]);
    }

    public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync()
    {
        Reads++;
        return Task.FromResult<IReadOnlyList<TimelineEntry>>(
            [.. Live.Where(e => e.Kind == TimelineKind.Change && e.SubjectType == SubjectType.Plant)]);
    }

    public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before)
    {
        Reads++;
        return Task.FromResult<IReadOnlyDictionary<Guid, DateTimeOffset>>(
            Live.Where(e => e.OccurredAt < before).GroupBy(e => e.SubjectId).ToDictionary(g => g.Key, g => g.Max(e => e.OccurredAt)));
    }

    public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync()
    {
        Reads++;
        return Task.FromResult<IReadOnlyList<TimelineEntry>>([.. Live.Where(NotesComingBack.IsWaiting)]);
    }

    public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since)
    {
        Reads++;
        return Task.FromResult<IReadOnlyList<TimelineEntry>>([.. Live.Where(e => e.OccurredAt >= since)]);
    }

    public Task AddAsync(TimelineEntry entry)
    {
        Entries.RemoveAll(e => e.Id == entry.Id);
        Entries.Add(entry);
        return Task.CompletedTask;
    }

    public Task UpdateAsync(TimelineEntry entry)
    {
        if (Clock is not null)
            entry.TouchUpdatedAt(Clock.GetUtcNow());
        Entries.RemoveAll(e => e.Id == entry.Id);
        Entries.Add(entry);
        return Task.CompletedTask;
    }

    public Task DeleteAsync(Guid id)
    {
        if (Entries.FirstOrDefault(e => e.Id == id) is { } entry)
        {
            if (Clock is not null)
                entry.TouchUpdatedAt(Clock.GetUtcNow());
            entry.DeletedAt = Clock is null ? DateTimeOffset.UtcNow : entry.UpdatedAt;
        }
        return Task.CompletedTask;
    }
}
