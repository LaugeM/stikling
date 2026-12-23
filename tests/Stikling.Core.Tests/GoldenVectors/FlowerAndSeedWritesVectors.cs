using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Crosses;
using Stikling.Core.Flowering;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Flower_and_seed_writes_match_the_services() => FlowerAndSeed.Run();

    private static class FlowerAndSeed
    {
        private static readonly FixedTime Clock = new(RoundNow, TimeSpan.FromHours(1));
        private static readonly DateOnly Day = Clock.Today();
        private static readonly DateTimeOffset Before = RoundNow.AddDays(-1);
        private static JsonObject Node(object value) => (JsonObject)JsonNode.Parse(Json(value).GetRawText())!;
        private static JsonObject Patch(JsonObject row, JsonObject patch)
        {
            var copy = (JsonObject)row.DeepClone();
            foreach (var (key, value) in patch)
            {
                var spelling = copy.Select(pair => pair.Key)
                    .LastOrDefault(k => k.Equals(key, StringComparison.OrdinalIgnoreCase)) ?? key;
                copy[spelling] = value?.DeepClone();
            }
            return copy;
        }

        private static JsonObject Rename(JsonObject row, string oldName, string newName)
        {
            var result = new JsonObject();
            foreach (var (k, v) in row) result[k == oldName ? newName : k] = v?.DeepClone();
            return result;
        }

        // Keep the raw row on edit, applying only differences visible to the C# model.
        private class Store<T>(World world, string kind, Func<T, IReadOnlyList<string>> check) : IRepository<T> where T : Entity
        {
            private readonly Dictionary<Guid, JsonObject> rows = [];
            // Preserve explicit IDs by default. Opt in only for forms or services known to allocate random IDs.
            public bool NormalizeRandomIds { get; set; }
            public void Seed(JsonObject row) => rows[Guid.Parse(row["id"]!.GetValue<string>())] = row;
            private static T Parse(JsonObject row) => Read<T>(Json(row));
            public Task<IReadOnlyList<T>> GetAllAsync() =>
                Task.FromResult<IReadOnlyList<T>>(rows.Values.Select(Parse).Where(x => !x.IsDeleted).ToList());
            public Task<T?> GetAsync(Guid id) =>
                Task.FromResult(rows.TryGetValue(id, out var r) && Parse(r) is { IsDeleted: false } value ? value : null);

            private void Capture(T item)
            {
                var after = Node(item);
                if (rows.TryGetValue(item.Id, out var row))
                {
                    var before = Node(Parse(row));
                    var changed = new JsonObject();
                    foreach (var (key, value) in after)
                        if (!JsonNode.DeepEquals(before[key], value)) changed[key] = value?.DeepClone();
                    after = Patch(row, changed);
                }
                rows[item.Id] = after;
                world.Writes.Add(new { kind, record = after });
            }

            public Task SaveAsync(T item)
            {
                if (check(item).Count != 0) throw new InvalidOperationException();
                if (NormalizeRandomIds && !rows.ContainsKey(item.Id)) item.Id = world.NextId();
                if (item.CreatedAt == default) item.CreatedAt = RoundNow;
                item.TouchUpdatedAt(RoundNow);
                Capture(item);
                return Task.CompletedTask;
            }
            public async Task DeleteAsync(Guid id)
            {
                if (await GetAsync(id) is not { } item) return;
                item.TouchUpdatedAt(RoundNow);
                item.DeletedAt = item.UpdatedAt;
                Capture(item);
            }
        }

        private sealed class Marks(World w) : Store<FloweringMark>(w, "floweringMarks", x => x.Validate(Day)), IFloweringMarkRepository;
        private sealed class Crosses(World w) : Store<Cross>(w, "crosses", x => x.Validate(Day)), ICrossRepository;
        private sealed class Lots(World w) : Store<SeedLot>(w, "seedLots", x => x.Validate(Day)), ISeedLotRepository;
        private sealed class Tests(World w) : Store<GerminationTest>(w, "germinationTests", x => x.Validate(Day)), IGerminationTestRepository;
        private sealed class Pollens(World w) : Store<Pollen>(w, "pollen", x => x.Validate(Day)), IPollenRepository;
        private sealed class Timeline(World w) : Store<TimelineEntry>(w, "timeline", _ => []), ITimelineRepository
        {
            public Task AddAsync(TimelineEntry e) { e.CreatedBy ??= RoundPerson; return SaveAsync(e); }
            public Task UpdateAsync(TimelineEntry e) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid id) => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(int count, IReadOnlySet<Guid> subjects, DateTimeOffset since, IReadOnlySet<Guid>? photos = null) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) => throw new NotSupportedException();
        }

        private sealed class World
        {
            public List<object> Writes { get; } = [];
            public List<Guid> Ids { get; } = [];
            public Guid NextId() { var id = Id(901 + Ids.Count); Ids.Add(id); return id; }
        }

        public static async Task Run()
        {
            var cases = new List<Case>();
            var sampleId = Id(800);
            var plant = Node(new { id = Id(801), future = new { preserve = true } });
            var member = (CollectionRole role) => new MemberAccess(RoundPerson, role, false, false);
            var past = Day.AddDays(-2);
            var tomorrow = Day.AddDays(1);
            foreach (var scenario in new[] { "known parent", "unidentified species", "missing parent", "existing lot", "deleted lot",
                "numeric qualifier", "lowercase qualifier", "quoted numeric qualifier" })
            {
                var w = new World();
                var parents = new FakePlantRepository();
                var pod = Node(new { id = Id(801), genus = "Hoya", species = "carnosa",
                    nameQualifier = scenario == "unidentified species" ? "Sp" : null });
                if (scenario == "numeric qualifier") pod["nameQualifier"] = 2;
                if (scenario == "lowercase qualifier") pod["nameQualifier"] = "sp";
                if (scenario == "quoted numeric qualifier") pod["nameQualifier"] = "2";
                if (scenario != "missing parent") parents.Plants[Id(801)] = Read<Plant>(Json(pod));
                var cross = Node(new { id = Id(805), podParentPlantId = Id(801), seedRipeOn = past,
                    seedAmount = 1.25m, seedAmountUnit = "Grams", seedAmountIsAbout = true });
                var lots = new Lots(w);
                var stable = CrossService.LotIdFor(Id(805));
                var prev = scenario is "existing lot" or "deleted lot" ? Node(new { id = stable, genus = "Keep my edit",
                    note = "old note", future = 1, updatedAt = Before, createdAt = Before,
                    deletedAt = scenario == "deleted lot" ? Before : (DateTimeOffset?)null }) : null;
                if (prev != null) lots.Seed(prev);
                var service = new CrossService(new Crosses(w), lots, new Tests(w), parents, new FakePropagationRepository());
                var lot = await service.LotFromCrossAsync(Read<Cross>(Json(cross)));
                Assert.Equal(stable, lot.Id);
                await service.SaveLotAsync(lot);
                cases.Add(new Case("lot from cross: " + scenario, new { kind = "seedLots", action = "lotFromCross",
                    fields = new { }, row = prev, cross, plant = scenario == "missing parent" ? null : pod,
                    role = CollectionRole.Editor, ids = w.Ids, now = RoundNow, person = RoundPerson },
                    new { refused = false, writes = w.Writes }));
            }
            foreach (var kind in new[] { "crosses", "seedLots", "germinationTests", "pollen" })
            {
                var valid = kind switch
                {
                    "crosses" => Node(new { podParentName = "Pod", pollenParentName = "Pollen", pollinatedOn = past, method = "Brush", flowersPollinated = 2, seedAmount = 10.50m, seedAmountUnit = "Grams", seedAmountIsAbout = true }),
                    "seedLots" => Node(new { genus = "Hoya", collectedOn = past, source = "Swap", amount = 9.25m, amountUnit = "Grams" }),
                    "germinationTests" => Node(new { seedLotId = Id(811), testedOn = past, sown = 8, cameUp = 5, note = "First" }),
                    _ => Node(new { fromName = "Kitchen plant", collectedOn = past, keptIn = "Freezer", amount = "One vial" })
                };
                var row = Patch(valid, Node(new { id = sampleId, createdAt = Before, updatedAt = Before, future = new { keep = new[] { 1, 2 } } }));
                async Task Example(string name, string action, object? fields, JsonObject? stored = null, CollectionRole role = CollectionRole.Editor)
                {
                    var w = new World();
                    var crosses = new Crosses(w); var lots = new Lots(w); var tests = new Tests(w); var pollen = new Pollens(w);
                    var cs = new CrossService(crosses, lots, tests, new FakePlantRepository(), new FakePropagationRepository());
                    var ps = new PollenService(pollen, new FakePlantRepository());
                    var patch = fields == null ? new JsonObject() : Node(fields);
                    var form = Patch(stored ?? new JsonObject(), patch);
                    var refused = !HelperSync.MaySend(kind, Json(form), member(role));
                    async Task Act<T>(Store<T> repo, Func<T, Task> save, Func<Guid, Task> delete) where T : Entity
                    {
                        if (stored != null) repo.Seed(stored);
                        else repo.NormalizeRandomIds = !form.ContainsKey("id");
                        if (action == "delete") await delete(sampleId);
                        else await save(Read<T>(Json(form)));
                    }
                    if (!refused)
                    {
                        try
                        {
                            switch (kind)
                            {
                                case "crosses": await Act(crosses, cs.SaveAsync, cs.DeleteAsync); break;
                                case "seedLots": await Act(lots, cs.SaveLotAsync, cs.DeleteLotAsync); break;
                                case "germinationTests": await Act(tests, cs.SaveGerminationTestAsync, cs.DeleteGerminationTestAsync); break;
                                default: await Act(pollen, ps.SaveAsync, ps.DeleteAsync); break;
                            }
                        }
                        catch (InvalidOperationException) { refused = true; }
                        catch (JsonException) { refused = true; }
                    }
                    cases.Add(new Case(kind + ": " + name,
                        new { kind, action, fields = patch, row = stored, role, ids = w.Ids, now = RoundNow, person = RoundPerson },
                        new { refused, writes = w.Writes }));
                }
                await Example("Create a valid record", "save", valid);
                await Example("Edit only the note", "save", new { note = "Kept on the shelf" }, row);
                await Example("Clear the note explicitly", "save", new { note = (string?)null }, Patch(row, Node(new { note = "Before" })));
                await Example("No changed fields with a clock ahead", "save", null, Patch(row, Node(new { updatedAt = RoundNow.AddMinutes(2).ToOffset(TimeSpan.FromHours(3)) })));
                await Example("Delete a record", "delete", null, row);
                await Example("Delete a missing record", "delete", null);
                await Example("Delete twice", "delete", null, Patch(row, Node(new { deletedAt = Before })));
                await Example("A viewer cannot edit", "save", null, row, CollectionRole.Viewer);
                await Example("A helper cannot delete", "delete", null, row, CollectionRole.Helper);
                var caseVaried = Rename(Rename(Rename(row, "createdAt", "CreatedAt"), "updatedAt", "UpdatedAt"),
                    valid.First().Key, valid.First().Key.ToUpperInvariant());
                await Example("Note edit reads case-varied source fields and timestamps", "save", new { note = "Checked" }, caseVaried);
                await Example("A case-varied tombstone remains deleted", "delete", null,
                    Rename(Patch(caseVaried, Node(new { deletedAt = Before })), "deletedAt", "DeletedAt"));
                if (kind is "crosses" or "seedLots")
                {
                    var key = kind == "crosses" ? "seedAmount" : "amount";
                    foreach (var value in new[] { "+5", ".5", "5.", "0005", "5.0", "05.0e+1", "5x", ".", " 5", "1,5", "5e" })
                    {
                        var changed = new JsonObject { [key] = value };
                        await Example("Parse quoted amount " + value, "save", changed, row);
                        if (value is "+5" or ".5" or "5." or "0005")
                            await Example("Leave stored amount " + value + " alone on note edit", "save",
                                new { note = "Checked" }, Patch(row, changed));
                    }
                }
                switch (kind)
                {
                    case "crosses":
                        await Example("Both parents are needed", "save", new { podParentName = "  " }, row);
                        await Example("The ripe day cannot precede pollination", "save", new { seedRipeOn = past.AddDays(-1) }, row);
                        await Example("The pollination day cannot be in the future", "save", new { pollinatedOn = tomorrow }, row);
                        await Example("One flower is the minimum", "save", new { flowersPollinated = 0 }, row);
                        await Example("The pod count has a maximum", "save", new { podsSet = 100001 }, row);
                        await Example("The seed amount cannot be zero", "save", new { seedAmount = 0 }, row);
                        break;
                    case "seedLots":
                        await Example("The lot needs a name, seller, source or cross", "save", new { genus = "", source = (string?)null }, row);
                        await Example("The lot accepts the maximum", "save", new { amount = 1000000m }, row);
                        await Example("Reject even slightly more than the maximum", "save", new { amount = 1000000.00000000000000000001m }, row);
                        await Example("A future collection is refused", "save", new { collectedOn = tomorrow }, row);
                        break;
                    case "germinationTests":
                        await Example("A retest is a new independent record", "save", new { seedLotId = Id(811), testedOn = Day, sown = 8, cameUp = 0 });
                        await Example("A lot is required", "save", new { seedLotId = Guid.Empty }, row);
                        await Example("The count cannot exceed the number sown", "save", new { cameUp = 9 }, row);
                        await Example("At least one seed must be sown", "save", new { cameUp = 0, sown = 0 }, row);
                        await Example("Future readings are refused", "save", new { testedOn = tomorrow }, row);
                        break;
                    default:
                        await Example("A source is required", "save", new { fromName = " " }, row);
                        await Example("Reject an amount with more than 80 code units", "save", new { amount = new string('a', 81) }, row);
                        await Example("The used-up day must not be earlier", "save", new { usedUpOn = past.AddDays(-1) }, row);
                        await Example("Future collection is refused", "save", new { collectedOn = tomorrow }, row);
                        break;
                }
            }

            async Task Flower(string name, string action, object fields, CollectionRole role = CollectionRole.Editor,
                bool withMark = false, bool withEntry = false, bool upperLink = false)
            {
                var w = new World();
                var marks = new Marks(w) { NormalizeRandomIds = true };
                var entries = new Timeline(w) { NormalizeRandomIds = true };
                var service = new FloweringService(marks, entries, Clock);
                var input = Json(fields);
                string? Text(string key) => input.TryGetProperty(key, out var p) ? p.GetString() : null;
                LooseDate? Loose(string key) => LooseDate.TryParse(Text(key), out var d) ? d : null;
                var stage = Enum.Parse<FloweringStage>(Text("stage") ?? "Buds");
                var target = Read<Plant>(Json(plant));
                JsonObject? row = withMark ? Node(new { id = sampleId, plantId = target.Id, on = "2024", stage = "Buds",
                    timelineEntryId = (Guid?)(Text("linked") != null ? Id(802) : null), future = new { nested = true }, updatedAt = Before }) : null;
                JsonObject? linked = withEntry ? Node(new { id = Id(802), subjectId = target.Id, kind = "Change", updatedAt = Before, future = "keep" }) : null;
                if (upperLink && row != null) row = Rename(row, "timelineEntryId", "TimelineEntryId");
                if (row != null) marks.Seed(row);
                if (linked != null) entries.Seed(linked);
                var refused = !HelperSync.MaySend("floweringMarks", Json(plant), member(role));
                if (!refused)
                {
                    try
                    {
                        switch (action)
                        {
                            case "mark": await service.MarkAsync(target, stage, DateOnly.Parse(Text("day")!)); break;
                            case "still": await service.StillAsync(target, stage); break;
                            case "past": await service.AddPastAsync(target, Loose("buds"), Loose("flower")!, Loose("until")); break;
                            default: await service.RemoveAsync(Read<FloweringMark>(Json(row))); break;
                        }
                    }
                    catch (InvalidOperationException) { refused = true; }
                }
                cases.Add(new Case(name, new { kind = "floweringMarks", action, fields, row, linked, plant, role, ids = w.Ids, now = RoundNow, person = RoundPerson },
                    new { refused, writes = w.Writes }));
            }
            foreach (var stage in new[] { "Buds", "InFlower", "Done" })
                await Flower("Mark " + stage + " on an earlier day", "mark", new { stage, day = past });
            await Flower("A mark today uses the current local time", "mark", new { day = Day });
            await Flower("No marks in the future", "mark", new { day = tomorrow });
            await Flower("A confirmation has no history entry", "still", new { stage = "InFlower" });
            await Flower("Only the flower month is known", "past", new { flower = "2025-07" });
            await Flower("Three ordered marks preserve date precision", "past", new { buds = "2025", flower = "2025-02", until = "2025-03-01" });
            await Flower("The end can equal the flower start", "past", new { flower = "2024", until = "2024-01" });
            await Flower("Reject buds after flowers", "past", new { buds = "2025-04", flower = "2024" });
            await Flower("Reject end before flowers", "past", new { flower = "2024-10", until = "2024" });
            await Flower("Reject a future end", "past", new { flower = "2024", until = "2027" });
            await Flower("Remove a linked line too", "remove", new { linked = "yes" }, withMark: true, withEntry: true);
            await Flower("A linked line with a capitalized reference is also removed", "remove", new { linked = "yes" }, withMark: true, withEntry: true, upperLink: true);
            await Flower("The linked line is already gone", "remove", new { linked = "yes" }, withMark: true);
            await Flower("Removing a past mark needs no line", "remove", new { }, withMark: true);
            foreach (var action in new[] { "mark", "still", "past", "remove" })
                await Flower("A helper cannot " + action, action, new { day = Day, flower = "2024" }, CollectionRole.Helper, withMark: true);
            Check("flower-and-seed-writes.json", "Synthetic writes from FloweringService, CrossService and PollenService. All dates use UTC+01:00.", cases);
        }
    }
}
