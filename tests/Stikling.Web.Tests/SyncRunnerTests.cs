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
using Stikling.Web.Components;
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
    private AccountService? account;
    private CollectionsService? collections;

    private readonly TaskCompletionSource reloaded = new(TaskCreationOptions.RunContinuationsAsynchronously);

    Task IAsyncLifetime.InitializeAsync()
    {
        Services.AddSingleton(_ => collections!);
        Services.AddSingleton(_ => runner!);
        // Read the history when navigation completes. Polling it can race with the next push.
        var navigation = Navigation;
        navigation.LocationChanged += (_, _) =>
        {
            if (navigation.History.First().Options.ForceLoad)
                reloaded.TrySetResult();
        };
        return Task.CompletedTask;
    }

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
        account = new AccountService(device, Navigation, files, clerk);
        var api = new StiklingApi(clerk, account, null!, null!, files);
        // Other tests run actions of their own at the same time
        collections = new CollectionsService(files, account, Services, store, Navigation, device) { IsBusy = () => false };
        runner = new SyncRunner(
            account, collections, api, store, db, new ThemeService(device, settings), new LookService(device, settings),
            new LanguageService(device, settings, Navigation, new SettingsPageTests.TestHostEnvironment()),
            new DisplayPreferences(settings), NullLogger<SyncRunner>.Instance, new PlantNameService(null!, null!, null!, settings, null!),
            new ShareLinkService(api), new PublicPageService(api, null!, null!, null!), files,
            new NotificationService(device, files, api, account, settings, null!, db, time, NullLogger<NotificationService>.Instance),
            new CalendarFeedService(files, api, account, settings, null!, store, Navigation, time, NullLogger<CalendarFeedService>.Instance),
            new Adoption([], (_, _) => { }), device, time);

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

    /// <summary>The ways a session is found to be over: by a sync, by the page taking its marker away, and by Clerk.</summary>
    public enum Ending { FoundBySync, MarkerGone, ToldByClerk }

    private async Task StartAndEndSessionAsync(Ending ending = Ending.FoundBySync)
    {
        OpenBesideSomebodyElsesPlants();
        if (ending == Ending.MarkerGone)
            device.BeforeSync = () => device.Files.Remove("signed-in");
        if (ending != Ending.ToldByClerk)
        {
            await StartAsync();
            return;
        }

        device.Session = new AccountState(true, null, "someone");
        await StartAsync(Serve(Garden));
        device.Theme = "dark";
        device.Language = "da";
        device.Session = new AccountState(false, null);
        await account!.OnChanged(device.Session);
        await UntilAsync(() => device.Language is null);
    }

    private static async Task UntilAsync(Func<bool> done)
    {
        for (var i = 0; i < 200 && !done(); i++)
            await Task.Delay(10);
        Assert.True(done());
    }

    private Task UntilReloadedAsync() => reloaded.Task.WaitAsync(TimeSpan.FromSeconds(2));

    [Theory]
    [InlineData(Ending.FoundBySync)]
    [InlineData(Ending.MarkerGone)]
    [InlineData(Ending.ToldByClerk)]
    public async Task A_session_that_ends_leaves_an_open_form_and_its_database_alone(Ending ending)
    {
        Navigation.NavigateTo("plants/new");

        await StartAndEndSessionAsync(ending);
        // No page was left, so nothing moved to the main database
        Assert.True(collections!.PendingMove.IsCompleted);
        // The look of the shared collection is gone once the ending has been handled
        await UntilAsync(() => device.Language is null);

        Assert.False(runner!.SignedIn);
        Assert.Equal(Navigation.BaseUri + "plants/new", Navigation.Uri);
        Assert.Single(Navigation.History);
        Assert.DoesNotContain("openCollection", device.Calls);
        Assert.Equal(Garden.ToString(), device.Files[OpenCollection.Key]);
        // The app can be closed from here, and the look is all that would follow it to the other plants
        Assert.Equal("system", device.Theme);
        Assert.Null(device.Language);
    }

    [Fact]
    public async Task A_session_the_page_found_to_be_over_does_not_load_the_sign_in()
    {
        await StartAndEndSessionAsync(Ending.MarkerGone);

        // Asking could mark the person as signed in again
        Assert.DoesNotContain("load", device.Calls);
    }

    [Theory]
    [InlineData(Ending.FoundBySync)]
    [InlineData(Ending.ToldByClerk)]
    public async Task The_next_page_after_a_session_that_ended_opens_the_main_database(Ending ending)
    {
        Navigation.NavigateTo("plants/new");
        await StartAndEndSessionAsync(ending);
        // Chosen on the page that stayed, so it was kept in the shared collection
        device.Theme = "dark";

        Navigation.NavigateTo("rooms");
        await UntilReloadedAsync();

        Assert.Null(device.Files[OpenCollection.Key]);
        Assert.Equal(Navigation.BaseUri + "rooms", Navigation.Uri);
        Assert.Equal("system", device.Theme);
        // Everything up to the reload was still kept in the database the app was opened with
        Assert.DoesNotContain("openCollection", device.Calls);
    }

    [Theory]
    [InlineData("account", "account")]
    [InlineData("sign-in?return=join/abc", "sign-in?return=join/abc")]
    [InlineData("join/55555555-5555-5555-5555-555555555555", "join/55555555-5555-5555-5555-555555555555")]
    [InlineData("received/abc", "received/abc")]
    // From a scanned label, which opens the plant once the person is signed in
    [InlineData("sign-in?return=l%2F55555555555555555555555555555555", "sign-in?return=l%2F55555555555555555555555555555555")]
    [InlineData("plants/55555555-5555-5555-5555-555555555555", "")]
    public async Task The_main_database_opens_at_the_page_gone_to_unless_it_is_about_one_record(string page, string opened)
    {
        await StartAndEndSessionAsync();

        Navigation.NavigateTo(page);
        await UntilReloadedAsync();

        Assert.Equal(Navigation.BaseUri + opened, Navigation.Uri);
    }

    [Fact]
    public async Task Something_opened_on_the_same_page_does_not_open_the_main_database()
    {
        Navigation.NavigateTo("plants");
        await StartAndEndSessionAsync();

        Navigation.NavigateTo("plants?filter=thirsty");
        await collections!.PendingMove;
        await Task.Yield();

        Assert.DoesNotContain(Navigation.History, h => h.Options.ForceLoad);
        Assert.Equal(Garden.ToString(), device.Files[OpenCollection.Key]);
    }

    [Fact]
    public async Task A_save_that_goes_to_another_page_is_over_before_the_main_database_opens()
    {
        Navigation.NavigateTo("plants/new");
        await StartAndEndSessionAsync();
        var saving = true;
        var polls = 0;
        collections!.IsBusy = () => { Interlocked.Increment(ref polls); return saving; };

        Navigation.NavigateTo("plants");
        // It asks again after a wait while the save goes on, and doesn't move to the main database yet
        await UntilAsync(() => Volatile.Read(ref polls) > 1);

        Assert.DoesNotContain(Navigation.History, h => h.Options.ForceLoad);
        Assert.Equal(Garden.ToString(), device.Files[OpenCollection.Key]);
        Assert.DoesNotContain("openCollection", device.Calls);

        saving = false;
        await UntilReloadedAsync();
        Assert.Null(device.Files[OpenCollection.Key]);
    }

    [Fact]
    public async Task A_long_save_does_not_take_what_is_typed_on_the_page_after_it()
    {
        Navigation.NavigateTo("plants/new");
        await StartAndEndSessionAsync();
        var saving = true;
        collections!.IsBusy = () => saving;
        // A long wait in the test's terms, so what is typed on the page isn't taken by the move
        collections!.LongestWait = TimeSpan.FromMilliseconds(100);

        Navigation.NavigateTo("notes/new");
        await collections!.PendingMove.WaitAsync(TimeSpan.FromSeconds(2));
        saving = false;
        await Task.Yield();
        Assert.DoesNotContain(Navigation.History, h => h.Options.ForceLoad);

        Navigation.NavigateTo("plants");
        await UntilReloadedAsync();
    }

    [Fact]
    public async Task The_answer_to_a_sign_in_from_the_phone_app_is_not_lost_with_a_reload()
    {
        await StartAndEndSessionAsync();

        Navigation.NavigateTo("auth/android-callback");
        await collections!.PendingMove;
        await Task.Yield();
        Assert.DoesNotContain(Navigation.History, h => h.Options.ForceLoad);

        Navigation.NavigateTo("plants");
        await UntilReloadedAsync();
    }

    [Fact]
    public async Task What_is_saved_after_the_session_ended_still_has_the_person_and_their_role()
    {
        await StartAndEndSessionAsync();

        Assert.Equal(Someone, await collections!.GetPersonIdAsync());
        Assert.Equal(CollectionRole.Editor, (await collections.GetAccessAsync()).Role);
        Assert.Equal(Garden, collections.Current?.Id);
    }

    [Fact]
    public async Task Signing_in_again_keeps_the_shared_collection_open()
    {
        await StartAndEndSessionAsync(Ending.ToldByClerk);
        device.Session = new AccountState(true, null, "someone");
        device.Files["signed-in"] = "yes";
        await account!.OnChanged(device.Session);
        await UntilAsync(() => runner!.SignedIn);

        Navigation.NavigateTo("plants");
        await collections!.PendingMove;
        await Task.Yield();

        Assert.DoesNotContain(Navigation.History, h => h.Options.ForceLoad);
        Assert.Equal(Garden.ToString(), device.Files[OpenCollection.Key]);
    }

    // The first is before anything is forgotten, the next while it is, and the last just before the look changes
    [Theory]
    [InlineData("cancelWaiting", true)]
    [InlineData("forgetSyncState", true)]
    [InlineData("listCopies", true)]
    [InlineData("forgetSyncState", false)]
    [InlineData("listCopies", false)]
    public async Task Signing_in_again_while_the_ending_is_handled_keeps_the_shared_collection_open(string slow, bool toldByClerk)
    {
        OpenBesideSomebodyElsesPlants();
        device.Session = new AccountState(true, null, "someone");
        await StartAsync(Serve(Garden));
        var finished = new TaskCompletionSource();
        device.Calls.Clear();
        device.Settings[Garden.ToString()] = SettingsWithoutLanguage.Replace("Light", "Dark");
        device.Theme = "dark";
        device.Slow = (slow, finished.Task);
        var ended = new AccountState(false, null);
        Task sync = Task.CompletedTask;
        if (toldByClerk)
            await account!.OnChanged(ended);
        else
        {
            // Only the sync finds out, so Clerk has reported nothing
            device.Files.Remove("signed-in");
            sync = runner!.SyncNowAsync();
        }
        await UntilAsync(() => device.Calls.Contains(slow) && !runner!.SignedIn);

        await account!.OnChanged(device.Session);
        device.Slow = null;
        finished.SetResult();
        await sync;
        await UntilAsync(() => !runner!.Running && runner.SignedIn);
        if (toldByClerk)
            await Task.Delay(20);
        Navigation.NavigateTo("plants");
        await collections!.PendingMove;
        await Task.Yield();

        if (slow == "cancelWaiting")
            Assert.DoesNotContain("forgetSyncState", device.Calls);
        Assert.DoesNotContain(Navigation.History, h => h.Options.ForceLoad);
        Assert.Equal(Garden.ToString(), device.Files[OpenCollection.Key]);
        Assert.Equal("dark", device.Theme);
        Assert.Equal("yes", device.Files["signed-in"]);
    }

    [Fact]
    public async Task Nothing_is_made_for_the_main_database_while_a_shared_one_is_still_open()
    {
        await StartAndEndSessionAsync();
        await runner!.AdoptWithoutAccountAsync();
        Assert.DoesNotContain("canAdoptSignedOut", device.Calls);

        // At the next start the main database is the open one
        await runner.DisposeAsync();
        await StartAsync();
        await runner.AdoptWithoutAccountAsync();
        Assert.Contains("canAdoptSignedOut", device.Calls);
    }

    [Fact]
    public async Task A_page_still_at_work_on_what_it_was_asked_holds_the_main_database_back()
    {
        Navigation.NavigateTo("plants/new");
        await StartAndEndSessionAsync();
        var busy = new CollectionsService(null!, null!, null!, null!, null!, null!).IsBusy;
        var polls = 0;
        collections!.IsBusy = () => { Interlocked.Increment(ref polls); return busy(); };
        var saved = new TaskCompletionSource();
        var page = Render<RecordBoundary>(p => p
            .AddCascadingValue(new Microsoft.AspNetCore.Components.RouteData(typeof(SaveButton), new Dictionary<string, object?>()))
            .AddChildContent<SaveButton>(b => b.Add(c => c.Save, () => saved.Task)));

        var click = page.Find("button").ClickAsync(new());
        Navigation.NavigateTo("plants");
        // It asks again after a wait while the save goes on, and doesn't move to the main database yet
        await UntilAsync(() => Volatile.Read(ref polls) > 1);
        Assert.DoesNotContain(Navigation.History, h => h.Options.ForceLoad);

        saved.SetResult();
        await click;
        await UntilReloadedAsync();
    }

    private sealed class SaveButton : RecordComponent
    {
        [Parameter] public Func<Task> Save { get; set; } = () => Task.CompletedTask;

        protected override void BuildRenderTree(Microsoft.AspNetCore.Components.Rendering.RenderTreeBuilder builder)
        {
            builder.OpenElement(0, "button");
            builder.AddAttribute(1, "onclick", EventCallback.Factory.Create(this, () => Save()));
            builder.CloseElement();
        }
    }

    [Fact]
    public async Task The_page_after_a_session_that_ended_says_so_until_somebody_signs_in()
    {
        await StartAndEndSessionAsync();
        var note = Render<SignInEndedNote>();
        // The shared plants are still the ones on the screen
        Assert.Empty(note.Markup.Trim());

        Navigation.NavigateTo("rooms");
        await UntilReloadedAsync();
        note = Render<SignInEndedNote>();
        Assert.Contains("You've been signed out", note.Find("[role=status]").TextContent);
        Assert.Equal("sign-in", note.Find("a").GetAttribute("href"));

        await account!.OnChanged(new AccountState(true, null, "someone"));
        Assert.Null(device.Files.GetValueOrDefault("sign-in-ended"));
        Assert.Empty(Render<SignInEndedNote>().Markup.Trim());
    }

    [Fact]
    public async Task The_line_about_a_session_that_ended_follows_the_page()
    {
        await StartAndEndSessionAsync();
        Navigation.NavigateTo("rooms");
        await UntilReloadedAsync();
        var note = Render<SignInEndedNote>();
        note.WaitForElement("[role=status]");

        Navigation.NavigateTo("sign-in");
        note.WaitForAssertion(() => Assert.Empty(note.Markup.Trim()));

        Navigation.NavigateTo("plants");
        note.WaitForElement("[role=status]");
    }

    /// <summary>What another tab did with the open collection before this one opened the main database.</summary>
    public enum Elsewhere { RemovedIt, LeftOnlySettings, DeletedTheAccountOnly }

    [Theory]
    [InlineData(Elsewhere.RemovedIt, false)]
    [InlineData(Elsewhere.LeftOnlySettings, false)]
    [InlineData(Elsewhere.DeletedTheAccountOnly, false)]
    [InlineData(Elsewhere.RemovedIt, true)]
    [InlineData(Elsewhere.LeftOnlySettings, true)]
    [InlineData(Elsewhere.DeletedTheAccountOnly, true)]
    public async Task Nothing_is_said_about_a_collection_another_tab_took_away(Elsewhere elsewhere, bool nextStart)
    {
        await StartAndEndSessionAsync();
        if (elsewhere == Elsewhere.DeletedTheAccountOnly)
            device.Files["current-person"] = null;
        else
            device.Copies = [device.Copies[0], .. elsewhere == Elsewhere.RemovedIt
                ? Array.Empty<DeviceCopy>() : [device.Copies[1] with { OnlySettings = true }]];

        if (nextStart)
        {
            await runner!.DisposeAsync();
            await StartAsync();
        }
        else
        {
            Navigation.NavigateTo("rooms");
            await UntilReloadedAsync();
        }

        Assert.Empty(Render<SignInEndedNote>().Markup.Trim());
    }

    [Fact]
    public async Task The_line_goes_once_the_collection_it_is_about_is_removed()
    {
        await StartAndEndSessionAsync();
        Navigation.NavigateTo("rooms");
        await UntilReloadedAsync();
        var note = Render<SignInEndedNote>();
        note.WaitForElement("[role=status]");

        Navigation.NavigateTo("account");
        device.Copies.RemoveAt(1);
        Navigation.NavigateTo("plants");

        note.WaitForAssertion(() => Assert.Empty(note.Markup.Trim()));
    }

    [Fact]
    public async Task Deleting_the_account_is_noted_for_other_tabs_before_they_hear_that_the_session_is_over()
    {
        SignIn();
        await StartAsync(Serve(Kitchen));

        await runner!.DeleteAccountAsync([]);

        Assert.Equal(Someone.ToString(), device.DeletedWhenTheSessionEnded);
        Assert.Null(device.Files["account-deleted"]);
    }

    [Theory]
    [InlineData("account")]
    [InlineData("sign-in")]
    [InlineData("join/abc")]
    [InlineData("l/abc")]
    public async Task A_page_that_offers_the_sign_in_does_not_say_it_twice(string page)
    {
        await StartAndEndSessionAsync();
        Navigation.NavigateTo(page);
        await UntilReloadedAsync();

        Assert.Empty(Render<SignInEndedNote>().Markup.Trim());
    }

    [Fact]
    public async Task The_line_about_a_session_that_ended_shows_at_the_next_start_and_can_be_closed()
    {
        await StartAndEndSessionAsync();
        await runner!.DisposeAsync();
        await StartAsync();
        var note = Render<SignInEndedNote>();

        await note.Find("button").ClickAsync(new());

        Assert.Empty(note.Markup.Trim());
        Assert.Empty(Render<SignInEndedNote>().Markup.Trim());
    }

    [Fact]
    public async Task The_next_start_after_a_session_that_ended_opens_the_main_database()
    {
        await StartAndEndSessionAsync();
        await runner!.DisposeAsync();

        await StartAsync();

        Assert.False(collections!.IsSharedOpen);
        Assert.Null(device.Files[OpenCollection.Key]);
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
                        ("DELETE", "/me") => (204, ""),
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

        public string? DeletedWhenTheSessionEnded { get; private set; }

        /// <summary>A call by this name waits for the task.</summary>
        public (string Call, Task Until)? Slow { get; set; }
        public bool MainIsOpen { get; private set; }

        public async ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args)
        {
            Calls.Add(identifier);
            if (Slow is { } slow && slow.Call == identifier)
                await slow.Until;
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
                case "deleteUser":
                    DeletedWhenTheSessionEnded = Files.GetValueOrDefault("account-deleted");
                    return (TValue)(object)(Session = new AccountState(false, null));
                case "getToken":
                    return (TValue)(object)"token";
                case "get" when args!.Length == 1:
                    return (TValue)(object?)Files.GetValueOrDefault((string)args[0]!)!;
                case "set":
                    Files[(string)args![0]!] = (string?)args[1];
                    return default!;
                case "mainSettings":
                    return JsonSerializer.Deserialize<TValue>(Settings.GetValueOrDefault("") ?? "null", Web)!;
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
                case "canAdoptSignedOut":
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
