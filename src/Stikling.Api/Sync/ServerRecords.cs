using System.Linq.Expressions;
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
/// so Core services can run on the server over them. Only the rows asked for are read, since a
/// write holds the collection's lock meanwhile, and each record read or written is remembered.
/// A write isn't in the database until the writer saves, so every read puts the remembered
/// records in place of the stored ones. Rows that can't be read as their kind are left out, as
/// on share pages.
/// </summary>
public sealed class ServerRecords
{
    // The app's records are written by Blazor's JS interop with the same web defaults
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    private readonly StiklingDbContext db;
    private readonly Collection collection;
    private readonly Guid personId;
    private readonly bool canWrite;
    private readonly Dictionary<string, object> read = [];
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
    public async Task<IReadOnlyList<T>> AllAsync<T>(RecordKind<T> kind) where T : Entity
    {
        var known = Known(kind);
        if (known.Loaded == Loaded.Nothing)
        {
            known.Rows = Merged(known, await RowsAsync(kind, r => r.DeletedAt == null));
            known.Loaded = Loaded.Live;
        }
        return known.Rows.Where(e => !e.IsDeleted).ToList();
    }

    /// <summary>The live row with this id, or null.</summary>
    public async Task<T?> FindAsync<T>(RecordKind<T> kind, Guid id) where T : Entity =>
        (await FindManyAsync(kind, [id])).SingleOrDefault();

    /// <summary>The live rows with these ids, in the order asked for and each once. An id with no live row is left out.</summary>
    public async Task<IReadOnlyList<T>> FindManyAsync<T>(RecordKind<T> kind, IReadOnlyCollection<Guid> ids) where T : Entity
    {
        var known = Known(kind);
        // With the live rows read, an id that isn't among them has no live row
        if (known.Loaded == Loaded.Nothing)
            await ReadAsync(kind, known, ids);
        return ids.Distinct().Select(id => known.ById.GetValueOrDefault(id)).OfType<T>().Where(e => !e.IsDeleted).ToList();
    }

    /// <summary>Everything of the kind, deleted rows too.</summary>
    internal async Task<IReadOnlyList<T>> StoredAsync<T>(RecordKind<T> kind) where T : Entity
    {
        var known = Known(kind);
        if (known.Loaded != Loaded.Everything)
        {
            known.Rows = Merged(known, await RowsAsync(kind, r => true));
            known.Loaded = Loaded.Everything;
        }
        return known.Rows;
    }

    /// <summary>The row with this id, deleted or not, or null.</summary>
    internal async Task<T?> FindStoredAsync<T>(RecordKind<T> kind, Guid id) where T : Entity
    {
        var known = Known(kind);
        if (known.Loaded != Loaded.Everything)
            await ReadAsync(kind, known, [id]);
        return known.ById.GetValueOrDefault(id);
    }

    /// <summary>The live care entries for one plant, including any changes waiting to be saved.</summary>
    internal async Task<IReadOnlyList<CareLog>> CareForAsync(Guid plantId)
    {
        var known = Known(RecordKinds.CareLogs);
        // The literal kind lets SQL Server use the filtered index. Read nulls too, since an older
        // client can spell plantId differently. The typed record decides which plant it belongs to.
        var rows = known.Loaded == Loaded.Nothing
            ? Merged(known, await db.Records.AsNoTracking()
                .Where(r => r.CollectionId == collection.Id && r.Kind == "careLogs" && r.DeletedAt == null
                    && (r.PlantId == plantId || r.PlantId == null))
                .Select(r => new StoredRow(r.Id, r.Data))
                .ToListAsync())
            : known.Rows;
        return rows.Where(e => !e.IsDeleted && e.PlantId == plantId).ToList();
    }

    /// <summary>The timeline entries of one plant or propagation, deleted ones too, by the indexed SubjectId column.</summary>
    internal async Task<IReadOnlyList<TimelineEntry>> TimelineForAsync(Guid subjectId)
    {
        var known = Known(RecordKinds.Timeline);
        var rows = known.Loaded == Loaded.Everything
            ? known.Rows
            : Merged(known, await RowsAsync(RecordKinds.Timeline, r => r.SubjectId == subjectId));
        return rows.Where(e => e.SubjectId == subjectId).ToList();
    }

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

        // The kind's other rows aren't read here. What is read later is merged with this one
        var known = Known(kind);
        known.ById[entity.Id] = entity;
        if (known.Loaded != Loaded.Nothing)
        {
            known.Rows.RemoveAll(e => e.Id == entity.Id);
            known.Rows.Add(entity);
        }
    }

    private SyncedRecord? Tracked(string kind, Guid id) =>
        db.ChangeTracker.Entries<SyncedRecord>().Select(e => e.Entity)
            .FirstOrDefault(r => r.CollectionId == collection.Id && r.Kind == kind && r.Id == id);

    private enum Loaded { Nothing, Live, Everything }

    /// <summary>What has been read or written of one kind.</summary>
    private sealed class KnownRecords<T> where T : Entity
    {
        /// <summary>Every record read or written, and null for an id that was looked for and has no readable row.</summary>
        public Dictionary<Guid, T?> ById { get; } = [];

        /// <summary>The kind's rows once <see cref="Loaded"/> says they are read, with what is written since.</summary>
        public List<T> Rows { get; set; } = [];

        public Loaded Loaded { get; set; }
    }

    private sealed record StoredRow(Guid Id, string Data);

    private KnownRecords<T> Known<T>(RecordKind<T> kind) where T : Entity
    {
        if (read.TryGetValue(kind.Name, out var known))
            return (KnownRecords<T>)known;
        var added = new KnownRecords<T>();
        read[kind.Name] = added;
        return added;
    }

    private Task<List<StoredRow>> RowsAsync<T>(RecordKind<T> kind, Expression<Func<SyncedRecord, bool>> which) where T : Entity =>
        db.Records.AsNoTracking()
            .Where(r => r.CollectionId == collection.Id && r.Kind == kind.Name)
            .Where(which)
            .Select(r => new StoredRow(r.Id, r.Data))
            .ToListAsync();

    // Reads the rows with these ids that haven't been looked for yet, by the primary key
    private async Task ReadAsync<T>(RecordKind<T> kind, KnownRecords<T> known, IReadOnlyCollection<Guid> ids) where T : Entity
    {
        var missing = ids.Where(id => !known.ById.ContainsKey(id)).Distinct().ToList();
        if (missing.Count == 0)
            return;

        var rows = missing is [var only]
            ? await RowsAsync(kind, r => r.Id == only)
            : await RowsAsync(kind, r => missing.Contains(r.Id));
        foreach (var id in missing)
            known.ById[id] = null;
        foreach (var row in rows)
            known.ById[row.Id] = SentRecord.Read<T>(row.Data);
    }

    // The rows from the database with every known record in place of its stored one, and the known records the
    // database didn't give, which are written and not saved yet or didn't match. The caller leaves those out
    private static List<T> Merged<T>(KnownRecords<T> known, List<StoredRow> rows) where T : Entity
    {
        var merged = new List<T>(rows.Count);
        var given = new HashSet<Guid>(rows.Count);
        foreach (var row in rows)
        {
            given.Add(row.Id);
            var entity = known.ById.GetValueOrDefault(row.Id) ?? SentRecord.Read<T>(row.Data);
            known.ById[row.Id] = entity;
            if (entity is not null)
                merged.Add(entity);
        }
        merged.AddRange(known.ById.Where(k => !given.Contains(k.Key)).Select(k => k.Value).OfType<T>());
        return merged;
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
