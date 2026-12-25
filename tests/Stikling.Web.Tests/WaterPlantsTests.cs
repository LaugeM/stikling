using Bunit;

using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Logging.Abstractions;

using Stikling.Core.Away;
using Stikling.Core.Care;
using Stikling.Core.Feeds;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Problems;
using Stikling.Core.Products;
using Stikling.Core.Propagations;
using Stikling.Core.Pots;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Settings;
using Stikling.Core.Stocktake;
using Stikling.Core.Timeline;
using Stikling.Core.Today;
using Stikling.Core.Wishlist;
using Stikling.Web.Pages;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>
/// The water page with everything it asks for wired to in-memory stores and empty repositories, the way
/// the plant page tests do it. One plant is due for water in one of two rooms.
/// </summary>
public class WaterPlantsTests : BunitContext
{
    private static readonly TimeProvider Clock = new FixedTimeProvider(new DateTimeOffset(2026, 4, 20, 12, 0, 0, TimeSpan.Zero));

    private static DateOnly Today => Clock.Today();

    private readonly InMemoryPlaces placeStore = new();
    private readonly InMemoryPlants plantStore = new();
    private readonly InMemoryPropagations propagationStore = new();
    private readonly InMemoryTimeline timelineStore = new();
    private readonly InMemoryCareLogs careLogStore = new();

    public WaterPlantsTests()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;
        JSInterop.SetupModule("./js/files.js").Mode = JSRuntimeMode.Loose;
        JSInterop.SetupModule("./js/wakelock.js").Mode = JSRuntimeMode.Loose;

        var photos = EmptyRepository.Of<IPhotoRepository>();
        // The watering reminder is off until it is turned on, so the settings here have it on
        var settings = new SettingsService(new SettingsWithWaterReminder());
        var putOffs = new PutOffService(EmptyRepository.Of<IPutOffRepository>());
        var lights = new GrowLightService(EmptyRepository.Of<IGrowLightRepository>());
        var away = new AwayService(EmptyRepository.Of<IAwayStretchRepository>());
        var rooms = new RoomService(placeStore, plantStore, propagationStore);
        var ownKinds = new OwnCareKindService(EmptyRepository.Of<IOwnCareKindRepository>(), careLogStore);
        var problems = new ProblemService(EmptyRepository.Of<IProblemRepository>(),
            EmptyRepository.Of<IProblemUpdateRepository>(), timelineStore, Clock);
        var plantService = new PlantService(plantStore, timelineStore, Clock);
        var propagationService = new PropagationService(propagationStore, plantStore, timelineStore,
            EmptyRepository.Of<IPropagationCareLogRepository>(), careLogStore, photos, Clock);
        var wishService = new WishService(EmptyRepository.Of<IWishRepository>(), photos, Clock);
        var orders = new OrderService(EmptyRepository.Of<IOrderRepository>(), EmptyRepository.Of<IOrderItemRepository>(),
            EmptyRepository.Of<ISellerRepository>(), plantStore, propagationStore, plantService, propagationService,
            EmptyRepository.Of<IWishRepository>(), wishService);
        var care = new CareService(careLogStore, timelineStore, plantStore, EmptyRepository.Of<IFeedRepository>(),
            EmptyRepository.Of<IProductRepository>(), EmptyRepository.Of<IOwnCareKindRepository>(), Clock);
        var today = new TodayService(plantStore, propagationStore, timelineStore, photos,
            EmptyRepository.Of<IPestCaseRepository>(), EmptyRepository.Of<IPestTreatmentRepository>(), careLogStore,
            EmptyRepository.Of<IPropagationCareLogRepository>(), EmptyRepository.Of<IPotRepository>(),
            EmptyRepository.Of<ICareIntervalRepository>(), EmptyRepository.Of<IFeedRepository>(), settings, putOffs,
            lights, away, ownKinds, problems, rooms, orders, EmptyRepository.Of<IStocktakeRepository>(), Clock);
        // The sync runner is only asked whether it is running, so what it is built from is never touched
        var sync = new SyncRunner(null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!,
            null!, null!, null!, null!, null!, null!, null!, Clock);

