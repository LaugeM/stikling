using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.JSInterop;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Sync;

namespace Stikling.Web.Tests;

/// <summary>
/// The browser's database as db.js keeps it, with the records as JSON, so what a form writes goes the whole
/// way through the real repositories. <see cref="ChangeElsewhere"/> and <see cref="DeleteElsewhere"/> are a
/// sync bringing what another device wrote.
/// </summary>
internal sealed class StoredRecords : IJSRuntime, IJSObjectReference
{
    private static readonly JsonSerializerOptions Web = new() { PropertyNamingPolicy = JsonNamingPolicy.CamelCase, PropertyNameCaseInsensitive = true };
    private readonly Dictionary<string, Dictionary<string, JsonObject>> stores = [];

    /// <summary>Runs just before the next write, like a sync that lands between the form's read and its write.</summary>
    public Action? BeforeNextWrite { get; set; }

    /// <summary>Runs before every write until it is taken off, like a sync that never lets the form in.</summary>
    public Action? BeforeEveryWrite { get; set; }

    private readonly HashSet<string> failing = [];

    /// <summary>The next write of this kind fails, like when the device runs out of room.</summary>
    public void FailNextWriteOf<T>(RecordKind<T> kind) where T : Entity => failing.Add(kind.Name);

    private Dictionary<string, JsonObject> In(string store) =>
        stores.TryGetValue(store, out var records) ? records : stores[store] = [];

    /// <summary>The record as it is stored.</summary>
    public JsonObject Record<T>(RecordKind<T> kind, Guid id) where T : Entity => In(kind.Name)[id.ToString()];

    /// <summary>The records of the kind as they are stored.</summary>
    public IReadOnlyList<JsonObject> All<T>(RecordKind<T> kind) where T : Entity => [.. In(kind.Name).Values];

    public string? Text<T>(RecordKind<T> kind, Guid id, string field) where T : Entity => Record(kind, id)[field]?.ToString();

    public void ChangeElsewhere<T>(RecordKind<T> kind, Guid id, string field, JsonNode? value) where T : Entity
    {
        var record = Record(kind, id);
        record[field] = value;
        Move(record);
    }

    public void DeleteElsewhere<T>(RecordKind<T> kind, Guid id) where T : Entity
    {
        var record = Record(kind, id);
        Move(record);
        record["deletedAt"] = record["updatedAt"]!.ToString();
    }

    /// <summary>A deletion that came through the server, which keeps only the id and the dates.</summary>
    public void DeleteElsewhereStripped<T>(RecordKind<T> kind, Guid id) where T : Entity
    {
        DeleteElsewhere(kind, id);
        var record = Record(kind, id);
        foreach (var field in record.Select(f => f.Key).Except(SyncRules.KeptWhenDeleted).ToList())
            record.Remove(field);
        if (HelperSync.Kinds.Contains(kind.Name))
            record["createdBy"] = Guid.NewGuid().ToString();
    }

    /// <summary>A record that is no longer in the database at all, like after signing in to another collection.</summary>
    public void Forget<T>(RecordKind<T> kind, Guid id) where T : Entity => In(kind.Name).Remove(id.ToString());

    private static void Move(JsonObject record) => record["updatedAt"] =
        DateTimeOffset.Parse(record["updatedAt"]!.ToString(), CultureInfo.InvariantCulture).AddMinutes(1).ToString("o", CultureInfo.InvariantCulture);

    public ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args)
    {
        switch (identifier)
        {
            case "import":
                return ValueTask.FromResult((TValue)(object)this);
            case "getAll":
                return Read<TValue>(new JsonArray([.. In((string)args![0]!).Values.Select(r => r.DeepClone())]));
            case "get":
                return Read<TValue>(In((string)args![0]!).GetValueOrDefault(args[1]!.ToString()!));
            case "put":
                return ValueTask.FromResult((TValue)(object)Put(args!)!);
            default:
                return ValueTask.FromResult(default(TValue)!);
        }
    }

    // The rules of put in db.js: fields the value doesn't have are kept, and a write over a version that
    // is no longer the stored one is turned down
    private object? Put(object?[] args)
    {
        if (BeforeNextWrite is { } first)
        {
            BeforeNextWrite = null;
            first();
        }
        BeforeEveryWrite?.Invoke();
        if (failing.Remove((string)args[0]!))
            throw new InvalidOperationException("It couldn't be written");
        var value = JsonSerializer.SerializeToNode(args[1], Web)!.AsObject();
        var records = In((string)args[0]!);
        var id = value["id"]!.ToString();
        var stored = records.GetValueOrDefault(id);
        var insertOnly = args is [_, _, true, ..];
        var over = args is [_, _, _, DateTimeOffset version, ..] ? version : (DateTimeOffset?)null;
        if (insertOnly && stored is not null)
            return false;
        if (over is { } expected && (stored is null || DateTimeOffset.Parse(stored["updatedAt"]!.ToString(), CultureInfo.InvariantCulture) != expected))
            return false;
        foreach (var (name, field) in stored ?? [])
        {
            if (!value.ContainsKey(name))
                value[name] = field?.DeepClone();
        }
        records[id] = value;
        return insertOnly || over is not null ? true : null;
    }

    public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args) =>
        InvokeAsync<TValue>(identifier, args);

    public ValueTask DisposeAsync() => ValueTask.CompletedTask;

    private static ValueTask<TValue> Read<TValue>(JsonNode? json) =>
        ValueTask.FromResult(json is null ? default! : json.Deserialize<TValue>(Web)!);
}
