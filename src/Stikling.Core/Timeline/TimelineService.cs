using Stikling.Core.Edits;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Tidy;
using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Timeline;

/// <summary>Adding and correcting the notes and photos on a plant's or propagation's history.</summary>
public sealed class TimelineService(
    ITimelineRepository timeline, IPhotoRepository photos, IMeasurementRepository measurements, TimeProvider time)
{
    /// <summary>
    /// Puts newly saved photos on the history, split by the day each was taken unless there is a
    /// note (see <see cref="PhotoEntries.For"/>). A <paramref name="day"/> picked by hand dates
    /// all of them, and they go on one entry.
    /// </summary>
    public async Task<IReadOnlyList<TimelineEntry>> AddPhotosAsync(
        SubjectType subjectType, Guid subjectId, IReadOnlyList<Photo> added, string? note = null, DateOnly? day = null,
        IReadOnlyList<Mention>? mentions = null, bool asNotes = false)
    {
        if (day is { } d)
        {
            var moment = time.MomentOn(d);
            foreach (var photo in added)
            {
                photo.TakenAt = moment;
                await photos.UpdateAsync(photo);
            }
        }

        var entries = PhotoEntries.For(subjectType, subjectId, added, time, note, asNotes);
        foreach (var entry in entries)
        {
            entry.Mentions = Mentions.Keep(entry.Text, mentions);
            await timeline.AddAsync(entry);
        }
        return entries;
    }

    /// <summary>
    /// Call after a photo moved from the reference photos to the history. A photo that an entry
    /// still lists is back where it was. One that was added as a reference photo has no entry, so it
    /// gets a Photo entry on the day it was taken, the same as the Photo button makes. Returns
    /// whether an entry was added.
    /// </summary>
    public async Task<bool> EnsureOnHistoryAsync(Photo photo)
    {
        if (photo.IsReference || photo.IsDeleted || photo.SubjectType is not (SubjectType.Plant or SubjectType.Propagation))
            return false;

        var listed = (await timeline.GetForAsync(photo.SubjectId)).Any(e => !e.IsDeleted && e.PhotoIds.Contains(photo.Id));
        if (listed)
            return false;

        foreach (var entry in PhotoEntries.For(photo.SubjectType, photo.SubjectId, [photo], time))
            await timeline.AddAsync(entry);
        return true;
    }

    /// <summary>
    /// Keeps a photo off the public collection page, or lets it show again. The photo and its place
    /// on the history stay as they are.
    /// </summary>
    public async Task SetPhotoHiddenFromPublicPageAsync(Photo photo, bool hidden)
    {
        if (photo.HiddenFromPublicPage == hidden)
            return;
        photo.HiddenFromPublicPage = hidden;
        await photos.UpdateAsync(photo);
    }

    /// <summary>
    /// Writes that a plant or propagation was looked over, with nothing else to log. It's a
    /// change entry with an event rather than a new kind, so older versions still load it.
    /// </summary>
    public async Task<TimelineEntry> LookedOverAsync(SubjectType type, Guid subjectId)
    {
        var entry = new TimelineEntry
        {
            SubjectType = type,
            SubjectId = subjectId,
            Kind = TimelineKind.Change,
            Event = TimelineEvent.LookedOver,
            OccurredAt = time.GetLocalNow()
        };
        HistoryText.Set(entry, [HistoryText.Line("LookedOver")]);
        await timeline.AddAsync(entry);
        return entry;
    }

    /// <summary>
    /// Call after a look over has started a wait on Today, with when that wait was saved. A fast clock can have put it
    /// hours ahead, and the entry gets the same time then, so a later visit can tell that they belong together.
    /// Nothing is written when the wait isn't ahead of the clock.
    /// </summary>
    public async Task StartedWaitAsync(TimelineEntry entry, DateTimeOffset waitSavedAt)
    {
        if (waitSavedAt <= time.GetUtcNow())
            return;
        // The save adds a tick
        entry.UpdatedAt = waitSavedAt.AddTicks(-1);
        await timeline.UpdateAsync(entry);
    }

    /// <summary>Takes an entry off the history again (soft delete), e.g. a look over tapped by mistake. Its measurements go with it.</summary>
    public async Task RemoveAsync(Guid entryId)
    {
        await timeline.DeleteAsync(entryId);
        await RemoveMeasurementsAsync(entryId);
    }

    /// <summary>Takes the measurements written with an entry off (soft delete), for when the entry has been deleted another way.</summary>
    public async Task RemoveMeasurementsAsync(Guid entryId)
    {
        foreach (var m in (await measurements.GetAllAsync()).Where(m => m.EntryId == entryId))
            await measurements.DeleteAsync(m.Id);
    }

    /// <summary>
    /// Only what the user wrote can be corrected, and an entry of measurements, whose day and values
    /// can be. Other automatic entries copy something stored elsewhere (a stage date, a care log), so
    /// they are fixed there instead.
    /// </summary>
    public static bool CanCorrect(TimelineEntry entry) =>
        !entry.IsDeleted && (entry.Kind is TimelineKind.Note or TimelineKind.Photo || MeasuredEntries.IsMeasured(entry));

    /// <summary>
    /// Changes an entry's text and day, keeping the version it replaces. Photos and measurements on the
    /// entry move to the new day with it. Returns false when nothing changed. An entry of measurements has
    /// no text of its own, so only its day changes. <paramref name="keepsMeasurements"/> says the entry has
    /// measurements after this, so a note without text or photos becomes an entry of measurements (the
    /// caller then writes them with <see cref="MeasurementService.SetForEntryAsync"/>). <paramref name="mentions"/>
    /// are the ones picked while editing, and the entry keeps those, and its earlier ones, whose "@Name" is still in the text.
    /// With <paramref name="asNotes"/>, a note stays a note without its text, since a helper may only send notes,
    /// and the measurements keep their day, since only an editor can change those.
    /// </summary>
    public async Task<bool> CorrectAsync(
        TimelineEntry entry, string? text, DateOnly day, bool keepsMeasurements = false, IReadOnlyList<Mention>? mentions = null,
        bool asNotes = false)
    {
        if (!CanCorrect(entry))
            throw new InvalidOperationException(Strings.Propagations.ErrOnlyNotesCorrected);

        if (day > time.Today())
            throw new ArgumentException(Strings.Propagations.ErrEntryFuture, nameof(day));

        var entryPhotos = await PhotosOfAsync(entry);

        var measured = MeasuredEntries.IsMeasured(entry);
        var cleanText = measured ? entry.Text : Clean(text);
        var becomesMeasured = !measured && !asNotes && cleanText is null && entryPhotos.Count == 0 && keepsMeasurements;
        if (cleanText is null && entryPhotos.Count == 0 && !measured && !becomesMeasured)
            throw new ArgumentException(Strings.Propagations.ErrNoteNeedsText, nameof(text));

        // The same day keeps the time it was recorded at
        var sameDay = time.LocalDay(entry.OccurredAt) == day;
        var occurredAt = sameDay ? entry.OccurredAt : time.MomentOn(day);
        // Only the names still in the text stay mentions, whether the note was edited by hand or by picking
        var keptMentions = measured ? null : Mentions.Keep(cleanText, mentions ?? entry.Mentions);
        if (cleanText == entry.Text && occurredAt == entry.OccurredAt && Mentions.Same(keptMentions, entry.Mentions))
            return false;

        // The measurements are not kept as versions, and neither is the line written for them
        if (!measured)
        {
            entry.Edits.Add(new TimelineEdit
            {
                Text = entry.Text,
                OccurredAt = entry.OccurredAt,
                ReplacedAt = time.GetUtcNow()
            });
        }
        entry.Text = cleanText;
        entry.Mentions = keptMentions;
        entry.OccurredAt = occurredAt;
        if (becomesMeasured)
        {
            entry.Kind = TimelineKind.Change;
            entry.Event = TimelineEvent.Measured;

            // Nothing is left to bring back
            entry.ComesBackOn = null;
            entry.CameBackDoneOn = null;
        }
        else if (!measured)
        {
            entry.Kind = cleanText is null && !asNotes ? TimelineKind.Photo : TimelineKind.Note;
        }
        await timeline.UpdateAsync(entry);

        if (!sameDay && !asNotes)
        {
            foreach (var m in (await measurements.GetAllAsync()).Where(m => m.EntryId == entry.Id))
            {
                await measurements.ChangeAsync(m, newest =>
                {
                    newest.MeasuredAt = occurredAt;
                    return true;
                });
            }
        }

        if (!sameDay)
        {
            foreach (var photo in entryPhotos)
            {
                await photos.ChangeAsync(photo, newest =>
                {
                    newest.TakenAt = occurredAt;
                    return true;
                });
            }
        }

        return true;
    }

    /// <summary>The photos of an entry that are still here.</summary>
    internal async Task<IReadOnlyList<Photo>> PhotosOfAsync(TimelineEntry entry)
    {
        var found = new List<Photo>();
        foreach (var id in entry.PhotoIds)
        {
            if (await photos.GetAsync(id) is { } photo)
                found.Add(photo);
        }
        return found;
    }

    /// <summary>
    /// Sets the day a note comes back on Today, or null to take it off. It isn't a correction, so the
    /// entry's edits stay as they are. A new day makes the note come back even if it was ticked Done before.
    /// </summary>
    public async Task SetComesBackAsync(TimelineEntry entry, DateOnly? day)
    {
        if (entry.IsDeleted)
            throw new InvalidOperationException(Strings.Propagations.ErrEntryDeleted);
        if (entry.Kind != TimelineKind.Note)
            day = null;
        if (entry.ComesBackOn == day)
            return;
        if (day is { } d && d <= time.Today())
            throw new ArgumentException(Strings.Propagations.ErrPickDayAfterToday, nameof(day));

        entry.ComesBackOn = day;
        entry.CameBackDoneOn = null;
        await timeline.UpdateAsync(entry);
    }

    /// <summary>Ticks a note that came back as Done on Today.</summary>
    public async Task MarkCameBackDoneAsync(TimelineEntry entry)
    {
        entry.CameBackDoneOn = time.Today();
        await timeline.UpdateAsync(entry);
    }

    /// <summary>Sends a note that came back on for another year.</summary>
    public async Task BringBackAgainAsync(TimelineEntry entry)
    {
        if (entry.ComesBackOn is not { } day)
            return;
        entry.ComesBackOn = NotesComingBack.NextYear(day, time.Today());
        entry.CameBackDoneOn = null;
        await timeline.UpdateAsync(entry);
    }

    /// <summary>
    /// Call after deleting a photo. An entry that only held photos goes too once none of them
    /// are left, so the history doesn't keep an empty "Photo" line. An entry with text stays. So does
    /// one with measurements, which is then an entry of measurements. With <paramref name="asNotes"/> it is
    /// a note, since a helper may only send notes.
    /// </summary>
    public async Task RemoveEmptiedEntriesAsync(Guid subjectId, Guid photoId, bool asNotes = false)
    {
        var deleted = new List<Guid>();
        foreach (var entry in await timeline.GetForAsync(subjectId))
        {
            if (!entry.PhotoIds.Contains(photoId) || !string.IsNullOrWhiteSpace(entry.Text))
                continue;

            var anyLeft = false;
            foreach (var id in entry.PhotoIds)
                anyLeft |= await photos.GetAsync(id) is not null;

            if (anyLeft)
                continue;

            var held = (await measurements.GetAllAsync()).Where(m => m.EntryId == entry.Id && m.HasKind).ToList();
            if (held.Count == 0)
            {
                await timeline.DeleteAsync(entry.Id);
                deleted.Add(entry.Id);
                continue;
            }

            entry.PhotoIds = [];
            if (asNotes)
                entry.Kind = TimelineKind.Note;
            else
                MeasuredEntries.Apply(entry, held);
            await timeline.UpdateAsync(entry);
        }
        await SetSameDeletionAsync(deleted, [photoId]);
    }

    /// <summary>
    /// Call after deleting entries together with their photos. A deletion is dated after the version it was made
    /// from, so one of them can be hours ahead of the others when a fast clock wrote that version. They all get the
    /// latest of their times then, since putting a photo back finds its entry by when they were deleted
    /// (<see cref="RecentlyRemovedService"/>). Nothing is written when they were deleted within
    /// <see cref="RemovedRules.SameStep"/> of each other, and a photo that was deleted earlier is left alone.
    /// </summary>
    public async Task SetSameDeletionAsync(IReadOnlyCollection<Guid> entryIds, IReadOnlyCollection<Guid> photoIds)
    {
        if (entryIds.Count == 0 || photoIds.Count == 0)
            return;

        var since = time.GetUtcNow() - RemovedRules.SameStep;
        var together = new List<Entity>();
        foreach (var id in entryIds)
        {
            if (await timeline.GetWithDeletedAsync(id) is { DeletedAt: { } at } entry && at >= since)
                together.Add(entry);
        }
        foreach (var id in photoIds)
        {
            if (await photos.GetWithDeletedAsync(id) is { DeletedAt: { } at } photo && at >= since)
                together.Add(photo);
        }
        if (together.Count == 0)
            return;

        var latest = together.Max(r => r.DeletedAt!.Value);
        foreach (var record in together.Where(r => latest - r.DeletedAt!.Value > RemovedRules.SameStep))
        {
            record.DeletedAt = latest;
            // The save adds a tick, so both dates end up the same as in any other deletion
            record.UpdatedAt = latest.AddTicks(-1);
            if (record is Photo photo)
                await photos.UpdateAsync(photo);
            else
                await timeline.UpdateAsync((TimelineEntry)record);
        }
    }
}
