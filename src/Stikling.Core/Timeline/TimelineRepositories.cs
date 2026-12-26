using Stikling.Core.Edits;
using Stikling.Core.Models;

namespace Stikling.Core.Timeline;

public interface ITimelineRepository
{
    /// <summary>Every timeline entry that isn't deleted, so a caller needing several views reads the store once.</summary>
    Task<IReadOnlyList<TimelineEntry>> GetAllAsync() =>
        throw new NotSupportedException("Reading the whole timeline is not supported by this repository.");

    /// <summary>One entry, also when it is deleted, for saving over the version that is stored now.</summary>
    async Task<TimelineEntry?> GetWithDeletedAsync(Guid id) => (await GetAllAsync()).FirstOrDefault(e => e.Id == id);

    /// <summary>The subject's entries, newest first, excluding deleted ones.</summary>
    Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid subjectId);

    /// <summary>The newest entry per subject, for "last activity" in lists.</summary>
    Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync();

    /// <summary>
    /// The newest entries for these subjects from <paramref name="since"/> on, for the activity
    /// list on Today. Deleted plants and propagations are left out by passing only the ones that
    /// are still there.
    /// </summary>
    Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(
        int count, IReadOnlySet<Guid> subjectIds, DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null);

    /// <summary>The change lines on plants' histories, for any plant, leaving out looking over and measuring. Kept apart from the rest for telling when plants were dormant.</summary>
    Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync();

    /// <summary>
    /// For each subject, the newest moment before <paramref name="before"/> of an entry that
    /// counts as activity (see <see cref="TimelineActivity.Counts"/>), for the daily round.
    /// </summary>
    Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before);

    /// <summary>The notes that aren't deleted, have a day to come back on and haven't been ticked Done since.</summary>
    Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync();

    /// <summary>The entries that aren't deleted and happened at or after <paramref name="since"/>.</summary>
    Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since);

    Task AddAsync(TimelineEntry entry);

    /// <summary>Saves a corrected entry.</summary>
    Task UpdateAsync(TimelineEntry entry);

    /// <summary>Soft-deletes an entry, e.g. a note added by mistake.</summary>
    Task DeleteAsync(Guid id);
}

public interface IPhotoRepository
{
    /// <summary>The subject's photos, newest first, excluding deleted ones.</summary>
    Task<IReadOnlyList<Photo>> GetForAsync(Guid subjectId);

    Task<Photo?> GetAsync(Guid id);

    /// <summary>One photo, also when it is deleted.</summary>
    Task<Photo?> GetWithDeletedAsync(Guid id) => GetAsync(id);

    /// <summary>Every photo of one kind of subject, excluding deleted ones, e.g. all pot photos for the pot library.</summary>
    Task<IReadOnlyList<Photo>> GetOfKindAsync(SubjectType subjectType);

    /// <summary>Every photo, excluding deleted ones.</summary>
    Task<IReadOnlyList<Photo>> GetAllAsync();

    /// <summary>The newest photo of each subject, by when it was taken, for the photo reminder. Reference photos don't count.</summary>
    Task<IReadOnlyDictionary<Guid, Photo>> GetNewestPerSubjectAsync();

    /// <summary>The ids of deleted photos, so a cover that was deleted can be told from one that hasn't synced yet.</summary>
    Task<IReadOnlySet<Guid>> GetDeletedIdsAsync();

    /// <summary>Saves photo metadata. The image data is stored separately by the photo service.</summary>
    Task AddAsync(Photo photo);

    /// <summary>Saves many photo records in one write.</summary>
    async Task AddManyAsync(IReadOnlyList<Photo> photos)
    {
        foreach (var photo in photos)
            await AddAsync(photo);
    }

    /// <summary>Saves changed metadata, e.g. a new date when its timeline entry was corrected.</summary>
    Task UpdateAsync(Photo photo);

    Task DeleteAsync(Guid id);
}

public static class PhotoChanges
{
    /// <summary>
    /// Changes the details of the newest version of a photo, and gives <paramref name="shown"/> what was stored. False
    /// with nothing written when the photo is gone or there is nothing to change (see <see cref="RecordChanges"/>).
    /// </summary>
    public static Task<bool> ChangeAsync(this IPhotoRepository photos, Photo shown, Func<Photo, bool> change) =>
        RecordChanges.ChangeAsync(shown, photos.GetAsync, (_, photo) => photos.UpdateAsync(photo), change);
}
