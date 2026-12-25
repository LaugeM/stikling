using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using Bunit;
using Bunit.TestDoubles;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.JSInterop;
using Stikling.Core.Names;
using Stikling.Core.People;
using Stikling.Core.Settings;
using Stikling.Core.Sharing;
using Stikling.Core.Sync;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>How the app looks after a sync that ended early, since the look is kept outside the databases.</summary>
public class SyncRunnerTests : BunitContext, IAsyncLifetime
{
    private static readonly Guid Kitchen = new("11111111-1111-1111-1111-111111111111");
    private static readonly Guid Garden = new("22222222-2222-2222-2222-222222222222");
    private static readonly Guid Someone = new("33333333-3333-3333-3333-333333333333");
    private static readonly Guid Other = new("44444444-4444-4444-4444-444444444444");
    private const string SettingsWithoutLanguage = """{"id":"00000000-0000-0000-0000-000000000001","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z","theme":"Light"}""";

    private readonly Device device = new();
    private HttpListener? server;
    private SyncRunner? runner;

    Task IAsyncLifetime.InitializeAsync() => Task.CompletedTask;

    async Task IAsyncLifetime.DisposeAsync()
    {
        if (runner is not null)
            await runner.DisposeAsync();
        server?.Close();
        await DisposeAsync();
    }

    private BunitNavigationManager Navigation => (BunitNavigationManager)Services.GetRequiredService<NavigationManager>();

    /// <summary>The app as it starts with somebody signed in since last time, once its first sync is over.</summary>
    private async Task StartAsync(string address = "http://127.0.0.1:1/")
    {
        var time = TimeProvider.System;
        var files = new DeviceFiles(device);
        var store = new IndexedDbSyncStore(device);
        var db = new IndexedDb(device);
        var settings = new SettingsService(new IndexedDbSettingsRepository(db, time));
        var clerk = new AccountSettings("key", "https://clerk.example", new Uri(address));
        var account = new AccountService(device, Navigation, files, clerk);
        var api = new StiklingApi(clerk, account, null!, null!, files);
        var collections = new CollectionsService(files, account, Services, store, Navigation, device);
        runner = new SyncRunner(
            account, collections, api, store, db, new ThemeService(device, settings), new LookService(device, settings),
            new LanguageService(device, settings, Navigation, new SettingsPageTests.TestHostEnvironment()),
            new DisplayPreferences(settings), NullLogger<SyncRunner>.Instance, new PlantNameService(null!, null!, null!, settings, null!),
            new ShareLinkService(api), new PublicPageService(api, null!, null!, null!), files,
            new NotificationService(device, files, api, account, settings, null!, db, time, NullLogger<NotificationService>.Instance),
            null!, new Adoption([], (_, _) => { }), device, time);

        await collections.LoadAsync();
        await runner.StartAsync();
        await runner.SyncNowAsync();
    }

    /// <summary>Somebody's own collection is open and has their look, beside plants another person kept in the main database.</summary>
    private void OpenBesideSomebodyElsesPlants()
    {
        device.Files["signed-in"] = "yes";
        device.Files["current-person"] = Someone.ToString();
        device.Files[OpenCollection.Key] = Garden.ToString();
        device.Files[CollectionRegistry.KeyFor(Someone)] = new CollectionRegistry(
            Someone, null, Garden, [new RegisteredCollection(Garden, "Garden", CollectionRole.Editor, true, true)]).ToJson();
        device.Copies =
        [
            new DeviceCopy(null, Kitchen, Other, "other", Records: 1),
            new DeviceCopy(Garden, Garden, Someone, "someone", Records: 1),
        ];
        device.Theme = "dark";
        device.Language = "da";
    }

    [Theory]
    [InlineData("")]
    [InlineData("plants")]
    public async Task A_session_found_to_be_over_by_a_sync_leaves_no_look_on_somebody_elses_plants(string page)
    {
        OpenBesideSomebodyElsesPlants();
        Navigation.NavigateTo(page);

        await StartAsync();

        Assert.True(device.MainIsOpen);
        Assert.Null(device.Files.GetValueOrDefault(OpenCollection.Key));
        Assert.Equal("system", device.Theme);
        Assert.Null(device.Language);
        Assert.True(Navigation.History.First().Options.ForceLoad);
        Assert.Equal("/", new Uri(Navigation.Uri).AbsolutePath);
        Assert.False(runner!.SignedIn);
    }

