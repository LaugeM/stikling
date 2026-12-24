using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.People;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Own_care_kind_writes_match_the_service() => OwnCareKindExamples.Run();

    private static class OwnCareKindExamples
    {
        private static readonly Guid Own = OwnCareKind.IdFor("Mist");
        private static readonly Guid LogId = Id(101);
        private static readonly DateTimeOffset Old = RoundNow.AddDays(-3);
        // A one-id repository read deserializes only that record, as IndexedDbEntityRepository does.
        private sealed class Kinds(RoundWorld world, JsonElement[] rows) : IOwnCareKindRepository
        {
            private readonly RoundRepo<OwnCareKind> repo = new(world, k => k.Validate());
            public List<JsonElement> Written => repo.Written;

            private void Load(Guid? key)
            {
                foreach (var row in rows)
                {
                    var id = row.GetProperty("id").GetGuid();
                    if ((key is null || key == id) && !repo.Stored.ContainsKey(id))
                        repo.Stored[id] = Read<OwnCareKind>(row);
                }
            }

            public Task<IReadOnlyList<OwnCareKind>> GetStoredAsync()
            {
                Load(null);
                return Task.FromResult<IReadOnlyList<OwnCareKind>>([.. repo.Stored.Values]);
            }
            public Task<IReadOnlyList<OwnCareKind>> GetAllAsync() { Load(null); return repo.GetAllAsync(); }
            public Task<OwnCareKind?> GetAsync(Guid id) { Load(id); return repo.GetAsync(id); }
            public Task DeleteAsync(Guid id) { Load(id); return repo.DeleteAsync(id); }
            public Task SaveAsync(OwnCareKind kind) => repo.SaveAsync(kind);
        }

        // A reclassified log already has its id, even if its first-save timestamp is missing.
        private sealed class Logs(RoundWorld world) : RoundRepo<CareLog>(world,
            l => l.Validate(world.Time.Today()), createdBy: true), ICareLogRepository;

        private static JsonElement Kind(string name = "Mist", string? counts = null, bool history = false,
            bool deleted = false, Guid? id = null) => Json(new { id = id ?? Own, name, countsAs = counts, onHistory = history,
                createdAt = Old, updatedAt = Old, deletedAt = deleted ? Old : (DateTimeOffset?)null, future = new { preserve = 42 } });
        private static JsonElement Log(Guid? id = null, Guid? ownId = null, string kind = "Rotated") =>
            Json(new { id = id ?? LogId, ownKindId = ownId ?? Own, ownKindName = "Former name", plantId = Id(4),
                occurredOn = RoundDay, createdAt = Old, updatedAt = Old, createdBy = RoundPerson, kind, future = new { n = 1 } });
        private static JsonElement With(JsonElement raw, string key, object? value)
        {
            var node = JsonNode.Parse(raw.GetRawText())!.AsObject();
            node[key] = JsonNode.Parse(Json(value).GetRawText());
            return Json(node);
        }

        // Apply only the fields changed by the service, retaining the raw spelling and extensions of an edit.
        private static JsonElement Changes<T>(JsonElement saved, JsonElement[] original) where T : Entity
        {
            var id = saved.GetProperty("id").GetGuid();
            var old = original.FirstOrDefault(x => x.GetProperty("id").GetGuid() == id);
            if (old.ValueKind == JsonValueKind.Undefined) return saved;
            var raw = JsonNode.Parse(old.GetRawText())!.AsObject();
            var before = JsonNode.Parse(Json(Read<T>(old)).GetRawText())!.AsObject();
            foreach (var (key, value) in JsonNode.Parse(saved.GetRawText())!.AsObject())
            {
                if (PreserveSyncStamp(raw, key, before[key], value)) continue;
                if (JsonNode.DeepEquals(value, before[key])) continue;
                var names = raw.Select(p => p.Key).Where(k => k.Equals(key, StringComparison.OrdinalIgnoreCase)).ToList();
                foreach (var shadow in names.SkipLast(1)) raw.Remove(shadow);
                raw[names.LastOrDefault() ?? key] = value?.DeepClone();
            }
            return Json(raw);
        }

        internal static async Task Run()
        {
            var cases = new List<Case>();
            async Task Example(string title, string action, string? name = null, CareKind? countsAs = null,
                bool flag = false, JsonElement[]? kinds = null, JsonElement[]? logs = null, Guid? key = null,
                string culture = "en", CollectionRole role = CollectionRole.Editor, bool collision = false)
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(culture);
                kinds ??= [Kind()]; logs ??= [];
                key ??= Own;
                var stored = Json(new { ownCareKinds = kinds, careLogs = logs });
                var ids = Enumerable.Range(810, 12).Select(Id).ToArray();
                var w = new RoundWorld(RoundPerson, ids, Json(new { }));
                var kr = new Kinds(w, kinds);
                var lr = new Logs(w);
                var access = new MemberAccess(RoundPerson, role, false, false);
                object? result = null;
                Guid? random = null;
                var refused = false;
                try
                {
                    if (action == "counts" && flag)
                        foreach (var l in logs.Select(Read<CareLog>)) lr.Stored[l.Id] = l;
                    var service = new OwnCareKindService(kr, lr);
                    if (!HelperSync.MaySend("ownCareKinds", Json(new {}), access))
                        throw new InvalidOperationException();
                    switch (action)
                    {
                        case "add":
                            var selected = await service.AddAsync(name!, countsAs, flag);
                            if (collision) random = selected.Id;
                            result = selected.Id;
                            break;
                        case "rename": await service.RenameAsync(key.Value, name!); break;
                        case "history": await service.SetOnHistoryAsync(key.Value, flag); break;
                        case "counts": result = await service.SetCountsAsAsync(key.Value, countsAs, flag); break;
                        case "remove": await service.RemoveAsync(key.Value); break;
                        default: throw new InvalidOperationException();
                    }
                    if (lr.Written.Any(r => !HelperSync.MaySend("careLogs", r, access))) refused = true;
                }
                catch (InvalidOperationException) { refused = true; }
                catch (JsonException) { refused = true; }
                var expected = Json(new { refused, result = refused ? null : result,
                    ownCareKinds = refused ? [] : kr.Written.Select(v => Changes<OwnCareKind>(v, kinds)).ToArray(),
                    careLogs = refused ? [] : lr.Written.Select(v => Changes<CareLog>(v, logs)).ToArray() });
                if (random is {} allocated)
                    expected = JsonDocument.Parse(expected.GetRawText().Replace(allocated.ToString(), ids[0].ToString())).RootElement.Clone();
                cases.Add(new(title, new { action, name, countsAs = countsAs?.ToString(), flag, stored, kindId = key, culture, role,
                    ids, now = RoundNow, person = RoundPerson }, expected));
            }
            await Example("A new name has its own stable id.", "add", "  Mist  ", kinds: []);
            await Example("A new feed kind shows its entries.", "add", " Foliar ", CareKind.Fertilised, true, kinds: []);
            await Example("A duplicate name keeps its existing settings.", "add", " mist ", CareKind.Watered, true);
            await Example("A deleted name restores the same row.", "add", "Mist", CareKind.Fertilised, true, [Kind(deleted: true)]);
            await Example("A renamed holder leads to a fresh id.", "add", "Mist", kinds: [Kind("Other")], collision: true);
            await Example("Danish names share a kind.", "add", "Aal", kinds: [Kind("Ål")], culture: "da");
            await Example("English names remain distinct.", "add", "Aal", kinds: [Kind("Ål")]);
            await Example("An empty name is refused.", "add", "\u0085");
            await Example("A kind cannot count as a prune.", "add", "Mist", CareKind.Pruned);
            await Example("A name changes without losing extensions.", "rename", "  Dew ");
            await Example("Renaming to the same name writes nothing.", "rename", "Mist");
            await Example("The last spelling of the name is edited.", "rename", "New", kinds: [With(Kind(), "Name", "Former")]);
            await Example("A case-only rename changes the displayed name.", "rename", "MIST");
            await Example("A name in use cannot be used again.", "rename", "other", kinds: [Kind(), Kind("Other", id: Id(6))]);
            await Example("A missing kind cannot be renamed.", "rename", "Mist", kinds: []);
            await Example("A blank rename is refused.", "rename", " ");
            await Example("A history toggle keeps other fields.", "history", flag: true);
            await Example("An unchanged toggle writes nothing.", "history");
            await Example("A deleted kind cannot be toggled.", "history", kinds: [Kind(deleted: true)]);
            await Example("Only future entries change by default.", "counts", countsAs: CareKind.Watered, logs: [Log()]);
            await Example("Matching entries are changed without losing their former names.", "counts", countsAs: CareKind.Watered, flag: true,
                logs: [Log(), Log(Id(102), Id(2)), Log(Id(103), kind: "Watered"), With(Log(Id(104)), "deletedAt", Old)]);
            await Example("A kind already set can still change its earlier entries.", "counts", flag: true, logs: [Log(kind: "Fertilised")]);
            await Example("Only valid rewritten entries change.", "counts", flag: true, logs: [Log(kind: "Fertilised"),
                With(Log(Id(102), kind: "Fertilised"), "waterLitres", "0.5"), With(Log(Id(103), kind: "Fertilised"), "moisture", "6")]);
            await Example("An unknown related id cannot silently skip an entry.", "counts", countsAs: CareKind.Watered, flag: true,
                logs: [With(Log(), "OwnKindId", "not-a-guid")]);
            await Example("The last casing of the entry kind wins.", "counts", countsAs: CareKind.Watered, flag: true,
                logs: [With(Log(), "Kind", "fertilised")]);
            await Example("Precise pH above fourteen cannot be kept on a feed.", "counts", countsAs: CareKind.Fertilised, flag: true,
                logs: [With(Log(), "ph", "14.00000000000000001")]);
            await Example("A helper cannot alter kind settings.", "history", flag: true, role: CollectionRole.Helper);
            await Example("A viewer cannot remove a kind.", "remove", role: CollectionRole.Viewer);
            await Example("A live kind is removed without touching its entries.", "remove", logs: [Log()]);
            await Example("Removing a kind twice writes nothing.", "remove", kinds: [Kind(deleted: true)]);
            await Example("An unknown kind cannot be reclassified.", "counts", countsAs: CareKind.Fertilised, kinds: []);
            await Example("An invalid counts-as value is refused.", "counts", countsAs: CareKind.Pruned);
            await Example("A restored name keeps its stored casing and extensions.", "add", "Mist", kinds: [With(Kind(deleted: true), "DeletedAt", Old)]);
            await Example("An unreadable toggle makes the record unreadable.", "rename", "New", kinds: [With(Kind(), "OnHistory", "true")]);
            await Example("A numeric kind can be rewritten.", "counts", countsAs: CareKind.Watered, flag: true, logs: [With(Log(), "Kind", 123)]);
            await Example("Quoted and exact values stay in their original form.", "counts", countsAs: CareKind.Fertilised, flag: true,
                logs: [With(With(Log(), "waterLitres", "2.50"), "ph", "13.99999999999999999999")]);
            await Example("A quoted product dose remains unchanged after a reclassification.", "counts", countsAs: CareKind.Fertilised,
                flag: true, logs: [With(Log(), "Products", new[] {new { Name = "Feed", Amount = "2.50", unit = "gRaMs", Extra = 4 }})]);
            await Example("An invalid product dose is refused before the writes.", "counts", countsAs: CareKind.Fertilised, flag: true,
                logs: [Log(), With(Log(Id(104)), "Products", new[] {new { Name = "Feed", Amount = "bad" }})]);
            await Example("Another spelling of the own id identifies the same kind.", "counts", countsAs: CareKind.Watered,
                flag: true, logs: [With(Log(), "OwnKindId", Own.ToString().ToUpperInvariant())]);
            await Example("Future logs that would be saved refuse the action.", "counts", countsAs: CareKind.Watered,
                flag: true, logs: [With(Log(), "OccurredOn", RoundDay.AddDays(1))]);
            await Example("A name with the registry's special dotted I keeps the same id.", "add", "İğne", kinds: []);
            await Example("A first save stamps the existing log without replacing its id.", "counts", countsAs: CareKind.Watered,
                flag: true, logs: [With(With(Log(), "createdAt", default(DateTimeOffset)), "createdBy", null)]);
            await Example("A future unknown kind can be reset to count as watering.", "counts", countsAs: CareKind.Watered,
                kinds: [With(Kind(), "CountsAs", 105)]);
            await Example("Resetting a legacy rotated setting need not add a calculated log kind.", "counts",
                kinds: [With(Kind(), "CountsAs", "Rotated")]);
            var otherUnknown = With(Kind("Other", id: Id(6)), "countsAs", "FutureKind");
            await Example("An unreadable separate kind does not block a toggle.", "history", flag: true, kinds: [Kind(), otherUnknown]);
            await Example("An unreadable separate kind does not block a removal.", "remove", kinds: [Kind(), otherUnknown]);
            await Example("An unreadable separate kind does not block a targeted reclassification.", "counts", countsAs: CareKind.Watered,
                kinds: [Kind(), otherUnknown]);
            await Example("A same-name rename does not read other kinds.", "rename", "Mist", kinds: [Kind(), otherUnknown]);
            await Example("A changed name must read every kind in the name lookup.", "rename", "New", kinds: [Kind(), otherUnknown]);
            await Example("An unreadable target kind still blocks a toggle.", "history", flag: true, kinds: [With(Kind(), "countsAs", "FutureKind")]);
            foreach (var unit in new[] {"Grams, Drops", "3"})
                await Example($"Dose unit {unit} is a valid unnamed enum value.", "counts", countsAs: CareKind.Fertilised, flag: true,
                    logs: [With(Log(), "products", new[] {new { name = "Feed", unit }})]);
            await Example("An Arabic-Indic digit is not an enum integer.", "counts", countsAs: CareKind.Watered, flag: true,
                logs: [Log(), With(Log(Id(104)), "kind", "٠")]);
            await Example("An ASCII zero names an existing watering.", "counts", countsAs: CareKind.Watered, flag: true,
                logs: [With(Log(), "kind", "0")]);
            await Example("A quoted non-ASCII moisture number cannot be read.", "counts", countsAs: CareKind.Watered, flag: true,
                logs: [Log(), With(Log(Id(104)), "moisture", "٢")]);
            Check("own-care-kind-writes.json", "Compare own care kinds and the logs they reclassify against the C# service.", cases);
        }
    }
}
