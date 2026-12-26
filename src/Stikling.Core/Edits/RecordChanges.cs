using Stikling.Core.Models;

namespace Stikling.Core.Edits;

/// <summary>
/// The rule for a button that changes a stored record with nothing typed, like a tick or a status. The page can show
/// a record that was changed or deleted somewhere else since, so the change is made to the newest one and nothing
/// else in it is touched. What someone typed goes through <see cref="RecordEdit{T}"/>, which can ask.
/// </summary>
public static class RecordChanges
{
    // Each time means another device wrote in the moment between the read and the write
    private const int MaxTries = 5;

    /// <summary>Makes a change to the newest version of a record that goes straight to its repository.</summary>
    public static Task<bool> ChangeAsync<T>(this IRepository<T> repository, T shown, Func<T, bool> change) where T : Entity =>
        ChangeAsync(shown, repository.GetWithDeletedAsync, (_, record) => repository.SaveAsync(record), change);

    /// <summary>Gives <paramref name="shown"/> what is stored now. False when the record is gone.</summary>
    public static async Task<bool> RefreshAsync<T>(this IRepository<T> repository, T shown) where T : Entity
    {
        if (await repository.GetWithDeletedAsync(shown.Id) is not { IsDeleted: false } stored)
            return false;
        RecordMerge.CopyTo(shown, stored);
        return true;
    }

    /// <summary>
    /// Makes a change to the newest version of a record, and gives <paramref name="shown"/> what was stored, so the
    /// page shows it. False with nothing written when the record is gone, or when the change is no longer right.
    /// </summary>
    /// <param name="read">Reads the stored record by its id.</param>
    /// <param name="write">Writes the changed record. The first argument is the version it replaces. It can run more than once.</param>
    /// <param name="change">Makes the change, or returns false when there is nothing to change. It can run more than once.</param>
    public static async Task<bool> ChangeAsync<T>(
        T shown, Func<Guid, Task<T?>> read, Func<T, T, Task> write, Func<T, bool> change) where T : Entity
    {
        for (var attempt = 1; ; attempt++)
        {
            var stored = await read(shown.Id);
            if (stored is not { IsDeleted: false })
            {
                // The page can then see that what it shows is gone
                shown.DeletedAt ??= stored?.DeletedAt ?? shown.UpdatedAt;
                return false;
            }
            // The copy keeps a repository in memory from handing out a half made change
            var before = RecordMerge.ToJson(stored);
            var record = RecordMerge.FromJson<T>(before);
            if (!change(record))
            {
                RecordMerge.CopyTo(shown, stored);
                return false;
            }

            record.WritesOver = stored.UpdatedAt;
            try
            {
                await write(RecordMerge.FromJson<T>(before), record);
            }
            catch (PartlySavedException)
            {
                RecordMerge.CopyTo(shown, record);
                throw;
            }
            catch (RecordChangedException) when (attempt < MaxTries)
            {
                continue;
            }
            finally
            {
                record.WritesOver = null;
            }
            RecordMerge.CopyTo(shown, record);
            return true;
        }
    }
}
