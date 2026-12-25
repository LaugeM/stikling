using Stikling.Core.Edits;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Strings = Stikling.Core.Resources;

namespace Stikling.Core.Timeline;

/// <summary>
/// What can be corrected on an entry of the history, with its measurements, which are records of their own.
/// It is never stored. It is only what <see cref="RecordEdit{T}"/> compares.
/// </summary>
public sealed class EntryDraft : Entity
{
    public string? Text { get; set; }

    public List<Mention>? Mentions { get; set; }

    public DateOnly Day { get; set; }

    public DateOnly? ComesBackOn { get; set; }

    /// <summary>The values by the name of a built-in kind, or the id of one of the person's own.</summary>
    public Dictionary<string, decimal> Measurements { get; set; } = [];

    public void SetMeasurements(IEnumerable<MeasureValue> values) =>
        Measurements = values.GroupBy(v => v.Kind?.ToString() ?? v.OwnKindId.ToString()!).ToDictionary(g => g.Key, g => g.Last().Value);

    internal IReadOnlyList<MeasureValue> Values =>
        [.. Measurements.Select(m => Enum.TryParse<MeasureKind>(m.Key, out var kind) ? MeasureValue.Of(kind, m.Value) : MeasureValue.OfOwn(Guid.Parse(m.Key), m.Value))];
}

/// <summary>
/// The correction of one entry of the history while its editor is open. It holds the entry as it was opened, so
/// what was changed elsewhere meanwhile is kept or asked about, and earlier versions stay on the entry.
/// </summary>
public sealed class EntryEdit
{
    private readonly EntryEdits deps;
    private readonly EntryDraft opened;
    private readonly RecordEdit<EntryDraft> question;

    internal EntryEdit(EntryEdits deps, TimelineEntry entry, IEnumerable<Measurement> measurements)
    {
        this.deps = deps;
        Entry = Copy(entry);
        opened = DraftOf(Entry);
        opened.SetMeasurements(measurements.Where(m => m.HasKind).Select(m => new MeasureValue(m.Kind, m.OwnKindId, m.Value)));
        // With no date, so an entry is always put together with the stored one: a measurement can change on its own
        opened.UpdatedAt = default;
        question = new RecordEdit<EntryDraft>(opened);
    }

    /// <summary>The entry as it was opened.</summary>
    public TimelineEntry Entry { get; }

    /// <summary>What to ask when it was changed or deleted elsewhere while the editor was open.</summary>
    public RecordEdit Question => question;

    /// <summary>The draft with what the entry had when it was opened, to put what was typed in.</summary>
    public EntryDraft NewDraft()
    {
        var draft = DraftOf(Entry);
        draft.Measurements = new(opened.Measurements);
        return draft;
    }

    /// <summary>
    /// Saves the correction, or stops to ask. Throws like <see cref="TimelineService.CorrectAsync"/> and
    /// <see cref="MeasurementService.SetForEntryAsync"/> when something typed can't be saved.
    /// </summary>
    /// <param name="asNotes">For a helper, who can only send notes and no measurements.</param>
    public Task<EditOutcome> SaveAsync(EntryDraft draft, bool asNotes)
    {
        TimelineEntry? entry = null;
        var hasPhotos = false;
        return question.SaveAsync(draft, ReadAsync, (_, wanted) => WriteAsync(entry, wanted, asNotes),
            wanted => WhatIsWrong(wanted, draft, entry ?? Entry, hasPhotos, asNotes));

        async Task<EntryDraft?> ReadAsync(Guid id)
        {
            entry = await deps.Timeline.GetWithDeletedAsync(id);
            hasPhotos = (await deps.Service.PhotosOfAsync(entry ?? Entry)).Count > 0;
            if (entry is null)
                return null;

            var (deleted, version) = (entry.IsDeleted, entry.UpdatedAt);
            if (RecordMerge.IsStripped(entry))
            {
                // Only the deletion is left of it, so what comes back is the entry as it was opened
                entry = Copy(Entry);
                (entry.UpdatedAt, entry.DeletedAt) = (version, version);
            }
            var stored = DraftOf(entry);
            if (deleted)
                stored.Measurements = new(opened.Measurements); // they were deleted with it
            else
                stored.SetMeasurements((await deps.Measurements.ForEntriesAsync([id])).GetValueOrDefault(id, [])
                    .Select(m => new MeasureValue(m.Kind, m.OwnKindId, m.Value)));
            return stored;
        }
    }

