using Stikling.Core.Models;
using Stikling.Core.Sync;

namespace Stikling.Web.Services;

/// <summary>
/// Shared storage logic for every kind of record: validation, timestamps and soft deletes.
/// </summary>
public abstract class IndexedDbEntityRepository<T>(IndexedDb db, TimeProvider time, RecordKind<T> kind) where T : Entity
{
    /// <summary>For subclasses whose validation depends on the date.</summary>
    protected DateOnly Today => time.Today();

    protected abstract IReadOnlyList<string> Validate(T entity);

    public virtual async Task<IReadOnlyList<T>> GetAllAsync() =>
        (await db.GetAllAsync<T>(kind)).Where(e => !e.IsDeleted).ToList();

    protected Task<IReadOnlyList<T>> GetLiveIgnoringConfirmedTombstonesAsync() => db.GetLiveIgnoringConfirmedTombstonesAsync(kind);

    /// <summary>Everything of the kind, deleted items too.</summary>
    protected Task<List<T>> GetStoredAsync() => db.GetAllAsync<T>(kind);

    public async Task<T?> GetAsync(Guid id)
    {
        var entity = await db.GetAsync<T>(kind, id);
        return entity is { IsDeleted: false } ? entity : null;
    }

    public Task<T?> GetWithDeletedAsync(Guid id) => db.GetAsync<T>(kind, id);

    /// <summary>True when a record with this id is stored and soft-deleted.</summary>
    public async Task<bool> IsDeletedAsync(Guid id) =>
        await db.GetAsync<T>(kind, id) is { IsDeleted: true };

    /// <summary>Runs when a record is saved for the first time, for kinds that note who added them.</summary>
    protected virtual Task BeforeFirstSaveAsync(T entity) => Task.CompletedTask;

    protected Task<bool> InsertAsync(T entity)
    {
        Check(entity);
        return db.InsertAsync(kind, entity);
    }

    private void Check(T entity)
    {
        var errors = Validate(entity);
        if (errors.Count > 0)
            throw new InvalidOperationException(string.Join(" ", errors));
    }

    public async Task SaveAsync(T entity)
    {
        await PrepareSaveAsync(entity);
        await db.PutAsync(kind, entity);
    }

    /// <summary>A first save under a known id must not replace a record created elsewhere in the meantime.</summary>
    protected async Task<bool> SaveIfNewAsync(T entity)
    {
        await PrepareSaveAsync(entity);
        if (!await db.InsertAsync(kind, entity))
            return false;
        RecordAction.Wrote();
        return true;
    }

    private async Task PrepareSaveAsync(T entity)
    {
        Check(entity);
        var now = time.GetUtcNow();
        if (entity.CreatedAt == default)
        {
            await BeforeFirstSaveAsync(entity);
            entity.CreatedAt = now;
        }

        // Later than the version already stored, also when the clock here is behind the one that wrote it, so
        // this edit doesn't lose to it
        entity.TouchUpdatedAt(now);
    }

    public async Task DeleteAsync(Guid id)
    {
        var entity = await db.GetAsync<T>(kind, id);
        if (entity is null || entity.IsDeleted)
            return;

        entity.TouchUpdatedAt(time.GetUtcNow());
        entity.DeletedAt = entity.UpdatedAt;
        await db.PutAsync(kind, entity);
    }
}
