using System.Text.Json;
using System.Text.Json.Serialization;
using Microsoft.Extensions.Logging;
using Microsoft.JSInterop;
using Stikling.Core;
using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Models.Json;
using Stikling.Core.Sync;

namespace Stikling.Web.Services;

public sealed record StorageEstimate(long Usage, long Quota, bool Persisted);

public sealed class RestoreBusyException() : InvalidOperationException
{
}

public sealed class RestoreSourceChangedException() : InvalidOperationException
{
}

/// <summary>
/// Typed access to the IndexedDB module. Objects are serialised to JSON on the way in and
/// back to C# types on the way out by Blazor's JS interop.
/// </summary>
public sealed partial class IndexedDb(IJSRuntime js, ILogger<IndexedDb>? logger = null, IndexedDbReadCache? cache = null)
    : JsModule(js, ModulePath), IRecordStore
{
    internal const string ModulePath = "./js/db.js";

    /// <summary>Raised after something is saved or deleted here, so sync can send it.</summary>
    public event Action? Changed;

    /// <summary>Raised with the store name after a record in it is saved or deleted, for listeners that watch one store. The cache is always the first to hear.</summary>
    public event Action<string>? StoreChanged = cache is null ? null : cache.Changed;

    // Only the private scope created by DisplayCollection has a source. Ordinary repositories,
    // including ones in event handlers, always require every record.
    private IndexedDb? displaySource;
    // What the private scope has read. Its services ask for the same stores over and over.
    private readonly Dictionary<(string Store, Type Type), Task> displayed = [];
    private readonly HashSet<(string Store, Guid Id)> unreadable = [];
    private static readonly JsonSerializerOptions Json = StoredJson.WithoutNulls(new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        MaxDepth = 32
    });

    /// <summary>
    /// What JS interop hands over, read with <see cref="Json"/>. Interop's own options can't be changed, and
    /// they would let a null into a list or a text that is never null.
    /// </summary>
    [JsonConverter(typeof(StoredConverterFactory))]
    private readonly record struct Stored<T>(T Value);

    private sealed class StoredConverterFactory : JsonConverterFactory
    {
        public override bool CanConvert(Type type) => type.IsGenericType && type.GetGenericTypeDefinition() == typeof(Stored<>);

        public override JsonConverter CreateConverter(Type type, JsonSerializerOptions options) =>
            (JsonConverter)Activator.CreateInstance(typeof(StoredConverter<>).MakeGenericType(type.GetGenericArguments()))!;
    }

    private sealed class StoredConverter<T> : JsonConverter<Stored<T>>
    {
        // Used directly, since JsonSerializer.Deserialize would go through the whole text twice
        private readonly JsonConverter<T> stored = (JsonConverter<T>)Json.GetConverter(typeof(T));

        // db.js answers null for a record that isn't there
        public override bool HandleNull => true;

        public override Stored<T> Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
        {
            if (reader.TokenType == JsonTokenType.Null)
                return default;
            var source = reader;
            var value = stored.Read(ref reader, typeof(T), Json)!;
            PageRecordDeletion.Apply(ref source, value);
            return new(value);
        }

        public override void Write(Utf8JsonWriter writer, Stored<T> value, JsonSerializerOptions options) =>
            stored.Write(writer, value.Value, Json);
    }

    public async Task<List<T>> GetAllAsync<T>(string store)
    {
        if (displaySource is not { } source)
            return cache is null ? await ReadStoreAsync<T>(store) : await cache.GetAllAsync(store, () => ReadStoreAsync<T>(store));

        if (!displayed.TryGetValue((store, typeof(T)), out var reading))
            displayed[(store, typeof(T))] = reading = source.ReadForDisplayAsync<T>(store);
        return [.. await (Task<List<T>>)reading];
    }

    /// <summary>For live-only lookups, an unambiguously deleted row does not need its old fields
    /// decoded. Unreadable live rows still stop the query. Stored/backup reads stay strict.</summary>
    internal async Task<IReadOnlyList<T>> GetLiveIgnoringConfirmedTombstonesAsync<T>(RecordKind<T> kind) where T : Entity
    {
        try
        {
            return [.. (await GetAllAsync<T>(kind)).Where(e => !e.IsDeleted)];
        }
        catch (UnreadableRecordException) when (displaySource is null)
        {
            var live = new List<T>();
            foreach (var row in await (await Module).InvokeAsync<List<JsonElement>>("getAll", kind.Name))
            {
                if (PageRecordDeletion.IsDeleted(row))
                    continue;
                try
                {
                    if (row.Deserialize<T>(Json) is { IsDeleted: false } record)
                        live.Add(record);
                }
                catch (JsonException)
                {
                    throw new UnreadableRecordException(kind.Name);
                }
            }
            return live;
        }
    }

    private async Task<List<T>> ReadStoreAsync<T>(string store)
    {
        var module = await Module;
        try
        {
            var all = (await module.InvokeAsync<Stored<List<T>>>("getAll", store)).Value;
            // Sync has replaced what couldn't be read
            if (unreadable.Count != 0)
                unreadable.RemoveWhere(record => record.Store == store);
            return all;
        }
        catch (Exception e) when (IsDecodingError(e))
        {
            if ((await ReadRowsAsync<T>(store)).Complete)
                throw;
            throw new UnreadableRecordException(store);
        }
    }

    private async Task<List<T>> ReadForDisplayAsync<T>(string store)
    {
        if (!unreadable.Any(record => record.Store == store))
        {
            try
            {
                return (await (await Module).InvokeAsync<Stored<List<T>>>("getAll", store)).Value;
            }
            catch (Exception e) when (IsDecodingError(e))
            {
                // Check the rows separately below.
            }
        }
        return (await ReadRowsAsync<T>(store)).Readable;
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
                {
                    if (record is Entity entityView)
                        PageRecordDeletion.Apply(row, entityView);
                    readable.Add(record);
                    // Sync may have skipped a local edit or brought another unreadable value.
                    // Only a successful read of the stored row proves it was repaired.
                    if (unreadable.Count != 0 && record is Entity entity)
                        unreadable.Remove((store, entity.Id));
                }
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
        // The next read of the store has to look at the records themselves
        cache?.Drop(store);
        if (unreadable.Add((store, id)))
            logger?.LogWarning("Cannot read {Store} record {Id} ({Error})", store, id, error.GetType().Name);
    }

    public Task<List<T>> GetAllAsync<T>(RecordKind<T> kind) where T : Entity => GetAllAsync<T>(kind.Name);

    public Task<T?> GetAsync<T>(RecordKind<T> kind, Guid id) where T : Entity => GetAsync<T>(kind.Name, id);

    public async Task PutAsync<T>(RecordKind<T> kind, T value) where T : Entity
    {
        if (value.WritesOver is not { } version)
        {
            await PutAsync(kind.Name, value);
            return;
        }

        RequireWritable();
        if (unreadable.Count != 0)
            await CheckKnownRecordAsync(kind.Name, value);
        // Compared in the same transaction as the write, so nothing can land in between
        bool written;
        try
        {
            written = await (await Module).InvokeAsync<bool>("put", kind.Name, value, false, version);
        }
        catch
        {
            cache?.Drop(kind.Name);
            throw;
        }
        if (!written)
        {
            // Another tab or a pull has changed it, so what is held is old
            cache?.Drop(kind.Name);
            throw new RecordChangedException();
        }
        RecordAction.Wrote();
        Changed?.Invoke();
        StoreChanged?.Invoke(kind.Name);
    }

    public Task PutManyAsync<T>(RecordKind<T> kind, IReadOnlyList<T> values) where T : Entity => PutManyAsync(kind.Name, values);

    public Task<T?> GetAsync<T>(string store, Guid id) where T : class => ReadAsync<T>(store, id);

    private async Task<T?> ReadAsync<T>(string store, Guid id)
    {
        var source = displaySource ?? this;
        var module = await source.Module;
        try
        {
            var record = (await module.InvokeAsync<Stored<T?>>("get", store, id)).Value;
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

    /// <summary>The settings in the main database, whichever one is open. Null when it has none.</summary>
    internal async Task<UserSettings?> GetMainSettingsAsync() =>
        (await (await Module).InvokeAsync<Stored<UserSettings?>>("mainSettings")).Value;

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

    internal async Task<bool> InsertAsync<T>(RecordKind<T> kind, T value) where T : Entity
    {
        RequireWritable();
        var inserted = false;
        try
        {
            inserted = await (await Module).InvokeAsync<bool>("put", kind.Name, value, true);
            if (inserted)
                Changed?.Invoke();
            return inserted;
        }
        finally
        {
            if (inserted)
                StoreChanged?.Invoke(kind.Name);
            else
                // Another tab may have filled the id, or the call may have failed after the write.
                cache?.Drop(kind.Name);
        }
    }

    public async Task PutAsync<T>(string store, T value)
    {
        RequireWritable();
        if (unreadable.Count != 0)
            await CheckKnownRecordAsync(store, value);
        try
        {
            await (await Module).InvokeVoidAsync("put", store, value);
            RecordAction.Wrote();
            Changed?.Invoke();
        }
        finally
        {
            StoreChanged?.Invoke(store);
        }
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
        try
        {
            await (await Module).InvokeVoidAsync("putMany", store, values);
            RecordAction.Wrote();
            Changed?.Invoke();
        }
        finally
        {
            StoreChanged?.Invoke(store);
        }
    }

    internal async Task<string> RestoreSessionAsync() =>
        await (await Module).InvokeAsync<string>("restoreTarget");

    internal async Task<RestoreSnapshot> SnapshotAsync(RestoreTarget target, bool saveFirst)
    {
        RequireWritable();
        var kinds = RecordKinds.All.Select(kind => kind.Name).ToArray();
        try
        {
            return new(await (await Module).InvokeAsync<IJSObjectReference>("restoreSnapshot", kinds, target.DatabaseId, saveFirst, target.Session));
        }
        catch (JSException error) when (error.Message.Contains("RestoreConflictingRecords", StringComparison.Ordinal))
        {
            throw new IncompleteSafetyCopyException(error) { ConflictingRecords = true };
        }
        catch (JSException error) when (error.Message.Contains("RestoreSourceChanged", StringComparison.Ordinal))
        {
            throw new RestoreSourceChangedException();
        }
        catch (JSException error) when (error.Message.Contains("RestoreBusy", StringComparison.Ordinal))
        {
            throw new RestoreBusyException();
        }
    }

    internal sealed class RestoreSnapshot(IJSObjectReference rows) : IRecordSource, IAsyncDisposable
    {
        public IJSObjectReference Rows => rows;

        public async Task<List<T>> GetAllAsync<T>(RecordKind<T> kind) where T : Entity
        {
            try
            {
                return (await rows.InvokeAsync<Stored<List<T>>>("getAll", kind.Name)).Value;
            }
            catch (Exception error) when (IsDecodingError(error))
            {
                throw new UnreadableRecordException(kind.Name);
            }
        }

        internal sealed record MediaSource(Guid CollectionId, string? Subject);

        public ValueTask<MediaSource?> MediaSourceAsync() =>
            rows.InvokeAsync<MediaSource?>("mediaSource");

        public ValueTask<Dictionary<string, long>> MediaSizesAsync() =>
            rows.InvokeAsync<Dictionary<string, long>>("mediaSizes");

        public async Task EnsureCurrentAsync()
        {
            if (!await rows.InvokeAsync<bool>("isCurrent"))
                throw new RestoreSourceChangedException();
        }

        public async ValueTask DisposeAsync()
        {
            try
            {
                await rows.InvokeVoidAsync("release");
            }
            finally
            {
                await rows.DisposeAsync();
            }
        }
    }

    internal readonly record struct RestoredMedia(int Photos, int Files);

    internal async Task<RestoredMedia> CommitRestoreAsync(RestoreSnapshot snapshot,
        IReadOnlyDictionary<string, List<JsonElement>> changes, Guid[] photos, Guid[] files, RestoreMedia media)
    {
        RequireWritable();
        using var reader = DotNetObjectReference.Create(media);
        RestoredMedia restored;
        try
        {
            restored = await snapshot.Rows.InvokeAsync<RestoredMedia>("commitRestore", changes, photos, files, reader);
        }
        catch (JSException error) when (error.Message.Contains("RestoreBusy", StringComparison.Ordinal))
        {
            throw new RestoreBusyException();
        }
        catch (JSException error) when (error.Message.Contains("RestoreSourceChanged", StringComparison.Ordinal))
        {
            cache?.Clear();
            throw new RestoreSourceChangedException();
        }
        catch
        {
            cache?.Clear();
            throw;
        }

        if (changes.Count > 0)
        {
            RecordAction.Wrote();
            Changed?.Invoke();
            foreach (var store in changes.Keys)
                StoreChanged?.Invoke(store);
        }
        return restored;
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
