using System.Text.Json;
using Microsoft.Extensions.Logging;
using Microsoft.JSInterop;
using Stikling.Core;
using Stikling.Core.Models;
using Stikling.Core.Sync;

namespace Stikling.Web.Services;

/// <summary>
/// Names of the IndexedDB object stores that don't hold records (see wwwroot/js/db.js). The record
/// stores are in <c>RecordKinds</c> in Core.
/// </summary>
public static class Stores
{
    public const string PhotoBlobs = "photoBlobs";

    /// <summary>The bytes of attached files, by the file's id. Their list to send is <c>fileUploads</c>.</summary>
    public const string FileBlobs = "fileBlobs";
    public const string FileUploads = "fileUploads";

    // Kept by sync, and not synced themselves
    public const string Changes = "changes";
    public const string SyncState = "syncState";
}

public sealed record StorageEstimate(long Usage, long Quota, bool Persisted);

/// <summary>
/// Typed access to the IndexedDB module. Objects are serialised to JSON on the way in and
/// back to C# types on the way out by Blazor's JS interop.
/// </summary>
public sealed class IndexedDb(IJSRuntime js, ILogger<IndexedDb>? logger = null) : JsModule(js, ModulePath), IRecordStore
{
    internal const string ModulePath = "./js/db.js";

    // Reads a record as Blazor reads what JavaScript returns
    private static readonly JsonSerializerOptions Json = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        MaxDepth = 32
    };

    // The records a list read has left out since the app started
    private readonly HashSet<(string Store, Guid Id)> leftOut = [];

    public bool HasLeftOut => leftOut.Count > 0;

    /// <summary>Raised when a read leaves out a record that hadn't been left out before.</summary>
    public event Action? RecordLeftOut;

    /// <summary>Raised after something is saved or deleted here, so sync can send it.</summary>
    public event Action? Changed;

    /// <summary>Raised with the store name after a record in it is saved or deleted, for listeners that watch one store.</summary>
    public event Action<string>? StoreChanged;

    /// <summary>
    /// Every record in the store that can be read. One that can't, like a value a newer version wrote,
    /// is left out and stays as it is stored. Inside <see cref="EveryRecord"/> it throws
    /// <see cref="UnreadableRecordException"/> instead.
    /// </summary>
    public async Task<List<T>> GetAllAsync<T>(string store)
    {
        var module = await Module;
        try
        {
            return await module.InvokeAsync<List<T>>("getAll", store);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            var (records, unread) = await ReadOneByOneAsync<T>(module, store);
            if (EveryRecord.IsRequired)
            {
                if (unread.Count > 0)
                    throw new UnreadableRecordException(store);
                throw; // every record reads, so something else was wrong
            }
            LeaveOut(store, unread);
            return records;
        }
    }

    private static async Task<(List<T> Records, List<(Guid Id, string Error)> Unread)> ReadOneByOneAsync<T>(IJSObjectReference module, string store)
    {
        var records = new List<T>();
        var unread = new List<(Guid, string)>();
        foreach (var stored in await module.InvokeAsync<List<JsonElement>>("getAll", store))
        {
            try
            {
                if (stored.Deserialize<T>(Json) is { } record)
                    records.Add(record);
            }
            catch (Exception e)
            {
                var id = stored.ValueKind == JsonValueKind.Object && stored.TryGetProperty("id", out var found)
                    && found.ValueKind == JsonValueKind.String && found.TryGetGuid(out var guid) ? guid : Guid.Empty;
                // The kind of error only, since its message can hold what the record says
                unread.Add((id, e.GetType().Name));
            }
        }
        return (records, unread);
    }

    private void LeaveOut(string store, List<(Guid Id, string Error)> unread)
    {
        var news = false;
        foreach (var (id, error) in unread)
        {
            if (!leftOut.Add((store, id)))
                continue;
            news = true;
            logger?.LogWarning("Left out a record that can't be read, {Id} in {Store} ({Error})", id, store, error);
        }
        if (news)
            RecordLeftOut?.Invoke();
    }

    public Task<List<T>> GetAllAsync<T>(RecordKind<T> kind) where T : Entity => GetAllAsync<T>(kind.Name);

    public Task<T?> GetAsync<T>(RecordKind<T> kind, Guid id) where T : Entity => GetAsync<T>(kind.Name, id);

    public Task PutAsync<T>(RecordKind<T> kind, T value) where T : Entity => PutAsync(kind.Name, value);

    public Task PutManyAsync<T>(RecordKind<T> kind, IReadOnlyList<T> values) where T : Entity => PutManyAsync(kind.Name, values);

    /// <summary>One record, or null. One that can't be read throws <see cref="UnreadableRecordException"/>.</summary>
    public Task<T?> GetAsync<T>(string store, Guid id) where T : class => ReadAsync<T>(store, id);

    private async Task<T?> ReadAsync<T>(string store, Guid id)
    {
        var module = await Module;
        try
        {
            return await module.InvokeAsync<T?>("get", store, id);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            var stored = await module.InvokeAsync<JsonElement?>("get", store, id);
            if (stored is { ValueKind: JsonValueKind.Object } found && !Reads<T>(found))
                throw new UnreadableRecordException(store);
            throw;
        }
    }

    private static bool Reads<T>(JsonElement stored)
    {
        try
        {
            stored.Deserialize<T>(Json);
            return true;
        }
        catch (Exception)
        {
            return false;
        }
    }

    public async Task PutAsync<T>(string store, T value)
    {
        await KeepUnreadableAsync(store, value);
        await (await Module).InvokeVoidAsync("put", store, value);
        Tell(store);
    }

    /// <summary>Puts many values in one store in one transaction, e.g. a restore writing a whole list at once.</summary>
    public async Task PutManyAsync<T>(string store, IReadOnlyList<T> values)
    {
        if (values.Count == 0)
            return;
        foreach (var value in values)
            await KeepUnreadableAsync(store, value);
        await (await Module).InvokeVoidAsync("putMany", store, values);
        Tell(store);
    }

    public async Task DeleteAsync(string store, Guid id)
    {
        await (await Module).InvokeVoidAsync("remove", store, id);
        Tell(store);
    }

    // A record that was left out is never written over, e.g. by a new one whose id comes from the same name.
    // Sync may have brought a version that reads since, and if not, this read throws.
    private async Task KeepUnreadableAsync<T>(string store, T value)
    {
        if (value is Entity entity && leftOut.Contains((store, entity.Id)))
            await ReadAsync<T>(store, entity.Id);
    }

    private void Tell(string store)
    {
        // What a listener reads, or starts, is not part of the change that was just written
        using var usual = EveryRecord.NotRequired();
        Changed?.Invoke();
        StoreChanged?.Invoke(store);
    }

    public async Task<long> CountAsync(string store) =>
        await (await Module).InvokeAsync<long>("count", store);

    public Task<long> CountAsync<T>(RecordKind<T> kind) where T : Entity => CountAsync(kind.Name);

    /// <param name="force">True to ask even when nothing is saved yet, like the button on the backup page.</param>
    public async Task<bool> RequestPersistenceAsync(bool force = false) =>
        await (await Module).InvokeAsync<bool>("requestPersistence", force);

    public async Task<StorageEstimate?> EstimateAsync() =>
        await (await Module).InvokeAsync<StorageEstimate?>("estimate");
}
