using System.Text.Json;
using Stikling.Core.Care;
using Stikling.Core.Feeds;
using Stikling.Core.Products;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Timeline;
using Stikling.Core.Today;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    // 07:15:42 UTC, which is 08:15:42 in Copenhagen in December. The last tick is not zero, so the
    // text the web writes keeps all seven fractional digits.
    private static readonly DateTimeOffset RoundNow = new DateTimeOffset(2026, 12, 18, 7, 15, 42, TimeSpan.Zero).AddTicks(1234567);
    private static readonly DateOnly RoundDay = new(2026, 12, 18);
    private static readonly TimeSpan RoundOffset = TimeSpan.FromHours(1);

    private static Guid RoundPerson => Id(7);

    /// <summary>
    /// The records one case reads and the ones written. Repositories stamp what they save the way the browser's do, and
    /// give each new care log and history entry the next id from the case, since the app takes new ids from its caller.
    /// </summary>
    private sealed class RoundWorld
    {
        private readonly Queue<Guid> ids;

        public RoundWorld(Guid? person, IEnumerable<Guid> newIds, JsonElement stored, TimeZoneInfo? zone = null)
        {
            Person = person;
            ids = new(newIds);
            Time = zone is null ? new FixedTime(RoundNow, RoundOffset) : new FixedTime(RoundNow, zone: zone);
            Plants = new(this);
            Feeds = new(this);
            Products = new(this);
            CareLogs = new(this);
            Timeline = new(this);
            PutOffs = new(this, p => string.IsNullOrWhiteSpace(p.Key) ? ["A put-off needs a key."] : [], createdBy: false, newId: false);
            Load(stored, "plants", Plants);
            Load(stored, "feeds", Feeds);
            Load(stored, "products", Products);
            Load(stored, "careLogs", CareLogs);
            Load(stored, "putOffs", PutOffs);
            if (stored.TryGetProperty("timeline", out var entries))
                foreach (var entry in entries.EnumerateArray().Select(Read<TimelineEntry>))
                    Timeline.Stored[entry.Id] = entry;
        }

        public Guid? Person { get; }
        public FixedTime Time { get; }
        public RoundPlants Plants { get; }
        public RoundFeeds Feeds { get; }
        public RoundProducts Products { get; }
        public RoundCareLogs CareLogs { get; }
        public RoundRepo<PutOff> PutOffs { get; }
        public RoundTimeline Timeline { get; }

        public Guid NextId() => ids.Dequeue();

        private static void Load<T>(JsonElement stored, string kind, RoundRepo<T> repo) where T : Entity
        {
            if (stored.TryGetProperty(kind, out var rows))
                foreach (var row in rows.EnumerateArray().Select(Read<T>))
                    repo.Stored[row.Id] = row;
        }

        public CareService Care() =>
            new(CareLogs, Timeline, Plants, Feeds, Products, new FakeOwnCareKindRepository(), Time);

        public WateringAnswers Answers(CareService care) =>
            new(care, CareLogs, new PutOffService(new RoundPutOffs(PutOffs)), Time);

        public object Written() => new
        {
            careLogs = CareLogs.Written,
            timeline = Timeline.Written,
            putOffs = PutOffs.Written
        };
    }

    /// <summary>The same steps as IndexedDbEntityRepository.SaveAsync and DeleteAsync, with the records kept in memory.</summary>
    private class RoundRepo<T>(RoundWorld world, Func<T, IReadOnlyList<string>> validate, bool createdBy = false, bool newId = false)
        : IRepository<T> where T : Entity
    {
        public Dictionary<Guid, T> Stored { get; } = [];
        public List<JsonElement> Written { get; } = [];

        public Task<IReadOnlyList<T>> GetAllAsync() =>
            Task.FromResult<IReadOnlyList<T>>(Stored.Values.Where(e => !e.IsDeleted).ToList());

        public Task<T?> GetAsync(Guid id) =>
            Task.FromResult(Stored.TryGetValue(id, out var e) && !e.IsDeleted ? e : null);

        public Task SaveAsync(T entity)
        {
            var errors = validate(entity);
            if (errors.Count > 0)
                throw new InvalidOperationException(string.Join(" ", errors));

            var now = world.Time.GetUtcNow();
            if (entity.CreatedAt == default)
            {
                // BeforeFirstSaveAsync: CareLog and PropagationCareLog note who added them
                if (createdBy && entity is IHasCreatedBy has)
                    has.CreatedBy ??= world.Person;
                if (newId)
                    entity.Id = world.NextId();
                entity.CreatedAt = now;
            }
            entity.TouchUpdatedAt(now);
            Put(entity);
            return Task.CompletedTask;
        }

        public Task DeleteAsync(Guid id)
        {
            if (!Stored.TryGetValue(id, out var entity) || entity.IsDeleted)
                return Task.CompletedTask;
            entity.TouchUpdatedAt(world.Time.GetUtcNow());
            entity.DeletedAt = entity.UpdatedAt;
            Put(entity);
            return Task.CompletedTask;
        }

        private void Put(T entity)
        {
            Stored[entity.Id] = entity;
            Written.Add(Json(entity));
        }
    }

    private sealed class RoundCareLogs(RoundWorld world)
        : RoundRepo<CareLog>(world, c => c.Validate(world.Time.Today()), createdBy: true, newId: true), ICareLogRepository;

    private sealed class RoundFeeds(RoundWorld world) : RoundRepo<Feed>(world, f => []), IFeedRepository;

    private sealed class RoundProducts(RoundWorld world) : RoundRepo<Product>(world, p => []), IProductRepository;

    private sealed class RoundPlants(RoundWorld world) : RoundRepo<Plant>(world, p => []), IPlantRepository
    {
        public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(Stored.TryGetValue(id, out var p) && p.IsDeleted);
    }

    private sealed class RoundPutOffs(RoundRepo<PutOff> repo) : IPutOffRepository
    {
        public Task<IReadOnlyList<PutOff>> GetAllAsync() => repo.GetAllAsync();
        public Task<PutOff?> GetAsync(Guid id) => repo.GetAsync(id);
        public Task SaveAsync(PutOff putOff) => repo.SaveAsync(putOff);
    }

    /// <summary>Mirrors IndexedDbTimelineRepository.AddAsync, UpdateAsync and DeleteAsync. Nothing else is used by the cases.</summary>
    private sealed class RoundTimeline(RoundWorld world) : ITimelineRepository
    {
        public Dictionary<Guid, TimelineEntry> Stored { get; } = [];
        public List<JsonElement> Written { get; } = [];

        public Task<TimelineEntry?> GetWithDeletedAsync(Guid id) => Task.FromResult(Stored.GetValueOrDefault(id));

        public Task AddAsync(TimelineEntry entry)
        {
            entry.Id = world.NextId();
            entry.CreatedAt = world.Time.GetUtcNow();
            entry.TouchUpdatedAt(entry.CreatedAt);
            entry.CreatedBy ??= world.Person;
            if (entry.OccurredAt == default)
                entry.OccurredAt = entry.CreatedAt;
            Put(entry);
            return Task.CompletedTask;
        }

        public Task DeleteAsync(Guid id)
        {
            if (!Stored.TryGetValue(id, out var entry) || entry.IsDeleted)
                return Task.CompletedTask;
            entry.TouchUpdatedAt(world.Time.GetUtcNow());
            entry.DeletedAt = entry.UpdatedAt;
            Put(entry);
            return Task.CompletedTask;
        }

        private void Put(TimelineEntry entry)
        {
            Stored[entry.Id] = entry;
            Written.Add(Json(entry));
        }

        public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid subjectId) => throw new NotSupportedException();
        public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
        public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(
            int count, IReadOnlySet<Guid> subjectIds, DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null) =>
            throw new NotSupportedException();
        public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() => throw new NotSupportedException();
        public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
        public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) =>
            throw new NotSupportedException();
        public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) => throw new NotSupportedException();

        public Task UpdateAsync(TimelineEntry entry)
        {
            entry.TouchUpdatedAt(world.Time.GetUtcNow());
            Put(entry);
            return Task.CompletedTask;
        }
    }

    // Stored records are written as the web app stores them, so each case carries only the fields it needs
    private static JsonElement RoundPlant(object fields) => Json(fields);

    private static JsonElement RoundLog(int n, int daysAgo, CareKind kind = CareKind.Watered, int? moisture = null,
        object? extra = null)
    {
        var at = RoundNow.AddDays(-daysAgo).AddMinutes(-60 + n);
        var fields = new Dictionary<string, object?>
        {
            ["id"] = Id(200 + n), ["plantId"] = Id(1), ["occurredOn"] = RoundDay.AddDays(-daysAgo), ["kind"] = kind,
            ["moisture"] = moisture, ["createdAt"] = at, ["updatedAt"] = at
        };
        if (extra is not null)
            foreach (var property in Json(extra).EnumerateObject())
                fields[property.Name] = property.Value;
        return Whole<CareLog>(Json(fields));
    }

    // A record as the web app has it stored: every field it knows is there, and the ones it doesn't know stay
    private static JsonElement Whole<T>(JsonElement record) => Json(Read<T>(record));

    private static readonly object RoundFeed = new
    {
        id = Id(20), name = "  Aroid feed ", createdAt = RoundNow.AddDays(-30), updatedAt = RoundNow.AddDays(-30),
        products = new object[]
        {
            // A product that still exists lends its current name. The unknown field stays on the dose.
            new { productId = Id(30), name = "Old name", amount = 2m, unit = "Millilitres", per = 1m, perUnit = "Litres", futureDose = new { a = 1 } },
            // A deleted product leaves the name as it was
            new { productId = Id(31), name = "Kept name", amount = 1.5m, unit = "Grams", per = 2m, perUnit = "Litres" },
            // Fields left out are read as their defaults
            new { name = "Silica", amount = 0.5m }
        }
    };

    private static readonly object[] RoundProductRows =
    [
        new { id = Id(30), name = " Hydro fertiliser ", createdAt = RoundNow.AddDays(-40), updatedAt = RoundNow.AddDays(-40) },
        new { id = Id(31), name = "Gone", createdAt = RoundNow.AddDays(-40), updatedAt = RoundNow.AddDays(-39), deletedAt = RoundNow.AddDays(-39) }
    ];

    private static JsonElement[] Rows(params object[] rows) => [.. rows.Select(r => r is JsonElement e ? e : Json(r))];

    [Fact]
    public async Task RoundWrites()
    {
        var cases = new List<Case>();
        var plant = Id(1);
        var label = (Enum e) => e.ToString();

        async Task Run(string name, string action, object fields, Func<RoundWorld, CareService, WateringAnswers, Task<object?>> act,
            object? stored = null, Guid? person = null, params int[] ids)
        {
            var storedJson = Json(stored ?? new { });
            var newIds = ids.Select(Id).ToArray();
            var world = new RoundWorld(person, newIds, storedJson);
            var care = world.Care();
            var result = await act(world, care, world.Answers(care));
            var input = new Dictionary<string, object?>
            {
                ["action"] = action, ["now"] = RoundNow, ["zone"] = "Europe/Copenhagen", ["personId"] = person,
                ["newIds"] = newIds, ["stored"] = storedJson
            };
            foreach (var property in fields.GetType().GetProperties())
                input[property.Name] = property.GetValue(fields);
            var written = Json(world.Written());
            var expected = new Dictionary<string, object?> { ["result"] = result };
            foreach (var property in written.EnumerateObject())
                expected[property.Name] = property.Value;
            cases.Add(new(name, input, expected));
        }

        // ---- watering ----
        var plain = RoundPlant(new { id = plant, nickname = "Fern" });
        await Run("water top watered no feed no person", "water", new { plantId = plant, form = WateringForm.TopWatered },
            async (w, c, a) => { await a.WaterAsync(plant, WateringForm.TopWatered, label); return null; },
            new { plants = new[] { plain } }, null, 101);
        await Run("water top watered with a person", "water", new { plantId = plant, form = WateringForm.TopWatered },
            async (w, c, a) => { await a.WaterAsync(plant, WateringForm.TopWatered, label); return null; },
            new { plants = new[] { plain } }, RoundPerson, 101);
        await Run("topped up reservoir", "water", new { plantId = plant, form = WateringForm.Reservoir },
            async (w, c, a) => { await a.WaterAsync(plant, WateringForm.Reservoir, label); return null; },
            new { plants = new[] { plain } }, RoundPerson, 101);

        var fed = RoundPlant(new { id = plant, nickname = "Fern", wateringFeedId = Id(20) });
        var withFeed = new { plants = new[] { fed }, feeds = new[] { RoundFeed }, products = RoundProductRows };
        await Run("water with a feed due", "water", new { plantId = plant, form = WateringForm.TopWatered },
            async (w, c, a) => { await a.WaterAsync(plant, WateringForm.TopWatered, label); return null; },
            withFeed, RoundPerson, 101, 102);
        await Run("topped up with a feed due", "water", new { plantId = plant, form = WateringForm.Reservoir },
            async (w, c, a) => { await a.WaterAsync(plant, WateringForm.Reservoir, label); return null; },
            withFeed, RoundPerson, 101);

        // Fed 5 days ago and watered 2 days ago: this is the second watering of three
        var everyThird = RoundPlant(new { id = plant, nickname = "Fern", wateringFeedId = Id(20), wateringFeedEvery = 3 });
        await Run("water with a feed not yet due", "water", new { plantId = plant, form = WateringForm.TopWatered },
            async (w, c, a) => { await a.WaterAsync(plant, WateringForm.TopWatered, label); return null; },
            new
            {
                plants = new[] { everyThird }, feeds = new[] { RoundFeed }, products = RoundProductRows,
                careLogs = new[] { RoundLog(1, 5, CareKind.Fertilised), RoundLog(2, 2) }
            }, RoundPerson, 101);

        // A feed chosen in the watering list is explicit: a plant's own default must not leak back in.
        foreach (var form in new[] { WateringForm.TopWatered, WateringForm.Reservoir, WateringForm.InWater })
        foreach (var pick in new Guid?[] { null, Id(20) })
        {
            await Run($"watering list {form} {(pick is null ? "no feed" : "with chosen feed")}", "passWater",
                new { plantId = plant, form, feedId = pick },
                async (w, c, a) =>
                {
                    var feed = pick is { } id ? await w.Feeds.GetAsync(id) : null;
                    await c.LogWateringAsync(new PassWatering(plant, WateringForms.DoneKind(form), feed), label);
                    return null;
                }, withFeed, RoundPerson, pick is not null && form == WateringForm.TopWatered ? [101, 102] : [101]);
        }

        // ---- meter readings ----
        await Run("reading new", "reading", new { plantId = plant, value = 4 },
            async (w, c, a) => { await a.ReadingAsync(plant, 4, null, label); return null; },
            new { plants = new[] { plain } }, RoundPerson, 101);

        var earlier = RoundLog(3, 0, CareKind.MoistureReading, 2,
            new { createdBy = RoundPerson, futureField = new { a = 1 }, updatedAt = RoundNow.AddHours(23) });
        await Run("reading replacing an earlier reading", "reading", new { plantId = plant, value = 6, replacing = Id(203) },
            async (w, c, a) => { await a.ReadingAsync(plant, 6, Id(203), label); return null; },
            new { plants = new[] { plain }, careLogs = new[] { earlier } }, RoundPerson);
        var farAhead = RoundLog(3, 0, CareKind.MoistureReading, 2,
            new { createdBy = RoundPerson, updatedAt = RoundNow.AddDays(2) });
        await Run("reading replacing a reading with a clock far ahead", "reading", new { plantId = plant, value = 6, replacing = Id(203) },
            async (w, c, a) => { await a.ReadingAsync(plant, 6, Id(203), label); return null; },
            new { plants = new[] { plain }, careLogs = new[] { farAhead } }, RoundPerson);
        var deletedReading = RoundLog(3, 0, CareKind.MoistureReading, 2, new { deletedAt = RoundNow.AddMinutes(-5) });
        await Run("reading replacing a deleted reading", "reading", new { plantId = plant, value = 6, replacing = Id(203) },
            async (w, c, a) => { await a.ReadingAsync(plant, 6, Id(203), label); return null; },
            new { plants = new[] { plain }, careLogs = new[] { deletedReading } }, RoundPerson, 101);
        var watering = RoundLog(4, 0, extra: new { futureField = new { a = 1 }, createdBy = RoundPerson });
        await Run("reading replacing a watering", "reading", new { plantId = plant, value = 6, replacing = Id(204) },
            async (w, c, a) => { await a.ReadingAsync(plant, 6, Id(204), label); return null; },
            new { plants = new[] { plain }, careLogs = new[] { watering } }, RoundPerson, 101);

        // ---- undo ----
        await Run("undo a watering", "delete", new { kind = "careLogs", id = Id(204) },
            async (w, c, a) => { await c.DeleteAsync(Id(204)); return null; },
            new { careLogs = new[] { watering } }, RoundPerson);
        await Run("undo a deleted watering", "delete", new { kind = "careLogs", id = Id(204) },
            async (w, c, a) => { await c.DeleteAsync(Id(204)); return null; },
            new { careLogs = new[] { RoundLog(4, 0, extra: new { deletedAt = RoundNow.AddMinutes(-5) }) } }, RoundPerson);

        // ---- looked over ----
        var cutting = Id(2);
        var subjects = new { plants = new[] { plain }, propagations = new[] { Json(new { id = cutting, nickname = "Cutting" }) } };
        await Run("looked over a plant", "lookedOver", new { subjectType = "Plant", subjectId = plant },
            async (w, c, a) => { await LookedOver(w, SubjectType.Plant, plant); return null; }, subjects, RoundPerson, 101);
        await Run("looked over a propagation", "lookedOver", new { subjectType = "Propagation", subjectId = cutting },
            async (w, c, a) => { await LookedOver(w, SubjectType.Propagation, cutting); return null; }, subjects, null, 101);

        var lookedOver = Whole<TimelineEntry>(Json(new
        {
            id = Id(250), subjectType = "Plant", subjectId = plant, kind = "Change", @event = "LookedOver",
            text = "Looked over", lines = new[] { new { key = "LookedOver", args = Array.Empty<object>() } },
            occurredAt = RoundNow.AddHours(-1).ToOffset(RoundOffset), createdAt = RoundNow.AddHours(-1), updatedAt = RoundNow.AddHours(-1),
            createdBy = RoundPerson, futureField = new { a = 1 }
        }));
        await Run("undo a looked over entry", "delete", new { kind = "timeline", id = Id(250) },
            async (w, c, a) => { await RemoveEntry(w, Id(250)); return null; },
            new { timeline = new[] { lookedOver } }, RoundPerson);

        // ---- put off ----
        var key = PutOffs.Water(plant, RoundDay.AddDays(-12));
        var until = RoundDay.AddDays(2);
        await Run("put off new", "putOff", new { key, until },
            async (w, c, a) => { await new PutOffService(new RoundPutOffs(w.PutOffs)).PutOffAsync(key, until); return null; },
            new { }, RoundPerson);
        var existing = Whole<PutOff>(Json(new
        {
            id = PutOff.IdFor(key), key, until = RoundDay.AddDays(-1), createdAt = RoundNow.AddDays(-3), updatedAt = RoundNow.AddDays(-3),
            futureField = new { a = 1 }
        }));
        await Run("put off an existing one", "putOff", new { key, until },
            async (w, c, a) => { await new PutOffService(new RoundPutOffs(w.PutOffs)).PutOffAsync(key, until); return null; },
            new { putOffs = new[] { existing } }, RoundPerson);
        await Run("put off a key with other letters", "putOff", new { key = "round:Åsa/Ø", until },
            async (w, c, a) => { await new PutOffService(new RoundPutOffs(w.PutOffs)).PutOffAsync("round:Åsa/Ø", until); return null; },
            new { }, null);

        // 93 characters, so the key is hashed over two blocks
        var interval = PutOffs.Interval(Id(5), plant, RoundDay.AddDays(-30));
        await Run("put off a long key", "putOff", new { key = interval, until },
            async (w, c, a) => { await new PutOffService(new RoundPutOffs(w.PutOffs)).PutOffAsync(interval, until); return null; },
            new { }, null);

        // ---- not yet ----
        async Task NotYet(string name, JsonElement[] logs, int? reading, WateringMode mode)
        {
            var model = Read<Plant>(plain);
            var guess = WateringGuess.Of(model, logs.Select(Read<CareLog>), [], WateringForm.TopWatered,
                false, Hemisphere.Northern, RoundDay, null, [], new FixedTime(RoundNow, RoundOffset));
            Assert.Equal(mode, guess.Mode);
            await Run(name, "notYet", new { plantId = plant, form = WateringForm.TopWatered, reading },
                async (w, c, a) =>
                {
                    var put = await a.NotYetAsync(model, guess, reading, false, label);
                    return put is { } p ? new { key = p.Key, until = p.Until } : null;
                },
                new { plants = new[] { plain }, careLogs = logs }, RoundPerson);
        }

        JsonElement[] weekly = [RoundLog(0, 28), RoundLog(1, 21), RoundLog(2, 14), RoundLog(3, 7)];
        await NotYet("not yet from the days between waterings", weekly, null, WateringMode.Interval);
        await NotYet("not yet with a reading from the days between waterings", weekly, 8, WateringMode.Interval);
        JsonElement[] dry = [RoundLog(1, 14), RoundLog(2, 8, CareKind.MoistureReading, 3), RoundLog(3, 7), RoundLog(4, 1, CareKind.MoistureReading, 6)];
        await NotYet("not yet for a meter plant with a reading", dry, 6, WateringMode.Meter);

        Check("round-writes.json",
            "The records the watering round writes, as stored, for each answer. input.stored holds what the rule reads. " +
            "New records take their ids from input.newIds in the order they are written. expected holds every record written, " +
            "in write order, with the whole stored record for an edit.",
            cases);
    }

    // The same two lines as the app: the service writes the entry, and the repository stamps it
    private static async Task LookedOver(RoundWorld world, SubjectType type, Guid id)
    {
        var photos = new FakePhotoRepository();
        var service = new TimelineService(world.Timeline, photos, new FakeMeasurementRepository(), world.Time);
        await service.LookedOverAsync(type, id);
    }

    private static async Task RemoveEntry(RoundWorld world, Guid id)
    {
        var service = new TimelineService(world.Timeline, new FakePhotoRepository(), new FakeMeasurementRepository(), world.Time);
        await service.RemoveAsync(id);
    }
}
