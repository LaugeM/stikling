using System.Text.Json;

namespace Stikling.Core.Sync;

/// <summary>
/// One record on its way to or from the server: its kind, and the record itself as the device
/// stores it. The server keeps the record as it is and only reads its <see cref="RecordStamp"/>.
/// </summary>
/// <param name="CreatedBy">
/// Who first sent the record, as the server knows it. The server fills it in on what it sends back,
/// and ignores it on what a device sends.
/// </param>
public sealed record SyncRecord(string Kind, JsonElement Data, Guid? CreatedBy = null);

/// <summary>The parts of a record that sync looks at.</summary>
public readonly record struct RecordStamp(Guid Id, DateTimeOffset UpdatedAt, DateTimeOffset? DeletedAt)
{
    /// <summary>
    /// Reads the id and dates, under the names the device stores them with. False when the
    /// record isn't an object with an id and an updatedAt. A name elsewhere in the record that can't
    /// be read (see <see cref="JsonText"/>) doesn't matter here, wherever it is.
    /// </summary>
    public static bool TryRead(JsonElement data, out RecordStamp stamp)
    {
        try
        {
            return TryReadParts(data, out stamp);
        }
        catch (InvalidOperationException)
        {
            // Looking a name up throws when it meets one it can't read first
        }

        try
        {
            return TryReadParts(JsonText.Repaired(data), out stamp);
        }
        catch (InvalidOperationException)
        {
            stamp = default;
            return false;
        }
    }

    private static bool TryReadParts(JsonElement data, out RecordStamp stamp)
    {
        stamp = default;
        if (data.ValueKind != JsonValueKind.Object
            || !data.TryGetProperty("id", out var id) || id.ValueKind != JsonValueKind.String || !id.TryGetGuid(out var guid) || guid == Guid.Empty
            || !data.TryGetProperty("updatedAt", out var updated) || updated.ValueKind != JsonValueKind.String || !updated.TryGetDateTimeOffset(out var updatedAt))
            return false;

        DateTimeOffset? deletedAt = null;
        if (data.TryGetProperty("deletedAt", out var deleted) && deleted.ValueKind != JsonValueKind.Null)
        {
            if (deleted.ValueKind != JsonValueKind.String || !deleted.TryGetDateTimeOffset(out var at))
                return false;
            deletedAt = at;
        }

        stamp = new RecordStamp(guid, updatedAt, deletedAt);
        return true;
    }
}

/// <summary>The rules the server and the devices both follow, so they always agree.</summary>
public static class SyncRules
{
    /// <summary>The most records sent or fetched in one request.</summary>
    public const int BatchSize = 500;

    /// <summary>The longest one record's JSON may be, in characters. Photo images don't count, since they aren't in the record.</summary>
    public const int MaxRecordLength = 100_000;

    /// <summary>
    /// How far ahead of the server's clock a record's updatedAt may be. A device whose clock is
    /// far ahead would otherwise write versions that no later edit could beat.
    /// </summary>
    public static readonly TimeSpan MaxAhead = TimeSpan.FromDays(1);

    /// <summary>
    /// Whether a version of a record takes the place of the one already there. The newest wins,
    /// and equal-time inferred containers prefer the larger owned count. Other ties use canonical
    /// JSON, so every device and the server end up with the same one.
    /// </summary>
    public static bool Replaces(RecordStamp incoming, string incomingJson, RecordStamp current, string currentJson)
    {
        if (incoming.UpdatedAt != current.UpdatedAt)
            return incoming.UpdatedAt > current.UpdatedAt;

        if (incoming.UpdatedAt == Adoption.InferredAt
            && incoming.DeletedAt is null && current.DeletedAt is null
            && TryContainerCount(incomingJson, out var incomingCount)
            && TryContainerCount(currentJson, out var currentCount)
            && incomingCount != currentCount)
            return incomingCount > currentCount;

        return string.CompareOrdinal(Canonical(incomingJson), Canonical(currentJson)) > 0;
    }

