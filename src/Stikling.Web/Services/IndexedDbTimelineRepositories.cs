using Stikling.Core.Models;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;
using Stikling.Core.Today;

namespace Stikling.Web.Services;

public sealed class IndexedDbTimelineRepository(IndexedDb db, TimeProvider time, CollectionsService people) : ITimelineRepository
{
    public async Task<IReadOnlyList<TimelineEntry>> GetAllAsync() =>
        (await db.GetAllAsync(RecordKinds.Timeline)).Where(e => !e.IsDeleted).ToList();

    public async Task<TimelineEntry?> GetWithDeletedAsync(Guid id) => await db.GetAsync(RecordKinds.Timeline, id);

    public async Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid subjectId) =>
        TimelineViews.ForSubject(await db.GetAllAsync(RecordKinds.Timeline), subjectId);

    public async Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() =>
        TimelineViews.LatestPerSubject(await db.GetAllAsync(RecordKinds.Timeline));

    public async Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(
        int count, IReadOnlySet<Guid> subjectIds, DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null) =>
        TodayBoard.RecentActivity(await db.GetAllAsync(RecordKinds.Timeline), subjectIds, since, count, referencePhotoIds);

    public async Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() =>
        TimelineViews.PlantChanges(await db.GetAllAsync(RecordKinds.Timeline));

    public async Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() =>
        (await db.GetAllAsync(RecordKinds.Timeline)).Where(NotesComingBack.IsWaiting).ToList();

    public async Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) =>
        TimelineActivity.LastBefore(await db.GetAllAsync(RecordKinds.Timeline), before);

    public async Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) =>
        (await db.GetAllAsync(RecordKinds.Timeline))
            .Where(e => !e.IsDeleted && e.OccurredAt >= since)
            .ToList();

    public async Task AddAsync(TimelineEntry entry)
    {
        entry.CreatedAt = time.GetUtcNow();
        entry.TouchUpdatedAt(entry.CreatedAt);
        entry.CreatedBy ??= await people.GetPersonIdAsync();
        if (entry.OccurredAt == default)
            entry.OccurredAt = entry.CreatedAt;
        await db.PutAsync(RecordKinds.Timeline, entry);
    }

    public async Task UpdateAsync(TimelineEntry entry)
    {
        entry.TouchUpdatedAt(time.GetUtcNow());
        await db.PutAsync(RecordKinds.Timeline, entry);
    }

    public async Task DeleteAsync(Guid id)
    {
        var entry = await db.GetAsync(RecordKinds.Timeline, id);
        if (entry is null || entry.IsDeleted)
            return;
        entry.TouchUpdatedAt(time.GetUtcNow());
        entry.DeletedAt = entry.UpdatedAt;
        await db.PutAsync(RecordKinds.Timeline, entry);
    }
}

public sealed class IndexedDbPhotoRepository(IndexedDb db, TimeProvider time, CollectionsService people) : IPhotoRepository
{
    public async Task<IReadOnlyList<Photo>> GetForAsync(Guid subjectId) =>
        (await db.GetAllAsync(RecordKinds.Photos))
            .Where(p => p.SubjectId == subjectId && !p.IsDeleted)
            .OrderByDescending(p => p.TakenAt)
            .ToList();

    public async Task<Photo?> GetAsync(Guid id)
    {
        var photo = await db.GetAsync(RecordKinds.Photos, id);
        return photo is { IsDeleted: false } ? photo : null;
    }

    public async Task<Photo?> GetWithDeletedAsync(Guid id) => await db.GetAsync(RecordKinds.Photos, id);

    public async Task<IReadOnlyList<Photo>> GetOfKindAsync(SubjectType subjectType) =>
        (await db.GetAllAsync(RecordKinds.Photos))
            .Where(p => p.SubjectType == subjectType && !p.IsDeleted)
            .OrderByDescending(p => p.TakenAt)
            .ToList();

    public async Task<IReadOnlyList<Photo>> GetAllAsync() =>
        (await db.GetAllAsync(RecordKinds.Photos))
            .Where(p => !p.IsDeleted)
            .OrderByDescending(p => p.TakenAt)
            .ToList();

    public async Task<IReadOnlyDictionary<Guid, Photo>> GetNewestPerSubjectAsync() =>
        (await db.GetAllAsync(RecordKinds.Photos))
            .Where(p => !p.IsDeleted && !p.IsReference)
            .GroupBy(p => p.SubjectId)
            .ToDictionary(g => g.Key, g => g.MaxBy(p => p.TakenAt)!);

    public async Task<IReadOnlySet<Guid>> GetDeletedIdsAsync() =>
        (await db.GetAllAsync(RecordKinds.Photos)).Where(p => p.IsDeleted).Select(p => p.Id).ToHashSet();

    public async Task AddAsync(Photo photo)
    {
        photo.CreatedAt = time.GetUtcNow();
        photo.TouchUpdatedAt(photo.CreatedAt);
        photo.CreatedBy ??= await people.GetPersonIdAsync();
        await db.PutAsync(RecordKinds.Photos, photo);
    }

    public async Task AddManyAsync(IReadOnlyList<Photo> photos)
    {
        if (photos.Count == 0)
            return;

        var now = time.GetUtcNow();
        var createdBy = photos.Any(p => p.CreatedBy is null) ? await people.GetPersonIdAsync() : null;
        foreach (var photo in photos)
        {
            photo.CreatedAt = now;
            photo.TouchUpdatedAt(now);
            photo.CreatedBy ??= createdBy;
        }
        await db.PutManyAsync(RecordKinds.Photos, photos);
    }

    public async Task UpdateAsync(Photo photo)
    {
        photo.TouchUpdatedAt(time.GetUtcNow());
        await db.PutAsync(RecordKinds.Photos, photo);
    }

    public async Task DeleteAsync(Guid id)
    {
        var photo = await db.GetAsync(RecordKinds.Photos, id);
        if (photo is null || photo.IsDeleted)
            return;
        photo.TouchUpdatedAt(time.GetUtcNow());
        photo.DeletedAt = photo.UpdatedAt;
        await db.PutAsync(RecordKinds.Photos, photo);
    }
}