    [Fact]
    public async Task A_session_the_page_found_to_be_over_leaves_no_look_on_somebody_elses_plants()
    {
        OpenBesideSomebodyElsesPlants();
        // The page takes the marker away between the start of the app and the sync
        device.BeforeSync = () => device.Files.Remove("signed-in");

        await StartAsync();

        Assert.True(device.MainIsOpen);
        Assert.Equal("system", device.Theme);
        Assert.Null(device.Language);
        Assert.False(runner!.SignedIn);
        // Asking would load the sign-in and could mark the person as signed in again
        Assert.DoesNotContain("load", device.Calls);
    }

    [Theory]
    [InlineData("account")]
    [InlineData("sign-in?return=join/abc")]
    [InlineData("join/abc")]
    [InlineData("received/abc")]
    public async Task A_session_found_to_be_over_keeps_a_page_that_is_not_about_the_collection(string page)
    {
        OpenBesideSomebodyElsesPlants();
        Navigation.NavigateTo(page);

        await StartAsync();

        Assert.True(device.MainIsOpen);
        Assert.True(Navigation.History.First().Options.ForceLoad);
        Assert.Equal(Navigation.BaseUri + page, Navigation.Uri);
    }

    [Fact]
    public async Task A_session_that_is_over_changes_nothing_when_the_main_database_was_open()
    {
        OpenBesideSomebodyElsesPlants();
        device.Files.Remove(OpenCollection.Key);

        await StartAsync();

        Assert.Equal("dark", device.Theme);
        Assert.Equal("da", device.Language);
        Assert.Empty(Navigation.History);
    }

    [Fact]
    public async Task The_language_of_a_deleted_account_goes_although_the_sync_fails_afterwards()
    {
        SignIn();
        device.Settings[""] = SettingsWithoutLanguage.Replace("Light", "Dark").Replace("\"theme\"", "\"language\":\"da\",\"theme\"");
        device.Inherited = true;
        device.Theme = "dark";
        device.Language = "da";

        await StartAsync(Serve(Kitchen));

        Assert.NotNull(runner!.Problem);
        Assert.False(device.Inherited);
        Assert.Equal("light", device.Theme);
        Assert.Null(device.Language);
    }

    [Fact]
    public async Task The_look_of_somebody_elses_plants_goes_although_the_first_sync_fails()
    {
        OpenBesideSomebodyElsesPlants();
        device.Session = new AccountState(true, null, "someone");

        await StartAsync(Serve(Garden, settings: false));

        Assert.NotNull(runner!.Problem);
        Assert.Equal("system", device.Theme);
        Assert.Null(device.Language);
    }

    private void SignIn()
    {
        device.Files["signed-in"] = "yes";
        device.Session = new AccountState(true, null, "someone");
        device.Main = Kitchen;
        device.Copies = [new DeviceCopy(null, Kitchen, Someone, "someone", Records: 1)];
    }

