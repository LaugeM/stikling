using Stikling.Core.Care;
using Stikling.Core.Feeds;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Products;
using Stikling.Core.Rooms;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;

namespace Stikling.Api.Sync;

/// <summary>
/// Shared storage logic for every kind of record on the server, the way
/// IndexedDbEntityRepository does it on a device: validation, timestamps and soft deletes.
/// </summary>
public abstract class ServerEntityRepository<T>(ServerRecords records, RecordKind<T> kind) : IRepository<T> where T : Entity
{
    protected ServerRecords Records => records;

    /// <summary>For subclasses whose validation depends on the date.</summary>
    protected DateOnly Today => records.Time.Today();

    protected abstract IReadOnlyList<string> Validate(T entity);

    public Task<IReadOnlyList<T>> GetAllAsync() => records.AllAsync(kind);

    /// <summary>Everything of the kind, deleted items too.</summary>
    protected Task<IReadOnlyList<T>> GetStoredAsync() => records.StoredAsync(kind);

    public Task<T?> GetAsync(Guid id) => records.FindAsync(kind, id);

    /// <summary>True when a record with this id is stored and soft-deleted.</summary>
    public async Task<bool> IsDeletedAsync(Guid id) =>
        await records.FindStoredAsync(kind, id) is { IsDeleted: true };

    public async Task SaveAsync(T entity)
    {
        var errors = Validate(entity);
        if (errors.Count > 0)
            throw new InvalidOperationException(string.Join(" ", errors));

        var now = records.Time.GetUtcNow();
        if (entity.CreatedAt == default)
        {
            if (entity is IHasCreatedBy has)
                has.CreatedBy ??= records.PersonId;
            entity.CreatedAt = now;
        }

        // Later than the version already stored, also when the clock here is behind the one that wrote it, so
        // this edit doesn't lose to it
        entity.TouchUpdatedAt(now);

        await records.PutAsync(kind, entity);
    }

    public async Task DeleteAsync(Guid id)
    {
        if (await records.FindStoredAsync(kind, id) is not { } entity || entity.IsDeleted)
            return;

        entity.TouchUpdatedAt(records.Time.GetUtcNow());
        entity.DeletedAt = entity.UpdatedAt;
        await records.PutAsync(kind, entity);
    }
}

public sealed class ServerPlantRepository(ServerRecords records)
    : ServerEntityRepository<Plant>(records, RecordKinds.Plants), IPlantRepository
{
    protected override IReadOnlyList<string> Validate(Plant plant) => plant.Validate(Today);
}

public sealed class ServerPlaceRepository(ServerRecords records)
    : ServerEntityRepository<Place>(records, RecordKinds.Places), IPlaceRepository
{
    // Merged places are deleted, but they're kept so what still points at them can find where they went
    public async Task<Places> GetPlacesAsync() =>
        new((await GetStoredAsync()).Where(p => !p.IsDeleted || p.MergedIntoId is not null));

    protected override IReadOnlyList<string> Validate(Place place) => place.Validate();
}

public sealed class ServerCareLogRepository(ServerRecords records)
    : ServerEntityRepository<CareLog>(records, RecordKinds.CareLogs), ICareLogRepository
{
    public Task<IReadOnlyList<CareLog>> GetForPlantAsync(Guid plantId) => Records.CareForAsync(plantId);

    protected override IReadOnlyList<string> Validate(CareLog entry) => entry.Validate(Today);
}

public sealed class ServerFeedRepository(ServerRecords records)
    : ServerEntityRepository<Feed>(records, RecordKinds.Feeds), IFeedRepository
{
    protected override IReadOnlyList<string> Validate(Feed feed) => feed.Validate();
}

public sealed class ServerProductRepository(ServerRecords records)
    : ServerEntityRepository<Product>(records, RecordKinds.Products), IProductRepository
{
    protected override IReadOnlyList<string> Validate(Product product) => product.Validate();
}

public sealed class ServerOwnCareKindRepository(ServerRecords records)
    : ServerEntityRepository<OwnCareKind>(records, RecordKinds.OwnCareKinds), IOwnCareKindRepository
{
    // Deleted kinds are kept in the list so a removed name can be brought back
    async Task<IReadOnlyList<OwnCareKind>> IOwnCareKindRepository.GetStoredAsync() => await GetStoredAsync();

    protected override IReadOnlyList<string> Validate(OwnCareKind kind) => kind.Validate();
}

public sealed class ServerPestCaseRepository(ServerRecords records)
    : ServerEntityRepository<PestCase>(records, RecordKinds.PestCases), IPestCaseRepository
{
    protected override IReadOnlyList<string> Validate(PestCase item) => item.Validate(Today);
}

public sealed class ServerPestTreatmentRepository(ServerRecords records)
    : ServerEntityRepository<PestTreatment>(records, RecordKinds.PestTreatments), IPestTreatmentRepository
{
    protected override IReadOnlyList<string> Validate(PestTreatment treatment) => treatment.Validate(Today);
}

public sealed class ServerTreatmentRecipeRepository(ServerRecords records)
    : ServerEntityRepository<TreatmentRecipe>(records, RecordKinds.TreatmentRecipes), ITreatmentRecipeRepository
{
    protected override IReadOnlyList<string> Validate(TreatmentRecipe recipe) => recipe.Validate();
}

public sealed class ServerTreatmentPlanRepository(ServerRecords records)
    : ServerEntityRepository<TreatmentPlan>(records, RecordKinds.TreatmentPlans), ITreatmentPlanRepository
{
    protected override IReadOnlyList<string> Validate(TreatmentPlan plan) => plan.Validate();
}

public sealed class ServerTimelineRepository(ServerRecords records) : ITimelineRepository
{
    private static readonly RecordKind<TimelineEntry> Kind = RecordKinds.Timeline;

    public async Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid subjectId) =>
        TimelineOrder.NewestFirst(await records.TimelineForAsync(subjectId));

    public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() =>
        throw new NotSupportedException("Not used on the server.");

    public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(
        int count, IReadOnlySet<Guid> subjectIds, DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null) =>
        throw new NotSupportedException("Not used on the server.");

    public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() =>
        throw new NotSupportedException("Not used on the server.");

    public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() =>
        throw new NotSupportedException("Not used on the server.");

    public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) =>
        throw new NotSupportedException("Not used on the server.");

    public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) =>
        throw new NotSupportedException("Not used on the server.");

    public async Task AddAsync(TimelineEntry entry)
    {
        entry.CreatedAt = records.Time.GetUtcNow();
        entry.TouchUpdatedAt(entry.CreatedAt);
        entry.CreatedBy ??= records.PersonId;
        if (entry.OccurredAt == default)
            entry.OccurredAt = entry.CreatedAt;
        await records.PutAsync(Kind, entry);
    }

    public async Task UpdateAsync(TimelineEntry entry)
    {
        entry.TouchUpdatedAt(records.Time.GetUtcNow());
        await records.PutAsync(Kind, entry);
    }

    public async Task DeleteAsync(Guid id)
    {
        if (await records.FindStoredAsync(Kind, id) is not { } entry || entry.IsDeleted)
            return;
        entry.TouchUpdatedAt(records.Time.GetUtcNow());
        entry.DeletedAt = entry.UpdatedAt;
        await records.PutAsync(Kind, entry);
    }
}
