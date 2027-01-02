using System.Text.Json;
using Microsoft.JSInterop;
using Stikling.Core.People;
using Stikling.Core.Sync;

namespace Stikling.Web.Services;

/// <summary>Whose the settings in a database are, before the person who is signed in takes it over.</summary>
public enum SettingsFrom
{
    /// <summary>Their own, or chosen before anyone synced it, and then they follow.</summary>
    ThePerson,

    /// <summary>An account that is deleted. They follow, unless the person has settings of their own.</summary>
    DeletedAccount,

    /// <summary>Another person, who has them on the server. They go when the database is taken over.</summary>
    SomeoneElse,

    /// <summary>The same, but the last of them were never sent.</summary>
    SomeoneElseUnsent,
}

/// <summary>
/// The records on this device as sync sees them: as the JSON they are stored as, so fields this
/// version of the app doesn't know travel too. The work is done in wwwroot/js/db.js, where the
/// change list is kept in the same transaction as each write, and the photo lists in the same
/// transaction as the images.
/// </summary>
public sealed class IndexedDbSyncStore(IJSRuntime js) : JsModule(js, IndexedDb.ModulePath), ISyncStore, IPhotoSyncStore, IFileSyncStore
{
    /// <summary>
    /// Raised with the kind after records from the server are saved.
    /// These writes don't go through <see cref="IndexedDb"/>, and <see cref="SyncRunner.Received"/> only comes when the whole sync is done.
    /// </summary>
    public event Action<string>? Stored;

    /// <summary>Raised with the id of a copy, null for the main database, after its records are removed. Other tabs can have it open.</summary>
    public event Action<Guid?>? Removed;

    public async Task<SyncState?> GetStateAsync() =>
        await (await Module).InvokeAsync<SyncState?>("getSyncState");

    public async Task SaveStateAsync(SyncState state) =>
        await (await Module).InvokeVoidAsync("saveSyncState", state);

    public async Task<Guid?> MainCollectionIdAsync(Guid? personId = null) =>
        await (await Module).InvokeAsync<Guid?>("mainCollectionId", personId);

    public async Task<bool> HasUnconfirmedDataAsync(Guid? currentId) =>
        await (await Module).InvokeAsync<bool>("hasUnconfirmedData", currentId);

    /// <summary>
    /// Claims the open database for this collection, when it may sync. What is written down with it is how the
    /// database later says whose it is and what to call it, see <see cref="DeviceCopy"/>.
    /// </summary>
    /// <remarks>Settings another person left in it are taken out, since they belong to them and not to the collection.</remarks>
    public async Task<bool> PrepareSyncAsync(Guid? openId, Guid personId, string? subject, string? personName, RegisteredCollection collection, bool confirmed)
    {
        if (!await (await Module).InvokeAsync<bool>("prepareSync", openId,
            new { personId, subject, personName, collectionId = collection.Id, collection.Role, collection.IsOwner, collection.Name, collection.OwnerName }, confirmed))
            return false;

        if (preparedFor != (personId, collection.Id))
            Stored?.Invoke(SyncKinds.Settings);
        preparedFor = (personId, collection.Id);
        return true;
    }

    private (Guid Person, Guid Collection)? preparedFor;

    /// <summary>Whose the settings in the open database are, seen from the person who is signed in.</summary>
    public async Task<SettingsFrom> WhoseSettingsAsync(string? subject) =>
        await (await Module).InvokeAsync<string?>("whoseSettings", subject) switch
        {
            "inherited" => SettingsFrom.DeletedAccount,
            "theirs" => SettingsFrom.SomeoneElse,
            "unsent" => SettingsFrom.SomeoneElseUnsent,
            _ => SettingsFrom.ThePerson,
        };

    /// <summary>Every copy of a collection on this device, the main database first, as each describes itself.</summary>
    public async Task<IReadOnlyList<DeviceCopy>> ListCopiesAsync() =>
        await (await Module).InvokeAsync<List<DeviceCopy>?>("listCopies") ?? [];

    /// <summary>The collections with a database of their own on this device.</summary>
    public async Task<IReadOnlyCollection<Guid>> SeparateIdsAsync() =>
        await (await Module).InvokeAsync<List<Guid>?>("separateIds") ?? [];

