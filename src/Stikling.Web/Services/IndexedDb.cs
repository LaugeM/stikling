using Microsoft.JSInterop;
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
public sealed class IndexedDb(IJSRuntime js) : JsModule(js, ModulePath), IRecordStore
{
    internal const string ModulePath = "./js/db.js";

    /// <summary>Raised after something is saved or deleted here, so sync can send it.</summary>
    public event Action? Changed;

    /// <summary>Raised with the store name after a record in it is saved or deleted, for listeners that watch one store.</summary>
    public event Action<string>? StoreChanged;

    public async Task<List<T>> GetAllAsync<T>(string store) =>
        await (await Module).InvokeAsync<List<T>>("getAll", store);

    public Task<List<T>> GetAllAsync<T>(RecordKind<T> kind) where T : Entity => GetAllAsync<T>(kind.Name);

    public Task<T?> GetAsync<T>(RecordKind<T> kind, Guid id) where T : Entity => GetAsync<T>(kind.Name, id);

    public Task PutAsync<T>(RecordKind<T> kind, T value) where T : Entity => PutAsync(kind.Name, value);

    public Task PutManyAsync<T>(RecordKind<T> kind, IReadOnlyList<T> values) where T : Entity => PutManyAsync(kind.Name, values);

    public async Task<T?> GetAsync<T>(string store, Guid id) where T : class =>
        await (await Module).InvokeAsync<T?>("get", store, id);

    internal async Task<bool> InsertAsync<T>(RecordKind<T> kind, T value) where T : Entity
    {
        var inserted = await (await Module).InvokeAsync<bool>("put", kind.Name, value, true);
        if (!inserted)
            return false;
        Changed?.Invoke();
        StoreChanged?.Invoke(kind.Name);
        return true;
    }

    public async Task PutAsync<T>(string store, T value)
    {
        await (await Module).InvokeVoidAsync("put", store, value);
        Changed?.Invoke();
        StoreChanged?.Invoke(store);
    }

    /// <summary>Puts many values in one store in one transaction, e.g. a restore writing a whole list at once.</summary>
    public async Task PutManyAsync<T>(string store, IReadOnlyList<T> values)
    {
        if (values.Count == 0)
            return;
        await (await Module).InvokeVoidAsync("putMany", store, values);
        Changed?.Invoke();
        StoreChanged?.Invoke(store);
    }

    public async Task DeleteAsync(string store, Guid id)
    {
        await (await Module).InvokeVoidAsync("remove", store, id);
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
