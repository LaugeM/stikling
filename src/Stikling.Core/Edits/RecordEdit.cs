using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;

namespace Stikling.Core.Edits;

/// <summary>Whose value a field gets when it was changed both in the form and somewhere else.</summary>
public enum EditChoice
{
    /// <summary>What is in the form.</summary>
    Mine,

    /// <summary>What was stored while the form was open.</summary>
    Newer
}

/// <summary>
/// A field changed both in the form and somewhere else, to different values. Fields that belong together, like
/// the parts of a plant's name, are one conflict (see <see cref="RecordGroups"/>).
/// </summary>
public sealed class EditConflict
{
    internal EditConflict(EditUnit unit, JsonNode? mine, JsonNode? newer)
    {
        Unit = unit;
        MineJson = mine;
        NewerJson = newer;
    }

    internal EditUnit Unit { get; }

    internal JsonNode? MineJson { get; }

    internal JsonNode? NewerJson { get; }

    /// <summary>The names of the properties that differ, as in the model.</summary>
    public IReadOnlyList<string> Fields { get; internal init; } = [];

    /// <summary>The entry that differs in a field with an entry for each key, like the person's own fields. Null for the others.</summary>
    public string? Key => Unit.Key;

    /// <summary>What the person picked. Null until they have, since nothing is picked for them.</summary>
    public EditChoice? Choice { get; set; }
}

/// <summary>What saving came to. Not saved and no errors means the person is asked something first.</summary>
public sealed record EditOutcome(bool Saved, IReadOnlyList<string> Errors)
{
    internal static readonly EditOutcome Done = new(true, []);
    internal static readonly EditOutcome Asked = new(false, []);
}

/// <summary>What a form asks about, whatever kind of record it edits. See <see cref="RecordEdit{T}"/>.</summary>
public abstract class RecordEdit
{
    /// <summary>The fields to choose between before the form can be saved.</summary>
    public IReadOnlyList<EditConflict> Conflicts { get; protected set; } = [];

    /// <summary>The record was deleted while the form was open, and the person hasn't said to bring it back.</summary>
    public bool IsGone { get; protected set; }

    /// <summary>Goes up each time saving stops to ask, so the page can bring the question into view again.</summary>
    public int TimesAsked { get; protected set; }

    public bool IsAsking => IsGone || Conflicts.Count > 0;

    /// <summary>The record as the form has it, for showing what was typed.</summary>
    public abstract Entity? Mine { get; }

    /// <summary>The record as it is stored now, for showing what is newer.</summary>
    public abstract Entity? Newer { get; }

    /// <summary>The person wants the deleted record back with what they typed. The next save stores it.</summary>
    public void BringBack()
    {
        IsGone = false;
        BroughtBack = true;
    }

    protected bool BroughtBack { get; set; }
}

/// <summary>
/// The rule for saving a form whose record may have changed since it was opened. It remembers the record as it
/// was opened, reads the stored one again when saving, and puts the two together:
/// a field changed in only one of the places keeps that change, a field changed in both to different values is
/// asked about, and a deleted record stays deleted unless the person brings it back. Nothing is written until
/// everything asked is answered. When nothing has changed elsewhere, the draft is saved as it is.
/// </summary>
public sealed class RecordEdit<T> : RecordEdit where T : Entity
{
    // Each time means another device wrote in the moment between the read and the write
    private const int MaxTries = 5;

    private readonly Dictionary<string, (EditChoice Choice, JsonNode? Mine, JsonNode? Newer)> answers = [];
    private JsonObject opened;
    private DateTimeOffset? version;
    private T? mine;
    private T? newer;

    // The fields put together weren't valid, so every newer value is chosen by hand
    private bool chooseAll;

    /// <summary>Start from the record as the form shows it, before anything is typed.</summary>
    public RecordEdit(T opened)
    {
        this.opened = RecordMerge.ToJson(opened);
        version = opened.UpdatedAt;
    }

    public override Entity? Mine => mine;

    public override Entity? Newer => newer;

    /// <summary>The record as the last save wrote it. The draft itself, unless it was put together with a newer version.</summary>
    public T? Written { get; private set; }

    /// <summary>Saves a draft that goes straight to its repository.</summary>
    public Task<EditOutcome> SaveAsync(T draft, IRepository<T> repository, Func<T, IReadOnlyList<string>>? validate = null) =>
        SaveAsync(draft, repository.GetWithDeletedAsync, (_, record) => repository.SaveAsync(record), validate);

