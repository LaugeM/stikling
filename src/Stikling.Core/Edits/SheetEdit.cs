using Stikling.Core.Models;

namespace Stikling.Core.Edits;

/// <summary>
/// The rule for something typed about a record in a sheet on its own page, like a verdict with a reason. It goes by
/// <see cref="RecordEdit{T}"/>, and the page's record gets what was stored.
/// </summary>
public sealed class SheetEdit<T> where T : Entity
{
    private readonly T shown;

    /// <summary>Start when the sheet opens, from the record the page shows.</summary>
    public SheetEdit(T shown)
    {
        this.shown = shown;
        Opened = RecordMerge.FromJson<T>(RecordMerge.ToJson(shown));
        Edit = new RecordEdit<T>(Opened);
    }

    public RecordEdit<T> Edit { get; }

    /// <summary>The id of the record.</summary>
    public Guid Id => Opened.Id;

    /// <summary>The record the page showed when the sheet opened. It gets what was stored.</summary>
    public T Shown => shown;

    /// <summary>The record as it was when the sheet opened.</summary>
    internal T Opened { get; }

    /// <summary>Saves what was typed, or stops to ask when the same was changed somewhere else, or the record was deleted.</summary>
    /// <param name="typed">Puts what the sheet has into a record.</param>
    /// <param name="write">
    /// Writes the record. The first argument is the version it replaces, which on a try after a
    /// <see cref="PartlySavedException"/> is the one that was saved, so nothing is put on the history twice.
    /// </param>
    /// <param name="validate">
    /// What is wrong with a record. What was wrong already when the sheet opened can't be corrected in it, so that
    /// doesn't stop it.
    /// </param>
    public async Task<EditOutcome> SaveAsync(
        Action<T> typed, Func<Guid, Task<T?>> read, Func<T, T, Task> write, Func<T, IReadOnlyList<string>>? validate = null)
    {
        var draft = RecordMerge.FromJson<T>(RecordMerge.ToJson(Opened));
        typed(draft);
        var already = validate?.Invoke(Opened) ?? [];
        try
        {
            var outcome = await Edit.SaveAsync(draft, read, (stored, record) => write(stored ?? Edit.Written ?? Opened, record),
                validate is null ? null : record => [.. validate(record).Except(already)]);
            if (outcome.Saved)
                RecordMerge.CopyTo(shown, Edit.Written!);
            return outcome;
        }
        catch (PartlySavedException)
        {
            RecordMerge.CopyTo(shown, Edit.Written!);
            throw;
        }
    }
}