    /// <summary>An API that answers everything but what is sent to it, and gives its address.</summary>
    private string Serve(Guid collection, bool settings = true)
    {
        var probe = new TcpListener(IPAddress.Loopback, 0);
        probe.Start();
        var address = $"http://127.0.0.1:{((IPEndPoint)probe.LocalEndpoint).Port}/";
        probe.Stop();
        server = new HttpListener();
        server.Prefixes.Add(address);
        server.Start();
        _ = AnswerAsync(server);
        return address;

        async Task AnswerAsync(HttpListener listener)
        {
            try
            {
                while (true)
                {
                    var context = await listener.GetContextAsync();
                    var (status, body) = (context.Request.HttpMethod, context.Request.Url!.AbsolutePath) switch
                    {
                        ("GET", "/me") => (200, $$"""{"personId":"{{Someone}}","collections":[{"id":"{{collection}}","name":"Plants","role":"Editor","managesPeople":true,"isOwner":true}]}"""),
                        ("GET", "/me/settings") => settings ? (200, SettingsWithoutLanguage) : (204, ""),
                        ("GET", var path) when path.EndsWith("/records") => (200, """{"records":[],"next":0,"more":false}"""),
                        ("GET", "/health") => (200, "{}"),
                        _ => (500, ""),
                    };
                    context.Response.StatusCode = status;
                    context.Response.ContentType = "application/json";
                    if (body.Length > 0)
                        await context.Response.OutputStream.WriteAsync(Encoding.UTF8.GetBytes(body));
                    context.Response.Close();
                }
            }
            catch (Exception e) when (e is HttpListenerException or ObjectDisposedException)
            {
                // The test is over
            }
        }
    }

    /// <summary>What the JavaScript modules keep on the device, with one plant that waits to be sent.</summary>
    private sealed class Device : IJSRuntime, IJSObjectReference
    {
        private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);

        public Dictionary<string, string?> Files { get; } = [];

        /// <summary>The settings in each database, the main one under no name.</summary>
        public Dictionary<string, string> Settings { get; } = [];

        public List<string> Calls { get; } = [];
        public List<DeviceCopy> Copies { get; set; } = [];
        public AccountState Session { get; set; } = new(false, null);
        public Guid? Main { get; set; }
        public bool Inherited { get; set; }
        public string Theme { get; set; } = "system";
        public string? Language { get; set; }
        public Action? BeforeSync { get; set; }
        public bool MainIsOpen { get; private set; }

        public async ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args)
        {
            Calls.Add(identifier);
            switch (identifier)
            {
                case "import":
                    return (TValue)(object)this;
                case "runLocked":
                    BeforeSync?.Invoke();
                    await ((DotNetObjectReference<SyncRunner>)args![0]!).Value.RunAsync();
                    return default!;
                case "load":
                    return (TValue)(object)Session;
                case "getToken":
                    return (TValue)(object)"token";
                case "get" when args!.Length == 1:
                    return (TValue)(object?)Files.GetValueOrDefault((string)args[0]!)!;
                case "set":
                    Files[(string)args![0]!] = (string?)args[1];
                    return default!;
                case "get":
                    return JsonSerializer.Deserialize<TValue>(Settings.GetValueOrDefault(OpenName) ?? "null", Web)!;
                case "openCollection":
                    MainIsOpen = args?[0] is null;
                    return default!;
                case "listCopies":
                    return (TValue)(object)Copies.ToList();
                case "mainCollectionId":
                    return (TValue)(object?)Main!;
                case "whoseSettings":
                    return (TValue)(object)(Inherited ? "inherited" : "own");
                case "prepareSync":
                    return (TValue)(object)true;
                case "replaceInheritedSettings":
                    if (!Inherited)
                        return (TValue)(object)false;
                    Inherited = false;
                    Settings[OpenName] = ((JsonElement)args![0]!).GetRawText();
                    return (TValue)(object)true;
                case "getMany":
                    return (TValue)(object)new List<JsonElement>();
                case "getPending":
                    var id = Guid.NewGuid();
                    var plant = JsonElement.Parse($$"""{"id":"{{id}}","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z"}""");
                    return (TValue)(object)new List<PendingRecord> { new("plants", id, plant, "1") };
                case "stiklingTheme.getMode":
                    return (TValue)(object)Theme;
                case "stiklingTheme.setMode":
                    return (TValue)(object)(Theme = (string)args![0]!);
                case "stiklingLanguage.get":
                    return (TValue)(object?)Language!;
                case "stiklingLanguage.set":
                    Language = (string?)args![0];
                    return default!;
                default:
                    return default!;
            }
        }

        // The database is chosen by what is kept as open, until the app switches without a reload
        private string OpenName => MainIsOpen ? "" : Files.GetValueOrDefault(OpenCollection.Key) ?? "";

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args) =>
            InvokeAsync<TValue>(identifier, args);

        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }
}
