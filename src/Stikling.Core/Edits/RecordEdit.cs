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

    /// <summary>
    /// The value in the form was put there while it was open. False for one that is as it was when the form was
    /// opened, which is only asked about when the newer value doesn't fit with what was typed elsewhere in it.
    /// </summary>
    public bool WasTyped { get; internal init; }

    /// <summary>What the person picked. Null until they have, since nothing is picked for them.</summary>
    public EditChoice? Choice { get; set; }

    /// <summary>The person has saved again without picking, so the question has to say that it is still open.</summary>
    public bool WasSkipped { get; internal set; }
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

    /// <summary>
    /// Why the fields are asked about, when it is more than two versions of the same thing: what would be wrong with
    /// the record if the form and the newer version were put together.
    /// </summary>
    public IReadOnlyList<string> Reasons { get; protected set; } = [];

    /// <summary>
    /// The names of what the form makes when it saves, by id, like a room that was typed. A question can be about one
    /// before it is stored.
    /// </summary>
    public Dictionary<Guid, string> NewNames { get; } = [];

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

    /// <summary>The next save stores the record though it is deleted.</summary>
    public bool IsBroughtBack => BroughtBack;

    protected bool BroughtBack { get; set; }
}

/// <summary>
/// The rule for saving a form whose record may have changed since it was opened. It remembers the record as it
/// was opened, reads the stored one again when saving, and puts the two together:
/// a field changed in only one of the places keeps that change, a field changed in both to different values is
/// asked about, and a deleted record stays deleted unless the person brings it back. A newer value that doesn't fit
/// with what is in the form is asked about too, with the reason. Nothing is written until
/// everything asked is answered. When nothing has changed elsewhere, the draft is saved as it is.
/// </summary>
public sealed class RecordEdit<T> : RecordEdit where T : Entity
{
    // Each time means another device wrote in the moment between the read and the write
    private const int MaxTries = 5;

    private static readonly HashSet<string> Nothing = [];

    private readonly Dictionary<string, (EditChoice Choice, JsonNode? Mine, JsonNode? Newer)> answers = [];
    private readonly Action<T>? tidy;
    private JsonObject opened;
    private DateTimeOffset? version;
    private T? mine;
    private T? newer;

