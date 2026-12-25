using Bunit;

using Microsoft.AspNetCore.Components;
using Microsoft.AspNetCore.Components.WebAssembly.Hosting;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.FileProviders;
using Microsoft.Extensions.Logging.Abstractions;

using Stikling.Core.Crosses;
using Stikling.Core.Care;
using Stikling.Core.Examples;
using Stikling.Core.Fields;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Notifications;
using Stikling.Core.Plants;
using Stikling.Core.Promises;
using Stikling.Core.Settings;
using Stikling.Core.Sharing;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;
using Stikling.Web.Services;

using SettingsPage = Stikling.Web.Pages.Settings;

namespace Stikling.Web.Tests;

/// <summary>The Settings page, with every service it asks for: an account that can be used but nobody signed in,
/// and everything else answered with nothing.</summary>
public class SettingsPageTests : RoomMapTestSupport
{
    public SettingsPageTests()
    {
        // A complete account setup, so Account.IsAvailable is true, but nothing on the device says anyone signed in
        var accountSettings = new AccountSettings("pk_test_example", "https://clerk.example.com", new Uri("https://api.example.com"));
        Services.AddSingleton(accountSettings);
        Services.AddSingleton(new GoogleSettings(null));
        Services.AddSingleton(_ => new DeviceFiles(JSInterop.JSRuntime));

        Services.AddSingleton(sp => new AccountService(JSInterop.JSRuntime,
            sp.GetRequiredService<NavigationManager>(), sp.GetRequiredService<DeviceFiles>(), accountSettings));
        Services.AddSingleton(sp => new ThemeService(JSInterop.JSRuntime, sp.GetRequiredService<SettingsService>()));
        Services.AddSingleton(sp => new LookService(JSInterop.JSRuntime, sp.GetRequiredService<SettingsService>()));
        Services.AddSingleton(sp => new DisplayPreferences(sp.GetRequiredService<SettingsService>()));
        Services.AddSingleton(sp => new LanguageService(JSInterop.JSRuntime, sp.GetRequiredService<SettingsService>(),
            sp.GetRequiredService<NavigationManager>(), new TestHostEnvironment()));
        Services.AddSingleton(sp => new PublicPageService(EmptyRepository.Of<IPublicPageServer>(), null!, null!, null!));
        Services.AddSingleton(sp => new CollectionsService(sp.GetRequiredService<DeviceFiles>(),
            sp.GetRequiredService<AccountService>(), sp, null!, sp.GetRequiredService<NavigationManager>(), JSInterop.JSRuntime));
        Services.AddSingleton(sp => new GooglePhotosService(JSInterop.JSRuntime, new GoogleSettings(null),
            sp.GetRequiredService<SettingsService>()));
        Services.AddSingleton(sp => new PlantNameService(new EmptyNameSource(), PlantStore, PropagationStore,
            sp.GetRequiredService<SettingsService>(), new EnglishDeviceLanguages()));
        Services.AddSingleton(sp => new IdentificationService(JSInterop.JSRuntime, sp.GetRequiredService<DeviceFiles>(),
            sp.GetRequiredService<AccountService>(), accountSettings, null!, sp.GetRequiredService<SyncRunner>(),
            sp.GetRequiredService<PlantNameService>()));
        Services.AddSingleton(sp => new NotificationService(JSInterop.JSRuntime, sp.GetRequiredService<DeviceFiles>(),
            null!, sp.GetRequiredService<AccountService>(), sp.GetRequiredService<SettingsService>(), null!,
            new IndexedDb(JSInterop.JSRuntime), Clock, NullLogger<NotificationService>.Instance));
        Services.AddSingleton(sp => new CollectionNumberService(PlantStore, PropagationStore));
        Services.AddSingleton(sp => new ExampleService(PlantStore, PropagationStore, sp.GetRequiredService<IPhotoRepository>(),
            TimelineStore, CareLogStore, CuttingLogStore, EmptyRepository.Of<IExamplePhotos>(), Clock));
        Services.AddSingleton(sp => new TourService(sp.GetRequiredService<NavigationManager>(), JSInterop.JSRuntime));
        Services.AddSingleton(sp => new OwnCareKindService(EmptyRepository.Of<IOwnCareKindRepository>(), CareLogStore));
        Services.AddSingleton(sp => new MeasurementService(EmptyRepository.Of<IMeasurementRepository>(),
            EmptyRepository.Of<IOwnMeasureKindRepository>(), TimelineStore, Clock));
        Services.AddSingleton(sp => new OwnFieldService(EmptyRepository.Of<IOwnFieldRepository>(), PlantStore));
        Services.AddSingleton(EmptyRepository.Of<ICareIntervalRepository>());
    }

    [Fact]
    public void An_old_link_to_care_opens_today()
    {
        Navigate("settings?section=care");

        var page = Render<SettingsPage>();

        page.WaitForAssertion(() =>
        {
            var today = page.Find("#today");
            Assert.DoesNotContain("settings-closed", today.ClassName ?? "");
            Assert.Contains("settings-closed", page.Find("#where").ClassName ?? "");
        });
    }

    [Fact]
    public void A_section_in_the_address_shows_only_that_one_with_a_back_link()
    {
        Navigate("settings?section=where");

        var page = Render<SettingsPage>();

        page.WaitForAssertion(() =>
        {
            Assert.Equal("settings", page.Find("a.settings-back").GetAttribute("href"));
            Assert.DoesNotContain("settings-closed", page.Find("#where").ClassName ?? "");
            Assert.Contains("settings-closed", page.Find("#today").ClassName ?? "");
        });
    }

