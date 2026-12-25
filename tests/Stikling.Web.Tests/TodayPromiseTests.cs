using Bunit;

using Microsoft.AspNetCore.Components;

using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;

using Stikling.Core.Crosses;
using Stikling.Core.Away;
using Stikling.Core.Care;
using Stikling.Core.Examples;
using Stikling.Core.Feeds;
using Stikling.Core.Flowering;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Pests;
using Stikling.Core.Pots;
using Stikling.Core.Problems;
using Stikling.Core.Products;
using Stikling.Core.Promises;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Settings;
using Stikling.Core.Stocktake;
using Stikling.Core.Timeline;
using Stikling.Core.Today;
using Stikling.Core.Wishlist;
using Stikling.Web.Services;

using HomePage = Stikling.Web.Pages.Home;

namespace Stikling.Web.Tests;

/// <summary>
/// The line Today adds for cuttings that have rooted and are promised to someone: on when the switch in
/// Settings is on, off when it is off, and nothing at all for a cutting still rooting or a promise already
/// handed over. The stores and the day come from the plant page's tests.
/// </summary>
public class TodayPromiseTests : PropagationPageTestSupport
{
    private readonly InMemorySettings settingsStore = new();
    private readonly InMemoryPromises promiseStore = new();

    public TodayPromiseTests()
    {
        // Everything is made when it is first asked for, since BUnit closes its provider once a service
        // has been read, and the tile services register the system clock after the fixed one
        var settings = new SettingsService(settingsStore);
        var photos = EmptyRepository.Of<IPhotoRepository>();
        var files = new DeviceFiles(JSInterop.JSRuntime);
        var putOffs = new PutOffService(EmptyRepository.Of<IPutOffRepository>());

        Services.AddSingleton(files);
        Services.AddSingleton<ISettingsRepository>(settingsStore);
        Services.AddSingleton(settings);
        Services.AddSingleton(putOffs);
        Services.AddSingleton(new AppBadge(JSInterop.JSRuntime));
        Services.AddSingleton(new ScreenAwake(JSInterop.JSRuntime, settings));
        Services.AddSingleton(new YearCardService(JSInterop.JSRuntime, files));
        Services.AddSingleton(new Announcer());
        Services.AddSingleton(new SitterSheetService(EmptyRepository.Of<ISitterSheetRepository>()));
        Services.AddSingleton(EmptyRepository.Of<IFloweringMarkRepository>());
        Services.AddSingleton(provider => new TourService(provider.GetRequiredService<NavigationManager>(), JSInterop.JSRuntime));
        Services.AddSingleton(provider => new OwnCareKindService(EmptyRepository.Of<IOwnCareKindRepository>(),
            provider.GetRequiredService<ICareLogRepository>()));
        Services.AddSingleton(provider => new ShareInbox(JSInterop.JSRuntime, provider.GetRequiredService<PhotoService>()));
        Services.AddSingleton(provider => new CareService(provider.GetRequiredService<ICareLogRepository>(),
            provider.GetRequiredService<ITimelineRepository>(), provider.GetRequiredService<IPlantRepository>(),
            EmptyRepository.Of<IFeedRepository>(), EmptyRepository.Of<IProductRepository>(),
            EmptyRepository.Of<IOwnCareKindRepository>(), Clock));
        Services.AddSingleton(provider => new CareIntervalService(provider.GetRequiredService<CareService>(),
            provider.GetRequiredService<ICareLogRepository>(), EmptyRepository.Of<IFeedRepository>(),
            EmptyRepository.Of<IProductRepository>(), EmptyRepository.Of<IOwnCareKindRepository>(), Clock));
        Services.AddSingleton(provider => new WateringAnswers(provider.GetRequiredService<CareService>(),
            provider.GetRequiredService<ICareLogRepository>(), putOffs, Clock));
        Services.AddSingleton(provider => new ExampleService(provider.GetRequiredService<IPlantRepository>(),
            provider.GetRequiredService<IPropagationRepository>(), photos, provider.GetRequiredService<ITimelineRepository>(),
            provider.GetRequiredService<ICareLogRepository>(), EmptyRepository.Of<IPropagationCareLogRepository>(),
            EmptyRepository.Of<IExamplePhotos>(), Clock));
        Services.AddSingleton(provider => new OrderService(EmptyRepository.Of<IOrderRepository>(),
            EmptyRepository.Of<IOrderItemRepository>(), new NoSellers(), provider.GetRequiredService<IPlantRepository>(),
            provider.GetRequiredService<IPropagationRepository>(), provider.GetRequiredService<PlantService>(),
            provider.GetRequiredService<PropagationService>(), EmptyRepository.Of<IWishRepository>(),
            new WishService(EmptyRepository.Of<IWishRepository>(), photos, Clock)));
        Services.AddSingleton(provider => new TodayService(provider.GetRequiredService<IPlantRepository>(),
            provider.GetRequiredService<IPropagationRepository>(), provider.GetRequiredService<ITimelineRepository>(),
            photos, provider.GetRequiredService<IPestCaseRepository>(),
            provider.GetRequiredService<IPestTreatmentRepository>(), provider.GetRequiredService<ICareLogRepository>(),
            EmptyRepository.Of<IPropagationCareLogRepository>(), EmptyRepository.Of<IPotRepository>(),
            EmptyRepository.Of<ICareIntervalRepository>(), EmptyRepository.Of<IFeedRepository>(), settings, putOffs,
            provider.GetRequiredService<GrowLightService>(), provider.GetRequiredService<AwayService>(),
            provider.GetRequiredService<OwnCareKindService>(), provider.GetRequiredService<ProblemService>(),
            provider.GetRequiredService<RoomService>(), provider.GetRequiredService<OrderService>(),
            EmptyRepository.Of<IStocktakeRepository>(), Clock));
        Services.AddSingleton<IPromiseRepository>(promiseStore);
        Services.AddSingleton(provider => new PromiseService(promiseStore,
            provider.GetRequiredService<IPropagationRepository>(), provider.GetRequiredService<IPlantRepository>(),
            EmptyRepository.Of<ISeedLotRepository>(), EmptyRepository.Of<IPollenRepository>(),
            provider.GetRequiredService<ITimelineRepository>(), EmptyRepository.Of<IPropagationCareLogRepository>(),
            provider.GetRequiredService<ICareLogRepository>(), photos, new SettingsService(settingsStore), Clock));
        Services.AddLogging(builder => builder.SetMinimumLevel(LogLevel.None));
        Services.AddSingleton(Clock);
    }

