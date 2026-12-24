using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.SoilMixes;
using Stikling.Core.Stock;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Soil_batch_writes_follow_the_service_in_order() => SoilBatchWritesCases.Run();

    private static class SoilBatchWritesCases
    {
        private static readonly DateTimeOffset Before = Now.AddDays(-3);
        private static Dictionary<string, JsonElement> Extra() => new() { ["future"] = Json(new { grow = new[] { "ø", "x" } }) };

        // Record the calls made by the real service. Supply fixed new ids and the web repository clock.
        private abstract class Spy<T>(string kind, int newId, List<object> writes) : FakeRepository<T> where T : Entity
        {
            public void Seed(T entity) => Records.Add(entity.Id, entity);
            public JsonElement[] Snapshot() => Records.Values.Select(entity => Json(entity)).ToArray();
            public override async Task SaveAsync(T entity)
            {
                if (!Records.ContainsKey(entity.Id) && entity.CreatedAt == default) entity.Id = Id(newId);
                await base.SaveAsync(entity);
                if (entity.CreatedAt == default) entity.CreatedAt = Now;
                entity.TouchUpdatedAt(Now);
                writes.Add(new { kind, record = Json(entity) });
            }
            public override async Task DeleteAsync(Guid id)
            {
                if (await GetAsync(id) is not { } entity) return;
                entity.TouchUpdatedAt(Now);
                entity.DeletedAt = entity.UpdatedAt;
                writes.Add(new { kind, record = Json(entity) });
            }
        }
        private sealed class Batches(List<object> writes) : Spy<SoilBatch>("soilBatches", 21, writes), ISoilBatchRepository { }
        private sealed class Mixings(List<object> writes) : Spy<BatchMixing>("batchMixings", 22, writes), IBatchMixingRepository
        {
            protected override void Check(BatchMixing item)
            {
                if (item.Validate().FirstOrDefault() is { } error) throw new InvalidOperationException(error);
            }
        }
        private sealed class Entries(List<object> writes) : Spy<SupplyEntry>("supplyEntries", 23, writes), ISupplyEntryRepository { }

        // Use the web reader before the service. Missing properties keep their model defaults.
        private static void RawInputs()
        {
            var cases = new List<Case>();
            void Try<T>(string kind, string name, Dictionary<string, object?> fields) where T : Entity
            {
                var raw = new Dictionary<string, object?>(fields) { ["id"] = Id(3), ["later"] = new { note = "keep" } };
                var input = new { kind, raw = Json(raw) };
                bool readable;
                try { _ = Read<T>(input.raw); readable = true; }
                catch (JsonException) { readable = false; }
                cases.Add(new($"{kind}: {name}", input, new { readable }));
            }
            var invalid = new { shape = 1 };
            Try<SoilBatch>("soilBatches", "only defaults", new());
            Try<SoilBatch>("soilBatches", "unknown date string", new() { ["UsedUpOn"] = "ikke-en-dato" });
            Try<SoilBatch>("soilBatches", "valid null flag", new() { ["UsedUpOn"] = null, ["DeletedAt"] = Before });
            Try<SoilBatch>("soilBatches", "null first date", new() { ["mixedOn"] = null });
            Try<SoilBatch>("soilBatches", "number for name", new() { ["mixName"] = 2 });
            Try<SoilBatch>("soilBatches", "invalid original id", new() { ["soilMixId"] = "bad" });
            Try<SoilBatch>("soilBatches", "null creation time", new() { ["createdAt"] = null });
            Try<SoilBatch>("soilBatches", "invalid notes", new() { ["notes"] = invalid });
            Try<BatchMixing>("batchMixings", "object for litres", new() { ["LiTrEs"] = invalid });
            Try<BatchMixing>("batchMixings", "null for litres", new() { ["litres"] = null });
            Try<BatchMixing>("batchMixings", "missing litres", new());
            Try<BatchMixing>("batchMixings", "quoted decimal", new() { ["litres"] = "2.50" });
            Try<BatchMixing>("batchMixings", "impossible day", new() { ["mixedOn"] = "2026-02-30" });
            Try<SupplyEntry>("supplyEntries", "object for amount", new() { ["amount"] = invalid });
            Try<SupplyEntry>("supplyEntries", "null amount", new() { ["amount"] = null });
            Try<SupplyEntry>("supplyEntries", "invalid price", new() { ["price"] = "large" });
            Try<SupplyEntry>("supplyEntries", "invalid seller", new() { ["sellerId"] = 7 });
            Try<SupplyEntry>("supplyEntries", "null supply", new() { ["supplyId"] = null });
            Try<SupplyEntry>("supplyEntries", "invalid moment", new() { ["at"] = null });
            Try<SupplyEntry>("supplyEntries", "null price and unknown mark", new() { ["price"] = null, ["kind"] = invalid });
            Try<SoilMix>("soilMixes", "invalid ingredient supply", new() { ["ingredients"] = new[] { new { supplyId = 7 } } });
            Try<SoilMix>("soilMixes", "invalid retired date", new() { ["retiredOn"] = "2026-02-30" });
            Try<SoilMix>("soilMixes", "null ingredients", new() { ["ingredients"] = null });
            Try<SoilMix>("soilMixes", "null ingredient element", new() { ["ingredients"] = new object?[] { null } });
            Check("soil-batch-read-inputs.json", "Typed records accepted or refused by the web JSON reader before soil batch actions.", cases);
        }

        public static async Task Run()
        {
            var cases = new List<Case>();
            async Task Example(string op, string state = "live", decimal litres = 2.125m, bool usedUp = false, string? name = "  Bark  ")
            {
                var writes = new List<object>();
                var batches = new Batches(writes);
                var mixings = new Mixings(writes);
                var entries = new Entries(writes);
                var supplies = new FakeSupplyRepository();
                var stock = new StockService(supplies, entries, new FakeShoppingItemRepository(), new FakeProductRepository(), new FakePotRepository(), Time);
                var service = new SoilBatchService(batches, mixings, new FakeSoilMixRepository(), supplies, stock, Time);
                var mix = new SoilMix { Id = Id(2), Name = name, ExtensionData = Extra() };
                var day = Today.AddDays(-1);
                var batch = new SoilBatch { Id = Id(3), SoilMixId = mix.Id, MixName = "Older name", MixedOn = Today.AddDays(-9),
                    CreatedAt = Before, UpdatedAt = Now.AddTicks(3), UsedUpOn = state == "spent" ? day : null,
                    DeletedAt = state == "gone" ? Before : null, Notes = "old note", ExtensionData = Extra() };
                if (state != "missing") batches.Seed(batch);
                foreach (var n in new[] { 8, 6, 9, 7 })
                {
                    if (n == 8 && state == "no mixing") continue;
                    mixings.Seed(new BatchMixing { Id = Id(n), BatchId = n == 9 ? Id(4) : batch.Id, Litres = n,
                        MixedOn = day, CreatedAt = Before, UpdatedAt = Before, DeletedAt = n == 7 || (n == 8 && state == "gone mixing") ? Before : null,
                        ExtensionData = Extra() });
                }
                foreach (var (n, source) in new[] { (12,6), (11,8), (13,7), (15,8), (14,9), (16,8) })
                    entries.Seed(new SupplyEntry { Id = Id(n), UsedForId = Id(source), SupplyId = Id(18), CreatedAt = Before, UpdatedAt = Before,
                        DeletedAt = n == 15 ? Before : null, ExtensionData = Extra() });
                var input = new { op, amount = litres, day, usedUp, now = Now, batchId = batch.Id, mixingId = Id(8), ids = new[] { Id(21), Id(22) },
                    mix = Json(mix), batches = batches.Snapshot(), mixings = mixings.Snapshot(), entries = entries.Snapshot() };
                bool refused = false;
                try
                {
                    switch (op)
                    {
                        case "mix": await service.MixAsync(mix, litres, day); break;
                        case "top": await service.TopUpAsync(batch.Id, litres, day); break;
                        case "set": await service.SetUsedUpAsync(batch, usedUp); break;
                        case "removeMixing": await service.DeleteMixingAsync(Id(8)); break;
                        case "removeBatch": await service.DeleteBatchAsync(batch.Id); break;
                        default: throw new ArgumentOutOfRangeException(nameof(op));
                    }
                }
                catch (InvalidOperationException) { refused = true; }
                cases.Add(new($"{op} {state}, {litres}, used up {usedUp}, name [{name ?? "(null)"}]", input, new { refused, rows = writes }));
            }

            foreach (var amount in new[] { 2.125m, 0m, -1m, 0.0000000000000000000000000001m })
                await Example("mix", litres: amount);
            await Example("mix", name: null);
            await Example("mix", name: "   ");
            foreach (var state in new[] { "live", "spent", "gone", "missing" }) await Example("top", state);
            await Example("top", "spent", 0m);
            await Example("top", "spent", -2m);
            foreach (var state in new[] { "live", "spent", "gone" })
                foreach (var value in new[] { true, false }) await Example("set", state, usedUp: value);
            foreach (var state in new[] { "live", "no mixing", "gone mixing" }) await Example("removeMixing", state);
            foreach (var state in new[] { "live", "gone", "missing" }) await Example("removeBatch", state);
            RawInputs();
            Check("soil-batch-writes.json", "Five SoilBatchService actions with deterministic ids, repository timestamps, stock returns and ordered writes.", cases);
        }
    }
}
