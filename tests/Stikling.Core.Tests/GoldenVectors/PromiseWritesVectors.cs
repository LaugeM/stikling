using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Promises;
using Stikling.Core.Propagations;
using Stikling.Core.Settings;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Promise_writes_match_the_service() => PromiseExamples.Run();

    private static class PromiseExamples
    {
        private sealed class Promises(RoundWorld w) : RoundRepo<Promise>(w, p => p.Validate(RoundDay)), IPromiseRepository;
        private sealed class Settings(RoundWorld w) : RoundRepo<UserSettings>(w, _ => []), ISettingsRepository;
        private sealed class Batches(RoundWorld w, IReadOnlyList<JsonElement> rows) : RoundRepo<Propagation>(w, p => p.Validate(RoundDay)), IPropagationRepository
        {
            // Read the wire record inside the service call, as the real repository does.
            Task<Propagation?> IRepository<Propagation>.GetAsync(Guid id)
            {
                if (Stored.ContainsKey(id)) return GetAsync(id);
                var raw = rows.FirstOrDefault(r => r.GetProperty("id").GetGuid() == id);
                if (raw.ValueKind == JsonValueKind.Undefined) return Task.FromResult<Propagation?>(null);
                var item = Read<Propagation>(raw);
                return Task.FromResult(item.IsDeleted ? null : item);
            }

            public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(Stored.TryGetValue(id, out var p) && p.IsDeleted);
        }

        private sealed class Plants(RoundWorld w) : IPlantRepository
        {
            public Task<IReadOnlyList<Plant>> GetAllAsync() => w.Plants.GetAllAsync();
            public Task<Plant?> GetAsync(Guid id) => w.Plants.GetAsync(id);
            public Task<bool> IsDeletedAsync(Guid id) => w.Plants.IsDeletedAsync(id);
            public Task DeleteAsync(Guid id) => w.Plants.DeleteAsync(id);
            public Task SaveAsync(Plant plant)
            {
                if (plant.Validate(RoundDay).Count > 0) throw new InvalidOperationException("The plant is invalid.");
                return w.Plants.SaveAsync(plant);
            }
        }

        private static readonly DateTimeOffset Old = RoundNow.AddDays(-2);
        private static JsonElement Row(object data) => Json(data);
        private static JsonElement Change(JsonElement original, object changes)
        {
            var node = JsonNode.Parse(original.GetRawText())!.AsObject();
            foreach (var field in Json(changes).EnumerateObject())
                node[field.Name] = JsonNode.Parse(field.Value.GetRawText());
            return JsonSerializer.SerializeToElement(node);
        }

        public static async Task Run()
        {
            var cases = new List<Case>();
            async Task Example(string name, string action, string type = "SeedLot", object? subjectChange = null,
                object? copyChange = null, object? storedChange = null, object? other = null,
                string state = "Reserved", bool missing = false, bool stripped = false, bool? setting = null, bool savedSettings = false,
                bool sold = false, bool companion = false, bool badCompanion = false, bool partial = false, CollectionRole role = CollectionRole.Editor, bool refused = false, object? wireChange = null)
            {
                var old = Row(new { id = Id(101), of = type, subjectId = Id(21), to = "Rae", count = (int?)null,
                    price = 12.75m, state = "Asked", madeOn = RoundDay.AddDays(-2), createdAt = Old, updatedAt = Old,
                    future = new { preserve = true } });
                if (storedChange != null) old = Change(old, storedChange);
                var draft = copyChange == null ? old : Change(old, copyChange);
                // The server keeps only the id and the dates of a deleted record
                if (stripped)
                    old = Row(new { id = Id(101), createdAt = Old, updatedAt = Old.AddHours(1), deletedAt = Old.AddHours(1) });
                var existing = action == "create" || (missing && action == "delete") ? new List<JsonElement>() : [old];
                if (other != null) existing.Add(Change(old, other));
                var rawSubject = Row(new { id = Id(21), createdAt = Old, updatedAt = Old, future = "unchanged" });
                if (subjectChange != null) rawSubject = Change(rawSubject, subjectChange);
                JsonElement[] plants = [], batches = [], lots = [], kept = [];
                if (!missing) switch (type)
                {
                    case "Plant":
                        plants = [Json(Read<Plant>(Change(rawSubject, new { nickname = "Test plant" })))];
                        if (companion)
                            plants = [.. plants, Json(Read<Plant>(Change(plants[0],
                                new { id = Id(22), nickname = "Companion", pottedWithPlantId = Id(21), count = badCompanion ? 0 : 1 })))];
                        break;
                    case "Propagation":
                        batches = [Json(Read<Propagation>(Change(rawSubject, new { nickname = "Test batch", startedOn = rawSubject.TryGetProperty("futureStart", out _) ? RoundDay.AddDays(1) : RoundDay.AddDays(-10) })))];
                        if (wireChange != null) batches[0] = Change(batches[0], wireChange);
                        break;
                    case "SeedLot": lots = [rawSubject]; break;
                    case "Pollen": kept = [rawSubject]; break;
                }
                var settings = savedSettings ? Row(new { id = UserSettings.SettingsId, promisesOnToday = setting,
                    futureSetting = "keep", updatedAt = Old, createdAt = Old }) : (JsonElement?)null;
                var ids = Enumerable.Range(301, 10).Select(Id).ToArray();
                var w = new RoundWorld(RoundPerson, ids, Json(new { plants }));
                var promises = new Promises(w);
                foreach (var row in existing.Select(Read<Promise>)) promises.Stored.Add(row.Id, row);
                var prop = new Batches(w, batches);
                var seeds = new FakeSeedLotRepository();
                foreach (var row in lots.Select(Read<SeedLot>)) seeds.Lots.Add(row.Id, row);
                var pollen = new FakePollenRepository();
                foreach (var row in kept.Select(Read<Pollen>)) pollen.Pollen.Add(row.Id, row);
                var prefs = new Settings(w);
                if (settings is {} saved) prefs.Stored.Add(UserSettings.SettingsId, Read<UserSettings>(saved));
                var service = new PromiseService(promises, prop, new Plants(w), seeds, pollen, w.Timeline,
                    new FakePropagationCareLogRepository(), w.CareLogs, new FakePhotoRepository(), new SettingsService(prefs), w.Time);
                var copy = Read<Promise>(draft);
                if (action == "create") copy.CreatedAt = copy.UpdatedAt = default;
                var rejected = false;
                var savedPart = false;
                try
                {
                    if (!HelperSync.MaySend("promises", draft, new MemberAccess(RoundPerson, role, false, false)))
                        throw new InvalidOperationException();
                    switch (action)
                    {
                        case "create": case "edit": await service.SaveAsync(copy); break;
                        case "setState": await service.SetStateAsync(copy, Enum.Parse<PromiseState>(state)); break;
                        case "handOver": await service.HandOverAsync(copy, sold, e => e switch { PlantStatus.Active => "In collection", PlantStatus.GivenAway => "Given away", _ => e.ToString() }); break;
                        case "delete": await service.DeleteAsync(copy.Id); break;
                        default: throw new NotSupportedException(action);
                    }
                }
                catch (JsonException) when (wireChange != null) { rejected = true; }
                catch (PartlySavedException) { savedPart = true; }
                catch (Exception e) when (e is ArgumentException or InvalidOperationException) { rejected = true; }
                Assert.True(rejected == refused && partial == savedPart, name);

                if (rejected)
                {
                    Assert.Empty(promises.Written);
                    Assert.Empty(prop.Written);
                    Assert.Empty(w.Timeline.Written);
                }

                // A stored row is patched, never replaced by a lossy serialization of an older model.
                JsonElement[] Applied<T>(IEnumerable<JsonElement> before, List<JsonElement> written) where T : Entity
                {
                    var current = before.ToDictionary(r => r.GetProperty("id").GetGuid());
                    return written.Select(after =>
                    {
                        var id = after.GetProperty("id").GetGuid();
                        if (!current.TryGetValue(id, out var original)) return current[id] = after;
                        var typed = Json(Read<T>(original));
                        var patch = JsonNode.Parse(original.GetRawText())!.AsObject();
                        foreach (var field in after.EnumerateObject())
                            if (!typed.TryGetProperty(field.Name, out var prev) || !JsonElement.DeepEquals(prev, field.Value))
                                patch[field.Name] = JsonNode.Parse(field.Value.GetRawText());
                        return current[id] = JsonSerializer.SerializeToElement(patch);
                    }).ToArray();
                }
                cases.Add(new Case(name, new { action, draft, state, sold, role, now = RoundNow,
                    offset = "+01:00", person = RoundPerson, ids = ids.Take(w.Timeline.Written.Count),
                    stored = new { promises = existing, plants, propagations = batches, seedLots = lots, pollen = kept, settings } },
                    new { refused = rejected, partial = savedPart, promises = Applied<Promise>(existing, promises.Written),
                        settings = Applied<UserSettings>(settings is {} s ? [s] : [], prefs.Written),
                        plants = Applied<Plant>(plants, w.Plants.Written), propagations = Applied<Propagation>(batches, prop.Written),
                        timeline = w.Timeline.Written }));
            }

            await Example("The first promise creates personal preferences once.", "create");
            await Example("An existing empty preference is turned on without removing its future field.", "create", savedSettings: true);
            await Example("A person can keep the Today line switched off.", "create", savedSettings: true, setting: false);
            await Example("A second promise leaves preferences alone.", "create", other: new { id = Id(102) });
            await Example("A deleted promise does not count as the first live one.", "create", other: new { id = Id(103), deletedAt = Old });
            await Example("A save trims the recipient and clears a blank note.", "edit", copyChange: new { to = "  Rae  ", note = "   " }, storedChange: new { note = "old" });
            await Example("Saving an open form restores a deleted promise, including the first-promise preference.", "edit",
                storedChange: new { deletedAt = Old }, copyChange: new { deletedAt = (DateTimeOffset?)null, note = "Restored" });
            await Example("A stripped promise comes back with everything the form had, unknown fields too.", "edit",
                stripped: true, copyChange: new { note = "Restored" });
            await Example("A deleted promise cannot be restored if its subject is missing.", "edit", missing: true,
                storedChange: new { deletedAt = Old }, copyChange: new { deletedAt = (DateTimeOffset?)null }, refused: true);
            await Example("A stale save does not overwrite the next change.", "edit", copyChange: new { updatedAt = Old.AddTicks(-1) }, refused: true);
            await Example("An equivalent timestamp with a different offset is current.", "edit", copyChange: new { updatedAt = Old.ToOffset(TimeSpan.FromHours(-4)) });
            await Example("An edit cannot reassign the subject.", "edit", copyChange: new { subjectId = Id(24) }, refused: true);
            await Example("A note is allowed after the subject is gone.", "edit", missing: true, copyChange: new { note = "Later" });
            await Example("Saving a new state dates the change.", "edit", copyChange: new { state = "Dropped" }, missing: true);
            await Example("An unknown state survives a note edit.", "edit", storedChange: new { state = "FutureState" }, copyChange: new { note = "Hello" });
            await Example("A sold promise cannot be reopened.", "edit", storedChange: new { state = "Sold" }, copyChange: new { state = "Asked" }, refused: true);
            await Example("A handover cannot be set by saving a form.", "edit", copyChange: new { state = "HandedOver" }, refused: true);
            await Example("A nonpositive count is refused.", "create", copyChange: new { count = 0 }, refused: true);
            await Example("A blank recipient is refused.", "edit", copyChange: new { to = "   " }, refused: true);
            await Example("A long recipient is refused.", "edit", copyChange: new { to = new string('x',121) }, refused: true);
            await Example("A negative price is refused.", "create", copyChange: new { price = -1 }, refused: true);
            await Example("A future day is refused.", "create", copyChange: new { madeOn = RoundDay.AddDays(1) }, refused: true);
            await Example("A helper cannot edit promises.", "edit", role: CollectionRole.Helper, refused: true);
            await Example("A viewer cannot delete promises.", "delete", role: CollectionRole.Viewer, refused: true);
            await Example("Setting the same state produces no writes.", "setState", state: "Asked", missing: true);
            await Example("A stale state on the copy is refused.", "setState", copyChange: new { state = "Reserved" }, refused: true);
            await Example("Manual sale is refused.", "setState", state: "Sold", refused: true);
            await Example("Dropping a missing subject is allowed.", "setState", missing: true, state: "Dropped");
            await Example("Used seed cannot be reserved.", "setState", subjectChange: new { usedUpOn = RoundDay }, refused: true);
            await Example("An ask cannot be made for a used subject.", "create", subjectChange: new { usedUpOn = RoundDay }, refused: true);
            await Example("An owed promise only checks existence on save.", "create", copyChange: new { state = "OwedBack" }, subjectChange: new { usedUpOn = RoundDay });
            await Example("A missing plant is refused.", "setState", "Plant", missing: true, refused: true);
            await Example("A plant only has one place to reserve.", "setState", "Plant", other: new { id = Id(103), state = "Reserved" }, refused: true);
            await Example("A plant which has left cannot be reserved.", "setState", "Plant", subjectChange: new { status = "Sold" }, refused: true);
            await Example("Only the remaining cuttings can be held back.", "setState", "Propagation",
                subjectChange: new { initialCount = 8, pottedUpCount = 2, givenAwayCount = 1, failedCount = 1, splitOffCount = 1 },
                storedChange: new { count = 2 }, other: new { id = Id(103), count = 2, state = "Reserved" }, refused: true);
            await Example("Approximate seeds do not limit reservations.", "setState", subjectChange: new { amount = 2, amountIsAbout = true }, storedChange: new { count = 50 });
            await Example("Weight is not a seed count.", "setState", subjectChange: new { amount = 1, amountUnit = "Grams" }, storedChange: new { count = 70 });
            await Example("Seed counts use midpoint to even.", "setState", subjectChange: new { amount = 2.5m }, storedChange: new { count = 3 }, refused: true);
            await Example("Other subjects do not use up capacity.", "setState", "Plant", other: new { id = Id(103), state = "Reserved", subjectId = Id(25) });
            await Example("A sold seed promise does not consume seed records.", "handOver", sold: true);
            await Example("Pollen portions are not counted.", "handOver", "Pollen", storedChange: new { count = 30 });
            await Example("A second handover is refused.", "handOver", storedChange: new { state = "HandedOver" }, refused: true);
            await Example("An unknown kind cannot be handed over.", "handOver", "FutureKind", refused: true);
            await Example("A stale copy cannot hand over the wrong promise.", "handOver", copyChange: new { updatedAt = Old.AddMinutes(1) }, refused: true);
            await Example("A plant and its companion are handed over together.", "handOver", "Plant", companion: true);
            await Example("A sold plant keeps its price.", "handOver", "Plant", sold: true);
            await Example("Some spare cuttings are sold and logged.", "handOver", "Propagation", sold: true,
                subjectChange: new { initialCount = 5, spareCount = 3 }, storedChange: new { count = 2 });
            await Example("Giving away the last cutting finishes the batch.", "handOver", "Propagation");
            await Example("A first leaf date that cannot be read refuses the handover before any save.", "handOver", "Propagation",
                wireChange: new { firstLeafOn = "not-a-date" }, refused: true);
            await Example("A spare count that cannot be read refuses the handover before any save.", "handOver", "Propagation",
                wireChange: new { spareCount = "not-a-number" }, refused: true);
            await Example("A readable but future first leaf date leaves the promise settled.", "handOver", "Propagation",
                subjectChange: new { firstLeafOn = RoundDay.AddDays(1) }, partial: true);
            await Example("A corm exactly two hundred millimetres wide can be handed over.", "handOver", "Propagation",
                subjectChange: new { cormSizeMm = 200m });
            await Example("A corm just over the limit fails only the batch save.", "handOver", "Propagation",
                subjectChange: new { cormSizeMm = 200.00000000000001m }, partial: true);
            await Example("The promise stays settled if a cutting batch starts in the future.", "handOver", "Propagation",
                subjectChange: new { initialCount = 1, futureStart = true }, partial: true);
            await Example("The promise and first plant stay changed when a companion cannot be saved.", "handOver", "Plant",
                companion: true, badCompanion: true, partial: true);
            await Example("A stored decimal scale is kept on the new record.", "create", copyChange: new { price = 3.7500m });
            await Example("A settled promise can still be deleted.", "delete", storedChange: new { state = "Dropped" });
            await Example("Deleting an absent promise does nothing.", "delete", missing: true);
            await Example("Deleting an already deleted promise does nothing.", "delete", storedChange: new { deletedAt = Old });
            Check("promise-writes.json", "Synthetic promises and subject records exercised through PromiseService. Compare every saved record in each store.", cases);
        }
    }
}
