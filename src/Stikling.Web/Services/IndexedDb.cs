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
public sealed partial class IndexedDb(IJSRuntime js, ILogger<IndexedDb>? logger = null) : JsModule(js, ModulePath), IRecordStore
{
    internal const string ModulePath = "./js/db.js";

    /// <summary>Raised after something is saved or deleted here, so sync can send it.</summary>
    public event Action? Changed;

    /// <summary>Raised with the store name after a record in it is saved or deleted, for listeners that watch one store.</summary>
    public event Action<string>? StoreChanged;

    // Only the private scope created by DisplayCollection has a source. Ordinary repositories,
    // including ones in event handlers, always require every record.
    private IndexedDb? displaySource;
    // What the private scope has read. Its services ask for the same stores over and over.
    private readonly Dictionary<(string Store, Type Type), Task> displayed = [];
    // The row-by-row read after a typed read failed, shared with the shorter view if it opens next
    private readonly Dictionary<(string Store, Type Type), Task> rowReads = [];
    private readonly HashSet<(string Store, Guid Id)> unreadable = [];
    private static readonly JsonSerializerOptions Json = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        MaxDepth = 32
    };

    public async Task<List<T>> GetAllAsync<T>(string store)
    {
        if (displaySource is not { } source)
            return await ReadStoreAsync<T>(store);

        if (!displayed.TryGetValue((store, typeof(T)), out var reading))
            displayed[(store, typeof(T))] = reading = source.ReadForDisplayAsync<T>(store);
        return [.. await (Task<List<T>>)reading];
    }

    private async Task<List<T>> ReadStoreAsync<T>(string store)
    {
        var module = await Module;
        try
        {
            var all = await module.InvokeAsync<List<T>>("getAll", store);
            // Sync has replaced what couldn't be read
            if (unreadable.Count != 0)
                unreadable.RemoveWhere(record => record.Store == store);
            ClearRowReads(store);
            return all;
        }
        catch (Exception e) when (IsDecodingError(e))
        {
            // Share the row-by-row read with concurrent requests and the shorter view that follows.
            var key = (store, typeof(T));
            if (!rowReads.TryGetValue(key, out var search))
                rowReads[key] = search = ReadRowsAsync<T>(store);
            if ((await (Task<(List<T>, bool Complete)>)search).Complete)
            {
                rowReads.Remove(key);
                throw;
            }
            throw new UnreadableRecordException(store);
        }
    }

    // A store known to hold a bad record is read row by row at once, since the typed read would only fail again
    private async Task<List<T>> ReadForDisplayAsync<T>(string store)
    {
        var key = (store, typeof(T));
        if (unreadable.Any(record => record.Store == store))
        {
            if (rowReads.Remove(key, out var cached))
                return (await (Task<(List<T>, bool Complete)>)cached).Item1;
            return (await ReadRowsAsync<T>(store)).Readable;
        }

        try
        {
            return await (await Module).InvokeAsync<List<T>>("getAll", store);
        }
        catch (Exception e) when (IsDecodingError(e))
        {
            if (!rowReads.TryGetValue(key, out var rows))
                rowReads[key] = rows = ReadRowsAsync<T>(store);
            var result = await (Task<(List<T>, bool Complete)>)rows;
            rowReads.Remove(key);
            return result.Item1;
        }
    }

    private void ClearRowReads(string store)
    {
        foreach (var key in rowReads.Keys.Where(key => key.Store == store).ToList())
            rowReads.Remove(key);
    }

    internal void RecordsSavedFromServer(string store, IReadOnlyList<ServerCopy> records)
    {
        foreach (var record in records)
        {
            if (RecordStamp.TryRead(record.Data, out var stamp))
                unreadable.Remove((store, stamp.Id));
        }
        ClearRowReads(store);
    }

    private async Task<(List<T> Readable, bool Complete)> ReadRowsAsync<T>(string store)
    {
        var rows = await (await Module).InvokeAsync<List<JsonElement>>("getAll", store);
        var readable = new List<T>(rows.Count);
        var complete = true;
        foreach (var row in rows)
        {
            try
            {
                if (row.Deserialize<T>(Json) is { } record)
                    readable.Add(record);
            }
            catch (JsonException error)
            {
                complete = false;
                var id = row.ValueKind == JsonValueKind.Object && row.TryGetProperty("id", out var key)
                    && key.ValueKind == JsonValueKind.String && key.TryGetGuid(out var guid) ? guid : Guid.Empty;
                Report(store, id, error);
            }
        }
        return (readable, complete);
    }

    private static bool IsDecodingError(Exception error) =>
        error is JsonException or JSException { InnerException: JsonException };

    private void Report(string store, Guid id, Exception error)
    {
        if (unreadable.Add((store, id)))
            logger?.LogWarning("Cannot read {Store} record {Id} ({Error})", store, id, error.GetType().Name);
    }

    public Task<List<T>> GetAllAsync<T>(RecordKind<T> kind) where T : Entity => GetAllAsync<T>(kind.Name);

    public Task<T?> GetAsync<T>(RecordKind<T> kind, Guid id) where T : Entity => GetAsync<T>(kind.Name, id);

    public Task PutAsync<T>(RecordKind<T> kind, T value) where T : Entity => PutAsync(kind.Name, value);

    public Task PutManyAsync<T>(RecordKind<T> kind, IReadOnlyList<T> values) where T : Entity => PutManyAsync(kind.Name, values);

    public Task<T?> GetAsync<T>(string store, Guid id) where T : class => ReadAsync<T>(store, id);

    private async Task<T?> ReadAsync<T>(string store, Guid id)
    {
        var source = displaySource ?? this;
        var module = await source.Module;
        try
        {
            var record = await module.InvokeAsync<T?>("get", store, id);
            source.unreadable.Remove((store, id));
            return record;
        }
        catch (Exception error) when (IsDecodingError(error))
        {
            source.Report(store, id, error.InnerException ?? error);
            if (displaySource is null)
                throw new UnreadableRecordException(store);
            return default;
        }
    }

    private void RequireWritable()
    {
        if (displaySource is not null)
            throw new InvalidOperationException("A display collection is read only.");
    }

    // A fixed id could otherwise overwrite a record we could not read. A sync may have
    // replaced it with a readable version since the warning.
    private async Task CheckKnownRecordAsync<T>(string store, T value)
    {
        if (value is Entity entity && unreadable.Contains((store, entity.Id)))
            await ReadAsync<T>(store, entity.Id);
    }

    public async Task PutAsync<T>(string store, T value)
    {
        RequireWritable();
        if (unreadable.Count != 0)
            await CheckKnownRecordAsync(store, value);
        await (await Module).InvokeVoidAsync("put", store, value);
        ClearRowReads(store);
        Changed?.Invoke();
        StoreChanged?.Invoke(store);
    }

    /// <summary>Puts many values in one store in one transaction, e.g. a restore writing a whole list at once.</summary>
    public async Task PutManyAsync<T>(string store, IReadOnlyList<T> values)
    {
        RequireWritable();
        if (unreadable.Count != 0)
            foreach (var value in values)
                await CheckKnownRecordAsync(store, value);
        if (values.Count == 0)
            return;
        await (await Module).InvokeVoidAsync("putMany", store, values);
        ClearRowReads(store);
        Changed?.Invoke();
        StoreChanged?.Invoke(store);
    }

    public async Task DeleteAsync(string store, Guid id)
    {
        RequireWritable();
        // Reading the whole store without trouble, as a page does after a sync, takes the record out of here
        if (unreadable.Contains((store, id)))
            throw new UnreadableRecordException(store);
        await (await Module).InvokeVoidAsync("remove", store, id);
        ClearRowReads(store);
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
