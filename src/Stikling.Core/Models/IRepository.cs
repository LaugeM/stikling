namespace Stikling.Core.Models;

/// <summary>
/// The four methods every kind of stored record has. Each store's own interface adds what is
/// particular to it.
/// </summary>
public interface IRepository<T> where T : Entity
{
    /// <summary>All records that aren't deleted.</summary>
    Task<IReadOnlyList<T>> GetAllAsync();

    /// <summary>The record with this id, or null if it doesn't exist or was deleted.</summary>
    Task<T?> GetAsync(Guid id);

    /// <summary>
    /// The record with this id even when it was deleted, for a form that has to tell a deletion from a change.
    /// A store that doesn't keep deleted records answers with null for them.
    /// </summary>
    Task<T?> GetWithDeletedAsync(Guid id) => GetAsync(id);

    /// <summary>
    /// Adds or updates the record and sets its dates. Throws if it isn't valid, and with
    /// <see cref="Entity.WritesOver"/> set also when the stored record has changed.
    /// </summary>
    Task SaveAsync(T item);

    /// <summary>Soft-deletes the record. Nothing happens if it doesn't exist or is already deleted.</summary>
    Task DeleteAsync(Guid id);
}