    /// <summary>Saves a draft of a valid record, or stops to ask.</summary>
    /// <param name="read">Reads the stored record by its id, also when it is deleted.</param>
    /// <param name="write">
    /// Writes the record it is given. The first argument is the stored version it replaces, for working out what
    /// changed, or null when nothing has changed since the form was opened. It can run more than once.
    /// </param>
    /// <param name="validate">What is wrong with a record, checked again once newer values are in it.</param>
    public async Task<EditOutcome> SaveAsync(
        T draft, Func<Guid, Task<T?>> read, Func<T?, T, Task> write, Func<T, IReadOnlyList<string>>? validate = null)
    {
        RememberAnswers();
        for (var attempt = 1; ; attempt++)
        {
            var stored = await read(draft.Id);
            if (stored is null or { IsDeleted: true } && !BroughtBack)
            {
                IsGone = true;
                Conflicts = [];
                TimesAsked++;
                return EditOutcome.Asked;
            }
            IsGone = false;

            var (before, record) = (default(T), draft);
            if (stored is not null && HasChanged(stored, draft) && !RecordMerge.IsStripped(stored))
            {
                var merge = RecordMerge.Merge(typeof(T), opened, RecordMerge.ToJson(draft), RecordMerge.ToJson(stored), chooseAll, Answer);
                if (merge.Conflicts.Any(c => c.Choice is null))
                    return Ask(merge.Conflicts, draft, stored);

                var merged = RecordMerge.FromJson<T>(merge.Record);
                if (validate?.Invoke(merged) is { Count: > 0 } errors)
                {
                    if (chooseAll)
                        return new EditOutcome(false, errors);
                    chooseAll = true;
                    merge = RecordMerge.Merge(typeof(T), opened, RecordMerge.ToJson(draft), RecordMerge.ToJson(stored), chooseAll, Answer);
                    return Ask(merge.Conflicts, draft, stored);
                }
                (before, record) = (RecordMerge.FromJson<T>(RecordMerge.ToJson(stored)), merged);
                before.DeletedAt = null;
            }

            record.DeletedAt = null;
            if (stored is not null)
                record.UpdatedAt = stored.UpdatedAt;
            record.WritesOver = stored?.UpdatedAt;
            try
            {
                await write(before, record);
            }
            catch (RecordChangedException) when (attempt < MaxTries)
            {
                continue;
            }
            catch (PartlySavedException)
            {
                Accept(draft, record);
                throw;
            }
            finally
            {
                record.WritesOver = null;
            }

            Accept(draft, record);
            return EditOutcome.Done;
        }
    }

    // A repository in memory can hand back the draft itself, which then has nothing newer in it
    private bool HasChanged(T stored, T draft) => stored.UpdatedAt != version && !ReferenceEquals(stored, draft);

    private EditOutcome Ask(IReadOnlyList<EditConflict> conflicts, T draft, T stored)
    {
        Conflicts = conflicts;
        mine = RecordMerge.FromJson<T>(RecordMerge.ToJson(draft));
        newer = stored;
        TimesAsked++;
        return EditOutcome.Asked;
    }

    private void RememberAnswers()
    {
        foreach (var conflict in Conflicts)
        {
            if (conflict.Choice is { } choice)
                answers[conflict.Unit.Name] = (choice, conflict.MineJson, conflict.NewerJson);
            else
                answers.Remove(conflict.Unit.Name);
        }
    }

    // An answer counts for the values it was given for. A newer value the person hasn't seen, or something typed
    // after they picked the newer one, is asked about again
    private EditChoice? Answer(EditUnit unit, JsonNode? mineNow, JsonNode? newerNow) =>
        answers.TryGetValue(unit.Name, out var answer) && RecordMerge.Same(answer.Newer, newerNow)
        && (answer.Choice == EditChoice.Mine || RecordMerge.Same(answer.Mine, mineNow))
            ? answer.Choice
            : null;

    // From here on the form counts from what it holds now, so saving again neither asks the same nor takes
    // back what the other device wrote
    private void Accept(T draft, T record)
    {
        opened = RecordMerge.ToJson(draft);
        version = ReferenceEquals(draft, record) ? record.UpdatedAt : null;
        Written = record;
        answers.Clear();
        Conflicts = [];
        chooseAll = false;
        BroughtBack = false;
    }
}
