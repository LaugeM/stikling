using Stikling.Core.Models;
using Stikling.Core.Sync;

namespace Stikling.Core.Backup;

/// <summary>What restoring one kind of record did, added up across kinds for the line shown afterwards.</summary>
public readonly record struct MergeCounts(int Added, int Updated, int BroughtBack, int Skipped)
{
    public static MergeCounts operator +(MergeCounts a, MergeCounts b) =>
        new(a.Added + b.Added, a.Updated + b.Updated, a.BroughtBack + b.BroughtBack, a.Skipped + b.Skipped);
}

/// <summary>
/// One kind of record paired with its list in <see cref="BackupData"/>, so saving and restoring a
/// backup can go through every kind without naming each one.
/// </summary>
public abstract class BackupList
{
    public abstract RecordKind Kind { get; }

    /// <summary>Reads every record of the kind on the device, deleted ones too, into the backup.</summary>
    public abstract Task ExportAsync(BackupData data, IRecordStore store);

    /// <summary>Merges the backup's records of the kind into the device (see <see cref="BackupMerge"/>).</summary>
    /// <param name="now">When the restore happens, which records brought back are stamped with.</param>
    public abstract Task<MergeCounts> RestoreAsync(BackupData data, IRecordStore store, DateTimeOffset now);

    /// <summary>The backup's list for the kind, or null when the file has null where the list belongs.</summary>
    public abstract IReadOnlyList<Entity>? ListOrNull(BackupData data);
}

public sealed class BackupList<T>(RecordKind<T> kind, Func<BackupData, List<T>> get, Action<BackupData, List<T>> set)
    : BackupList where T : Entity
{
    public override RecordKind<T> Kind => kind;

    /// <summary>The backup's records of this kind.</summary>
    public List<T> In(BackupData data) => get(data);

    public override async Task ExportAsync(BackupData data, IRecordStore store) =>
        set(data, await store.GetAllAsync(kind));

    public override async Task<MergeCounts> RestoreAsync(BackupData data, IRecordStore store, DateTimeOffset now) =>
        (await MergeAsync(data, store, now)).Counts;

    public override IReadOnlyList<Entity>? ListOrNull(BackupData data) => get(data);

    /// <summary>Like <see cref="RestoreAsync"/>, with what was written, for a kind that has more to do afterwards.</summary>
    public async Task<MergeResult<T>> MergeAsync(BackupData data, IRecordStore store, DateTimeOffset now)
    {
        var result = BackupMerge.Merge(await store.GetAllAsync(kind), get(data), now);

        // One transaction for the whole kind, so a restore doesn't write the same store record by record
        await store.PutManyAsync(kind, result.ToSave);
        return result;
    }
}
