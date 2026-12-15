using Microsoft.EntityFrameworkCore;
using Stikling.Api.Collections;
using Stikling.Api.Data;

namespace Stikling.Api.Sync;

/// <summary>
/// Runs Core code against one collection on the server, the way a device's push runs against
/// it: the collection locked, one transaction retried as a whole, and the person's role read
/// again under the lock.
/// </summary>
public sealed class CollectionWriter(StiklingDbContext db)
{
    /// <summary>
    /// Runs work with the collection locked, in one transaction retried as a whole.
    /// The person's role is read again under the lock; without the right nothing is written.
    /// </summary>
    public Task<WriteResult<T>> WriteAsync<T>(Guid collectionId, Guid personId, CollectionRight right,
        TimeProvider time, Func<ServerRecords, Task<T>> work) =>
        db.RetryingAsync(async () =>
        {
            await using var transaction = await db.Database.BeginTransactionAsync();

            // Two writers to one collection take turns, so change numbers are committed in order
            await db.LockCollectionAsync(collectionId);

            // The caller's role is read again under the lock: they may have been removed, or made a
            // viewer, since the caller let the request in
            if (await db.RightsNowAsync(collectionId, personId) is not { } caller || !caller.Allows(right))
                return new WriteResult<T>(false, default, []);

            var collection = await db.Collections.SingleAsync(c => c.Id == collectionId);

            // A fresh one per try, so nothing from a failed try is kept
            var records = new ServerRecords(db, collection, personId, time, canWrite: true);
            T value;
            try
            {
                value = await work(records);
            }
            catch
            {
                // What the work added is still tracked, and a later SaveChangesAsync in the same
                // request would write it
                db.ChangeTracker.Clear();
                throw;
            }
            await db.SaveChangesAsync();
            await transaction.CommitAsync();
            return new WriteResult<T>(true, value, records.Written);
        });

    /// <summary>Reads without a lock or a transaction (canWrite false). Null when the person has no View right.</summary>
    public async Task<ServerRecords?> ReadAsync(Guid collectionId, Guid personId, TimeProvider time)
    {
        if (await db.RightsNowAsync(collectionId, personId) is not { } caller || !caller.Allows(CollectionRight.View))
            return null;

        var collection = await db.Collections.SingleAsync(c => c.Id == collectionId);
        return new ServerRecords(db, collection, personId, time, canWrite: false);
    }
}

/// <summary>The answer of a write: whether the person had the right, what the work returned, and what it wrote.</summary>
public sealed record WriteResult<T>(bool Allowed, T? Value, IReadOnlyList<WrittenRecord> Written);