    private InMemoryCareLogs CareLogs => (InMemoryCareLogs)Services.GetRequiredService<ICareLogRepository>();

    private InMemoryPropagations Cuttings => (InMemoryPropagations)Services.GetRequiredService<IPropagationRepository>();

    private InMemoryPestTreatments Treatments => (InMemoryPestTreatments)Services.GetRequiredService<IPestTreatmentRepository>();

    private async Task<Propagation> AddRootedCuttingAsync(string name, PropagationStage stage = PropagationStage.Rooted)
    {
        var propagation = await AddCuttingAsync(name, stage);
        propagation.InitialCount = 3;
        propagation.SpareCount = 3;
        await Cuttings.SaveAsync(propagation);
        return propagation;
    }

    private async Task ReserveAsync(Propagation propagation, string to)
    {
        await promiseStore.SaveAsync(new Promise
        {
            Of = PromiseOf.Propagation,
            SubjectId = propagation.Id,
            To = to,
            State = PromiseState.Reserved,
            MadeOn = Today
        });
    }

    private void TurnTheLineOn(bool on) =>
        settingsStore.Settings[UserSettings.SettingsId] = new UserSettings { PromisesOnToday = on };

    [Fact]
    public async Task A_rooted_cutting_promised_to_someone_comes_up_on_today()
    {
        TurnTheLineOn(true);
        var propagation = await AddRootedCuttingAsync("Monstera cut");
        await ReserveAsync(propagation, "Anna");

        var page = Render<HomePage>();

        page.WaitForAssertion(() =>
        {
            var section = page.Find(".rooted-reserved");
            Assert.Equal("Rooted and reserved", section.QuerySelector("h2")!.TextContent.Trim());
            Assert.Contains("Reserved for Anna, rooted, ready to hand over", section.TextContent);
            Assert.Equal($"propagations/{propagation.Id}", section.QuerySelector("a.item-card")!.GetAttribute("href"));
        });
    }

    [Fact]
    public async Task With_the_switch_off_today_says_nothing_about_reserved_cuttings()
    {
        TurnTheLineOn(false);
        var propagation = await AddRootedCuttingAsync("Monstera cut");
        await ReserveAsync(propagation, "Anna");

        var page = Render<HomePage>();

        page.WaitForAssertion(() => Assert.NotEmpty(page.FindAll(".today-section")));
        Assert.Empty(page.FindAll(".rooted-reserved"));
        Assert.DoesNotContain("Reserved for Anna", page.Markup);
    }

    [Fact]
    public async Task A_cutting_still_rooting_or_a_promise_already_handed_over_is_not_on_today()
    {
        TurnTheLineOn(true);
        var rooting = await AddRootedCuttingAsync("Monstera cut", PropagationStage.Rooting);
        await ReserveAsync(rooting, "Anna");
        var handed = await AddRootedCuttingAsync("Pothos cut");
        await promiseStore.SaveAsync(new Promise
        {
            Of = PromiseOf.Propagation,
            SubjectId = handed.Id,
            To = "Bo",
            State = PromiseState.HandedOver,
            MadeOn = Today
        });

        var page = Render<HomePage>();

        page.WaitForAssertion(() => Assert.NotEmpty(page.FindAll(".today-section")));
        Assert.Empty(page.FindAll(".rooted-reserved"));
    }

    /// <summary>The sellers of a collection with none in it, which the orders service asks for while Today loads.</summary>
    private sealed class NoSellers : ISellerRepository
    {
        public Task<bool> AddAdoptedAsync(Seller item) => throw new NotSupportedException();

        public Task<SellerList> GetSellersAsync() => Task.FromResult(SellerList.None);

        public Task SaveAsync(Seller seller) => Task.CompletedTask;

        public Task DeleteAsync(Guid id) => Task.CompletedTask;
    }

    /// <summary>A settings store that keeps what was saved, so the line can be turned on before Today opens.</summary>
    private sealed class InMemorySettings : ISettingsRepository
    {
        public Dictionary<Guid, UserSettings> Settings { get; } = [];

        public Task<UserSettings?> GetAsync(Guid id) =>
            Task.FromResult(Settings.TryGetValue(id, out var settings) && !settings.IsDeleted ? settings : null);

        public Task SaveAsync(UserSettings settings)
        {
            Settings[settings.Id] = settings;
            return Task.CompletedTask;
        }
    }
}