    private static bool TryContainerCount(string json, out int count)
    {
        // Reading a name with half a surrogate pair in it throws
        using var document = JsonDocument.Parse(JsonText.Repaired(json));
        if (document.RootElement.ValueKind != JsonValueKind.Object)
        {
            count = default;
            return false;
        }
        var isContainer = false;
        var hasOwned = false;
        count = default;
        foreach (var property in document.RootElement.EnumerateObject())
        {
            if (string.Equals(property.Name, "forPropagation", StringComparison.OrdinalIgnoreCase))
                isContainer = property.Value.ValueKind == JsonValueKind.True;
            else if (string.Equals(property.Name, "owned", StringComparison.OrdinalIgnoreCase))
                hasOwned = property.Value.ValueKind == JsonValueKind.Number && property.Value.TryGetInt32(out count);
        }
        return isContainer && hasOwned;
    }

    /// <summary>
    /// The JSON as versions are compared. The browser and the server can write the same record with different
    /// spacing, escaping or key order. The keys are sorted, at every level, so logically identical objects
    /// always compare the same. A key written twice counts once, with its last value, as it does when the
    /// record is read. Half a surrogate pair counts as the replacement character, which is what a device gets
    /// for it from the server, so the two copies are the same version.
    /// </summary>
    public static string Canonical(string json)
    {
        using var document = JsonDocument.Parse(JsonText.Repaired(json));
        using var stream = new MemoryStream();
        using (var writer = new Utf8JsonWriter(stream))
            WriteCanonical(writer, document.RootElement);
        return System.Text.Encoding.UTF8.GetString(stream.ToArray());
    }

    private static void WriteCanonical(Utf8JsonWriter writer, JsonElement element)
    {
        switch (element.ValueKind)
        {
            case JsonValueKind.Object:
                var properties = new SortedDictionary<string, JsonElement>(StringComparer.Ordinal);
                foreach (var property in element.EnumerateObject())
                    properties[property.Name] = property.Value;

                writer.WriteStartObject();
                foreach (var (name, value) in properties)
                {
                    writer.WritePropertyName(name);
                    WriteCanonical(writer, value);
                }
                writer.WriteEndObject();
                break;

            case JsonValueKind.Array:
                writer.WriteStartArray();
                foreach (var item in element.EnumerateArray())
                    WriteCanonical(writer, item);
                writer.WriteEndArray();
                break;

            default:
                element.WriteTo(writer);
                break;
        }
    }

    /// <summary>
    /// What a deleted record keeps on the server. The rest, like names and notes, is dropped when the
    /// deletion arrives, except the name of <see cref="NamedWhenDeletedKinds"/>.
    /// </summary>
    public static readonly IReadOnlyList<string> KeptWhenDeleted = ["id", "createdAt", "updatedAt", "deletedAt"];

    /// <summary>
    /// The kinds that keep their <c>name</c> too when they're deleted: the kinds of care and of
    /// measurement people add themselves. What was logged with one carries the name it had then and
    /// goes by the last name it had, so every device needs that name after the kind is removed.
    /// </summary>
    public static readonly IReadOnlyList<string> NamedWhenDeletedKinds = ["ownCareKinds", "ownMeasureKinds"];

    /// <summary>
    /// The longest name a deleted record keeps, which is the most the name fields take. A longer one
    /// is dropped rather than cut, since a cut name would be one the kind never had.
    /// </summary>
    public const int MaxKeptNameLength = 60;

    /// <summary>
    /// The kinds whose records can be merged into another of the same kind, and point at it with
    /// <c>mergedIntoId</c>: places (rooms and spots) and sellers.
    /// </summary>
    public static readonly IReadOnlyList<string> MergeableKinds = ["places", "sellers"];

