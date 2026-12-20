using System.Text.Json;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.JSInterop;
using Stikling.Core.Sharing;
using Stikling.Core.Sync;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>
/// What signing out does about a settings edit that is still waiting: whose it is noted as, and when. The
/// browser side is a recording stand-in that answers each JavaScript call in order.
/// </summary>
public class SyncRunnerSignOutTests
{
    private static readonly Guid Person = Guid.NewGuid();
    private static readonly JsonElement Record = JsonSerializer.SerializeToElement(
        new { id = Guid.NewGuid(), createdAt = "2026-09-28T12:00:00Z", updatedAt = "2026-09-28T12:00:00Z", highContrast = true });

    private readonly RecordingJs js = new();

    private SyncRunner Runner()
    {
        var settings = new AccountSettings("pk_test_example", "https://clerk.example.com", new Uri("https://api.example.com"));
        var files = new DeviceFiles(js);
        var account = new AccountService(js, null!, files, settings);
        var store = new IndexedDbSyncStore(js);
        var api = new StiklingApi(settings, account, null!, null!, files);
        var collections = new CollectionsService(files, account, null!, store, null!, js);
        var notifications = new NotificationService(js, files, null!, account, null!, null!, null!, TimeProvider.System,
            NullLogger<NotificationService>.Instance);
        var calendar = new CalendarFeedService(files, api, account, null!, null!, store, null!, TimeProvider.System,
            NullLogger<CalendarFeedService>.Instance);
        return new SyncRunner(account, collections, api, store, null!, null!, null!, null!, null!,
            NullLogger<SyncRunner>.Instance, null!, new ShareLinkService(null!), new PublicPageService(null!, null!, null!, null!),
            files, notifications, calendar, js, TimeProvider.System)
        {
            SignOutSettingsWait = TimeSpan.FromMilliseconds(200)
        };
    }

    private void SettingsEditWaiting(Guid? signedInPerson)
    {
        js.Answer("db.js", "getPending", new List<PendingRecord> { new(SyncKinds.Settings, Guid.NewGuid(), Record, "mark-1") });
        js.Answer("db.js", "getSignedInPerson", signedInPerson);
        js.Answer("account.js", "signOut", new AccountState(false, null));
    }

    [Fact]
    public async Task The_waiting_edit_is_noted_for_the_person_who_was_signed_in_before_Clerk_signs_out()
    {
        SettingsEditWaiting(Person);

        await Runner().SignOutAsync(keepData: true, "/");

        var note = js.Calls.First(c => c.Is("db.js", "saveSettingsEditOwner"));
        Assert.Equal([Person, "mark-1"], note.Args.Take(2));
        Assert.True(js.Calls.IndexOf(note) < js.Calls.IndexOf(js.Calls.Single(c => c.Is("account.js", "signOut"))));
    }

    [Fact]
    public async Task Nothing_is_noted_when_nobody_is_known_to_have_been_signed_in()
    {
        SettingsEditWaiting(null);

        await Runner().SignOutAsync(keepData: true, "/");

        Assert.DoesNotContain(js.Calls, c => c.Is("db.js", "saveSettingsEditOwner"));
        Assert.Contains(js.Calls, c => c.Is("account.js", "signOut"));
    }

    [Fact]
    public async Task Nothing_is_noted_when_no_edit_is_waiting()
    {
        js.Answer("db.js", "getSignedInPerson", Person);
        js.Answer("account.js", "signOut", new AccountState(false, null));

        await Runner().SignOutAsync(keepData: true, "/");

        Assert.DoesNotContain(js.Calls, c => c.Is("db.js", "saveSettingsEditOwner"));
    }

    [Fact]
    public async Task A_send_that_never_gets_a_token_is_given_up_on_and_signing_out_carries_on()
    {
        SettingsEditWaiting(Person);
        js.HangUntilCancelled("account.js", "getToken");

        await Runner().SignOutAsync(keepData: true, "/");

        var calls = js.Calls.Select(c => $"{c.Module}:{c.Identifier}").ToList();
        Assert.Contains("account.js:getToken", calls);
        Assert.True(js.Cancelled);
        Assert.True(calls.IndexOf("db.js:saveSettingsEditOwner") < calls.IndexOf("account.js:signOut"));
    }
}

/// <summary>An <see cref="IJSRuntime"/> that notes every call a module gets and answers from what it was told.</summary>
internal sealed class RecordingJs : IJSRuntime
{
    internal sealed record Call(string Module, string Identifier, object?[] Args)
    {
        public bool Is(string module, string identifier) => Module == module && Identifier == identifier;
    }

    private readonly Dictionary<(string Module, string Identifier), object?> answers = [];
    private readonly HashSet<(string Module, string Identifier)> hangs = [];

    public List<Call> Calls { get; } = [];

    /// <summary>True once a call that hung was cancelled.</summary>
    public bool Cancelled { get; private set; }

    public void Answer(string module, string identifier, object? value) => answers[(module, identifier)] = value;

    public void HangUntilCancelled(string module, string identifier) => hangs.Add((module, identifier));

    public ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args) =>
        InvokeAsync<TValue>(identifier, CancellationToken.None, args);

    public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args)
    {
        if (identifier == "import")
            return new((TValue)(object)new Module(this, Path.GetFileName((string)args![0]!)));

        throw new InvalidOperationException($"Nothing but imports go to the runtime: {identifier}");
    }

    private sealed class Module(RecordingJs owner, string name) : IJSObjectReference
    {
        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args) =>
            InvokeAsync<TValue>(identifier, CancellationToken.None, args);

        public async ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args)
        {
            owner.Calls.Add(new Call(name, identifier, args ?? []));
            if (owner.hangs.Contains((name, identifier)))
            {
                try
                {
                    await Task.Delay(Timeout.Infinite, cancellationToken);
                }
                catch (OperationCanceledException)
                {
                    owner.Cancelled = true;
                    throw;
                }
            }

            if (owner.answers.TryGetValue((name, identifier), out var answer))
                return (TValue)answer!;

            // Lists come back empty and everything else as nothing, like a database with nothing in it
            return typeof(TValue).IsGenericType && typeof(TValue).GetGenericTypeDefinition() == typeof(List<>)
                ? (TValue)Activator.CreateInstance(typeof(TValue))!
                : default!;
        }

        public ValueTask DisposeAsync() => default;
    }
}