        Services.AddSingleton<IPlaceRepository>(placeStore);
        Services.AddSingleton<IPlantRepository>(plantStore);
        Services.AddSingleton<IPropagationRepository>(propagationStore);
        Services.AddSingleton<ITimelineRepository>(timelineStore);
        Services.AddSingleton<ICareLogRepository>(careLogStore);
        Services.AddSingleton(EmptyRepository.Of<IPhotoRepository>());
        Services.AddSingleton(EmptyRepository.Of<IPestCaseRepository>());
        Services.AddSingleton(EmptyRepository.Of<IPestTreatmentRepository>());
        Services.AddSingleton(EmptyRepository.Of<IPropagationCareLogRepository>());
        Services.AddSingleton(EmptyRepository.Of<IPotRepository>());
        Services.AddSingleton(EmptyRepository.Of<ICareIntervalRepository>());
        Services.AddSingleton(EmptyRepository.Of<IFeedRepository>());
        Services.AddSingleton(EmptyRepository.Of<IOwnCareKindRepository>());
        Services.AddSingleton(EmptyRepository.Of<IOrderRepository>());
        Services.AddSingleton(EmptyRepository.Of<IOrderItemRepository>());
        Services.AddSingleton(EmptyRepository.Of<ISellerRepository>());
        Services.AddSingleton(EmptyRepository.Of<IWishRepository>());
        Services.AddSingleton(EmptyRepository.Of<IGrowLightRepository>());
        Services.AddSingleton(EmptyRepository.Of<IAwayStretchRepository>());
        Services.AddSingleton(EmptyRepository.Of<IPutOffRepository>());
        Services.AddSingleton(settings);
        Services.AddSingleton(putOffs);
        Services.AddSingleton(lights);
        Services.AddSingleton(away);
        Services.AddSingleton(rooms);
        Services.AddSingleton(ownKinds);
        Services.AddSingleton(problems);
        Services.AddSingleton(orders);
        Services.AddSingleton(care);
        Services.AddSingleton(today);
        Services.AddSingleton(new PropagationCareService(EmptyRepository.Of<IPropagationCareLogRepository>(), Clock));
        Services.AddSingleton(new WateringAnswers(care, careLogStore, putOffs, Clock));
        Services.AddSingleton(new ScreenAwake(JSInterop.JSRuntime, settings));
        Services.AddSingleton(new Announcer());
        Services.AddSingleton(new DeviceFiles(JSInterop.JSRuntime));
        Services.AddSingleton(new CoverPhotos(photos));
        Services.AddSingleton(sync);
        Services.AddSingleton<TimeProvider>(Clock);
        Services.AddSingleton<ILogger<WaterPlants>>(NullLogger<WaterPlants>.Instance);
    }

    [Fact]
    public async Task Due_true_starts_the_pass_with_the_plants_due_now()
    {
        await AddDuePlantInTwoRoomsAsync();

        // A query parameter is passed by navigating, not by setting it on the component
        Services.GetRequiredService<NavigationManager>().NavigateTo("water?due=true");
        var cut = Render<WaterPlants>();

        // The room picker is gone and the pass has started with the plant Today lists under Water now
        Assert.Empty(cut.FindAll(".pass-actions"));
        var rows = cut.FindAll("li.pass-item");
        Assert.Single(rows);
        Assert.Equal("Monstera", rows[0].QuerySelector("a.pass-name")!.TextContent.Trim());
        Assert.DoesNotContain("Ficus", cut.Markup);
    }

    [Fact]
    public async Task Without_due_the_page_asks_for_rooms_first_when_there_are_several()
    {
        await AddDuePlantInTwoRoomsAsync();

        var cut = Render<WaterPlants>();

        Assert.Equal(2, cut.FindAll(".chip.pass-room").Count);
        Assert.Empty(cut.FindAll("li.pass-item"));
    }

    [Fact]
    public async Task Watering_a_plant_and_taking_it_back_shows_at_once_without_reading_every_entry_again()
    {
        var room = new Place { Name = "Living room" };
        await placeStore.SaveAsync(room);
        foreach (var name in new[] { "Aloe", "Ficus" })
            await plantStore.SaveAsync(new Plant { Nickname = name, PlaceId = room.Id });
        Services.AddSingleton(FailingRepository.Over<ICareLogRepository>(careLogStore, out var reads));
        var cut = Render<WaterPlants>();
        cut.WaitForAssertion(() => Assert.Equal(2, cut.FindAll("li.pass-item").Count));
        reads.Calls.Clear();
        int[] Drawn() => [.. cut.FindComponents<Stikling.Web.Components.PassRowBody>().Select(r => r.RenderCount)];
        var ficus = Drawn()[1];

        await cut.Find("li.pass-item .pass-anyway").ClickAsync(new());

        Assert.Single(cut.FindAll("li.pass-item.done"));
        Assert.Single(careLogStore.Records.Values);
        // The other plant's row wasn't drawn again for it
        Assert.Equal(ficus, Drawn()[1]);

        await cut.Find("li.pass-item.done button").ClickAsync(new());

        Assert.Empty(cut.FindAll("li.pass-item.done"));
        Assert.Equal(ficus, Drawn()[1]);
        Assert.Empty(reads.Calls);

        // The other row still works, and says it was watered the way a page opened again does
        await cut.FindAll("li.pass-item .pass-anyway")[1].ClickAsync(new());
        Assert.Contains("Ficus", Assert.Single(cut.FindAll("li.pass-item.done")).TextContent);
    }

    [Fact]
    public async Task Undoing_a_watering_that_was_deleted_elsewhere_still_clears_the_row()
    {
        await plantStore.SaveAsync(new Plant { Nickname = "Aloe" });
        var cut = Render<WaterPlants>();
        cut.WaitForAssertion(() => Assert.Single(cut.FindAll("li.pass-item")));
        await cut.Find("li.pass-item .pass-anyway").ClickAsync(new());
        var watered = Assert.Single(careLogStore.Records.Values);

        // A copy, since the page holds the same object as the store
        careLogStore.Records[watered.Id] = new CareLog
        {
            Id = watered.Id, PlantId = watered.PlantId, Kind = watered.Kind,
            OccurredOn = watered.OccurredOn, DeletedAt = Clock.GetUtcNow()
        };
        await cut.Find("li.pass-item.done button").ClickAsync(new());

        Assert.Empty(cut.FindAll("li.pass-item.done"));
    }

    /// <summary>Two rooms, a plant due for water in one and one with the reminder off in the other.</summary>
    private async Task AddDuePlantInTwoRoomsAsync()
    {
        var living = new Place { Name = "Living room" };
        var kitchen = new Place { Name = "Kitchen" };
        await placeStore.SaveAsync(living);
        await placeStore.SaveAsync(kitchen);

        var due = new Plant { Nickname = "Monstera", PlaceId = living.Id };
        await plantStore.SaveAsync(due);
        // Four weekly waterings ending ten days ago, so it is due now
        for (var i = 0; i < 4; i++)
            await careLogStore.SaveAsync(new CareLog { PlantId = due.Id, Kind = CareKind.Watered, OccurredOn = Today.AddDays(-10 - 7 * i) });

        var other = new Plant { Nickname = "Ficus", PlaceId = kitchen.Id, WateringReminder = false };
        await plantStore.SaveAsync(other);
    }

    /// <summary>Settings with the watering reminder on, so Today lists plants under Water now.</summary>
    private sealed class SettingsWithWaterReminder : ISettingsRepository
    {
        private readonly UserSettings settings = new() { WateringReminder = true };

        public Task<UserSettings?> GetAsync(Guid id) => Task.FromResult<UserSettings?>(settings);

        public Task SaveAsync(UserSettings value) => Task.CompletedTask;
    }
}
