using System.Collections;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Sync;

namespace Stikling.Web.Services;

/// <summary>A device reads the last spelling of a field; sync reads the exact lower-case stamp.
/// If either sees a genuine deletion, don't show or edit a live plant by mistake. Only the
/// in-memory page view changes; backups and the database are never rewritten to reconcile it.</summary>
internal static class PageRecordDeletion
{
    internal static void Apply<T>(ref Utf8JsonReader source, T value)
    {
        if (value is Entity one)
            Inspect(ref source, one);
        else if (value is IList { Count: > 0 } rows && rows[0] is Entity)
        {
            foreach (Entity row in rows)
            {
                source.Read();
                Inspect(ref source, row);
            }
        }
    }

    private static void Inspect(ref Utf8JsonReader source, Entity row)
    {
        if (row.IsDeleted || source.TokenType != JsonTokenType.StartObject)
        {
            source.Skip();
            return;
        }

        // A live record normally has no deletion stamp, or null. Only the exceptional case
        // needs a document or a second deserialization of its stamps.
        var start = source;
        while (source.Read() && source.TokenType == JsonTokenType.PropertyName)
        {
            var deletion = source.ValueTextEquals("deletedAt"u8);
            source.Read();
            if (deletion && source.TokenType == JsonTokenType.String)
            {
                using var record = JsonDocument.ParseValue(ref start);
                if (RecordStamp.TryRead(record.RootElement, out var stamp) && stamp.Id == row.Id)
                    row.DeletedAt = stamp.DeletedAt;
                source = start;
                return;
            }
            source.Skip();
        }
    }

    internal static void Apply(JsonElement record, Entity row)
    {
        if (!row.IsDeleted && RecordStamp.TryRead(record, out var stamp) && stamp.Id == row.Id)
            row.DeletedAt = stamp.DeletedAt;
    }

    // Only the exact id, update and deletion stamps are enough to skip decoding an old
    // history subject. A stray date in some older casing isn't evidence to omit the row.
    internal static bool IsDeleted(JsonElement row) =>
        RecordStamp.TryRead(row, out var stamp) && stamp.DeletedAt is not null;
}