    [Fact]
    public void Signed_out_with_an_account_available_the_account_card_shows_and_notifications_do_not()
    {
        var page = Render<SettingsPage>();

        page.WaitForAssertion(() =>
        {
            var card = page.Find(".account-card");
            Assert.Equal("With an account", card.QuerySelector("h3")!.TextContent.Trim());
            Assert.NotNull(card.QuerySelector("a.btn-primary[href='sign-in']"));
            Assert.Empty(page.FindAll("#notifications"));
            Assert.Empty(page.FindAll("#calendar"));
            Assert.Empty(page.FindAll("a[href='settings/public-page']"));
        });
    }

    [Fact]
    public async Task Turning_notifications_on_leaves_the_time_unset_until_one_is_picked()
    {
        var store = new InMemorySettings();
        await store.SaveAsync(new UserSettings { Theme = ThemeMode.Dark });
        var module = JSInterop.SetupModule("./js/notifications.js");
        module.Setup<NotificationService.SubscriptionInfo>("subscribe", "key")
            .SetResult(new("https://push.example.com/subscription", "public", "auth", null));
        JSInterop.SetupModule("./js/files.js");
        await using var notifications = new NotificationService(JSInterop.JSRuntime, Services.GetRequiredService<DeviceFiles>(),
            new NotificationServer(), Services.GetRequiredService<AccountService>(), new SettingsService(store), null!,
            new IndexedDb(JSInterop.JSRuntime), Clock, NullLogger<NotificationService>.Instance);

        Assert.Equal(ServerCheck.Available, await notifications.CheckServerAsync());
        Assert.Equal(TurnOnResult.Done, await notifications.TurnOnAsync());
        Assert.Null(store.Settings[UserSettings.SettingsId].NotifyAt);
    }

    private sealed class NotificationServer : INotificationServer
    {
        public Task<string?> GetNotificationKeyAsync() => Task.FromResult<string?>("key");
        public Task PutSubscriptionAsync(SubscriptionRequest subscription) => Task.CompletedTask;
        public Task RemoveSubscriptionAsync(string endpoint) => throw new NotSupportedException();
        public Task PutNotificationDaysAsync(DaysRequest days) => throw new NotSupportedException();
        public Task<System.Net.HttpStatusCode> SendNotificationTestAsync(string endpoint, string? title, string? body) =>
            throw new NotSupportedException();
    }

    [Fact]
    public async Task The_stocktake_reminder_switch_turns_on_and_is_saved()
    {
        // A settings store that keeps what was saved, so the switch is checked against more than the page's own field
        var settings = new InMemorySettings();
        Services.AddSingleton<ISettingsRepository>(settings);
        Services.AddSingleton(new SettingsService(settings));

        var page = Render<SettingsPage>();
        page.WaitForAssertion(() => Assert.Null(page.Find("#stocktake-reminder").GetAttribute("checked")));

        await page.Find("#stocktake-reminder").ChangeAsync(true);

        page.WaitForAssertion(() =>
        {
            Assert.NotNull(page.Find("#stocktake-reminder").GetAttribute("checked"));
            Assert.True(settings.Settings[UserSettings.SettingsId].StocktakeReminder);
        });
    }

    [Fact]
    public async Task The_promises_switch_appears_once_a_promise_exists_and_turns_the_line_on()
    {
        var settings = new InMemorySettings();
        Services.AddSingleton<ISettingsRepository>(settings);
        Services.AddSingleton(new SettingsService(settings));
        var promises = new InMemoryPromises();
        Services.AddSingleton<IPromiseRepository>(promises);
        Services.AddSingleton(new PromiseService(promises, PropagationStore, PlantStore,
            EmptyRepository.Of<ISeedLotRepository>(), EmptyRepository.Of<IPollenRepository>(), TimelineStore,
            CuttingLogStore, CareLogStore, EmptyRepository.Of<IPhotoRepository>(), new SettingsService(settings), Clock));

        // Nothing is promised yet, so there is nothing to turn on
        var page = Render<SettingsPage>();
        page.WaitForAssertion(() => Assert.Single(page.FindAll("#stocktake-reminder")));
        Assert.Empty(page.FindAll("#promises-on-today"));

        await promises.SaveAsync(new Promise { Of = PromiseOf.Propagation, SubjectId = Guid.NewGuid(), To = "Anna", MadeOn = Today });
        page = Render<SettingsPage>();

        page.WaitForAssertion(() => Assert.Single(page.FindAll("#promises-on-today")));
        Assert.Null(page.Find("#promises-on-today").GetAttribute("checked"));
        await page.Find("#promises-on-today").ChangeAsync(true);

        page.WaitForAssertion(() =>
        {
            Assert.NotNull(page.Find("#promises-on-today").GetAttribute("checked"));
            Assert.True(settings.Settings[UserSettings.SettingsId].PromisesOnToday);
        });
    }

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

    internal sealed class TestHostEnvironment : IWebAssemblyHostEnvironment
    {
        public string Environment => "Production";
        public string BaseAddress => "https://localhost/";
        public IFileProvider ContentRootFileProvider { get; } = new NullFileProvider();
        public string ContentRootPath => "/";
        public IFileProvider WebRootFileProvider { get; } = new NullFileProvider();
        public string WebRootPath => "/";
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
