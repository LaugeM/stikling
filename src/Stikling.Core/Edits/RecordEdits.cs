using Stikling.Core.Models;

namespace Stikling.Core.Edits;

public static class RecordEdits
{
    /// <summary>
    /// Saves the draft of a form that makes and edits records of one kind. A new record has no
    /// <paramref name="edit"/> and is stored as it is.
    /// </summary>
    /// <param name="first">
    /// What has to be stored before the record, like a room that was typed. It gets the record about to be written,
    /// and runs again when the write is turned down.
    /// </param>
    public static async Task<EditOutcome> SaveAsync<T>(
        this IRepository<T> repository, T draft, RecordEdit<T>? edit, Func<T, IReadOnlyList<string>>? validate = null,
        Func<T, Task>? first = null) where T : Entity
    {
        if (edit is null)
        {
            await WriteAsync(draft);
            return EditOutcome.Done;
        }
        return await edit.SaveAsync(draft, repository.GetWithDeletedAsync, (_, record) => WriteAsync(record), validate);

        async Task WriteAsync(T record)
        {
            if (first is not null)
                await first(record);
            await repository.SaveAsync(record);
        }
    }
}
