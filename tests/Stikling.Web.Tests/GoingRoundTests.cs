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
    private readonly InMemorySettings settingsStore = new();
    private readonly PutOffsAhead putOffStore = new();

    public GoingRoundTests()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;
        JSInterop.SetupModule("./js/files.js").Mode = JSRuntimeMode.Loose;
        JSInterop.SetupModule("./js/wakelock.js").Mode = JSRuntimeMode.Loose;
        JSInterop.SetupModule("./js/camera.js").Mode = JSRuntimeMode.Loose;

        var photos = EmptyRepository.Of<IPhotoRepository>();
        var settings = new SettingsService(settingsStore);
        var putOffs = new PutOffService(putOffStore);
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

    // Saves every wait hours ahead, as when a fast clock wrote the version before
    private sealed class PutOffsAhead : IPutOffRepository
    {
        public Dictionary<Guid, PutOff> Saved { get; } = [];

        public Task<IReadOnlyList<PutOff>> GetAllAsync() => Task.FromResult<IReadOnlyList<PutOff>>([.. Saved.Values]);

        public Task<PutOff?> GetAsync(Guid id) => Task.FromResult(Saved.GetValueOrDefault(id));

        public Task SaveAsync(PutOff putOff)
        {
            putOff.UpdatedAt = Clock.GetUtcNow().AddHours(3);
            Saved[putOff.Id] = putOff;
            return Task.CompletedTask;
        }
    }

    [Fact]
    public async Task Looked_over_is_saved_with_the_time_of_the_wait_it_starts()
    {
        await settingsStore.SaveAsync(new UserSettings { WateringReminder = true });
        var room = new Place { Name = "Kitchen" };
        await placeStore.SaveAsync(room);
        var plant = new Plant { Nickname = "Fern", PlaceId = room.Id };
        await plantStore.SaveAsync(plant);
        await plantStore.SaveAsync(new Plant { Nickname = "Zebrina", PlaceId = room.Id });
        await careLogStore.SaveAsync(new CareLog { PlantId = plant.Id, OccurredOn = Today.AddDays(-50), Kind = CareKind.Watered });
        await careLogStore.SaveAsync(new CareLog { PlantId = plant.Id, OccurredOn = Today.AddDays(-41), Kind = CareKind.Watered });

        var cut = Render<GoingRound>(p => p.Add(x => x.PlaceId, room.Id));
        cut.WaitForElement(".round-card");
        cut.FindAll("button").Single(b => b.TextContent.Trim() == "Looked over").Click();

        cut.WaitForAssertion(() =>
        {
            var wait = Assert.Single(putOffStore.Saved.Values);
            var entry = Assert.Single(timelineStore.Entries, e => e.Event == TimelineEvent.LookedOver);
            Assert.InRange(wait.UpdatedAt - entry.UpdatedAt, TimeSpan.Zero, TimeSpan.FromTicks(1));
        });
    }

    [Fact]
    public async Task The_last_reading_is_not_repeated_when_the_due_line_names_it()
    {
        await settingsStore.SaveAsync(new UserSettings { WateringReminder = true });
        var room = new Place { Name = "Kitchen" };
        await placeStore.SaveAsync(room);
        var plant = new Plant { Nickname = "Fern", PlaceId = room.Id };
        await plantStore.SaveAsync(plant);
        await careLogStore.SaveAsync(new CareLog { PlantId = plant.Id, OccurredOn = Today.AddDays(-50), Kind = CareKind.Watered });
        await careLogStore.SaveAsync(new CareLog { PlantId = plant.Id, OccurredOn = Today.AddDays(-46), Kind = CareKind.MoistureReading, Moisture = 3 });
        await careLogStore.SaveAsync(new CareLog { PlantId = plant.Id, OccurredOn = Today.AddDays(-41), Kind = CareKind.Watered });
        await careLogStore.SaveAsync(new CareLog { PlantId = plant.Id, OccurredOn = Today.AddDays(-2), Kind = CareKind.MoistureReading, Moisture = 4 });

        var cut = Render<GoingRound>(p => p.Add(x => x.PlaceId, room.Id));
        cut.WaitForAssertion(() =>
        {
            var lines = cut.FindAll(".round-facts .round-meta").Select(line => line.TextContent.Trim()).ToList();
            Assert.Equal(2, lines.Count);
            Assert.Equal("watered 41 days ago", lines[0]);
            Assert.Contains("last reading 4, 2 days ago", lines[1]);
            var sentence = cut.Find(".round-card").GetAttribute("aria-label");
            Assert.Single(System.Text.RegularExpressions.Regex.Matches(sentence!, "last reading 4, 2 days ago").Cast<System.Text.RegularExpressions.Match>());
        });

        await settingsStore.SaveAsync(new UserSettings { WateringReminder = false });
        var withoutDue = Render<GoingRound>(p => p.Add(x => x.PlaceId, room.Id));
        withoutDue.WaitForAssertion(() =>
        {
            var lines = withoutDue.FindAll(".round-facts .round-meta").Select(line => line.TextContent.Trim()).ToList();
            Assert.Single(lines);
            Assert.Equal("watered 41 days ago · last reading 4, 2 days ago", lines[0]);
        });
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

    private sealed class InMemorySettings : ISettingsRepository
    {
        private UserSettings? settings;

        public Task<UserSettings?> GetAsync(Guid id) => Task.FromResult(settings);

        public Task SaveAsync(UserSettings settings)
        {
            this.settings = settings;
            return Task.CompletedTask;
        }
    }

    private sealed class InMemoryFeeds : InMemoryRecords<Feed>, IFeedRepository;
}