    /// <summary>
    /// The record as the server keeps it: stripped to <see cref="KeptWhenDeleted"/> when it's
    /// deleted, without a createdAt that isn't a date, and to those and its name for <see cref="NamedWhenDeletedKinds"/>. A place or seller
    /// merged into another is deleted too, but kept whole. Devices follow
    /// it to where things went, and when two devices merge the same places in opposite directions,
    /// one of the merged places is the one that stays. Any other kind is stripped even when it has a
    /// <c>mergedIntoId</c>, so a deleted plant can't keep its notes on the server that way.
    /// What is kept whole can still hold something that can't be written again, see <see cref="StoredProblem"/>.
    /// </summary>
    public static string AsStored(string kind, JsonElement data)
    {
        if (!RecordStamp.TryRead(data, out var stamp) || stamp.DeletedAt is null)
            return data.GetRawText();

        // A deletion goes through although something in it can't be read, since nearly all of it is dropped
        var readable = JsonText.Repaired(data);
        if (MergeableKinds.Contains(kind, StringComparer.Ordinal)
            && readable.TryGetProperty("mergedIntoId", out var merged) && merged.ValueKind != JsonValueKind.Null)
            return data.GetRawText();

        using var stream = new MemoryStream();
        using (var writer = new Utf8JsonWriter(stream))
        {
            writer.WriteStartObject();
            foreach (var name in KeptWhenDeleted)
            {
                // TryRead has read the id and the other dates. Without a creation date a record is still read
                // by every app, but with one that isn't a date the web app can't read any of its kind
                if (readable.TryGetProperty(name, out var value) && value.ValueKind != JsonValueKind.Null
                    && (name != "createdAt" || value.ValueKind == JsonValueKind.String && value.TryGetDateTimeOffset(out _)))
                {
                    writer.WritePropertyName(name);
                    value.WriteTo(writer);
                }
            }
            if (NamedWhenDeletedKinds.Contains(kind, StringComparer.Ordinal) && KeptName(data) is { } keptName)
                writer.WriteString("name", keptName);
            writer.WriteEndObject();
        }
        return System.Text.Encoding.UTF8.GetString(stream.ToArray());
    }

    // The name as the apps read it: under any casing, and the last one when there are several.
    // Null when there is nothing to show, and the entries then go on using the name they carry
    private static string? KeptName(JsonElement data)
    {
        JsonElement? last = null;
        foreach (var property in data.EnumerateObject())
        {
            if (string.Equals(TextOrNull(() => property.Name), "name", StringComparison.OrdinalIgnoreCase))
                last = property.Value;
        }

        if (last is not { ValueKind: JsonValueKind.String } value)
            return null;
        var name = TextOrNull(value.GetString);
        return string.IsNullOrWhiteSpace(name) || name.Length > MaxKeptNameLength ? null : name;
    }

    // Half a surrogate pair is valid JSON when it's escaped, but it can't be read as text
    private static string? TextOrNull(Func<string?> read)
    {
        try
        {
            return read();
        }
        catch (InvalidOperationException)
        {
            return null;
        }
    }

    /// <summary>Why the server won't keep a record, or null when it will.</summary>
    public static string? Problem(JsonElement data, DateTimeOffset now)
    {
        if (!RecordStamp.TryRead(data, out var stamp))
            return "A record needs to be an object with an id and an updatedAt.";
        try
        {
            if (data.GetRawText().Length > MaxRecordLength)
                return $"A record can be at most {MaxRecordLength} characters of JSON.";
        }
        catch (InvalidOperationException)
        {
            // The bytes that were sent aren't UTF-8, so there is no text to keep
            return UnreadableProblem;
        }
        if (stamp.UpdatedAt > now + MaxAhead)
            return "The record was changed in the future. Check the date and time on the device.";
        return null;
    }

    private const string UnreadableProblem = "The record has text in it that can't be read, so it couldn't be sent back.";

    /// <summary>
    /// Why the server won't keep what <see cref="AsStored"/> gave, or null when it will. It is asked about
    /// the stored form and not the sent one, so what is dropped from a deleted record can't hold it back.
    /// </summary>
    public static string? StoredProblem(string stored) => JsonText.IsWhole(stored) ? null : UnreadableProblem;
}

/// <summary><c>POST /collections/{id}/records</c>: changes made on a device.</summary>
public sealed record PushRequest(List<SyncRecord> Records);

/// <param name="Newer">
/// Records the server already had a newer version of. They are sent back so the device can take
/// them in place of its own.
/// </param>
/// <param name="Refused">Records the server didn't keep. The others were kept.</param>
public sealed record PushResponse(List<SyncRecord> Newer, List<RefusedRecord> Refused);

/// <param name="Index">Where the record was in the list that was sent.</param>
public sealed record RefusedRecord(int Index, string Reason);

/// <summary><c>GET /collections/{id}/records?after=N</c>: what changed on the server after change N.</summary>
/// <param name="Next">The change number to ask after next time.</param>
/// <param name="More">True when there is more to fetch straight away.</param>
/// <param name="StartOver">
/// The device asked after a change number the server hasn't reached, which happens when the
/// server's database was put back to an older copy. The device should fetch from the start and
/// send everything it has again.
/// </param>
public sealed record PullResponse(List<SyncRecord> Records, long Next, bool More, bool StartOver = false);
