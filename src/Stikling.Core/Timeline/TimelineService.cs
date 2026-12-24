using Stikling.Core.Measurements;
using Stikling.Core.Models;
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

        // An entry that can't be read may list it already, and a second one mustn't be made
        var listed = (await EveryRecord.Of(() => timeline.GetForAsync(photo.SubjectId))).Any(e => !e.IsDeleted && e.PhotoIds.Contains(photo.Id));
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

    /// <summary>Takes an entry off the history again (soft delete), e.g. a look over tapped by mistake. Its measurements go with it.</summary>
    public async Task RemoveAsync(Guid entryId)
    {
        // Read first, so an entry isn't taken off while its measurements stay
        await EveryRecord.Of(measurements.GetAllAsync);
        await timeline.DeleteAsync(entryId);
        await RemoveMeasurementsAsync(entryId);
    }

    /// <summary>Throws now what <see cref="EnsureOnHistoryAsync"/> would, for a caller that saves the photo first.</summary>
    public async Task CheckHistoryReadableAsync(Guid subjectId) => await EveryRecord.Of(() => timeline.GetForAsync(subjectId));

    /// <summary>
    /// Throws when an entry couldn't be taken off with all that goes with it, for a caller that deletes it
    /// another way and needs to know before the first write.
    /// </summary>
    public async Task CheckRemovableAsync(TimelineEntry entry, bool measurementsToo)
    {
        foreach (var id in entry.PhotoIds)
            await photos.GetAsync(id);
        if (measurementsToo)
            await EveryRecord.Of(measurements.GetAllAsync);
    }

    /// <summary>Takes the measurements written with an entry off (soft delete), for when the entry has been deleted another way.</summary>
    public async Task RemoveMeasurementsAsync(Guid entryId)
    {
        foreach (var m in (await EveryRecord.Of(measurements.GetAllAsync)).Where(m => m.EntryId == entryId))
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

        var entryPhotos = new List<Photo>();
        foreach (var id in entry.PhotoIds)
        {
            if (await photos.GetAsync(id) is { } photo)
                entryPhotos.Add(photo);
        }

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

        // The measurements move with the day, all of them or the entry stays as it was
        var moved = !sameDay && !asNotes ? await EveryRecord.Of(measurements.GetAllAsync) : [];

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
            foreach (var m in moved.Where(m => m.EntryId == entry.Id))
            {
                m.MeasuredAt = occurredAt;
                await measurements.SaveAsync(m);
            }
        }

        if (!sameDay)
        {
            foreach (var photo in entryPhotos)
            {
                photo.TakenAt = occurredAt;
                await photos.UpdateAsync(photo);
            }
        }

        return true;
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
        foreach (var entry in await timeline.GetForAsync(subjectId))
        {
            if (!entry.PhotoIds.Contains(photoId) || !string.IsNullOrWhiteSpace(entry.Text))
                continue;

            var anyLeft = false;
            foreach (var id in entry.PhotoIds)
                anyLeft |= await photos.GetAsync(id) is not null;

            if (anyLeft)
                continue;

            // The entry stays as it is when one that can't be read may belong to it
            if (await EveryRecord.OrNothing(measurements.GetAllAsync) is not { } all)
                continue;
            var held = all.Where(m => m.EntryId == entry.Id && m.HasKind).ToList();
            if (held.Count == 0)
            {
                await timeline.DeleteAsync(entry.Id);
                continue;
            }

            entry.PhotoIds = [];
            if (asNotes)
                entry.Kind = TimelineKind.Note;
            else
                MeasuredEntries.Apply(entry, held);
            await timeline.UpdateAsync(entry);
        }
    }
}
