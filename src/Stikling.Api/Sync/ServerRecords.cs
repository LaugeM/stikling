using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Data;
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

/// <summary>One record the server wrote into the collection, with the change number it got.</summary>
public sealed record WrittenRecord(string Kind, Guid Id, long Version);

/// <summary>
/// One collection's records, read and written the way a device's push reads and writes them,
/// so Core services can run on the server over them. Each kind is read once and kept in a
/// cache that <see cref="PutAsync{T}"/> updates. Rows that can't be read as their kind are
/// left out, as on share pages.
/// </summary>
public sealed class ServerRecords
{
    // The app's records are written by Blazor's JS interop with the same web defaults
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    private readonly StiklingDbContext db;
    private readonly Collection collection;
    private readonly Guid personId;
    private readonly bool canWrite;
    private readonly Dictionary<string, object> cache = [];
    private readonly List<WrittenRecord> written = [];

    public ServerRecords(StiklingDbContext db, Collection collection, Guid personId, TimeProvider time, bool canWrite)
    {
        this.db = db;
        this.collection = collection;
        this.personId = personId;
        Time = time;
        this.canWrite = canWrite;

        Plants = new ServerPlantRepository(this);
        Places = new ServerPlaceRepository(this);
        CareLogs = new ServerCareLogRepository(this);
        Timeline = new ServerTimelineRepository(this);
        Feeds = new ServerFeedRepository(this);
        Products = new ServerProductRepository(this);
        OwnCareKinds = new ServerOwnCareKindRepository(this);
        PestCases = new ServerPestCaseRepository(this);
        PestTreatments = new ServerPestTreatmentRepository(this);
        TreatmentRecipes = new ServerTreatmentRecipeRepository(this);
        TreatmentPlans = new ServerTreatmentPlanRepository(this);
    }

    public TimeProvider Time { get; }

    /// <summary>The records written through this instance, in the order they were written.</summary>
    public IReadOnlyList<WrittenRecord> Written => written;

    internal Guid PersonId => personId;

    /// <summary>The live rows of the kind.</summary>
    public async Task<IReadOnlyList<T>> AllAsync<T>(RecordKind<T> kind) where T : Entity =>
        (await LoadAsync(kind)).Where(e => !e.IsDeleted).ToList();

    /// <summary>The live row with this id, or null.</summary>
    public async Task<T?> FindAsync<T>(RecordKind<T> kind, Guid id) where T : Entity =>
        (await LoadAsync(kind)).FirstOrDefault(e => e.Id == id && !e.IsDeleted);

    /// <summary>Everything of the kind, deleted rows too.</summary>
    internal async Task<IReadOnlyList<T>> StoredAsync<T>(RecordKind<T> kind) where T : Entity => await LoadAsync(kind);

    /// <summary>The row with this id, deleted or not, or null.</summary>
    internal async Task<T?> FindStoredAsync<T>(RecordKind<T> kind, Guid id) where T : Entity =>
        (await LoadAsync(kind)).FirstOrDefault(e => e.Id == id);

    /// <summary>
    /// Keeps the record the way a push keeps it: checked with SyncRules.Problem, stripped of a
    /// deleted record's fields, and given the collection's next change number when it wins.
    /// Throws when the record can't be kept. Doesn't save; the writer does.
    /// </summary>
    public async Task PutAsync<T>(RecordKind<T> kind, T entity) where T : Entity
    {
        if (!canWrite)
            throw new InvalidOperationException("This ServerRecords only reads.");

        var now = Time.GetUtcNow();
        var element = JsonSerializer.SerializeToElement(entity, Json);
        if (SyncRules.Problem(element, now) is { } problem)
            throw new InvalidOperationException(problem);
        var data = SyncRules.AsStored(kind.Name, element);
        if (SyncRules.StoredProblem(data) is { } unreadable)
            throw new InvalidOperationException(unreadable);
        var stamp = new RecordStamp(entity.Id, entity.UpdatedAt, entity.DeletedAt);

        // A row added earlier in this work isn't in the database yet, so it is looked for among the
        // tracked rows first. Tracked either way, since it may be replaced
        var current = Tracked(kind.Name, entity.Id)
            ?? await db.Records.SingleOrDefaultAsync(r => r.CollectionId == collection.Id && r.Kind == kind.Name && r.Id == entity.Id);
        var write = RecordStore.Apply(db, collection, current, kind.Name, stamp, data, personId);
        if (write is RecordWrite.Older or RecordWrite.Same)
            throw new InvalidOperationException("The record was changed elsewhere.");

        // One line per record, with the change number it ended on
        var row = current ?? Tracked(kind.Name, entity.Id)!;
        written.RemoveAll(w => w.Kind == kind.Name && w.Id == entity.Id);
        written.Add(new WrittenRecord(kind.Name, entity.Id, row.Version));

        // Loaded first, so the kind's other rows are still there for reads later in the work
        var list = await LoadAsync(kind);
        list.RemoveAll(e => e.Id == entity.Id);
        list.Add(entity);
    }

    private SyncedRecord? Tracked(string kind, Guid id) =>
        db.ChangeTracker.Entries<SyncedRecord>().Select(e => e.Entity)
            .FirstOrDefault(r => r.CollectionId == collection.Id && r.Kind == kind && r.Id == id);

    private async Task<List<T>> LoadAsync<T>(RecordKind<T> kind) where T : Entity
    {
        if (cache.TryGetValue(kind.Name, out var cached))
            return (List<T>)cached;

        var rows = await db.Records.AsNoTracking()
            .Where(r => r.CollectionId == collection.Id && r.Kind == kind.Name)
            .Select(r => r.Data)
            .ToListAsync();
        var list = new List<T>();
        foreach (var data in rows)
        {
            T? entity;
            try
            {
                entity = JsonSerializer.Deserialize<T>(JsonText.Repaired(data), Json);
            }
            catch (JsonException)
            {
                continue;
            }
            if (entity is not null)
                list.Add(entity);
        }
        cache[kind.Name] = list;
        return list;
    }

    // Repositories, created once per ServerRecords
    public IPlantRepository Plants { get; }
    public IPlaceRepository Places { get; }
    public ICareLogRepository CareLogs { get; }
    public ITimelineRepository Timeline { get; }
    public IFeedRepository Feeds { get; }
    public IProductRepository Products { get; }
    public IOwnCareKindRepository OwnCareKinds { get; }
    public IPestCaseRepository PestCases { get; }
    public IPestTreatmentRepository PestTreatments { get; }
    public ITreatmentRecipeRepository TreatmentRecipes { get; }
    public ITreatmentPlanRepository TreatmentPlans { get; }
}
