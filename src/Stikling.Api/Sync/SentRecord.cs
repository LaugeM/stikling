using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.Models.Json;
using Stikling.Core.People;
using Stikling.Core.Sync;

namespace Stikling.Api.Sync;

/// <summary>
/// A stored record as a device gets it. Nearly every record is sent as it is. One stored before
/// <see cref="SyncRules.StoredProblem"/> was checked can hold text that can't be written again, and is sent
/// repaired (<see cref="JsonText.Repaired(string)"/>). The app reads a whole kind of record at once, so one
/// record with U+FFFD where a date or a choice should be would hide every other one of its kind. It is
/// therefore only sent in a form the app can read. The stored record isn't changed.
/// </summary>
internal static class SentRecord
{
    // As the browser database's records are read in the app, where nothing is nested deeper than this
    private static readonly JsonSerializerOptions OnADevice = StoredJson.WithoutNulls(new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        MaxDepth = 32,
    });

    private static readonly JsonSerializerOptions OnTheServer = StoredJson.WithoutNulls(new(JsonSerializerDefaults.Web));

    /// <summary>
    /// The record to send, or null when no device could read it. It then stays here and in the export only.
    /// </summary>
    public static JsonElement? Of(string kind, string stored)
    {
        if (JsonText.IsWhole(stored))
            return JsonElement.Parse(stored);

        var record = JsonElement.Parse(JsonText.Repaired(stored));
        if (RecordKinds.All.FirstOrDefault(k => k.Name == kind)?.Type is not { } type || CanBeRead(record, type))
            return record;

        var readable = WithoutUnreadable(record, kind, type);
        if (CanBeRead(readable, type))
            return readable;

        // Other devices still have to hear that something was deleted, so that much is sent
        return RecordStamp.TryRead(record, out var stamp) && stamp.DeletedAt is not null
            ? JsonElement.Parse(SyncRules.AsStored(kind, new JsonObject
            {
                ["id"] = stamp.Id,
                ["updatedAt"] = JsonValue.Create(record.GetProperty("updatedAt")),
                ["deletedAt"] = JsonValue.Create(record.GetProperty("deletedAt")),
            }.Deserialize<JsonElement>()))
            : null;
    }

    /// <summary>
    /// A stored record for the server's own use, on its pages and in its writer. It reads what a device gets, so
    /// they show the same. Null for one no device gets, and for one this version can't read, like one from a
    /// newer app, which is then left out instead of breaking the rest.
    /// </summary>
    public static T? Read<T>(string stored) where T : Entity
    {
        try
        {
            return JsonText.IsWhole(stored)
                ? JsonSerializer.Deserialize<T>(stored, OnTheServer)
                : Of(RecordKinds.All.Single(k => k.Type == typeof(T)).Name, stored)?.Deserialize<T>(OnTheServer);
        }
        catch (JsonException)
        {
            return null;
        }
    }

    /// <summary>The person's settings to send. What can't be read is left out, and has its default on the device.</summary>
    public static JsonElement OfSettings(string stored) =>
        Of(SyncKinds.Settings, stored) ?? JsonElement.Parse(JsonText.Repaired(stored));

    /// <summary>
    /// Whether this is the copy a device got of a stored record that can't be sent as it is. It must not take
    /// the original's place although its JSON sorts last, since nobody changed anything. Who added the record
    /// doesn't count, since the server fills that in on what it sends and clears it with their account. Nor
    /// does how a number is written, since a browser writes 10.50 as 10.5.
    /// </summary>
    public static bool IsCopyOf(string kind, string stored, string incoming)
    {
        if (JsonText.IsWhole(stored) || Of(kind, stored) is not { } sent)
            return false;
        return JsonNode.DeepEquals(Comparable(kind, SyncRules.AsStored(kind, sent)), Comparable(kind, incoming));
    }

    private static JsonObject Comparable(string kind, string json)
    {
        var record = JsonNode.Parse(SyncRules.Canonical(json))!.AsObject();
        if (HelperSync.Kinds.Contains(kind, StringComparer.Ordinal))
            record.Remove("createdBy");
        return record;
    }

    private static bool CanBeRead(JsonElement record, Type type)
    {
        try
        {
            return record.Deserialize(type, OnADevice) is not null;
        }
        catch (JsonException)
        {
            return false;
        }
    }

    // Leaves out a value the app can do without, and only when that value itself can't be read: an optional
    // date, id or choice, and createdAt, which a record can already lack. Anything else would get a value
    // nobody chose. Settings can't be held back, and every one of them has a default
    private static JsonElement WithoutUnreadable(JsonElement record, string kind, Type type)
    {
        var optional = OnADevice.GetTypeInfo(type).Properties
            .Where(p => Nullable.GetUnderlyingType(p.PropertyType) is not null)
            .Select(p => p.Name)
            .Append("createdAt")
            .ToHashSet(StringComparer.OrdinalIgnoreCase);

        using var stream = new MemoryStream();
        using (var writer = new Utf8JsonWriter(stream))
        {
            writer.WriteStartObject();
            foreach (var property in record.EnumerateObject())
            {
                var canGo = kind == SyncKinds.Settings
                    || property.Value.ValueKind == JsonValueKind.String && optional.Contains(property.Name);
                if (!canGo || CanBeRead(JsonSerializer.SerializeToElement(new Dictionary<string, JsonElement> { [property.Name] = property.Value }), type))
                    property.WriteTo(writer);
            }
            writer.WriteEndObject();
        }
        return JsonElement.Parse(stream.ToArray());
    }
}
