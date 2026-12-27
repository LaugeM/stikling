using System.Text.Json;
using Stikling.Core.Edits;
using Stikling.Core.Models;

namespace Stikling.Core.Tests;

/// <summary>What the question says beside the two versions: why it is asked, and what is still open.</summary>
public class RecordEditQuestionTests
{
    private readonly Propagation opened = new() { Nickname = "Corms", InitialCount = 5, UpdatedAt = Day(1) };
    private Propagation stored = null!;
    private int writes;

    private static DateTimeOffset Day(int day) => new(2026, 1, day, 12, 0, 0, TimeSpan.Zero);

    private static T Copy<T>(T record) => JsonSerializer.Deserialize<T>(JsonSerializer.Serialize(record))!;

    private void Elsewhere(Action<Propagation> change)
    {
        stored = Copy(stored ?? opened);
        stored.UpdatedAt = stored.UpdatedAt.AddDays(1);
        change(stored);
    }

    private Task<EditOutcome> Save(RecordEdit<Propagation> edit, Propagation draft, Func<Propagation, IReadOnlyList<string>>? validate = null) =>
        edit.SaveAsync(draft, _ => Task.FromResult<Propagation?>(Copy(stored ?? opened)), (_, record) =>
        {
            writes++;
            stored = Copy(record);
            return Task.CompletedTask;
        }, validate);

    private static IReadOnlyList<string> CountIsRight(Propagation p) => p.InitialCount < p.PottedUpCount + p.FailedCount ? ["Too few"] : [];

    [Fact]
    public async Task A_newer_value_that_does_not_fit_comes_with_the_reason()
    {
        var draft = Copy(opened);
        var edit = new RecordEdit<Propagation>(draft);
        draft.InitialCount = 3;
        Elsewhere(p => p.PottedUpCount = 4);

        await Save(edit, draft, CountIsRight);

        Assert.Equal(["Too few"], edit.Reasons);
        Assert.False(Assert.Single(edit.Conflicts).WasTyped);
        Assert.Equal(0, writes);

        edit.Conflicts[0].Choice = EditChoice.Mine;
        Assert.True((await Save(edit, draft, CountIsRight)).Saved);
        Assert.Equal((3, 0), (stored.InitialCount, stored.PottedUpCount));
        Assert.Empty(edit.Reasons);
    }

    [Fact]
    public async Task Newer_values_that_only_solve_it_together_are_asked_about_together()
    {
        var draft = Copy(opened);
        var edit = new RecordEdit<Propagation>(draft);
        draft.InitialCount = 1;
        Elsewhere(p => (p.PottedUpCount, p.FailedCount, p.SitterNote) = (2, 2, "Water on Sundays"));

        await Save(edit, draft, CountIsRight);

        Assert.Equal([nameof(Propagation.FailedCount), nameof(Propagation.PottedUpCount)], edit.Conflicts.Select(c => c.Fields.Single()).Order());
    }

    [Fact]
    public async Task What_no_newer_value_can_solve_is_an_error_and_not_a_question()
    {
        var draft = Copy(opened);
        var edit = new RecordEdit<Propagation>(draft);
        Elsewhere(p => p.SitterNote = "Water on Sundays");

        var outcome = await Save(edit, draft, _ => ["Wrong whatever is kept"]);

        Assert.Equal(["Wrong whatever is kept"], outcome.Errors);
        Assert.False(edit.IsAsking);
        Assert.Equal(0, writes);
    }

    [Fact]
    public async Task A_question_left_open_says_so_the_second_time()
    {
        var draft = Copy(opened);
        var edit = new RecordEdit<Propagation>(draft);
        (draft.Nickname, draft.SitterNote) = ("Typed", "Typed");
        Elsewhere(p => (p.Nickname, p.SitterNote) = ("Elsewhere", "Elsewhere"));
        await Save(edit, draft);
        Assert.All(edit.Conflicts, c => Assert.True(c is { WasTyped: true, WasSkipped: false }));

        edit.Conflicts.Single(c => c.Fields[0] == nameof(Propagation.Nickname)).Choice = EditChoice.Mine;
        await Save(edit, draft);

        Assert.Equal([nameof(Propagation.SitterNote)], edit.Conflicts.Where(c => c.WasSkipped).Select(c => c.Fields[0]));
    }

    [Fact]
    public async Task What_the_form_changes_by_itself_is_not_something_typed()
    {
        opened.CollectionNumber = " 12 a";
        void Tidy(Propagation p) => p.CollectionNumber = p.CollectionNumber?.Replace(" ", "");
        var draft = Copy(opened);
        var edit = new RecordEdit<Propagation>(draft, Tidy);
        draft.Nickname = "Typed";
        Tidy(draft);
        Elsewhere(p => p.CollectionNumber = " 14 b");

        Assert.True((await Save(edit, draft)).Saved);

        Assert.Equal(("Typed", "14b"), (stored.Nickname, stored.CollectionNumber));
    }

    [Fact]
    public async Task A_refused_write_leaves_the_draft_as_it_was_typed()
    {
        var draft = Copy(opened);
        var edit = new RecordEdit<Propagation>(draft);
        draft.Nickname = "Typed";

        await Assert.ThrowsAsync<RecordChangedException>(() => edit.SaveAsync(draft, _ => Task.FromResult<Propagation?>(Copy(opened)), (_, record) =>
        {
            record.SitterNote = "Set while it was written";
            throw new RecordChangedException();
        }));

        Assert.Equal(("Typed", null), (draft.Nickname, draft.SitterNote));
    }
}
