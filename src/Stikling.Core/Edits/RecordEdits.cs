using Stikling.Core.Models;

namespace Stikling.Core.Edits;

public static class RecordEdits
{
    /// <summary>
    /// Saves the draft of a form that makes and edits records of one kind. A new record has no
    /// <paramref name="edit"/> and is stored as it is.
    /// </summary>
    public static async Task<EditOutcome> SaveAsync<T>(
        this IRepository<T> repository, T draft, RecordEdit<T>? edit, Func<T, IReadOnlyList<string>>? validate = null) where T : Entity
    {
        if (edit is not null)
            return await edit.SaveAsync(draft, repository, validate);
        await repository.SaveAsync(draft);
        return EditOutcome.Done;
    }
}