    // What can't be stored as it was put together. Correcting an entry says the same, but only once it is too late to ask
    private IReadOnlyList<string> WhatIsWrong(EntryDraft wanted, EntryDraft draft, TimelineEntry entry, bool hasPhotos, bool asNotes)
    {
        if (!string.IsNullOrWhiteSpace(wanted.Text))
            return [];
        if (!hasPhotos && wanted.Measurements.Count == 0)
            return [MeasuredEntries.IsMeasured(Entry) ? Strings.Measures.EntryNeedsValue : Strings.Propagations.ErrNoteNeedsText];

        // Only a note comes back, and without text the entry becomes one of photos or measurements. That is fine for
        // the person who took the text out, but not for a day somebody picked while the text was taken out elsewhere
        var staysNote = hasPhotos
            && (asNotes || entry.Kind == TimelineKind.Note && string.IsNullOrWhiteSpace(entry.Text) && deps.Time.LocalDay(entry.OccurredAt) == wanted.Day);
        var asTyped = string.IsNullOrWhiteSpace(draft.Text) && wanted.ComesBackOn == draft.ComesBackOn;
        return staysNote || asTyped || wanted.ComesBackOn is null || wanted.ComesBackOn == opened.ComesBackOn
            ? []
            : [Strings.Propagations.ErrComingBackNeedsText];
    }

    // Each write says which version it writes over, so one that lands in between is read and put together again
    private async Task WriteAsync(TimelineEntry? stored, EntryDraft wanted, bool asNotes)
    {
        // An entry that is gone from the store has no version to write over, and is written as it was opened
        var entry = stored ?? Copy(Entry);
        if (MeasuredEntries.IsMeasured(entry) && !MeasuredEntries.IsMeasured(Entry) && !string.IsNullOrWhiteSpace(wanted.Text))
        {
            // Its text was cleared elsewhere, which left its measurements. With text it is a note again
            (entry.Kind, entry.Event, entry.Lines, entry.Text) = (Entry.Kind, Entry.Event, Entry.Lines, null);
        }

        var values = wanted.Values;
        await deps.Measurements.CheckAsync(entry, values);

        var bringBack = stored is null or { IsDeleted: true };
        entry.DeletedAt = null;
        entry.WritesOver = stored is null || stored.UpdatedAt == default ? null : stored.UpdatedAt;
        try
        {
            var corrected = await deps.Service.CorrectAsync(
                entry, wanted.Text, wanted.Day, keepsMeasurements: values.Count > 0, mentions: wanted.Mentions ?? [], asNotes: asNotes);
            if (bringBack && !corrected)
                await deps.Timeline.UpdateAsync(entry);
            if (!asNotes)
            {
                entry.WritesOver = entry.UpdatedAt;
                await deps.Measurements.SetForEntryAsync(entry, values);
            }
            if (entry.Kind == TimelineKind.Note || entry.ComesBackOn is not null)
            {
                entry.WritesOver = entry.UpdatedAt;
                await deps.Service.SetComesBackAsync(entry, wanted.ComesBackOn);
            }
        }
        finally
        {
            entry.WritesOver = null;
        }
    }

    private EntryDraft DraftOf(TimelineEntry entry) => new()
    {
        Id = entry.Id,
        UpdatedAt = entry.UpdatedAt,
        DeletedAt = entry.DeletedAt,
        // The line the app writes for measurements is not something the person typed
        Text = MeasuredEntries.IsMeasured(entry) ? null : entry.Text,
        Mentions = entry.Mentions is { } mentions ? [.. mentions] : null,
        Day = deps.Time.LocalDay(entry.OccurredAt),
        ComesBackOn = entry.ComesBackOn
    };

    private static TimelineEntry Copy(TimelineEntry entry) => RecordMerge.FromJson<TimelineEntry>(RecordMerge.ToJson(entry));
}

/// <summary>Opens entries of the history for correcting.</summary>
public sealed class EntryEdits(ITimelineRepository timeline, TimelineService service, MeasurementService measurements, TimeProvider time)
{
    internal ITimelineRepository Timeline => timeline;

    internal TimelineService Service => service;

    internal MeasurementService Measurements => measurements;

    internal TimeProvider Time => time;

    /// <summary>Starts correcting an entry, with the measurements it shows.</summary>
    public EntryEdit Open(TimelineEntry entry, IEnumerable<Measurement> measurements) => new(this, entry, measurements);
}
