using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Timeline;
using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Leaves;

/// <summary>A leaf in a log. AsCutting is set for a leaf logged on the cutting a plant was potted up from.</summary>
public sealed record LoggedLeaf(Leaf Leaf, bool AsCutting);

/// <summary>
/// The leaf log of plants and cuttings. Each leaf is a record of its own and writes a line on the
/// history, so removing a leaf takes its line off again. Nothing is copied from a cutting to the
/// plants it becomes: the leaves stay on the cutting and the plant reads them from there.
/// </summary>
public sealed class LeafService(ILeafRepository leaves, ITimelineRepository timeline, TimeProvider time)
{
    private DateOnly Today => time.Today();

    /// <summary>The leaves of one plant or cutting, newest first.</summary>
    public async Task<IReadOnlyList<Leaf>> ForAsync(Guid subjectId) =>
        Newest((await leaves.GetAllAsync()).Where(l => !l.IsDeleted && l.SubjectId == subjectId)).ToList();

    /// <summary>
    /// The plant's own leaves, and when it was potted up from a cutting, that cutting's leaves
    /// from before it was potted up (all of them when the day isn't known). Newest first.
    /// </summary>
    public async Task<IReadOnlyList<LoggedLeaf>> ForPlantAsync(Plant plant)
    {
        var all = (await leaves.GetAllAsync()).Where(l => !l.IsDeleted).ToList();
        var found = all.Where(l => l.SubjectId == plant.Id).Select(l => new LoggedLeaf(l, false)).ToList();
        if (plant.FromPropagationId is { } propagationId)
        {
            // The last day of the month or year when the date is only that loose
            var pottedUp = plant.AcquiredOn is { } on
                ? on.Day is not null ? on.Start : on.Month is not null ? on.Start.AddMonths(1).AddDays(-1) : on.Start.AddYears(1).AddDays(-1)
                : (DateOnly?)null;
            found.AddRange(all.Where(l => l.SubjectId == propagationId && (pottedUp is null || l.On <= pottedUp))
                .Select(l => new LoggedLeaf(l, true)));
        }
        return [.. found.OrderByDescending(l => l.Leaf.On).ThenByDescending(l => l.Leaf.CreatedAt)];
    }

    /// <summary>The cutting's own leaves, newest first.</summary>
    public async Task<IReadOnlyList<LoggedLeaf>> ForPropagationAsync(Guid propagationId) =>
        [.. (await ForAsync(propagationId)).Select(l => new LoggedLeaf(l, false))];

    /// <summary>Logs a leaf and writes it on the history, with any photos taken for it.</summary>
    public async Task<Leaf> AddAsync(
        SubjectType subjectType, Guid subjectId, Variegation rating, DateOnly day, string? note, IReadOnlyList<Guid> photoIds)
    {
        var leaf = new Leaf { SubjectType = subjectType, SubjectId = subjectId, Rating = rating, On = day, Note = Clean(note) };
        Check(leaf);

        var entry = new TimelineEntry
        {
            SubjectType = subjectType,
            SubjectId = subjectId,
            Kind = TimelineKind.Change,
            Event = TimelineEvent.NewLeaf,
            OccurredAt = time.MomentOn(day),
            PhotoIds = [.. photoIds]
        };
        HistoryText.Set(entry, LeafText.Lines(leaf));
        await timeline.AddAsync(entry);

        leaf.TimelineEntryId = entry.Id;
        await leaves.SaveAsync(leaf);
        return leaf;
    }

    /// <summary>
    /// Saves a corrected leaf and rewrites its line, unless it has to ask first because the leaf was changed or
    /// deleted elsewhere. The photos on the line are kept. A leaf that is brought back gets its line again.
    /// </summary>
    /// <param name="edit">The leaf as the form opened it.</param>
    public async Task<EditOutcome> EditAsync(Leaf leaf, RecordEdit<Leaf> edit)
    {
        leaf.Note = Clean(leaf.Note);
        Check(leaf);

        return await edit.SaveAsync(leaf, leaves.GetWithDeletedAsync, async (_, record) =>
        {
            var line = record.TimelineEntryId is { } id
                ? (await timeline.GetForAsync(record.SubjectId)).FirstOrDefault(e => e.Id == id)
                : null;
            var added = line is null && edit.IsBroughtBack
                ? new TimelineEntry { SubjectType = record.SubjectType, SubjectId = record.SubjectId }
                : null;
            if (added is not null)
                record.TimelineEntryId = added.Id;

            // The leaf before a new line, so saving again after one of them failed doesn't add a second line
            if (added is not null)
                await leaves.SaveAsync(record);
            if ((line ?? added) is { } entry)
            {
                (entry.Kind, entry.Event) = (TimelineKind.Change, TimelineEvent.NewLeaf);
                HistoryText.Set(entry, LeafText.Lines(record));
                entry.OccurredAt = time.MomentOn(record.On);
                if (added is null)
                    await timeline.UpdateAsync(entry);
                else
                    await PartlySavedException.AfterSaveAsync(() => timeline.AddAsync(entry));
            }
            if (added is null)
                await leaves.SaveAsync(record);
        }, l => l.Validate(Today));
    }

    /// <summary>
    /// Takes a leaf off, and the history line it wrote. Photos on the line are never deleted:
    /// a line that has some stays on the history as a plain photo entry.
    /// </summary>
    public async Task RemoveAsync(Leaf leaf)
    {
        await leaves.DeleteAsync(leaf.Id);
        if (leaf.TimelineEntryId is not { } id)
            return;
        var entry = (await timeline.GetForAsync(leaf.SubjectId)).FirstOrDefault(e => e.Id == id);
        if (entry is { PhotoIds.Count: > 0 })
        {
            entry.Kind = TimelineKind.Photo;
            entry.Event = null;
            entry.Text = null;
            entry.Lines = null;
            await timeline.UpdateAsync(entry);
        }
        else
        {
            await timeline.DeleteAsync(id);
        }
    }

    private static IEnumerable<Leaf> Newest(IEnumerable<Leaf> found) =>
        found.OrderByDescending(l => l.On).ThenByDescending(l => l.CreatedAt);

    private void Check(Leaf leaf)
    {
        if (leaf.Validate(Today).FirstOrDefault() is { } error)
            throw new ArgumentException(error);
    }
}
