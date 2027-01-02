using Strings = Stikling.Web.Resources;
using System.Net;
using Microsoft.Extensions.Logging;
using Microsoft.JSInterop;
using Stikling.Core;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.People;
using Stikling.Core.Sharing;
using Stikling.Core.Sync;
using static Stikling.Core.Text.Format;

namespace Stikling.Web.Services;

/// <summary>
/// Decides when this device syncs, and runs <see cref="SyncService"/> for whoever is signed in.
/// It syncs once the app is open, a moment after a change, when the connection comes back, when
/// the app is switched back to, and every few minutes while it is on screen. Nothing happens on a
/// device where nobody is signed in, so Clerk isn't loaded there.
/// </summary>
public sealed class SyncRunner(
    AccountService account,
    CollectionsService collections,
    StiklingApi api,
    IndexedDbSyncStore store,
    IndexedDb db,
    ThemeService theme,
    LookService look,
    LanguageService language,
    DisplayPreferences display,
    ILogger<SyncRunner> logger,
    PlantNameService names,
    ShareLinkService shares,
    PublicPageService publicPage,
    DeviceFiles files,
    NotificationService notifications,
    CalendarFeedService calendar,
    Adoption adoption,
    IJSRuntime js,
    TimeProvider time) : JsModule(js, ModulePath), ISyncNow
{
    internal const string ModulePath = "./js/sync.js";

    /// <summary>True when the last sync that brought something left settings this version can't read.</summary>
    public bool SettingsUnavailable { get; private set; }

    /// <summary>When the open database last synced. A shared collection's database has its id added, see <see cref="DeviceFiles.KeyForOpenAsync"/>.</summary>
    internal const string LastSyncKey = "last-sync";

    /// <summary>How long to wait after a change, so a few changes in a row go in one sync.</summary>
    private static readonly TimeSpan AfterChange = TimeSpan.FromSeconds(2);

    private DotNetObjectReference<SyncRunner>? self;
    private bool started;
    private bool signedIn;
    private bool again;
    private bool offline;
    private bool paused;
    private bool busy;
    // Cancelled to cut short what is running, e.g. a wait after the server said too much at once, and then replaced
    private CancellationTokenSource stopping = new();
    private CancellationTokenSource? waiting;
    private Task current = Task.CompletedTask;
    private readonly Dictionary<(Guid, PhotoSize), Task<bool>> fetching = [];
    private readonly HashSet<(Guid, PhotoSize)> notOnServer = [];
    private readonly Dictionary<Guid, Task<bool>> fetchingFiles = [];
    private readonly HashSet<Guid> filesNotOnServer = [];
    private readonly RefusedUploads refusals = new();

    public bool Running { get; private set; }

    /// <summary>True when someone is signed in on this device, as far as the last check knows.</summary>
    public bool SignedIn => signedIn;

    public DateTimeOffset? LastSynced { get; private set; }

    /// <summary>
    /// True during the first sync on this device since signing in, before which the lists may be
    /// empty although the account has plants. Once one has failed, e.g. offline, the retries don't
    /// count, since the problem shows in Settings instead.
    /// </summary>
    public bool FirstSync => Running && LastSynced is null && !firstSyncFailed;

    private bool firstSyncFailed;

    /// <summary>Why the last sync didn't finish, in words for the person, or null when it did.</summary>
    public string? Problem { get; private set; }
    public bool ShowingConfirmation { get; private set; }

    /// <summary>Changes the server wouldn't keep in the last sync. They are tried again next time.</summary>
    public int Refused { get; private set; }

    /// <summary>Changes still waiting because this person's role prevents sending them.</summary>
    public int Blocked { get; private set; }

    public sealed record SyncChoice(Guid PersonId, Guid CollectionId, string Name, bool IsOwner);
    public SyncChoice? AwaitingConfirmation { get; private set; }

    /// <summary>Whether the collection in <see cref="AwaitingConfirmation"/> also has a separate copy on this device, which stays when the person agrees.</summary>
    public bool ChoiceHasSeparateCopy { get; private set; }

    /// <summary>Whose the settings here are, which says what becomes of them when the person agrees.</summary>
    public SettingsFrom ChoiceSettings { get; private set; }

    /// <summary>False when there is nothing here but settings, so the question can't be about plants.</summary>
    public bool ChoiceHasData { get; private set; }

    private SyncChoice? confirmed;

    /// <summary>One attempt only, for the person and collection named on the Account page.</summary>
    public async Task ConfirmSyncAsync(SyncChoice choice)
    {
        if (Running || !signedIn || choice != AwaitingConfirmation)
            return;

        confirmed = choice;
        try
        {
            await SyncNowAsync();
        }
        finally
        {
            confirmed = null;
        }
    }

    /// <summary>The collection that opens after signing out, even when a different one is open now.</summary>
    public async Task<string?> MainCollectionNameAsync()
    {
        var registry = await collections.GetRegistryAsync();
        return await store.MainCollectionIdAsync(registry?.PersonId) is { } id && registry?.Find(id) is { Gone: false } main
            ? CollectionText.Name(main)
            : null;
    }

    /// <summary>Changes here that haven't reached the server yet.</summary>
    public int Pending { get; private set; }

    /// <summary>True when the last sync couldn't send photos because the collection's space on the server is used up.</summary>
    public bool PhotosFull { get; private set; }

    /// <summary>Photos and files the server won't take because of their format or size. They stay on this device.</summary>
    public int RefusedMedia { get; private set; }

    public int WaitingMedia { get; private set; }

    public async Task<bool> HasUnconfirmedDataAsync() =>
        !collections.IsSharedOpen && await store.HasUnconfirmedDataAsync(collections.Current?.Id);

    /// <summary>True when the last sync left something the person should look at, for the dot on Settings and More in the menu. Nothing counts as a problem while the browser is offline.</summary>
    public bool HasProblem => !Running && !offline && (Problem is not null || Refused > 0 || Blocked > 0 || PhotosFull || RefusedMedia > 0 || WaitingMedia > 0);

    private Guid? CollectionId { get; set; }

    /// <summary>Raised when a sync starts or ends, for the status in Settings.</summary>
    public event Action? StatusChanged;

    /// <summary>Raised when a sync saved changes from the server, so the page on screen can reload.</summary>
    public event Action? Received;

    /// <summary>
    /// Lets the pages on screen reload, for changes they didn't make themselves, like what a sync
    /// brought or the sellers made from the Source text of older plants.
    /// </summary>
    public void NotifyChanged() => Received?.Invoke();

    /// <summary>Raised when a sync fetched thumbnails, so photos shown as missing can look again.</summary>
    public event Action? PhotosArrived;

    /// <summary>Called once the app is on screen.</summary>
    public async Task StartAsync()
    {
        if (started || !account.IsAvailable)
            return;

        started = true;
        db.Changed += OnLocalChange;
        account.Changed += OnAccountChanged;
        LastSynced = DateTimeOffset.TryParse(await files.GetAsync(await files.KeyForOpenAsync(LastSyncKey, collections.OpenId)), out var at) ? at : null;

        self = DotNetObjectReference.Create(this);
        await (await Module).InvokeVoidAsync("watch", self);

        signedIn = await account.WasSignedInAsync();

        // Uploads the notification text after changes, and when the app opens
        _ = notifications.StartAsync();

        if (signedIn)
        {
            // Clerk loads before the first request, so the API starts while it does
            api.Wake();
            _ = SyncNowAsync();
        }
        else
            await ForgetDeletedAccountAsync();
    }

    /// <summary>Syncs now, or once more after the sync that is running. Never throws.</summary>
    public Task SyncNowAsync()
    {
        // Also keeps a sync from starting while signing out, or while a restore writes into the database
        if (!signedIn)
            return current;

        if (paused)
            return current;

        // Counts from before the wait for the lock, so another call can't start a second one meanwhile
        if (busy)
        {
            again = true;
            return current;
        }

        busy = true;
        var done = new TaskCompletionSource();
        current = done.Task;
        _ = RunUntilCaughtUpAsync(done);
        return done.Task;
    }

    private async Task RunUntilCaughtUpAsync(TaskCompletionSource done)
    {
        try
        {
            // Asked for again while the lock was being given back, so it goes once more
            do
            {
                again = false;
                await RunLockedAsync();
            }
            while (again && signedIn && !paused);
        }
        catch (Exception e)
        {
            logger.LogError(e, "Starting a sync failed");
            Problem = F(Strings.Account.SyncSomethingWrong, e.Message);
            StatusChanged?.Invoke();
        }
        finally
        {
            busy = false;
            done.SetResult();
        }
    }

    /// <summary>Runs the sync through the Web Lock in sync.js, so tabs on the same collection take turns.</summary>
    private async Task RunLockedAsync()
    {
        if (self is null)
        {
            await RunAsync();
            return;
        }

        var module = await Module;
        if (signedIn && !paused)
            await module.InvokeVoidAsync("runLocked", self, nameof(RunAsync));
    }

    // Cuts short the sync that is running and one still waiting for another tab's lock, and waits for it
    // to be over. The caller has already stopped new ones from starting
    private async Task HaltAsync()
    {
        waiting?.Cancel();
        var halted = stopping;
        halted.Cancel();
        try
        {
            await IfLoadedAsync(m => m.InvokeVoidAsync("cancelWaiting"));
        }
        catch (JSException e)
        {
            logger.LogWarning(e, "Giving up the wait for the sync lock failed");
        }

        await current;
        if (stopping == halted)
            stopping = new CancellationTokenSource();
    }

    /// <summary>
    /// Takes copies off this device while no tab syncs, for a collection the person left or lost and for one nothing
    /// else leads to. The app reloads when the open one goes, and otherwise syncing carries on.
    /// </summary>
    /// <param name="reload">Whether to reload once they are all gone, even when the open one wasn't among them.</param>
    /// <returns>Those that couldn't be removed, or have more in them that isn't sent than the person saw, as they are now.</returns>
    /// <exception cref="JSException">The other tabs couldn't be kept from syncing, so nothing was removed.</exception>
    public async Task<IReadOnlyList<DeviceCopy>> RemoveCopiesAsync(IReadOnlyList<DeviceCopy> copies, bool reload = false)
    {
        var wasSignedIn = signedIn;
        var open = collections.OpenId;
        var mustReload = false;
        var module = await BeginSessionEndAsync();
        try
        {
            var left = await collections.RemoveCopiesAsync(copies);
            mustReload = left.Count == 0 && reload || copies.Any(c => c.Id == open) && left.All(c => c.Id != open);
            return left;
        }
        finally
        {
            await module.InvokeVoidAsync("endSessionEnd");
            if (mustReload)
                await collections.OpenMainAsync();
            else
            {
                signedIn = wasSignedIn;
                _ = SyncNowAsync();
            }
        }
    }

    /// <summary>
    /// Stops syncs from starting while a restore writes into the database, and ends the one that is
    /// running, so the two don't race. What it didn't get to is synced after <see cref="Resume"/>.
    /// </summary>
    public async Task PauseAsync()
    {
        paused = true;
        await HaltAsync();
    }

    /// <summary>Syncs may start again, after <see cref="PauseAsync"/>, and one starts now.</summary>
    public void Resume()
    {
        paused = false;

        // The restore may have put other bytes in place of the ones the server wouldn't take
        refusals.Clear();

        // The restore may also have brought texts with no seller or container yet, which this run sees to
        adoption.Reset();
        _ = SyncNowAsync();
    }

    /// <summary>
    /// At start-up and after a restore, makes what <see cref="Adoption"/> makes, when nobody is signed in and
    /// the data here isn't kept from someone else's collection. Signed in, a sync run does it.
    /// </summary>
    public async Task AdoptWithoutAccountAsync()
    {
        try
        {
            await collections.LoadAsync();
            // Whether it may is asked of the main database, which isn't the one open when a session has ended in a shared one
            if (collections.LookingAt is not null || collections.IsSharedOpen && !await account.WasSignedInAsync())
                return;
            if (await store.CanAdoptSignedOutAsync() && await adoption.WithoutAccountAsync(await store.GetStateAsync(), await account.WasSignedInAsync()))
                NotifyChanged(); // so a page opened first shows them
        }
        catch (JSException e)
        {
            logger.LogWarning(e, "Finding out whether this device has an account failed");
        }
    }

    /// <summary>How many of these photos haven't been sent to the server yet. Nothing is waiting when nobody is signed in.</summary>
    public async Task<int> CountPhotosWaitingAsync(IReadOnlyCollection<Guid> ids) =>
        signedIn ? await store.CountUploadsAmongAsync(ids) : 0;

    /// <summary>
    /// Fetches one of a photo's images from the server and keeps it here, e.g. the full size when
    /// the photo is opened. False when nobody is signed in, the server doesn't have it, or it can't
    /// be reached. Never throws.
    /// </summary>
    public Task<bool> FetchPhotoAsync(Guid photoId, PhotoSize size)
    {
        // A photo on screen twice is fetched once, and one the server didn't have isn't asked for
        // again until the next sync, when it may have arrived
        if (notOnServer.Contains((photoId, size)))
            return Task.FromResult(false);
        if (fetching.TryGetValue((photoId, size), out var running))
            return running;

        // One that finished straight away, e.g. with nobody signed in, has already cleared itself
        var fetch = FetchAsync(photoId, size);
        if (!fetch.IsCompleted)
            fetching[(photoId, size)] = fetch;
        return fetch;
    }

    private async Task<bool> FetchAsync(Guid photoId, PhotoSize size)
    {
        try
        {
            if (!signedIn || await CollectionIdAsync() is not { } collectionId)
                return false;

            var fetched = await api.DownloadAsync(collectionId, photoId, size, stopping.Token);
            if (!fetched)
                notOnServer.Add((photoId, size));
            return fetched;
        }
        catch (Exception e) when (e is HttpRequestException or AccountUnavailableException or JSException or OperationCanceledException)
        {
            return false;
        }
        finally
        {
            fetching.Remove((photoId, size));
        }
    }

    /// <summary>
    /// Fetches the bytes of an attached file from the server and keeps them here, for a file added on
    /// another device that is being opened. False when nobody is signed in, the server doesn't have it,
    /// or it can't be reached. Never throws.
    /// </summary>
    public Task<bool> FetchFileAsync(Guid fileId)
    {
        // A file asked for twice is fetched once, and one the server didn't have isn't asked for
        // again until the next sync, when it may have arrived
        if (filesNotOnServer.Contains(fileId))
            return Task.FromResult(false);
        if (fetchingFiles.TryGetValue(fileId, out var running))
            return running;

        var fetch = FetchFileCoreAsync(fileId);
        if (!fetch.IsCompleted)
            fetchingFiles[fileId] = fetch;
        return fetch;
    }

    // A safety copy must not change the same media it is about to compare.
    internal async Task<byte[]?> ReadBackupMediaAsync(IndexedDb.RestoreSnapshot snapshot, Guid id, PhotoSize? size)
    {
        if (!signedIn || await snapshot.MediaSourceAsync() is not { } source)
            return null;
        return await api.ReadBackupMediaAsync(source.CollectionId, id, size, source.Subject, stopping.Token);
    }

    private async Task<bool> FetchFileCoreAsync(Guid fileId)
    {
        try
        {
            if (!signedIn || await CollectionIdAsync() is not { } collectionId)
                return false;

            var fetched = await api.DownloadFileAsync(collectionId, fileId, stopping.Token);
            if (!fetched)
                filesNotOnServer.Add(fileId);
            return fetched;
        }
        catch (Exception e) when (e is HttpRequestException or AccountUnavailableException or JSException or OperationCanceledException)
        {
            return false;
        }
        finally
        {
            fetchingFiles.Remove(fileId);
        }
    }

    /// <summary>How much space the collection's photos and files take on the server, or null when it can't be found out now.</summary>
    public async Task<PhotoUsage?> GetPhotoUsageAsync()
    {
        try
        {
            if (!signedIn || await CollectionIdAsync() is not { } collectionId)
                return null;

            return await api.GetPhotoUsageAsync(collectionId);
        }
        catch (Exception e) when (e is HttpRequestException or AccountUnavailableException or JSException or TaskCanceledException)
        {
            return null;
        }
    }

    /// <summary>
    /// Saves a ZIP of everything the server holds about the person. It syncs first, so the latest
    /// changes from this device are in it.
    /// </summary>
    /// <exception cref="HttpRequestException">The server couldn't be reached or turned the request away.</exception>
    public async Task DownloadMyDataAsync()
    {
        await SyncNowAsync();
        await api.DownloadMyDataAsync($"stikling-data-{time.Today():yyyy-MM-dd}.zip");
    }

    /// <summary>
    /// Signs out after the step a running sync is in, and then takes the copies in <paramref name="remove"/> off the
    /// device. What isn't among them stays as it is, and so does what it syncs with.
    /// </summary>
    /// <returns>The copies that are still here although they were to go. The person is signed out all the same.</returns>
    /// <exception cref="JSException">Clerk couldn't sign out, usually because there is no connection. Nothing was removed.</exception>
    public async Task<IReadOnlyList<DeviceCopy>> SignOutAsync(IReadOnlyList<DeviceCopy> remove, string redirectUrl)
    {
        var module = await BeginSessionEndAsync();
        try
        {
            return await SignOutLockedAsync(remove, redirectUrl);
        }
        finally
        {
            await module.InvokeVoidAsync("endSessionEnd");
        }
    }

    /// <summary>
    /// Stops syncing and takes the lock that keeps other tabs from syncing too. If the lock can't be taken,
    /// nobody was signed out, so syncing may go on.
    /// </summary>
    private async Task<IJSObjectReference> BeginSessionEndAsync()
    {
        var wasSignedIn = signedIn;
        signedIn = false;
        try
        {
            await HaltAsync();
            var module = await Module;
            await module.InvokeVoidAsync("beginSessionEnd");
            return module;
        }
        catch
        {
            signedIn = wasSignedIn;
            throw;
        }
    }

    private async Task<IReadOnlyList<DeviceCopy>> SignOutLockedAsync(IReadOnlyList<DeviceCopy> remove, string redirectUrl)
    {
        // The sign out can navigate away before it returns. Reset the cursor first.
        var attempt = Guid.NewGuid();
        bool mainIsOthers;
        try
        {
            // Nobody can say once the session is over
            mainIsOthers = await collections.IsMainSomeoneElsesAsync();
            await store.ForgetStateAsync(attempt);
        }
        catch (JSException e)
        {
            signedIn = true;
            throw new AccountUnavailableException(e, storageFailed: true);
        }

        try
        {
            await account.SignOutAsync(redirectUrl);
        }
        catch (JSException)
        {
            signedIn = true;
            await store.ResumeAfterFailedSignOutAsync(attempt);
            throw;
        }

        return await AfterSessionAsync(remove, mainIsOthers, deleted: false);
    }

    /// <summary>
    /// Deletes the account after the step a running sync is in: first everything on the server, then
    /// the sign-in at Clerk. Then the copies in <paramref name="remove"/> are taken off the device, and the app
    /// carries on without an account. If it stops halfway, asking again finishes it.
    /// </summary>
    /// <returns>The copies that are still here although they were to go. The account is deleted all the same.</returns>
    /// <exception cref="HttpRequestException">The server couldn't be reached or didn't delete it.</exception>
    /// <exception cref="JSException">Clerk couldn't delete the sign-in.</exception>
    public async Task<IReadOnlyList<DeviceCopy>> DeleteAccountAsync(IReadOnlyList<DeviceCopy> remove)
    {
        var module = await BeginSessionEndAsync();
        try
        {
            string? subject;
            bool ownsMain, mainIsOthers;
            try
            {
                // Nobody can say who it was once the sign-in is deleted
                subject = (await account.LoadAsync()).Subject;
                ownsMain = await collections.OwnsMainAsync();
                mainIsOthers = await collections.IsMainSomeoneElsesAsync();
                await api.DeleteMeAsync();
                await NoteAccountDeletedAsync();
                await account.DeleteUserAsync();
            }
            catch (Exception e) when (e is HttpRequestException or AccountUnavailableException or JSException or TaskCanceledException)
            {
                signedIn = true;
                throw;
            }

            // What stays in the main database can't go on belonging to an account that is gone. Before anything that
            // reloads the app. One that is to be removed still has to say whose it is, so it is let go only if it is left
            var mainGoes = remove.Any(c => c.IsMain);
            if (!mainGoes)
                await ReleaseMainAsync(subject, ownsMain);

            var left = await AfterSessionAsync(remove, mainIsOthers, deleted: true);
            if (left.Any(c => c.IsMain) && await ReleaseMainAsync(subject, ownsMain))
                left = [.. left.Select(c => c.IsMain ? c with { Subject = null, PersonId = null, CollectionId = null } : c)];
            return left;
        }
        finally
        {
            await module.InvokeVoidAsync("endSessionEnd");
        }
    }

    // Other tabs hear that the session is over when the sign-in is deleted, and then have to know that nobody comes back
    private async Task NoteAccountDeletedAsync()
    {
        try
        {
            await collections.NoteAccountDeletedAsync();
        }
        catch (JSException e)
        {
            logger.LogWarning(e, "Noting for other tabs that the account is deleted failed");
        }
    }

    // The account is deleted by now, so a failure here must not read as if it wasn't
    private async Task<bool> ReleaseMainAsync(string? subject, bool ownsMain)
    {
        try
        {
            if (!await store.ReleaseMainForSubjectAsync(subject, ownsMain))
                return false;
            await ForgetMainRenamesAsync();
            return true;
        }
        catch (JSException e)
        {
            logger.LogWarning(e, "Letting go of the main database after deleting the account failed");
            return false;
        }
    }

    // The public pages they were for belong to the collection the main database held until now
    private Task ForgetMainRenamesAsync() => files.SetAsync(OpenCollection.KeyFor(PendingTagRenames.Key, null), null);

    /// <summary>
    /// What follows once the person is signed out or their account deleted, for certain. A failure here must not read as
    /// if that hadn't happened, so it is logged, and what couldn't be removed is in the answer. Signed out, the main
    /// database is the one that opens.
    /// </summary>
    private async Task<IReadOnlyList<DeviceCopy>> AfterSessionAsync(IReadOnlyList<DeviceCopy> remove, bool mainIsOthers, bool deleted)
    {
        // No page may go on showing what was removed, or the copy of someone who isn't signed in
        var openId = collections.OpenId;
        var reload = openId is not null || remove.Any(c => c.Id == openId);
        try
        {
            // Without a session the server can't be asked, and it deletes the subscriptions with an account,
            // so only this device is told
            await notifications.TurnOffAsync(fromServer: false);
            await calendar.ForgetDeviceAsync();
            // Signing out reset the cursor before the session ended
            await ForgetAsync(cursorReset: !deleted);
        }
        catch (JSException e)
        {
            logger.LogWarning(e, "Clearing up after the session failed");
        }

        IReadOnlyList<DeviceCopy> left = [];
        if (remove.Count > 0)
            left = await collections.RemoveCopiesAsync(remove);
        try
        {
            deleted |= await collections.IsAccountDeletedAsync();
            if (remove.Count > 0 || deleted)
                await collections.ForgetListAsync(deleted);
        }
        catch (JSException e)
        {
            logger.LogWarning(e, "Forgetting the list of collections failed");
        }

        // The main database is the one in use from here, and it shows with its own settings. When it has none, the look
        // on the screen still goes if the person took their data with them, or if the plants there are somebody else's
        if (collections.IsSharedOpen)
            await collections.UseMainAsync();
        try
        {
            if (remove.Count > 0 || openId is not null)
                await ApplySettingsAsync(orDefault: remove.Count > 0 || mainIsOthers);
        }
        catch (JSException e)
        {
            logger.LogWarning(e, "Going back to the look of the main database failed");
        }

        // The page has to say what is left, so then the app isn't reloaded until that is settled
        if (left.Count == 0 && reload)
            await collections.OpenMainAsync();
        else if (left.Count > 0)
        {
            // Without a reload, what is worked out from the records is still from before
            NotifyChanged();
        }
        return left;
    }

    // Before the first sync since the app opened, the one this device synced with last time
    private async Task<Guid?> CollectionIdAsync() =>
        CollectionId ?? (await store.GetStateAsync())?.CollectionId;

    /// <summary>One sync run, called through the Web Lock in sync.js. Never throws.</summary>
    [JSInvokable]
    public async Task RunAsync()
    {
        // The lock can be given after signing out or a restore began
        if (!signedIn || paused)
            return;

        var token = stopping.Token;
        Running = true;
        StatusChanged?.Invoke();
        try
        {
            // Nothing is awaited between the last check of "again" and Running turning false, so
            // a sync asked for while this one ends is never dropped
            do
            {
                again = false;
                await SyncOnceAsync(token);
                if (LastSynced is null && Problem is not null)
                    firstSyncFailed = true;
                Pending = await store.CountPendingAsync();
            }
            while (again && signedIn && !paused);

            // The records are as they will be for a while, so the notification text is worked out from them
            if (Problem is null && signedIn)
            {
                _ = notifications.UploadAsync();
                _ = calendar.UploadAsync();
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested)
        {
            // The app is closing, signing out or restoring: not a problem to show
        }
        catch (Exception e)
        {
            // Nothing else may stop the app, since nothing waits for a sync that runs by itself
            logger.LogError(e, "Syncing failed");
            Problem = F(Strings.Account.SyncSomethingWrong, e.Message);
            if (LastSynced is null)
                firstSyncFailed = true;
        }
        finally
        {
            Running = false;
            StatusChanged?.Invoke();
        }
    }

    private async Task SyncOnceAsync(CancellationToken token)
    {
        string? subject = null;
        try
        {
            Problem = null;
            ShowingConfirmation = false;
            adoption.RunStarting();
            var approval = confirmed;
            confirmed = null;
            // The page on screen can have found out first that the session is over
            var session = await account.WasSignedInAsync() ? await account.LoadAsync() : new AccountState(false, null);
            if (!session.SignedIn)
            {
                signedIn = false;
                await ForgetAsync(clearInbox: false);
                // Somebody can sign in again meanwhile, and then this sync runs once more
                if (!signedIn)
                    await ForgetDeletedAccountAsync();
                await LeaveSharedAsync();
                return;
            }
            subject = session.Subject;
            await collections.FollowSessionAsync();

            account.SyncVerified = false;
            var me = await api.GetMeAsync(session.Subject);
            AwaitingConfirmation = null;
            if (me.Collections.Count == 0)
                return;

            // Which collection this device syncs, and what the person may do in it. The main database holds
            // one collection and every other collection has a database of its own, of which one is open
            var openId = collections.OpenId;
            var wasLooking = collections.LookingAt is not null;
            var registry = await collections.ApplyMeAsync(me);

            // Nothing in a copy that is only open to look at syncs, until it turns out to be of a collection the person is in
            if (collections.LookingAt is not null)
                return;
            if (wasLooking)
                NotifyChanged();

            if (openId is not null && collections.OpenId is null)
            {
                await collections.SwitchToAsync(null);
                return;
            }

            RegisteredCollection? collection;
            if (openId is null)
                collection = registry.MainCollectionId is { } main ? registry.Find(main) : null;
            else if ((collection = registry.Find(openId.Value)) is null)
            {
                await collections.SwitchToAsync(null);
                return;
            }

            if (collection is null)
                return;

            // Removed by someone else. What is on the device stays for the person to look at or save,
            // and nothing syncs
            if (collection.Gone)
            {
                Refused = 0;
                Blocked = 0;
                RefusedMedia = 0;
                return;
            }

            token.ThrowIfCancellationRequested();
            // A collection already kept separately stays there, and an empty main database has nothing to ask about.
            // With plants in it the question comes back at every sign-in, until they have been synced or removed
            if (await collections.MustOpenSeparatelyAsync(collection.Id) && !await collections.MainHasDataAsync())
            {
                CollectionId = null;
                LastSynced = null;
                Problem = F(Strings.Account.OpenSeparateCollection, CollectionText.Name(collection));
                return;
            }

            var first = CollectionId != collection.Id;
            var settingsFrom = first ? await store.WhoseSettingsAsync(session.Subject) : SettingsFrom.ThePerson;
            var choice = new SyncChoice(me.PersonId, collection.Id, CollectionText.Name(collection), collection.IsOwner);
            if (!await store.PrepareSyncAsync(openId, me.PersonId, session.Subject, me.Name, collection, approval == choice))
            {
                ChoiceHasSeparateCopy = openId is null && await store.HasSeparateDatabaseAsync(collection.Id);
                ChoiceSettings = settingsFrom;
                ChoiceHasData = await collections.OpenHasDataAsync();
                AwaitingConfirmation = choice;
                ShowingConfirmation = true;
                Problem = F(ChoiceHasData ? Strings.Account.ConfirmSync : Strings.Account.ConfirmSyncNoPlants, choice.Name);
                CollectionId = null;
                LastSynced = null;
                return;
            }

            if (openId is null)
            {
                if (collections.StoredMain != collection.Id)
                    await ForgetMainRenamesAsync();
                collections.StoredMain = collection.Id;
            }
            CollectionId = collection.Id;

            // The settings the person before left were taken out as this one took the database over, and what
            // they looked like goes with them. The person's own database can also have opened beside plants somebody
            // else kept, still looking like theirs. Right away, since this is the only run that knows, and it can fail
            var looksLikeOthers = settingsFrom is SettingsFrom.SomeoneElse or SettingsFrom.SomeoneElseUnsent
                || first && openId is not null && await collections.IsMainSomeoneElsesAsync();
            if (looksLikeOthers)
                await ApplySettingsAsync(orDefault: true);
            account.SyncVerified = true;
            var access = collection.AccessFor(me.PersonId);
            var result = await new SyncService(store, api, time, refusals, () => ApplySettingsAsync(orDefault: true), session.Subject).SyncAsync(collection.Id, access, token);
            Refused = result.Refused;
            Blocked = result.Blocked;

            // One that stopped with more left isn't a finished sync, so it doesn't count as the last one
            if (result.More)
                Problem = Strings.Account.SyncNotFinished;
            else
            {
                LastSynced = time.GetUtcNow();
                await files.SetAsync(await files.KeyForOpenAsync(LastSyncKey, collections.OpenId), LastSynced.Value.ToString("O"));
            }

            // The records are in, and this run still has the lock, so no other tab can save a seller
            // between the reading and the writing. A run cut short here leaves it to the next one, and the
            // pages still hear about the records that came
            var adopted = !token.IsCancellationRequested && await adoption.AfterRecordsAsync(result, access);

            // Never throws, so a problem with the links can't stop the photos
            await shares.RefreshAsync(collection.Id);
            await publicPage.RefreshAsync(collection.Id);

            // The records are in, so the first sync's notice can go while the photos carry on
            StatusChanged?.Invoke();

            if (result.Received > 0 || first)
                await ApplySettingsAsync(orDefault: looksLikeOthers);

            if (result.Received > 0 || adopted)
                NotifyChanged();

            // After the records, since the server only takes a photo's images once it has its record.
            // If this fails, the records have still synced, and the problem shows on its own.
            var photos = await new PhotoSyncService(store, api, refusals).SyncAsync(collection.Id, access, token);
            PhotosFull = photos.CollectionFull;
            RefusedMedia = photos.Refused;
            notOnServer.Clear();
            if (photos.Downloaded > 0)
                PhotosArrived?.Invoke();

            // The same for the files' bytes. A full collection is the same problem as full photo space.
            var attached = await new FileSyncService(store, api, refusals).SyncAsync(collection.Id, access, token);
            PhotosFull |= attached.CollectionFull;
            RefusedMedia += attached.Refused;
            WaitingMedia = await store.CountPhotoUploadsAsync() + await store.CountFileUploadsAsync();
            filesNotOnServer.Clear();

            // Last, and it never throws, so the names can't hold up anything else
            await RefreshPeopleAsync(registry, collection.Id);
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested)
        {
            // Cut short on purpose, which isn't a server that can't be reached
            throw;
        }
        catch (JSException e) when (e.Message.StartsWith("stikling-settings-changed", StringComparison.Ordinal))
        {
            // Another tab changed the destination or reserved the settings before the write.
            Problem = Strings.Account.SyncNotFinished;
        }
        catch (HttpRequestException e) when (e.StatusCode == HttpStatusCode.Gone)
        {
            // Deleted on another device, which ends this sign-in within a minute or so
            if (subject is not null && await store.ReleaseMainForSubjectAsync(subject))
                await ForgetMainRenamesAsync();
            await collections.NoteAccountDeletedAsync();
            Problem = Strings.Account.SyncAccountDeleted;
        }
        catch (HttpRequestException e) when (e.StatusCode == HttpStatusCode.Unauthorized)
        {
            // Clerk had no session to give a token for, or the API didn't accept it
            Problem = Strings.Account.SyncSignInRanOut;
        }
        catch (HttpRequestException e) when (e.StatusCode == HttpStatusCode.TooManyRequests)
        {
            // More than the server takes from one account in a short time. The next sync picks up where this one stopped
            Problem = Strings.Account.SyncTooMany;
        }
        catch (AccountUnavailableException e) when (e.StorageFailed)
        {
            Problem = Strings.Account.AccountStorageFailed;
        }
        catch (Exception e) when (e is AccountUnavailableException or HttpRequestException or TaskCanceledException)
        {
            // Not being able to reach the server is expected. The server answering with an error is not.
            if (e is HttpRequestException { StatusCode: >= HttpStatusCode.InternalServerError })
                logger.LogError(e, "The server answered a sync with an error");
            Problem = Strings.Account.SyncUnreachable;
        }
    }

    /// <summary>Shows the app the way the settings in the open database say.</summary>
    /// <param name="orDefault">Whether to go back to how the app looks from new when there are none. Otherwise it stays as it is.</param>
    private async Task ApplySettingsAsync(bool orDefault)
    {
        try
        {
            await theme.ApplySavedAsync(orDefault);
            await look.ApplySavedAsync(orDefault);
            await language.ApplySavedAsync(orDefault);
            await display.ApplySavedAsync();
            SettingsUnavailable = false;
        }
        catch (UnreadableRecordException)
        {
            // The layout says so. The pages still hear about the records, and the photos still sync.
            SettingsUnavailable = true;
        }
        names.SettingsChanged();
    }

    /// <summary>
    /// Keeps the names of the people in the open collection, and of those who left it, so the names next to
    /// entries show offline. If it fails the names from before stay. Never throws.
    /// </summary>
    private async Task RefreshPeopleAsync(CollectionRegistry registry, Guid collectionId)
    {
        try
        {
            var details = await api.GetCollectionAsync(collectionId);
            var people = new Dictionary<Guid, string>();
            foreach (var former in details.FormerMembers.Where(f => !string.IsNullOrWhiteSpace(f.Name)))
                people[former.PersonId] = former.Name!;
            foreach (var member in details.Members.Where(m => !string.IsNullOrWhiteSpace(m.Name)))
                people[member.PersonId] = member.Name!;

            var ownerName = details.Members.FirstOrDefault(m => m.IsOwner)?.Name;
            await collections.SaveRegistryAsync(registry with
            {
                Collections = [.. registry.Collections.Select(c => c.Id != collectionId
                    ? c
                    : c with { People = people, OwnerName = string.IsNullOrWhiteSpace(ownerName) ? c.OwnerName : ownerName, Name = details.Name })],
            });
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            // An outage, or anything else, keeps the names from last time. Nothing waits for them
            logger.LogWarning(e, "Fetching the people of the collection failed");
        }
    }

    private void OnLocalChange()
    {
        if (!signedIn)
            return;

        _ = OnLocalChangeAsync();
    }

    private async Task OnLocalChangeAsync()
    {
        var old = waiting;
        var mine = waiting = new CancellationTokenSource();
        if (old is not null)
        {
            old.Cancel();
            old.Dispose();
        }

        try
        {
            await Task.Delay(AfterChange, mine.Token);
            await SyncNowAsync();
        }
        catch (OperationCanceledException)
        {
            // Another change came in, or the app is closing
        }
        catch (Exception e)
        {
            // Nothing waits for this, so it mustn't stop the app
            logger.LogError(e, "Syncing after a change failed");
        }
        finally
        {
            // A disposed one can't be cancelled, so it isn't left for the next change to find
            if (waiting == mine)
                waiting = null;
            mine.Dispose();
        }
    }

    private void OnAccountChanged(AccountState state) => _ = OnAccountChangedAsync(state);

    private async Task OnAccountChangedAsync(AccountState state)
    {
        // Clerk also reports each renewed token
        if (state.SignedIn == signedIn)
            return;

        signedIn = state.SignedIn;
        if (signedIn)
        {
            collections.StayInShared();
            await SyncNowAsync();
            return;
        }

        try
        {
            // Signed out in another tab. The data stays, like choosing to keep it
            await HaltAsync();
            if (!signedIn)
            {
                await notifications.TurnOffAsync(fromServer: false);
                await calendar.ForgetDeviceAsync();
            }
            if (!signedIn)
                await ForgetAsync();
            if (!signedIn)
                await ForgetDeletedAccountAsync();
            await LeaveSharedAsync();

            // Somebody signed in again while this went on, and the sync that started then can have been cut short
            if (signedIn)
                await SyncNowAsync();
        }
        catch (Exception e) when (e is JSException or HttpRequestException or TaskCanceledException)
        {
            // Nothing waits for this, so it mustn't stop the app
            logger.LogWarning(e, "Forgetting the device after a sign-out in another tab failed");
        }
    }

    /// <summary>
    /// The sign-in is over by itself or in another tab, and then the main database is the one that opens. The page on the
    /// screen can hold something typed or be saving, so that waits for the next page or the next start. The look changes
    /// now, since the app can be closed before that.
    /// </summary>
    private async Task LeaveSharedAsync()
    {
        if (signedIn || !collections.IsSharedOpen)
            return;

        // A copy that is only open to look at can stay open without a sign-in
        var mainIsOthers = false;
        if (collections.LookingAt is null)
            collections.OpenMainAtNextPage(() => ApplyMainLookAsync(mainIsOthers));
        StatusChanged?.Invoke();
        mainIsOthers = await collections.IsMainSomeoneElsesAsync();
        if (signedIn)
            return;
        await ApplyMainLookAsync(mainIsOthers);
        // Signed in again meanwhile, so the collection stays open with its own look
        if (signedIn)
            await ApplySettingsAsync(orDefault: false);
    }

    /// <summary>
    /// Shows the look the main database has, while another one is open. Units and dates stay as they are, since a
    /// number typed on the page would come to mean something else. With no settings there, it goes back to how the app
    /// looks from new when the plants are somebody else's.
    /// </summary>
    private async Task ApplyMainLookAsync(bool mainIsOthers)
    {
        try
        {
            UserSettings? saved = null;
            try
            {
                saved = await db.GetMainSettingsAsync();
            }
            catch (JSException e)
            {
                logger.LogWarning(e, "Reading the settings of the main database failed");
            }
            await theme.ApplyAsync(saved, mainIsOthers);
            await look.ApplyAsync(saved, mainIsOthers);
            await language.ApplyAsync(saved, mainIsOthers);
        }
        catch (JSException e)
        {
            logger.LogWarning(e, "Going back to the look of the main database failed");
        }
    }

    /// <summary>
    /// The sign-in is over, and the account was deleted on another device before that. Nobody comes back for its list
    /// of collections, so it goes as it does when the account is deleted here. Never throws.
    /// </summary>
    private async Task ForgetDeletedAccountAsync()
    {
        try
        {
            if (await collections.IsAccountDeletedAsync())
                await collections.ForgetListAsync(deleted: true);
        }
        catch (JSException e)
        {
            logger.LogWarning(e, "Forgetting the list of a deleted account failed");
        }
    }

    private async Task ForgetAsync(bool cursorReset = false, bool clearInbox = true)
    {
        if (!cursorReset)
            await store.ForgetStateAsync();
        await files.SetAsync(await files.KeyForOpenAsync(LastSyncKey, collections.OpenId), null);
        LastSynced = null;
        adoption.Reset();
        AwaitingConfirmation = null;
        ShowingConfirmation = false;
        confirmed = null;
        firstSyncFailed = false;
        Problem = null;
        Refused = 0;
        Blocked = 0;
        PhotosFull = false;
        RefusedMedia = 0;
        WaitingMedia = 0;
        refusals.Clear();
        CollectionId = null;
        notOnServer.Clear();
        filesNotOnServer.Clear();
        shares.Clear();
        publicPage.Clear();
        if (clearInbox)
            await IfLoadedAsync(m => m.InvokeVoidAsync("clearShareInbox"));
        StatusChanged?.Invoke();
    }

    /// <summary>A moment the browser reports: back online, back on screen, or the timer.</summary>
    [JSInvokable]
    public void OnBrowserNudge()
    {
        if (signedIn)
            _ = SyncNowAsync();
    }

    /// <summary>
    /// Another tab is signing out or removing data, and waits for the syncs in the others. The one running here stops
    /// after the step it is in, and starts over once the other tab is done, if somebody is still signed in.
    /// </summary>
    [JSInvokable]
    public async Task OnSessionEnding()
    {
        if (!busy)
            return;

        await HaltAsync();
        _ = SyncNowAsync();
    }

    /// <summary>Another tab on the same collection finished a sync, so what it got is worth reloading for here.</summary>
    [JSInvokable]
    public void OnSyncedElsewhere()
    {
        if (!Running)
            Received?.Invoke();
    }

    /// <summary>The browser went offline or came back. While offline, no problem is shown.</summary>
    [JSInvokable]
    public void OnConnectionChanged(bool online)
    {
        offline = !online;
        StatusChanged?.Invoke();
    }

    public override async ValueTask DisposeAsync()
    {
        db.Changed -= OnLocalChange;
        account.Changed -= OnAccountChanged;
        waiting?.Cancel();
        waiting = null;
        stopping.Cancel();
        await IfLoadedAsync(m => m.InvokeVoidAsync("forget"));
        await base.DisposeAsync();

        self?.Dispose();
    }
}
