using Bunit;

using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Logging.Abstractions;

using Stikling.Core.Away;
using Stikling.Core.Care;
using Stikling.Core.Feeds;
using Stikling.Core.Lights;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Products;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Settings;
using Stikling.Core.Timeline;
using Stikling.Core.Today;
using Stikling.Web.Pages;
using Stikling.Web.Services;

using GoingRound = Stikling.Web.Pages.GoingRound;

namespace Stikling.Web.Tests;

/// <summary>The round, with in-memory stores for what it writes and empty repositories for the rest.</summary>
public class GoingRoundTests : BunitContext
{
    private static readonly TimeProvider Clock = new FixedTimeProvider(new DateTimeOffset(2026, 4, 20, 12, 0, 0, TimeSpan.Zero));

    private static DateOnly Today => Clock.Today();

    private readonly InMemoryPlaces placeStore = new();
    private readonly InMemoryPlants plantStore = new();
    private readonly InMemoryPropagations propagationStore = new();
    private readonly InMemoryTimeline timelineStore = new();
    private readonly InMemoryCareLogs careLogStore = new();
    private readonly InMemoryFeeds feedStore = new();

    public GoingRoundTests()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;
        JSInterop.SetupModule("./js/files.js").Mode = JSRuntimeMode.Loose;
        JSInterop.SetupModule("./js/wakelock.js").Mode = JSRuntimeMode.Loose;
        JSInterop.SetupModule("./js/camera.js").Mode = JSRuntimeMode.Loose;

        var photos = EmptyRepository.Of<IPhotoRepository>();
        var settings = new SettingsService(EmptyRepository.Of<ISettingsRepository>());
        var putOffs = new PutOffService(EmptyRepository.Of<IPutOffRepository>());
        var care = new CareService(careLogStore, timelineStore, plantStore, feedStore,
            EmptyRepository.Of<IProductRepository>(), EmptyRepository.Of<IOwnCareKindRepository>(), Clock);
        var timeline = new TimelineService(timelineStore, photos, EmptyRepository.Of<IMeasurementRepository>(), Clock);

        Services.AddSingleton<IPlantRepository>(plantStore);
        Services.AddSingleton<IPropagationRepository>(propagationStore);
        Services.AddSingleton<ITimelineRepository>(timelineStore);
        Services.AddSingleton<ICareLogRepository>(careLogStore);
        Services.AddSingleton(photos);
        Services.AddSingleton(EmptyRepository.Of<IPotRepository>());
        Services.AddSingleton(EmptyRepository.Of<IPestCaseRepository>());
        Services.AddSingleton(settings);
        Services.AddSingleton(putOffs);
        Services.AddSingleton(care);
        Services.AddSingleton(timeline);
        Services.AddSingleton(new GrowLightService(EmptyRepository.Of<IGrowLightRepository>()));
        Services.AddSingleton(new AwayService(EmptyRepository.Of<IAwayStretchRepository>()));
        Services.AddSingleton(new RoomService(placeStore, plantStore, propagationStore));
        Services.AddSingleton(new WateringAnswers(care, careLogStore, putOffs, Clock));
        Services.AddSingleton(new ScreenAwake(JSInterop.JSRuntime, settings));
        Services.AddSingleton(new Announcer());
        Services.AddSingleton(new DeviceFiles(JSInterop.JSRuntime));
        Services.AddSingleton(new CoverPhotos(photos));
        // Only asked for a photo, which these tests never take
        Services.AddSingleton(new CameraService(JSInterop.JSRuntime, null!));
        Services.AddSingleton(new SubjectPhotos(null!, timeline, plantStore, propagationStore, null!));
        Services.AddSingleton<TimeProvider>(Clock);
        Services.AddSingleton<ILogger<GoingRound>>(NullLogger<GoingRound>.Instance);
    }

    [Fact]
    public async Task Taking_back_a_watering_also_takes_back_the_feed_logged_with_it()
    {
        var feed = new Feed { Name = "Aroid feed", Products = [new ProductDose { Name = "Fertiliser", Amount = 2 }] };
        await feedStore.SaveAsync(feed);
        var room = new Place { Name = "Kitchen" };
        await placeStore.SaveAsync(room);
        await plantStore.SaveAsync(new Plant { Nickname = "Monstera", PlaceId = room.Id, WateringFeedId = feed.Id });
        // A second plant, so the round goes on to another card instead of ending
        await plantStore.SaveAsync(new Plant { Nickname = "Zebrina", PlaceId = room.Id });

        var cut = Render<GoingRound>(p => p.Add(x => x.PlaceId, room.Id));
        cut.WaitForElement("button.round-action.btn-primary").Click();
        cut.WaitForAssertion(() => Assert.Equal(2, careLogStore.Records.Values.Count(l => !l.IsDeleted)));

        cut.Find("button.round-back").Click();
        cut.WaitForElement("button.round-action.btn-primary[aria-pressed=true]").Click();

        cut.WaitForAssertion(() => Assert.DoesNotContain(careLogStore.Records.Values, l => !l.IsDeleted));
    }

    private sealed class InMemoryFeeds : InMemoryRecords<Feed>, IFeedRepository;
}
