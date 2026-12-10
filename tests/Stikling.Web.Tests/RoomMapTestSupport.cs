using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Web.Services;
using RoomMapEditPage = Stikling.Web.Pages.RoomMapEdit;
using RoomMapPage = Stikling.Web.Pages.RoomMap;

namespace Stikling.Web.Tests;

/// <summary>
/// What the two map pages need to be drawn without a browser: rooms, spots and plants in memory, the
/// services they ask for, and the script the drawing talks to.
/// </summary>
public abstract class RoomMapTestSupport : BunitContext, IAsyncLifetime
{
    private readonly InMemoryPlaces placeStore = new();
    private readonly InMemoryPlants plantStore = new();

    protected RoomMapTestSupport()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;

        // attach hands back the object the drawing moves the room with. In loose mode bUnit gives one back
        // that takes update, show, turn and dispose and records what it was told.
        var homemap = JSInterop.SetupModule("./js/homemap.js");
        homemap.Mode = JSRuntimeMode.Loose;
        Drawing = homemap.SetupModule("attach", _ => true);
        Drawing.Mode = JSRuntimeMode.Loose;

        var pageScripts = JSInterop.SetupModule("./js/page.js");
        pageScripts.Mode = JSRuntimeMode.Loose;

        var propagations = EmptyRepository.Of<IPropagationRepository>();
        Rooms = new RoomService(placeStore, plantStore, propagations);

        Services.AddSingleton<IPlaceRepository>(placeStore);
        Services.AddSingleton<IPlantRepository>(plantStore);
        Services.AddSingleton(propagations);
        Services.AddSingleton(Rooms);
        Services.AddScoped(_ => new RoomMapView(JSInterop.JSRuntime));
        Services.AddScoped(_ => new PageScripts(JSInterop.JSRuntime));
        Services.AddSingleton(Sync());

        this.AddTileServices();
    }

    public Task InitializeAsync() => Task.CompletedTask;

    // The pages hold a JavaScript module each, which is let go of asynchronously, as it is in the app
    Task IAsyncLifetime.DisposeAsync() => DisposeAsync().AsTask();

    /// <summary>Every room and spot, as the pages save them.</summary>
    protected InMemoryPlaces PlaceStore => placeStore;

    /// <summary>Every plant, as the pages save them.</summary>
    protected InMemoryPlants PlantStore => plantStore;

    /// <summary>The rooms service over the places and plants in memory.</summary>
    protected RoomService Rooms { get; }

    /// <summary>What the drawing was told, which is what the script would have been told.</summary>
    protected BunitJSModuleInterop Drawing { get; }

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

    // The runner only has its Received event used, so nothing it is built from is touched
    private static SyncRunner Sync() =>
        new(null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, TimeProvider.System);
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