    /// <summary>Start from the record as the form shows it, before anything is typed.</summary>
    /// <param name="tidy">
    /// What the form changes by itself before it saves, like clearing amounts nobody counts any more. Every version is
    /// compared with this done to it, so it never looks like something the person typed.
    /// </param>
    public RecordEdit(T opened, Action<T>? tidy = null)
    {
        this.tidy = tidy;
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

    /// <summary>
    /// Whether saving would go through, without writing anything. For a form with several records, so that nothing is
    /// written until everything asked about any of them is answered.
    /// </summary>
    public Task<EditOutcome> CheckAsync(T draft, Func<Guid, Task<T?>> read, Func<T, IReadOnlyList<string>>? validate = null) =>
        RunAsync(draft, read, null, validate);

    /// <summary>Whether the draft has something in it that wasn't there when the form was opened.</summary>
    public bool HasTyped(T draft) => !RecordMerge.Same(Tidied(opened), Tidied(RecordMerge.ToJson(draft)));

    /// <summary>
    /// The form shows something that is stored in another record, which has changed. So the record is compared even if
    /// it is itself as it was.
    /// </summary>
    public bool ComparesAlways { get; set; }

    /// <summary>Saves a draft of a valid record, or stops to ask.</summary>
    /// <param name="read">Reads the stored record by its id, also when it is deleted.</param>
    /// <param name="write">
    /// Writes the record it is given. The first argument is the stored version it replaces, for working out what
    /// changed, or null when nothing has changed since the form was opened. It can run more than once.
    /// </param>
    /// <param name="validate">What is wrong with a record. Every record is checked before it is written, also one put together with newer values.</param>
    public Task<EditOutcome> SaveAsync(
        T draft, Func<Guid, Task<T?>> read, Func<T?, T, Task> write, Func<T, IReadOnlyList<string>>? validate = null) =>
        RunAsync(draft, read, write, validate);

    private async Task<EditOutcome> RunAsync(
        T draft, Func<Guid, Task<T?>> read, Func<T?, T, Task>? write, Func<T, IReadOnlyList<string>>? validate)
    {
        RememberAnswers();
        // A write can change the draft and then be turned down, and none of that was typed
        var typed = RecordMerge.ToJson(draft);
        for (var attempt = 1; ; attempt++)
        {
            var stored = await read(draft.Id);
            if (stored is null or { IsDeleted: true } && !BroughtBack)
            {
                IsGone = true;
                Conflicts = [];
                Reasons = [];
                TimesAsked++;
                return EditOutcome.Asked;
            }
            IsGone = false;

            var (before, record) = (default(T), draft);
            IReadOnlyList<string> errors;
            if (stored is not null && HasChanged(stored, draft) && !RecordMerge.IsStripped(stored))
            {
                var storedJson = RecordMerge.ToJson(stored);
                var (was, mineNow, newerNow) = (Tidied(opened), Tidied(typed), Tidied(storedJson));
                if (stored.Id != draft.Id)
                    was = RecordMerge.OpenedAs(typeof(T), was, mineNow, newerNow);
                MergeResult Merge(IReadOnlySet<string> alsoAsk, IReadOnlySet<string> keepMine) =>
                    RecordMerge.Merge(typeof(T), was, mineNow, newerNow, storedJson, alsoAsk,
                        (unit, mine, newer) => keepMine.Contains(unit.Name) ? EditChoice.Mine : Answer(unit, mine, newer));
                IReadOnlyList<string> ErrorsIn(MergeResult merge) => validate?.Invoke(Finished(merge)) ?? [];

                var merge = Merge(Nothing, Nothing);
                errors = IsAnswered(merge) ? ErrorsIn(merge) : [];
                if (errors.Count > 0)
                {
                    var solves = WhatSolves(merge.OnlyNewer, kept => ErrorsIn(Merge(Nothing, kept)).Count == 0);
                    if (solves.Count > 0)
                        merge = Merge(solves, Nothing);
                }
                if (!IsAnswered(merge))
                {
                    Show(merge.Conflicts, mineNow, stored, errors);
                    TimesAsked++;
                    return EditOutcome.Asked;
                }
                // Answered, and still wrong. The answers stay up, so another can be picked
                if (errors.Count > 0)
                {
                    Show(merge.Conflicts, mineNow, stored, []);
                    return new EditOutcome(false, errors);
                }

                (before, record) = (RecordMerge.FromJson<T>(storedJson), Finished(merge));
                before.DeletedAt = null;
            }
            else
            {
                errors = validate?.Invoke(draft) ?? [];
                if (errors.Count > 0)
                    return new EditOutcome(false, errors);
            }

            if (write is null)
                return EditOutcome.Done;

            record.DeletedAt = null;
            if (stored is not null)
                record.UpdatedAt = stored.UpdatedAt;
            record.WritesOver = stored?.UpdatedAt;
            try
            {
                await write(before, record);
            }
            catch (PartlySavedException)
            {
                // What comes back with the record, like its line in the history, is still to be written
                var broughtBack = BroughtBack;
                Accept(draft, record);
                BroughtBack = broughtBack;
                throw;
            }
            catch (Exception ex)
            {
                if (ReferenceEquals(record, draft))
                    RecordMerge.PutBack(draft, typed);
                if (ex is RecordChangedException && attempt < MaxTries)
                    continue;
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

    // A repository in memory can hand back the draft itself, which then has nothing newer in it. Another id is the
    // record this one was merged into
    private bool HasChanged(T stored, T draft) =>
        (stored.UpdatedAt != version || stored.Id != draft.Id || ComparesAlways) && !ReferenceEquals(stored, draft);

    private JsonObject Tidied(JsonObject record)
    {
        if (tidy is null)
            return record;
        var tidied = RecordMerge.FromJson<T>(record);
        tidy(tidied);
        return RecordMerge.ToJson(tidied);
    }

    // The form tidies its own fields, so what comes of two versions is tidied the same way
    private T Finished(MergeResult merge)
    {
        var record = RecordMerge.FromJson<T>(merge.Record);
        tidy?.Invoke(record);
        return record;
    }

    private static bool IsAnswered(MergeResult merge) => merge.Conflicts.All(c => c.Choice is not null);

    /// <summary>
    /// Which newer values to ask about when they don't fit with what is in the form: the ones that each make the
    /// record right again when the form's value is kept instead, or else the fewest that do it together. Empty when
    /// none do, and then the person has to correct something in the form.
    /// </summary>
    private static HashSet<string> WhatSolves(IReadOnlyList<string> onlyNewer, Func<IReadOnlySet<string>, bool> isRight)
    {
        var alone = onlyNewer.Where(unit => isRight(new HashSet<string> { unit })).ToHashSet();
        var together = onlyNewer.ToHashSet();
        if (alone.Count > 0 || !isRight(together))
            return alone;
        foreach (var unit in onlyNewer)
        {
            together.Remove(unit);
            if (!isRight(together))
                together.Add(unit);
        }
        return together;
    }

    private void Show(IReadOnlyList<EditConflict> conflicts, JsonObject typed, T stored, IReadOnlyList<string> reasons)
    {
        var skipped = Conflicts.Where(c => c.Choice is null).Select(c => c.Unit.Name).ToHashSet();
        foreach (var conflict in conflicts)
            conflict.WasSkipped = conflict.Choice is null && skipped.Contains(conflict.Unit.Name);
        Conflicts = conflicts;
        Reasons = reasons;
        mine = RecordMerge.FromJson<T>(typed);
        newer = stored;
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

    /// <summary>The form created its first record. Later edits compare with that write, not the unsaved defaults.</summary>
    internal void AcceptCreated(T saved)
    {
        IsGone = false;
        Accept(saved, saved);
    }

    // From here on the form counts from what it holds now, so saving again neither asks the same nor takes
    // back what the other device wrote
    private void Accept(T draft, T record)
    {
        opened = RecordMerge.ToJson(draft);
        version = ReferenceEquals(draft, record) ? record.UpdatedAt : null;
        Written = record;
        answers.Clear();
        Conflicts = [];
        Reasons = [];
        BroughtBack = false;
    }
}