    /// <summary>
    /// Empties the main database, or deletes any other. False when the copy has changed hands or has more unsent in it
    /// than <paramref name="shown"/>, or the main database holds another collection by now, and then nothing is removed.
    /// </summary>
    public async Task<bool> RemoveCopyAsync(DeviceCopy shown)
    {
        try
        {
            return await (await Module).InvokeAsync<bool>("removeCopy", shown.Id, new { shown.CollectionId, shown.Subject, shown.Pending, shown.Media });
        }
        finally
        {
            Removed?.Invoke(shown.Id);
        }
    }

    /// <summary>The copy that was only looked at is one the person syncs after all.</summary>
    public async Task StopLookingAsync() =>
        await (await Module).InvokeVoidAsync("stopLooking");

    /// <summary>Resets the cursor on sign out without losing which collection the main database holds.</summary>
    public async Task ForgetStateAsync(Guid? attempt = null) =>
        await (await Module).InvokeVoidAsync("forgetSyncState", attempt);

    public async Task ResumeAfterFailedSignOutAsync(Guid attempt) =>
        await (await Module).InvokeVoidAsync("resumeAfterFailedSignOut", attempt);

    /// <summary>Whether <see cref="Adoption"/> may add to the main database while nobody is signed in: not to a collection the person can't edit.</summary>
    public async Task<bool> CanAdoptSignedOutAsync() =>
        await (await Module).InvokeAsync<bool>("canAdoptSignedOut");

    /// <summary>
    /// Forgets which collection the main database holds, once the account that owned it is deleted. The records
    /// stay. The database knows whose it is and never lets go of another person's.
    /// </summary>
    /// <param name="listedAsOwner">
    /// Whether the saved list says the person owns it. Only used for what the database doesn't know: older
    /// data without an owner, or a collection handed to this person after its last sync.
    /// </param>
    public async Task<bool> ReleaseMainForSubjectAsync(string? subject, bool listedAsOwner = false) =>
        await (await Module).InvokeAsync<bool>("releaseMainForSubject", subject, listedAsOwner);

    public async Task<bool> HasSeparateDatabaseAsync(Guid id) =>
        await (await Module).InvokeAsync<bool>("hasSeparateDatabase", id);

    public async Task<bool> MainReleasedAsync() =>
        await (await Module).InvokeAsync<bool>("mainReleased");

    public async Task<bool> ReleaseUnclaimedMainAsync() =>
        await (await Module).InvokeAsync<bool>("releaseUnclaimedMain");

    public async Task<IReadOnlyList<PendingRecord>> GetPendingAsync(IReadOnlyCollection<string> kinds, int max, string? after = null) =>
        await (await Module).InvokeAsync<List<PendingRecord>>("getPending", kinds, max, after, preparedFor?.Person);

    /// <summary>How many changes here haven't reached the server yet.</summary>
    public async Task<int> CountPendingAsync() =>
        await (await Module).InvokeAsync<int>("countPending");

    public async Task MarkSentAsync(IReadOnlyList<PendingRecord> sent, string? attempt = null)
    {
        if (sent.Count > 0)
            await (await Module).InvokeVoidAsync("markSent", sent.Select(p => new { p.Kind, p.Id, p.Mark, p.FirstMark }), preparedFor?.Person, attempt);
    }

    public async Task QueueAllAsync() =>
        await (await Module).InvokeVoidAsync("queueAll", SyncKinds.All);

    public async Task<IReadOnlyList<JsonElement>> GetAsync(string kind, IReadOnlyCollection<Guid> ids) =>
        ids.Count == 0 ? [] : await (await Module).InvokeAsync<List<JsonElement>>("getMany", kind, ids, preparedFor?.Person);

    public async Task<string?> GetFirstSettingsMarkAsync() =>
        await (await Module).InvokeAsync<string?>("getFirstSettingsMark", preparedFor?.Person);

    public async Task<bool> FirstSettingsInFlightAsync() =>
        await (await Module).InvokeAsync<bool>("firstSettingsInFlight", preparedFor?.Person);

    public async Task<string[]?> GetFirstSettingsMergeAsync() =>
        await (await Module).InvokeAsync<string[]?>("getFirstSettingsMerge", preparedFor?.Person);

    public async Task<bool> BeginFirstSettingsAsync(string[] changed, PendingRecord record, string attempt) =>
        await (await Module).InvokeAsync<bool>("beginFirstSettings", changed, preparedFor?.Person, record.Mark, attempt, record.FirstMark ?? record.Mark);

    public async Task EndFirstSettingsAsync(string attempt, bool merge) =>
        await (await Module).InvokeVoidAsync("endFirstSettings", preparedFor?.Person, attempt, merge);

