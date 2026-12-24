using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Measurement_writes_match_the_records_saved_by_the_service() => MeasurementExamples.Run();

    private static class MeasurementExamples
    {
        private static readonly DateTimeOffset Earlier = RoundNow.AddDays(-4);
        private static readonly Guid EntryId = Id(80);
        private static readonly Guid SubjectId = Id(50);
        private static readonly Guid Nodes = OwnMeasureKind.IdFor("Nodes");

        // Existing records keep fields this version cannot read. New records have the service's complete shape.
        private class Store<T>(World world, string kind) : IRepository<T> where T : Entity
        {
            private readonly Dictionary<Guid, JsonElement> rows = [];
            public void Seed(JsonElement row) => rows.Add(row.GetProperty("id").GetGuid(), row);
            public Task<IReadOnlyList<T>> GetStoredAsync() => Task.FromResult<IReadOnlyList<T>>([.. rows.Values.Select(Read<T>)]);
            public async Task<IReadOnlyList<T>> GetAllAsync() => [.. (await GetStoredAsync()).Where(r => !r.IsDeleted)];
            public Task<T?> GetAsync(Guid id) =>
                Task.FromResult(rows.TryGetValue(id, out var raw) && Read<T>(raw) is { IsDeleted: false } row ? row : null);

            protected void Capture(T row)
            {
                var after = JsonNode.Parse(Json(row).GetRawText())!.AsObject();
                if (rows.TryGetValue(row.Id, out var old))
                {
                    var before = JsonNode.Parse(Json(Read<T>(old)).GetRawText())!.AsObject();
                    var merged = JsonNode.Parse(old.GetRawText())!.AsObject();
                    foreach (var (key, value) in after)
                    {
                        if (PreserveSyncStamp(merged, key, before[key], value)) continue;
                        if (JsonNode.DeepEquals(value, before[key])) continue;
                        // Web reads the last case-insensitive match. Patch that spelling, not a second key.
                        var spellings = merged.Select(p => p.Key)
                            .Where(n => n.Equals(key, StringComparison.OrdinalIgnoreCase)).ToArray();
                        foreach (var stale in spellings.SkipLast(1)) merged.Remove(stale);
                        merged[spellings.LastOrDefault() ?? key] = value?.DeepClone();
                    }
                    after = merged;
                }
                else if (kind != "ownMeasureKinds" || world.RandomOwnId)
                    world.Alias(row.Id);
                rows[row.Id] = Json(after);
                world.Writes.Add(new { kind, record = after });
            }

            public Task SaveAsync(T row)
            {
                if (row.CreatedAt == default) row.CreatedAt = RoundNow;
                row.TouchUpdatedAt(RoundNow);
                Capture(row);
                return Task.CompletedTask;
            }

            public async Task DeleteAsync(Guid id)
            {
                if (await GetAsync(id) is not { } row) return;
                row.TouchUpdatedAt(RoundNow);
                row.DeletedAt = row.UpdatedAt;
                Capture(row);
            }
        }

        private sealed class Measurements(World world) : Store<Measurement>(world, "measurements"), IMeasurementRepository;
        private sealed class Kinds(World world) : Store<OwnMeasureKind>(world, "ownMeasureKinds"), IOwnMeasureKindRepository;
        private sealed class History(World world) : Store<TimelineEntry>(world, "timeline"), ITimelineRepository
        {
            public Task AddAsync(TimelineEntry row)
            {
                row.CreatedBy ??= RoundPerson;
                return SaveAsync(row);
            }
            public Task UpdateAsync(TimelineEntry row)
            {
                row.TouchUpdatedAt(RoundNow);
                Capture(row);
                return Task.CompletedTask;
            }
            public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid id) => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(int count, IReadOnlySet<Guid> subjects, DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) => throw new NotSupportedException();
        }

        private sealed class World
        {
            public List<object> Writes { get; } = [];
            public bool RandomOwnId { get; init; }
            public Dictionary<Guid, Guid> Aliases { get; } = [];
            public void Alias(Guid original) => Aliases.TryAdd(original, Id(901 + Aliases.Count));
            public JsonElement Stable(object value)
            {
                var text = Json(value).GetRawText();
                foreach (var (from, to) in Aliases) text = text.Replace(from.ToString(), to.ToString(), StringComparison.Ordinal);
                return JsonDocument.Parse(text).RootElement.Clone();
            }
        }

        private static JsonElement Entry(bool measured = false, SubjectType subject = SubjectType.Plant) =>
            Json(new { id = EntryId, subjectType = subject, subjectId = SubjectId, occurredAt = Earlier.ToOffset(RoundOffset),
                kind = measured ? "Change" : "Note", @event = measured ? "Measured" : null, text = "Original note",
                createdAt = Earlier, updatedAt = Earlier, future = new { note = "keep" } });
        private static JsonElement Custom(Guid id, string name, bool length = false, bool deleted = false) =>
            Json(new { id, name, isLength = length, createdAt = Earlier, updatedAt = Earlier,
                deletedAt = deleted ? Earlier : (DateTimeOffset?)null, future = new { label = "keep" } });
        private static JsonElement Measure(int id, string? kind, decimal value, Guid? own = null, bool length = false,
            string? label = null, bool deleted = false, int order = 0, Guid? entry = null) =>
            Json(new { id = Id(id), subjectType = "Plant", subjectId = SubjectId, entryId = entry ?? EntryId,
                measuredAt = Earlier.ToOffset(RoundOffset), kind, ownKindId = own, ownKindName = label,
                ownKindIsLength = own.HasValue ? length : (bool?)null, value, createdAt = Earlier,
                updatedAt = Earlier.AddHours(order), deletedAt = deleted ? Earlier : (DateTimeOffset?)null, future = new { note = "keep" } });

        public static async Task Run()
        {
            var cases = new List<Case>();
            async Task Example(string title, string action, MeasureValue[]? values = null, JsonElement[]? measurements = null,
                JsonElement[]? kinds = null, JsonElement? entry = null, string? name = null, bool length = false,
                Guid? ownId = null, CollectionRole role = CollectionRole.Editor, string language = "en", bool collision = false,
                DateOnly? day = null, SubjectType subject = SubjectType.Plant)
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                var w = new World { RandomOwnId = collision };
                var m = new Measurements(w);
                var k = new Kinds(w);
                var t = new History(w);
                var entryRaw = entry ?? Entry();
                t.Seed(entryRaw);
                foreach (var row in measurements ?? []) m.Seed(row);
                foreach (var row in kinds ?? []) k.Seed(row);
                var service = new MeasurementService(m, k, t, new FixedTime(RoundNow, RoundOffset));
                var refused = false;
                Guid? result = null;
                if (!HelperSync.MaySend(action.EndsWith("Kind", StringComparison.Ordinal) ? "ownMeasureKinds" : "measurements",
                        entryRaw, new MemberAccess(RoundPerson, role, false, false))) refused = true;
                else try
                {
                    switch (action)
                    {
                        case "set": await service.SetForEntryAsync(Read<TimelineEntry>(entryRaw), values ?? []); break;
                        case "add": result = (await service.AddMeasuredEntryAsync(subject, SubjectId, values ?? [], day)).Id; break;
                        case "remove": await service.RemoveForEntryAsync(EntryId); break;
                        case "check": await service.CheckAsync(Read<TimelineEntry>(entryRaw), values ?? []); break;
                        case "addKind": result = (await service.AddOwnKindAsync(name!, length)).Id; break;
                        case "renameKind": await service.RenameOwnKindAsync(ownId!.Value, name!); break;
                        case "removeKind": await service.RemoveOwnKindAsync(ownId!.Value); break;
                        default: throw new ArgumentOutOfRangeException(nameof(action));
                    }
                }
                catch (InvalidOperationException) { refused = true; }
                catch (JsonException) { refused = true; }
                cases.Add(new(title, new { action, now = RoundNow, zone = "+01:00", personId = RoundPerson, role, language,
                    entry = entryRaw, subject, subjectId = SubjectId, entryId = EntryId, values = (values ?? []).Select(v =>
                        new { kind = v.Kind?.ToString(), v.OwnKindId, v.Value }).ToArray(),
                    measurements = measurements ?? [], kinds = kinds ?? [], name, length, ownId, day, ids = w.Aliases.Values.ToArray() },
                    w.Stable(new { refused, result, writes = w.Writes })));
            }

            var h = (decimal v) => MeasureValue.Of(MeasureKind.Height, v);
            var leaves = (decimal v) => MeasureValue.Of(MeasureKind.Leaves, v);
            var custom = (decimal v) => MeasureValue.OfOwn(Nodes, v);
            var nodes = Custom(Nodes, "Nodes");
            var height = Measure(1, "Height", 1.1m);
            var count = Measure(2, "Leaves", 2);
            var oldOwn = Measure(3, null, 2, Nodes, label: "Former name");

            await Example("A note gets a height and an integral count.", "set", [h(1.25m), leaves(2)]);
            await Example("The last supplied value wins without changing the order.", "set", [leaves(4), h(12.05m), leaves(7)]);
            await Example("The newest duplicate is edited and obsolete records are deleted.", "set", [h(5)], [height, Measure(4, "Height", 2, order: 2), count]);
            await Example("Equal stamps keep the first duplicate.", "set", [h(1.1m)], [height, Measure(4, "Height", 10)]);
            await Example("An identical value does not rewrite a note.", "set", [h(1.10m)], [height]);
            await Example("An empty list clears known kinds but preserves unknown kinds.", "set", [], [height, Measure(5,"FutureKind",3), count]);
            await Example("A measurement on a different entry stays untouched.", "set", [], [Measure(5, "Height", 3, entry:Id(100))]);
            await Example("Deleted values are not restored by editing a note.", "set", [h(2)], [Measure(5, "Height", 3, deleted:true)]);
            await Example("A changed own kind refreshes the copied name and unit.", "set", [custom(2.35m)], [oldOwn], [Custom(Nodes, "Nodes", true)]);
            await Example("A removed own kind already in the entry keeps its saved unit.", "set", [custom(7)], [oldOwn], [Custom(Nodes, "Nodes", deleted:true)]);
            await Example("A new measurement cannot use a removed kind.", "set", [custom(2)], kinds:[Custom(Nodes,"Nodes",deleted:true)]);
            await Example("A new measurement cannot use a missing kind.", "set", [custom(2)]);
            await Example("A negative value fails before the preceding length is saved.", "set", [h(1.55m), leaves(-1)]);
            await Example("A count cannot have a fraction.", "set", [leaves(2.1m)]);
            await Example("A value needs exactly one kind.", "set", [new MeasureValue(MeasureKind.Height, Nodes, 3)], kinds:[nodes]);
            await Example("A value needs a kind.", "set", [new MeasureValue(null,null,2)]);
            await Example("A very small negative length rounds to zero before validation.", "set", [h(-0.04m)]);
            await Example("A large exact decimal does not pass through floating point.", "set", [h(9007199254740993.25m)]);
            await Example("Measurements require a plant or propagation.", "set", [h(1)], entry:Entry(subject:SubjectType.Pot));
            await Example("A measured entry rewrites its line even if its value is unchanged.", "set", [h(1.1m)], [height], entry:Entry(true));
            await Example("A measured entry cannot lose its last value.", "set", [], [height], entry:Entry(true));
            await Example("A standalone entry uses the current instant and plural names.", "add", [leaves(3),h(2.25m)]);
            await Example("An earlier propagation entry uses noon on the selected day.", "add", [custom(5),leaves(1)], kinds:[nodes], day:RoundDay.AddDays(-2), subject:SubjectType.Propagation);
            await Example("A standalone entry with no measurements is rejected.", "add", []);
            await Example("An unchanged measurement passes a read-only check.", "check", [h(1.1m)], [height]);
            await Example("A missing own kind also fails a read-only check.", "check", [custom(3)]);
            await Example("Removing an entry soft deletes even measurements of a future kind.", "remove", measurements:[Measure(5,"FutureKind",3),height,count]);
            await Example("Removing measurements from an empty entry does nothing.", "remove");
            await Example("An own kind gets a stable id for its trimmed name.", "addKind", name:"  Nodes ", length:true);
            await Example("A translated own kind gets its invariant id.", "addKind", name:"  BladÅrer  ", language:"da");
            await Example("A live duplicate returns its existing id and keeps its unit.", "addKind", kinds:[Custom(Id(32),"NODES")], name:" nodes ", length:true);
            await Example("A deleted holder is restored and keeps its unknown fields.", "addKind", kinds:[Custom(Nodes,"Old",deleted:true)], name:"Nodes",length:true);
            await Example("A renamed holder forces a new random id.", "addKind", kinds:[Custom(Nodes,"Former")], name:"Nodes",collision:true);
            await Example("A blank kind is refused.", "addKind", name:"  ");
            await Example("A Danish built-in cannot be added.", "addKind",name:" højDE ",language:"da");
            await Example("An enum name cannot be added.", "addKind",name:"ROOTlength",language:"da");
            await Example("An English built-in cannot be added.", "addKind",name:"root length");
            await Example("Renaming keeps the id and unknown fields.", "renameKind",kinds:[nodes],ownId:Nodes,name:" Roots ");
            await Example("Renaming to the same spelling writes nothing.", "renameKind",kinds:[nodes],ownId:Nodes,name:" Nodes ");
            await Example("Renaming to another kind's name is refused.", "renameKind",kinds:[nodes,Custom(Id(33),"Roots")],ownId:Nodes,name:" roots ");
            await Example("A blank new name is refused.", "renameKind",kinds:[nodes],ownId:Nodes,name:" ");
            await Example("A built-in new name is refused.", "renameKind",kinds:[nodes],ownId:Nodes,name:"Blade",language:"da");
            await Example("A removed kind cannot be renamed.", "renameKind",kinds:[Custom(Nodes,"Nodes",deleted:true)],ownId:Nodes,name:"new");
            await Example("Removing a kind does not remove its measurements.", "removeKind",kinds:[nodes],measurements:[oldOwn],ownId:Nodes);
            await Example("Removing an absent kind writes nothing.", "removeKind",ownId:Nodes);
            await Example("A restored older count kind keeps the absent default unit absent.", "addKind",
                kinds:[Json(new { id = Nodes, name = "Old", deletedAt = Earlier, updatedAt = Earlier, future = "keep" })], name:"Nodes");
            var skew = JsonNode.Parse(height.GetRawText())!.AsObject();
            skew["updatedAt"] = RoundNow.AddSeconds(42).ToOffset(TimeSpan.FromHours(-5));
            skew["measuredAt"] = Earlier.ToOffset(TimeSpan.FromHours(-5));
            await Example("A changed value copies the entry offset and advances from a fast clock.", "set",
                [h(7)], [Json(skew)]);
            var spelled = JsonNode.Parse(height.GetRawText())!.AsObject();
            foreach (var key in new[] { "entryId", "subjectId", "kind", "value", "updatedAt" })
            {
                var raw = spelled[key]!.DeepClone();
                spelled.Remove(key);
                spelled[char.ToUpperInvariant(key[0]) + key[1..]] = raw;
            }
            await Example("Removing an entry also finds differently cased measurement links.", "remove", measurements:[Json(spelled)]);
            await Example("Editing a differently cased value keeps one key and the unknown field.", "set", [h(3)], [Json(spelled)]);
            var extension = JsonNode.Parse(height.GetRawText())!.AsObject();
            extension["measuredAt"] = Earlier.AddDays(-2);
            extension["meaſuredAt"] = "This is not a measurement field.";
            await Example("Correcting the measurement time leaves an unrelated field with a long s untouched.",
                "set", [h(3)], [Json(extension)]);
            var quoted = JsonNode.Parse(height.GetRawText())!.AsObject();
            quoted["value"] = "2.5";
            await Example("A quoted decimal can be changed to a numeric value.", "set", [h(3)], [Json(quoted)]);
            await Example("An equal quoted decimal is left untouched.", "set", [h(2.5m)], [Json(quoted)]);
            quoted["value"] = "not a decimal";
            await Example("An unreadable quoted decimal prevents the edit.", "set", [h(3)], [Json(quoted)]);
            foreach (var culture in new[] { "da", "en" })
            {
                var eel = Custom(Id(48), "Ål");
                await Example($"Adding Aal with Ål already present follows {culture} collation.", "addKind",
                    kinds:[eel], name:"Aal", language:culture);
                await Example($"Renaming to Aal with Ål already present follows {culture} collation.", "renameKind",
                    kinds:[nodes,eel], ownId:Nodes, name:"Aal", language:culture);
            }
            foreach (var role in new[] { CollectionRole.Helper, CollectionRole.Viewer })
                foreach (var action in new[] { "set", "add", "remove", "addKind", "renameKind", "removeKind" })
                    await Example($"{role} cannot perform {action}.", action, [h(1)], [height], [nodes], name:"Other", ownId:Nodes, role:role);
            Check("measurement-writes.json", "Synthetic writes of MeasurementService. Compare refusals, results, record order and unknown fields. Generated ids follow save order.", cases);
        }
    }
}
