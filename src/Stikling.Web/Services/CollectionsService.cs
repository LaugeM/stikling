using System.Text.RegularExpressions;
using Microsoft.AspNetCore.Components;
using Microsoft.AspNetCore.Components.Routing;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.JSInterop;
using Stikling.Core.People;

namespace Stikling.Web.Services;

/// <summary>
/// The collections this device holds and which one is open. Each collection the person is invited into
/// has a database of its own on the device. The main database can also hold one they handed over. Only the open
/// one is read, written and synced, and switching reloads the app so nothing keeps state from the other.
/// <para>
/// Which copies are here, whose they are and what is in them is asked of the databases themselves
/// (<see cref="GetCopiesAsync"/>), and <see cref="DeviceCopies"/> decides what the person may list and remove. The list
/// of the person's collections comes from the server on every sync and is kept in <see cref="DeviceFiles"/>, so it can
/// be shown offline. It says what the person is a member of, never what is on the device.
/// </para>
/// Everything that depends on the person's role in the open collection asks
/// <see cref="GetAccessAsync"/>.
/// </summary>
public sealed partial class CollectionsService(
    DeviceFiles files, AccountService account, IServiceProvider services, IndexedDbSyncStore store, NavigationManager nav, IJSRuntime js,
    TimeProvider? time = null)
    : JsModule(js, IndexedDb.ModulePath)
{
    // Asked for when needed: the repositories use this service, and the API reaches them through the photo service, so it can't be a constructor parameter
    private StiklingApi Api => services.GetRequiredService<StiklingApi>();

    // The clock the wait for a page's save is measured on. Program.cs registers TimeProvider.System
    private readonly TimeProvider clock = time ?? TimeProvider.System;

    private CollectionRegistry? registry;
    private Guid? openId;
    private bool loaded;
    internal Guid? StoredMain { get; set; }

    /// <summary>The shared collection that is open, or null when the main database is. Read once at the start.</summary>
    public Guid? OpenId => openId;

    /// <summary>True when a shared collection's database is the one open, not the main one.</summary>
    public bool IsSharedOpen => openId is not null;

    /// <summary>The shared collection that is open, or null when the main database is, or a copy is only open to look at. Kept up to date by <see cref="LoadAsync"/> and every sync.</summary>
    public RegisteredCollection? Open => LookingAt is null && openId is { } id ? registry?.Find(id) : null;

    /// <summary>The key in <see cref="DeviceFiles"/> for the id of the shared collection that closed because the sign-in ended.</summary>
    internal const string SignInEndedKey = "sign-in-ended";

    /// <summary>The key in <see cref="DeviceFiles"/> for the copy that is only open to look at. <c>db.js</c> reads it too, and then writes nothing.</summary>
    internal const string LookingKey = "looking-at";

    /// <summary>
    /// The copy that is open to look at and back up, for one that belongs to a collection the person isn't in, or when nobody
    /// is signed in. Nothing in it can be changed and nothing syncs. Null when the open copy is an ordinary one.
    /// </summary>
    public DeviceCopy? LookingAt { get; private set; }

    /// <summary>
    /// Reads what the device kept, once. Nobody is signed in on a device that was signed out in another tab or
    /// before the app was updated, so it opens the main database: the choice is cleared before anything
    /// has opened a database, so no reload is needed.
    /// </summary>
    public async Task LoadAsync()
    {
        if (loaded)
            return;

        // Each person has a registry of their own. The device remembers whose is in use, until someone else's sync takes over
        registry = await ReadRegistryAsync(files, await files.GetAsync(PersonKey));
        openId = await files.GetOpenCollectionAsync();

        if (openId is not null && OpenCollection.Parse(await files.GetAsync(LookingKey)) == openId)
            LookingAt = (await GetCopiesAsync()).FirstOrDefault(c => c.Id == openId);

        // Signed out, or a collection that isn't in this person's list, opens the main database
        if (openId is not null && LookingAt is null && (!await account.WasSignedInAsync() || registry?.Find(openId.Value) is null))
        {
            if (!await account.WasSignedInAsync())
                await RememberSignInEndedAsync();
            openId = null;
            await files.SetAsync(OpenCollection.Key, null);
        }

        StoredMain = registry is null ? null : await store.MainCollectionIdAsync(registry.PersonId);
        loaded = true;
    }

    /// <summary>The key in <see cref="DeviceFiles"/> for the id of the person whose registry is in use.</summary>
    internal const string PersonKey = "current-person";

    internal static async Task<CollectionRegistry?> ReadRegistryAsync(DeviceFiles files, string? personText)
    {
        if (!Guid.TryParse(personText, out var person))
            return null;

        var read = CollectionRegistry.FromJson(await files.GetAsync(CollectionRegistry.KeyFor(person)));
        return read?.PersonId == person ? read : null;
    }

    /// <summary>
    /// The collection whose database is open: the shared one, or else the one the main database holds. Null before
    /// the first sync, and when the main database holds one the person is no longer in.
    /// </summary>
    public RegisteredCollection? Current => openId is null ? MainEntry : Open;

    // One that is gone is only in the list because of its separate copy
    private RegisteredCollection? MainEntry => StoredMain is { } id && registry?.Find(id) is { Gone: false } main ? main : null;

    /// <summary>
    /// Asks the server for the person's collections and name and brings the list up to date, so a collection
    /// that was just joined can be opened and a new name shows. Returns what the server said, or null when it
    /// listed no collections. Sync does the same on every run.
    /// </summary>
    /// <exception cref="HttpRequestException">The API couldn't be reached or turned the request away.</exception>
    public async Task<Me?> RefreshAsync()
    {
        var me = await Api.GetMeAsync();
        if (me.Collections.Count == 0)
            return null;

        var openBefore = openId;
        await ApplyMeAsync(me);

        // Someone else is signed in than on the last sync, so the shared collection that was open isn't theirs
        if (openBefore is not null && openId is null)
            await SwitchToAsync(null);
        return me;
    }

    /// <summary>
    /// Merges what <c>/me</c> says into the registry and saves it, see <see cref="CollectionRegistry.Merge"/>.
    /// Refreshing this list never changes the database's sync destination.
    /// </summary>
    internal async Task<CollectionRegistry> ApplyMeAsync(Me me)
    {
        await LoadAsync();

        // Someone else is signed in than the person whose list this was. Theirs is read, and the shared
        // collection that was open isn't in it, so the main database opens
        if (registry?.PersonId != me.PersonId)
        {
            registry = await ReadRegistryAsync(files, me.PersonId.ToString("D"));
            await files.SetAsync(PersonKey, me.PersonId.ToString("D"));
            if (LookingAt is null && openId is { } open && registry?.Find(open) is null)
            {
                openId = null;
                await files.SetAsync(OpenCollection.Key, null);
            }
        }

        StoredMain = await store.MainCollectionIdAsync(me.PersonId);
        var mine = me.Collections
            .Select(c => new RegisteredCollection(c.Id, c.Name, CollectionRoles.Parse(c.Role), c.ManagesPeople, c.IsOwner, c.OwnerName))
            .ToList();
        var updated = CollectionRegistry.Merge(registry, me.PersonId, me.Name, mine, StoredMain, await store.SeparateIdsAsync());

        await SaveRegistryAsync(updated);

        // It was opened while signed out, and it is of a collection the person is in, so it goes on as the open one.
        // Whether it may sync is asked of the database like always
        if (LookingAt?.Id is { } looked && updated.Find(looked) is { Gone: false })
        {
            await store.StopLookingAsync();
            LookingAt = null;
        }
        return updated;
    }

    /// <summary>Every copy on this device, as the databases describe themselves.</summary>
    /// <exception cref="JSException">A database couldn't be read.</exception>
    public Task<IReadOnlyList<DeviceCopy>> GetCopiesAsync() => store.ListCopiesAsync();

    /// <summary>What removing the data takes with it for the person who is signed in, and what stays.</summary>
    public async Task<RemovalPlan> GetRemovalAsync()
    {
        await FollowSessionAsync();
        return DeviceCopies.Removal(await GetCopiesAsync(), account.Subject, openId, registry);
    }

    /// <summary>The copies nothing else on the screen leads to, see <see cref="DeviceCopies.OutOfReach"/>.</summary>
    public async Task<IReadOnlyList<DeviceCopy>> GetOutOfReachAsync()
    {
        await LoadAsync();
        var signedIn = await account.WasSignedInAsync();
        return DeviceCopies.OutOfReach(await GetCopiesAsync(), signedIn ? registry : null, account.Subject, openId);
    }

    private string? followed;

    /// <summary>
    /// Uses the list of the person who is signed in, before the server has said who that is. The device remembers
    /// whose list was in use last, which can be somebody else's, but a database knows the sign-in of its person.
    /// </summary>
    internal async Task FollowSessionAsync()
    {
        await LoadAsync();
        if (account.Subject is not { } subject || subject == followed)
            return;

        var copies = await GetCopiesAsync();
        var person = DeviceCopies.PersonFor(copies, subject);
        var isOthers = registry is not null && (person is not null
            ? registry.PersonId != person
            : copies.Any(c => c.PersonId == registry.PersonId && c.OwnerFor(subject) == CopyOwner.SomeoneElses));
        if (isOthers || (registry is null && person is not null))
        {
            registry = await ReadRegistryAsync(files, person?.ToString("D"));
            await files.SetAsync(PersonKey, person?.ToString("D"));
            StoredMain = person is null ? null : await store.MainCollectionIdAsync(person);
        }
        followed = subject;
    }

    public async Task<CollectionRegistry?> GetRegistryAsync()
    {
        await LoadAsync();
        return registry;
    }

    /// <summary>
    /// What the person may do in the open collection. Everything while nobody is signed in and in their own
    /// collection. A shared one that is still open after the session ended keeps their role. A collection they were
    /// removed from reads as a viewer's, and so does one the registry doesn't know, which is the safest.
    /// </summary>
    public async Task<MemberAccess> GetAccessAsync()
    {
        await LoadAsync();
        if (LookingAt is not null)
            return new MemberAccess(registry?.PersonId ?? Guid.Empty, CollectionRole.Viewer, false, false);

        if (registry is null || !IsInShared && !await account.WasSignedInAsync())
            return MemberAccess.Full(Guid.Empty);

        if (openId is { } id)
            return registry.Find(id)?.AccessFor(registry.PersonId) ?? new MemberAccess(registry.PersonId, CollectionRole.Viewer, false, false);

        if (await MustOpenSeparatelyAsync(registry.MainCollectionId))
            return new MemberAccess(registry.PersonId, CollectionRole.Viewer, false, false);

        return MainEntry is { IsOwner: false } shared
            ? shared.AccessFor(registry.PersonId)
            : MemberAccess.Full(registry.PersonId);
    }

    // The app never starts here signed out, so without a session it is the collection of the person who had one
    private bool IsInShared => openId is not null && LookingAt is null;

    internal async Task<bool> MustOpenSeparatelyAsync(Guid? collectionId) =>
        openId is null && collectionId is { } id && StoredMain != id
        && await store.HasSeparateDatabaseAsync(id) && !await store.MainReleasedAsync();

    internal async Task<bool> MainHasDataAsync() =>
        (await GetCopiesAsync()).Any(c => c is { IsMain: true, HasData: true });

    /// <summary>
    /// The signed-in person's id, or null when nobody is and the shared collection they had open is closed. It is what
    /// new care entries, photos and notes are marked with.
    /// </summary>
    public async Task<Guid?> GetPersonIdAsync()
    {
        await LoadAsync();
        return registry is not null && (IsInShared || await account.WasSignedInAsync()) ? registry.PersonId : null;
    }

    /// <summary>
    /// The name of a person in the open collection, as it was when the device last synced it, or null when
    /// nobody is named. People who have left are named too.
    /// </summary>
    public string? NameOf(Guid? personId)
    {
        if (personId is not { } id || registry is null)
            return null;

        var here = Current;
        if (here is not null && here.People.TryGetValue(id, out var name))
            return name;
        return id == registry.PersonId ? registry.PersonName : null;
    }

    /// <summary>
    /// The name to show after an entry as "by {name}": who made it, when it wasn't the person and the open
    /// collection knows them. Null otherwise, so nothing is shown in a collection nobody else is in.
    /// </summary>
    public string? LoggedBy(Guid? createdBy) =>
        createdBy is { } id && registry is not null && id != registry.PersonId ? NameOf(id) : null;

    /// <summary>
    /// Raised when another database is about to open, with or without a reload, so nothing read from the
    /// one that was open is used again.
    /// </summary>
    public event Action? Switching;

    /// <summary>
    /// The collection the main database would sync with, while the database is kept apart from it. Null when it
    /// already syncs, or a shared collection is open.
    /// </summary>
    public RegisteredCollection? Proposed =>
        openId is null && Current is null && registry?.MainCollectionId is { } id ? registry.Find(id) : null;

    /// <summary>
    /// Opens another collection and reloads the app at the front page. Null, or the collection the main
    /// database holds, opens the main database. So does the one proposed for a main database whose plants
    /// aren't in any of the person's collections. They were on the device first, so it opens at the Account page,
    /// which asks about them. An empty one has nothing to ask about. Plants that are known to be somebody else's are left out of it.
    /// </summary>
    public Task SwitchToAsync(Guid? collectionId) => SwitchToAsync(collectionId, openSeparately: false);

    public async Task OpenSeparatelyAsync(Guid collectionId)
    {
        await store.ReleaseUnclaimedMainAsync();
        await SwitchToAsync(collectionId, openSeparately: true);
    }

    /// <summary>
    /// Whether this device has two copies of the open collection: one in the main database and one of its own.
    /// That happens when someone kept the plants here apart from it first, and later chose to sync them with it.
    /// Neither is ever taken away because of the other, since either can hold something that isn't sent.
    /// </summary>
    /// <remarks>One that someone else kept is theirs, so it isn't the person's other copy.</remarks>
    public async Task<bool> HasOtherCopyAsync()
    {
        await LoadAsync();
        if (Current is not { } here || here.Id != StoredMain)
            return false;
        return IsSharedOpen || (await GetCopiesAsync()).Any(c => c.Id == here.Id && c.HasData && c.OwnerFor(account.Subject) != CopyOwner.SomeoneElses);
    }

    /// <summary>Opens the other of the two copies, see <see cref="HasOtherCopyAsync"/>.</summary>
    public Task OpenOtherCopyAsync(Guid collectionId) => IsSharedOpen ? OpenMainAsync() : SwitchToAsync(collectionId, openSeparately: true);

    /// <summary>Opens the main database, whatever it holds.</summary>
    public Task OpenMainAsync() => ReloadToAsync(null, "/");

    private Func<Task>? leaving;
    private string? pageLeft;
    private int moves;

    /// <summary>Whether something the person asked for is still running, which can be a save with more than one step.</summary>
    public Func<bool> IsBusy { get; set; } = () => RecordAction.AnyRunning;

    /// <summary>How long the next page may wait for that. A move later than this could take what somebody has begun to type there.</summary>
    public TimeSpan LongestWait { get; set; } = TimeSpan.FromSeconds(1);

    /// <summary>How often it asks again while it waits for that.</summary>
    public TimeSpan PollInterval { get; set; } = TimeSpan.FromMilliseconds(50);

    /// <summary>The move to the main database the page left behind is doing, so it can be waited for. Completed when there is none.</summary>
    public Task PendingMove { get; private set; } = Task.CompletedTask;

    /// <summary>
    /// Opens the main database once the person goes to another page. What is typed on this one is only on the screen, and
    /// what it saves belongs in the collection it was opened with, so the database is never switched under it.
    /// </summary>
    /// <param name="before">Run just before the app reloads.</param>
    internal void OpenMainAtNextPage(Func<Task> before)
    {
        if (leaving is null)
            nav.LocationChanged += OnLocationChanged;
        leaving = before;
        pageLeft = PathOf(nav.Uri);
    }

    /// <summary>Somebody is signed in again, so the collection stays open.</summary>
    internal void StayInShared()
    {
        nav.LocationChanged -= OnLocationChanged;
        leaving = null;
        moves++;
    }

    /// <summary>
    /// Whether the shared collection that was open closed because the sign-in ended, and nobody has signed in or closed
    /// the line about it since. It is kept on the device, since the app reloads or starts again in between. The databases
    /// are asked each time, since the collection can be removed at any moment, also in another tab.
    /// </summary>
    internal async Task<bool> HasSignInEndedAsync()
    {
        await LoadAsync();
        if (OpenCollection.Parse(await files.GetAsync(SignInEndedKey)) is not { } closed || LookingAt?.Id == closed
            || await account.WasSignedInAsync())
            return false;

        try
        {
            return (await GetCopiesAsync()).Any(c => c.Id == closed && c.HasData);
        }
        catch (JSException)
        {
            // Better to say nothing than something that may not be so
            return false;
        }
    }

    internal Task ForgetSignInEndedAsync() => files.SetAsync(SignInEndedKey, null);

    // Without a list, the account is deleted or its data removed, maybe in another tab that still had one when this one started
    private async Task RememberSignInEndedAsync()
    {
        if (registry is not null && await files.GetAsync(PersonKey) is not null)
            await files.SetAsync(SignInEndedKey, openId?.ToString("D"));
    }

    private void OnLocationChanged(object? sender, LocationChangedEventArgs e)
    {
        // Something opened beside a list, or a filter, is the same page
        if (PathOf(e.Location) != pageLeft)
            PendingMove = OpenMainFromAsync(e.Location);
    }

    private async Task OpenMainFromAsync(string address)
    {
        pageLeft = PathOf(address);
        var move = ++moves;
        // What this page was opened with is only in memory
        if (pageLeft == "auth/android-callback")
            return;

        // A save often goes to another page before it is over
        await Task.Yield();
        // By the clock, since a delay can take much longer than it was asked to on a busy device
        var waited = clock.GetTimestamp();
        while (IsBusy())
        {
            if (clock.GetElapsedTime(waited) >= LongestWait)
                return;
            await Task.Delay(PollInterval, clock);
        }
        if (move != moves || leaving is not { } before)
            return;

        await before();
        if (move != moves)
            return;
        await RememberSignInEndedAsync();
        if (move == moves)
            await ReloadToAsync(null, IsInAnyCollection(address) ? address : "/");
    }

    private string PathOf(string address) => nav.ToBaseRelativePath(address).Split('?', '#')[0].ToLowerInvariant();

    // The page of one plant, room and so on isn't in the main database. The code in a link is looked up when it opens,
    // and the sign-in can carry one to go back to
    private bool IsInAnyCollection(string address) =>
        PathOf(address).Split('/')[0] is "sign-in" or "join" or "received" or "compare" or "l" || !RecordId().IsMatch(address);

    [GeneratedRegex("[0-9a-f]{8}-?([0-9a-f]{4}-?){3}[0-9a-f]{12}", RegexOptions.IgnoreCase)]
    private static partial Regex RecordId();

    /// <summary>Opens a copy from <see cref="GetOutOfReachAsync"/>: the main database as always, any other one to look at.</summary>
    public async Task OpenCopyAsync(DeviceCopy copy)
    {
        Switching?.Invoke();
        await files.SetAsync(LookingKey, copy.Id?.ToString("D"));
        await files.SetAsync(OpenCollection.Key, copy.Id?.ToString("D"));
        nav.NavigateTo("/", forceLoad: true);
    }

    private async Task ReloadToAsync(Guid? collectionId, string page)
    {
        StayInShared();
        Switching?.Invoke();
        await files.SetAsync(LookingKey, null);
        await files.SetAsync(OpenCollection.Key, collectionId?.ToString("D"));
        nav.NavigateTo(page, forceLoad: true);
    }

    private async Task SwitchToAsync(Guid? collectionId, bool openSeparately)
    {
        await LoadAsync();
        var page = "/";
        if (collectionId is { } id)
        {
            // Another tab may have synced or signed out since this one read it
            StoredMain = await store.MainCollectionIdAsync(registry?.PersonId);
            if (id == StoredMain && !openSeparately && registry?.Find(id) is not { Gone: true })
                collectionId = null;
            else if (!openSeparately && id == registry?.MainCollectionId && id != StoredMain
                && (await GetCopiesAsync()) is var copies && !copies.Any(c => c.Id == id && c.HasData)
                && copies.FirstOrDefault(c => c.IsMain) is var main && main?.OwnerFor(account.Subject) != CopyOwner.SomeoneElses)
            {
                collectionId = null;
                if (main is { HasData: true })
                    page = "/account";
            }
        }

        await ReloadToAsync(collectionId, page);
    }

    /// <summary>Whether the main database holds a collection the person owns, as far as this device knows.</summary>
    internal async Task<bool> OwnsMainAsync()
    {
        await LoadAsync();
        return registry is not null && await store.MainCollectionIdAsync(registry.PersonId) is { } id
            && registry.Find(id) is { IsOwner: true };
    }

    /// <summary>
    /// Takes these copies off the device, each as it was when the person said yes, and what was kept about them.
    /// The caller has stopped every sync (<see cref="SyncRunner.RemoveCopiesAsync"/>). When the open copy goes,
    /// the main database is the one in use, and the app has to be reloaded.
    /// </summary>
    /// <returns>Those that are still here, as they are now.</returns>
    internal async Task<IReadOnlyList<DeviceCopy>> RemoveCopiesAsync(IReadOnlyList<DeviceCopy> copies)
    {
        await LoadAsync();
        var left = new List<DeviceCopy>();
        foreach (var copy in copies)
        {
            try
            {
                if (!await store.RemoveCopyAsync(copy))
                {
                    left.Add(copy);
                    continue;
                }
            }
            catch (JSException)
            {
                left.Add(copy);
                continue;
            }

            await files.SetAsync(OpenCollection.KeyFor(SyncRunner.LastSyncKey, copy.Id), null);
            await files.SetAsync(OpenCollection.KeyFor(DeviceFiles.LastBackupKey, copy.Id), null);
            await files.SetAsync(OpenCollection.KeyFor(PendingTagRenames.Key, copy.Id), null);
            await ForgetLineAsync(copy);
        }

        if (copies.Any(c => c.Id == openId && !left.Contains(c)))
            await UseMainAsync();

        if (left.Count == 0)
            return left;

        // More may have been added to them since they were shown, and that is what the next yes is about
        try
        {
            var now = await GetCopiesAsync();
            return [.. now.Where(c => left.Any(l => l.Id == c.Id))];
        }
        catch (JSException)
        {
            return left;
        }
    }

    // The line about a separate copy that is gone, in the list of the person whose it was. Their list needn't be the one in use
    private async Task ForgetLineAsync(DeviceCopy copy)
    {
        if (copy.Id is not { } id)
            return;

        var inUse = registry is not null && (copy.PersonId ?? registry.PersonId) == registry.PersonId;
        var list = inUse ? registry : await ReadRegistryAsync(files, copy.PersonId?.ToString("D"));
        if (list?.Find(id) is null)
            return;

        var rest = list with { Collections = [.. list.Collections.Where(c => c.Id != id)] };
        if (inUse)
            await SaveRegistryAsync(rest);
        else
            await files.SetAsync(CollectionRegistry.KeyFor(list.PersonId), rest.Collections.Count == 0 ? null : rest.ToJson());
    }

    /// <summary>Switches the database in use to the main one without reloading. Any sync on the other one has been stopped.</summary>
    public async Task UseMainAsync()
    {
        Switching?.Invoke();
        openId = null;
        LookingAt = null;
        await (await Module).InvokeVoidAsync("openCollection", null);
    }

    /// <summary>
    /// Forgets the person's list of collections, once their data is removed or their account deleted, except for the
    /// lines of the copies that stay, see <see cref="CollectionRegistry.AfterForgetting"/>.
    /// </summary>
    internal async Task ForgetListAsync(bool deleted)
    {
        await LoadAsync();
        if (registry is not null)
        {
            var kept = registry.AfterForgetting(await GetCopiesAsync(), deleted);
            await files.SetAsync(CollectionRegistry.KeyFor(registry.PersonId), kept?.ToJson());
        }

        await files.SetAsync(PersonKey, null);
        await files.SetAsync(DeletedKey, null);
        registry = null;
        followed = null;
    }

    /// <summary>The key in <see cref="DeviceFiles"/> for the id of the person whose account is deleted while a tab still has their list.</summary>
    private const string DeletedKey = "account-deleted";

    /// <summary>
    /// Remembers that the account was deleted, on another device or just now in this tab, for the other tabs. The list goes
    /// when the sign-in ends, however and whenever that is, since the pages still need it until then.
    /// </summary>
    internal async Task NoteAccountDeletedAsync()
    {
        await LoadAsync();
        if (registry is not null)
            await files.SetAsync(DeletedKey, registry.PersonId.ToString("D"));
    }

    /// <summary>Whether the account of the person whose list is in use was deleted on another device or in another tab.</summary>
    internal async Task<bool> IsAccountDeletedAsync()
    {
        await LoadAsync();
        return registry is not null && await files.GetAsync(DeletedKey) == registry.PersonId.ToString("D");
    }

    /// <summary>Whether the main database is known to belong to somebody else than the person who is signed in, or to anyone when nobody is.</summary>
    internal async Task<bool> IsMainSomeoneElsesAsync()
    {
        var copies = await GetCopiesAsync();
        // A session that ended by itself no longer says who it was, but the open database does
        return (account.Subject ?? copies.FirstOrDefault(c => c.Id == openId)?.Subject) is { } subject
            && copies.Any(c => c.IsMain && c.OwnerFor(subject) == CopyOwner.SomeoneElses);
    }

    /// <summary>Whether the open database holds anything but settings.</summary>
    internal async Task<bool> OpenHasDataAsync() =>
        (await GetCopiesAsync()).Any(c => c.Id == openId && c.HasData);

    internal async Task SaveRegistryAsync(CollectionRegistry updated)
    {
        registry = updated;
        await files.SetAsync(CollectionRegistry.KeyFor(updated.PersonId), updated.ToJson());
        await files.SetAsync(PersonKey, updated.PersonId.ToString("D"));
    }

    public override ValueTask DisposeAsync()
    {
        StayInShared();
        return base.DisposeAsync();
    }
}
