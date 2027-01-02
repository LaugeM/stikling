using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Sync;

namespace Stikling.Core.Backup;

/// <summary>What a restore does to one kind of entity.</summary>
/// <param name="ToSave">The items to write: the ones missing here, newer in the backup, or deleted here since.</param>
/// <param name="BroughtBack">Items deleted on this device that the backup still had, so they return.</param>
public sealed record MergeResult<T>(IReadOnlyList<T> ToSave, int Added, int Updated, int BroughtBack, int Skipped, IReadOnlyList<Guid>? BroughtBackIds = null)
    where T : Entity
{
    public IReadOnlyList<Guid> RestoredIds => BroughtBackIds ?? [];
    public MergeCounts Counts => new(Added, Updated, BroughtBack, Skipped);
}

/// <summary>
/// Restoring merges rather than replaces: what's already on the device is kept unless the backup
/// holds a newer version of it. A backup can then be restored onto a device that has been used
/// since, without losing what was added in between.
///
/// Deleting is the exception. A delete here is not treated as the newer change, because the
/// point of restoring a backup is to get back what was deleted after it was made. What comes back
/// gets a new updatedAt, later than the deletion, or sync would treat the deletion here and on the
/// server as the newer change and delete it again. Restoring is an explicit action, so it brings
/// back inferred sellers and containers too; the restored record is stamped newer than the deletion.
/// </summary>
public static class BackupMerge
{
    /// <param name="now">When the restore happens, which an item brought back is stamped with.</param>
    public static MergeResult<T> Merge<T>(IEnumerable<T> existing, IEnumerable<T> incoming, DateTimeOffset now) where T : Entity
    {
        // Older restores could leave two keys differing only in case on the device.
        var mine = Newest(existing).ToDictionary(e => e.Id);
        var save = new List<T>();
        var broughtBackIds = new List<Guid>();
        int added = 0, updated = 0, broughtBack = 0, skipped = 0;

        foreach (var item in Newest(incoming))
        {
            if (!mine.TryGetValue(item.Id, out var current))
                added++;
            else if (current.IsDeleted && !item.IsDeleted)
            {
                // Deleted here after the backup was made. The backup still has it, so it comes back
                item.UpdatedAt = BroughtBackAt(item, current, now);
                broughtBackIds.Add(item.Id);
                broughtBack++;
            }
            else if (Wins(item, current))
                updated++;
            else
            {
                skipped++;
                continue;
            }

            save.Add(item);
        }

        return new MergeResult<T>(save, added, updated, broughtBack, skipped, broughtBackIds);
    }

    /// <summary>
    /// The updatedAt of an item brought back: now, or just after the deletion when the device's clock
    /// is behind it, so it is the newest version here and on the server.
    /// </summary>
    private static DateTimeOffset BroughtBackAt(Entity item, Entity deleted, DateTimeOffset now)
    {
        var at = now > deleted.UpdatedAt ? now : deleted.UpdatedAt.AddTicks(1);
        return at > item.UpdatedAt ? at : item.UpdatedAt;
    }

    private static bool Inferred(Entity item) =>
        item is Seller or Pot && item.UpdatedAt == Adoption.InferredAt;

    // Two devices can infer different counts from the batches they have. Settle that tie as sync does.
    private static bool Wins<T>(T item, T current) where T : Entity =>
        item.UpdatedAt > current.UpdatedAt || (Inferred(item) && Inferred(current) &&
            SyncRules.Replaces(new(item.Id, item.UpdatedAt, item.DeletedAt), JsonSerializer.Serialize(item, BackupZip.Json),
                new(current.Id, current.UpdatedAt, current.DeletedAt), JsonSerializer.Serialize(current, BackupZip.Json)));

    /// <summary>
    /// One version of each item. The same id can appear more than once in a hand-edited file;
    /// the newest one wins.
    /// </summary>
    public static IEnumerable<T> Newest<T>(IEnumerable<T> items) where T : Entity =>
        items.GroupBy(i => i.Id).Select(g => g.Aggregate((a, b) => Wins(b, a) ? b : a));
}