    public async Task<bool> ReplacePendingSettingsAsync(JsonElement expected, JsonElement merged)
    {
        if (!await (await Module).InvokeAsync<bool>("replacePendingSettings", expected, merged, preparedFor?.Person))
            return false;

        Stored?.Invoke(SyncKinds.Settings);
        return true;
    }

    public async Task<bool> ReplaceInheritedSettingsAsync(JsonElement settings)
    {
        if (!await (await Module).InvokeAsync<bool>("replaceInheritedSettings", settings, preparedFor?.Person))
            return false;

        Stored?.Invoke(SyncKinds.Settings);
        return true;
    }

    public async Task SaveFromServerAsync(string kind, IReadOnlyList<ServerCopy> records)
    {
        try
        {
            await (await Module).InvokeVoidAsync("saveFromServer", kind, records, preparedFor?.Person);
        }
        finally
        {
            Stored?.Invoke(kind);
        }
    }

    public async Task<IReadOnlyList<Guid>> GetUploadsAsync(Guid? after, int max) =>
        await (await Module).InvokeAsync<List<Guid>>("getPhotoUploads", after, max);

    public async Task RemoveUploadsAsync(IReadOnlyCollection<Guid> ids) =>
        await (await Module).InvokeVoidAsync("removePhotoUploads", ids);

    public async Task<IReadOnlyList<Guid>> GetDownloadsAsync(Guid? after, int max) =>
        await (await Module).InvokeAsync<List<Guid>>("getPhotoDownloads", after, max);

    public async Task RemoveDownloadsAsync(IReadOnlyCollection<Guid> ids) =>
        await (await Module).InvokeVoidAsync("removePhotoDownloads", ids);

    public async Task<IReadOnlyList<Guid>> GetFileUploadsAsync(Guid? after, int max) =>
        await (await Module).InvokeAsync<List<Guid>>("getFileUploads", after, max);

    public async Task RemoveFileUploadsAsync(IReadOnlyCollection<Guid> ids) =>
        await (await Module).InvokeVoidAsync("removeFileUploads", ids);

    /// <summary>How many photos taken or restored here haven't reached the server yet.</summary>
    public async Task<int> CountPhotoUploadsAsync() =>
        await (await Module).InvokeAsync<int>("countPhotoUploads");

    public async Task<int> CountFileUploadsAsync() =>
        await (await Module).InvokeAsync<int>("countFileUploads");

    /// <summary>How many of these photos are still waiting to be sent to the server.</summary>
    public async Task<int> CountUploadsAmongAsync(IReadOnlyCollection<Guid> ids) =>
        ids.Count == 0 ? 0 : await (await Module).InvokeAsync<int>("countUploadsAmong", ids);

    public async Task<IReadOnlyDictionary<Guid, Guid?>> GetCreatedByAsync(IReadOnlyCollection<Guid> photoIds)
    {
        var found = new Dictionary<Guid, Guid?>();
        foreach (var photo in await GetAsync(SyncKinds.Photos, photoIds))
        {
            if (RecordStamp.TryRead(photo, out var stamp))
            {
                found[stamp.Id] = JsonText.Repaired(photo).TryGetProperty("createdBy", out var by) && by.ValueKind == JsonValueKind.String && by.TryGetGuid(out var who)
                    ? who
                    : null;
            }
        }
        return found;
    }

    public async Task<bool> HasImageAsync(Guid id, PhotoSize size) =>
        await (await Module).InvokeAsync<bool>("hasBlob", size == PhotoSize.Full ? id.ToString() : $"{id}:thumb");

    public Task<bool> IsPhotoDeletedAsync(Guid id) => IsDeletedAsync(SyncKinds.Photos, id);

    public Task<bool> IsPhotoPendingAsync(Guid id) => IsPendingAsync(SyncKinds.Photos, id);

    public Task<bool> IsFileDeletedAsync(Guid id) => IsDeletedAsync(SyncKinds.Files, id);

    public Task<bool> IsFilePendingAsync(Guid id) => IsPendingAsync(SyncKinds.Files, id);

    private async Task<bool> IsPendingAsync(string kind, Guid id) =>
        await (await Module).InvokeAsync<bool>("isPending", kind, id);

    private async Task<bool> IsDeletedAsync(string kind, Guid id) =>
        (await GetAsync(kind, [id])).Any(r => RecordStamp.TryRead(r, out var stamp) && stamp.DeletedAt is not null);
}
