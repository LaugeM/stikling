using Stikling.Api.Data;
using Stikling.Core.Sync;

namespace Stikling.Api.Sync;

public enum RecordWrite { Added, Replaced, Older, Same }

/// <summary>
/// Keeps one record in a collection the way a push keeps it: the version that wins gets the
/// collection's next change number. Shared by the push and the server's own writer.
/// </summary>
internal static class RecordStore
{
    /// <summary>
    /// Adds the record, or replaces the stored one when this version wins (SyncRules.Replaces),
    /// giving it the collection's next change number. Older: the stored one is newer and is kept.
    /// Same: neither wins (the same version again, or the copy a device got of it).
    /// </summary>
    public static RecordWrite Apply(StiklingDbContext db, Collection collection, SyncedRecord? current,
        string kind, RecordStamp stamp, string data, Guid createdBy)
    {
        if (current is null)
        {
            db.Records.Add(new SyncedRecord
            {
                CollectionId = collection.Id,
                Kind = kind,
                Id = stamp.Id,
                Version = ++collection.LastVersion,
                UpdatedAt = stamp.UpdatedAt,
                DeletedAt = stamp.DeletedAt,
                CreatedBy = createdBy,
                Data = data,
            });
            return RecordWrite.Added;
        }

        var here = new RecordStamp(current.Id, current.UpdatedAt, current.DeletedAt);
        if (stamp.UpdatedAt == here.UpdatedAt && SentRecord.IsCopyOf(kind, current.Data, data))
            return RecordWrite.Same;
        if (SyncRules.Replaces(stamp, data, here, current.Data))
        {
            current.Version = ++collection.LastVersion;
            current.UpdatedAt = stamp.UpdatedAt;
            current.DeletedAt = stamp.DeletedAt;
            current.Data = data;
            return RecordWrite.Replaced;
        }
        if (SyncRules.Replaces(here, current.Data, stamp, data))
            return RecordWrite.Older;
        return RecordWrite.Same;
    }
}
