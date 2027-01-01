using Stikling.Core.Models;
using Stikling.Core.Sync;

namespace Stikling.Core.Backup;

/// <summary>What restoring one kind of record did, added up across kinds for the line shown afterwards.</summary>
public readonly record struct MergeCounts(int Added, int Updated, int BroughtBack, int Skipped)
{
    public static MergeCounts operator +(MergeCounts a, MergeCounts b) =>
        new(a.Added + b.Added, a.Updated + b.Updated, a.BroughtBack + b.BroughtBack, a.Skipped + b.Skipped);
}

/// <summary>The changes to one store, held until every store has been read.</summary>
public sealed record PreparedRestore(MergeCounts Counts, IReadOnlyList<Entity> RecordsToSave);

/// <summary>
/// One kind of record paired with its list in <see cref="BackupData"/>, so saving and restoring a
/// backup can go through every kind without naming each one.
/// </summary>
public abstract class BackupList
{
    public abstract RecordKind Kind { get; }

    /// <summary>Reads every record of the kind on the device, deleted ones too, into the backup.</summary>
    public abstract Task ExportAsync(BackupData data, IRecordSource store);

    /// <summary>Merges the backup's records of the kind into the device (see <see cref="BackupMerge"/>).</summary>
    /// <param name="now">When the restore happens, which records brought back are stamped with.</param>
    public abstract Task<MergeCounts> RestoreAsync(BackupData data, IRecordStore store, DateTimeOffset now);

    /// <summary>Plan against exactly the records that went into the safety copy.</summary>
    public abstract PreparedRestore Prepare(BackupData data, BackupData existing, DateTimeOffset now);

    /// <summary>The backup's list for the kind, or null when the file has null where the list belongs.</summary>
    public abstract IReadOnlyList<Entity>? ListOrNull(BackupData data);
}

public sealed class BackupList<T>(RecordKind<T> kind, Func<BackupData, List<T>> get, Action<BackupData, List<T>> set)
    : BackupList where T : Entity
{
    public override RecordKind<T> Kind => kind;

    /// <summary>The backup's records of this kind.</summary>
    public List<T> In(BackupData data) => get(data);

    public override async Task ExportAsync(BackupData data, IRecordSource store) =>
        set(data, await store.GetAllAsync(kind));

    public override IReadOnlyList<Entity>? ListOrNull(BackupData data) => get(data);

    public override async Task<MergeCounts> RestoreAsync(BackupData data, IRecordStore store, DateTimeOffset now)
    {
        var result = BackupMerge.Merge(await store.GetAllAsync(kind), get(data), now);
        await store.PutManyAsync(kind, result.ToSave);
        return result.Counts;
    }

    public override PreparedRestore Prepare(BackupData data, BackupData existing, DateTimeOffset now)
    {
        var result = BackupMerge.Merge(get(existing), get(data), now);
        return new(result.Counts, result.ToSave);
    }
}
