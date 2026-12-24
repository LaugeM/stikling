using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.People;
using Stikling.Core.Plants;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Order_writes_match_the_records_the_service_saves() => OrderWritesCases.Run();

    private static class OrderWritesCases
    {
        private static readonly DateTimeOffset Old = RoundNow.AddDays(-3);
        private static readonly Guid OrderId = Id(101), LineId = Id(201), PlantId = Id(301), WishId = Id(401);
        private static readonly Guid Allocated = Id(951);
        private sealed record Write(string Kind, JsonElement Record);

        // Load fresh instances and capture only changes to a stored record, like the other write vectors.
        private class Repo<T>(string kind, List<Write> writes, Func<T, IReadOnlyList<string>> validate) : IRepository<T> where T : Entity
        {
            private readonly Dictionary<Guid, JsonElement> rows = [];
            public void Seed(JsonElement row) => rows[row.GetProperty("id").GetGuid()] = row;
            public Task<IReadOnlyList<T>> GetAllAsync() => Task.FromResult<IReadOnlyList<T>>(
                rows.Values.Select(Read<T>).Where(r => !r.IsDeleted).ToList());
            public Task<T?> GetAsync(Guid id) => Task.FromResult(rows.TryGetValue(id, out var raw)
                && Read<T>(raw) is { IsDeleted: false } row ? row : null);
            public bool Allocate { get; set; }
            public Task SaveAsync(T row)
            {
                if (validate(row).Count != 0) throw new InvalidOperationException("The row is invalid.");
                if (Allocate && !rows.ContainsKey(row.Id)) row.Id = Allocated;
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
            private void Capture(T row)
            {
                var full = Json(row);
                if (rows.TryGetValue(row.Id, out var old))
                {
                    var before = Json(Read<T>(old));
                    var merged = JsonNode.Parse(old.GetRawText())!.AsObject();
                    foreach (var field in full.EnumerateObject())
                        if (!before.TryGetProperty(field.Name, out var previous) || !JsonElement.DeepEquals(previous, field.Value))
                            merged[field.Name] = JsonNode.Parse(field.Value.GetRawText());
                    full = Json(merged);
                }
                Seed(full);
                writes.Add(new(kind, full));
            }
        }
        private sealed class Orders(List<Write> writes) : Repo<Order>("orders", writes, o => o.Validate(RoundDay)), IOrderRepository;
        private sealed class Items(List<Write> writes) : Repo<OrderItem>("orderItems", writes, i => i.Validate()), IOrderItemRepository;
        private sealed class Plants(List<Write> writes) : Repo<Plant>("plants", writes, p => p.Validate(RoundDay)), IPlantRepository
        {
            public Task<bool> IsDeletedAsync(Guid id) => throw new NotSupportedException();
        }

        public static async Task Run()
        {
            var cases = new List<Case>();
            var order = Json(new { id = OrderId, sellerName = "  Moss   House ", orderedOn = RoundDay,
                shipping = 7.5m, updatedAt = Old, future = "unchanged" });
            var plant = Json(new { id = PlantId, nickname = "Little leaf", genus = "Hoya", pricePaid = 7m,
                createdAt = Old, updatedAt = Old, future = new { x = 1 } });
            var wish = Json(new { id = WishId, name = "Pink", genus = "Hoya", future = 1 });
            var item = Json(new { id = LineId, orderId = OrderId, name = "Pink", updatedAt = Old, future = new[] { 1, 2 } });
            var linked = Json(new { id = LineId, orderId = OrderId, name = "Pink", price = 3m, plantId = PlantId, updatedAt = Old, future = 1 });
            var wishItem = Json(new { id = LineId, orderId = OrderId, wishId = WishId, name = "Pink", updatedAt = Old, future = 2 });
            var seller = Json(new { id = Id(501), name = "Moss House", createdAt = Old, future = true });
            var other = Json(new { id = Id(203), orderId = Id(104), name = "Other order", updatedAt = Old });
            var hidden = Json(new { id = Id(204), orderId = OrderId, name = "Concurrent item", updatedAt = Old });
            var gone = Json(new { id = Id(205), orderId = OrderId, deletedAt = Old, updatedAt = Old });
            var draft = Json(new { id = OrderId, sellerName = "  Moss   House ", orderedOn = RoundDay,
                expectedOn = RoundDay.AddDays(10), shipping = 7.5m, notes = "Take indoors" });
            var line = Json(new { id = LineId, name = "Pink", genus = "Hoya", price = 6.25m });
            var newLinked = Json(new { id = Id(209), name = "Houseplant", plantId = PlantId, price = 6.25m });

            async Task Example(string name, string action, JsonElement[]? os = null, JsonElement[]? its = null,
                JsonElement[]? ps = null, JsonElement[]? ws = null, JsonElement[]? ss = null,
                JsonElement? form = null, JsonElement[]? lines = null, Guid[]? removed = null, JsonElement[]? opened = null,
                bool didNotCome = true, CollectionRole role = CollectionRole.Editor)
            {
                var writes = new List<Write>();
                var orders = new Orders(writes);
                var items = new Items(writes) { Allocate = action is "addPlant" or "addWish" };
                var plants = new Plants(writes);
                var wishes = new FakeWishRepository();
                var sellers = new FakeSellerRepository();
                foreach (var r in os ?? []) orders.Seed(r);
                foreach (var r in its ?? []) items.Seed(r);
                foreach (var r in ps ?? []) plants.Seed(r);
                foreach (var r in ws ?? []) { var w = Read<Wish>(r); wishes.Wishes[w.Id] = w; }
                foreach (var r in ss ?? []) { var s = Read<Seller>(r); sellers.Sellers[s.Id] = s; }
                var service = new OrderService(orders, items, sellers, plants, null!, null!, null!, wishes, null!);
                Guid? result = null;
                var kind = action == "setDidNotCome" ? "orderItems" : "orders";
                var refused = !HelperSync.MaySend(kind, order, new MemberAccess(RoundPerson, role, false, false));
                if (!refused)
                    try
                    {
                        switch (action)
                        {
                            case "save":
                                // The form edits the rows it loaded. Preserve their original stamps and links.
                                T Draft<T>(JsonElement fields, JsonElement[] stored) where T : Entity
                                {
                                    var id = fields.GetProperty("id").GetGuid();
                                    bool Same(JsonElement e) => e.GetProperty("id").GetGuid() == id;
                                    var existing = (opened ?? []).Concat(stored).FirstOrDefault(Same);
                                    var row = existing.ValueKind == JsonValueKind.Undefined ? new JsonObject()
                                        : JsonNode.Parse(existing.GetRawText())!.AsObject();
                                    foreach (var f in fields.EnumerateObject()) row[f.Name] = JsonNode.Parse(f.Value.GetRawText());
                                    return Read<T>(Json(row));
                                }
                                await service.SaveAsync(Draft<Order>(form!.Value, os ?? []),
                                    (lines ?? []).Select(f => Draft<OrderItem>(f, its ?? [])).ToList(), removed);
                                break;
                            case "addWish": result = (await service.AddWishAsync(OrderId, WishId))?.Id; break;
                            case "addPlant": result = (await service.AddPlantAsync(OrderId, PlantId))?.Id; break;
                            case "setDidNotCome": await service.SetDidNotComeAsync(LineId, didNotCome); break;
                            case "delete": await service.DeleteAsync(OrderId); break;
                            default: throw new ArgumentOutOfRangeException(nameof(action));
                        }
                    }
                    catch (InvalidOperationException) { refused = true; }
                cases.Add(new Case(name, new { action, orderId = OrderId, itemId = LineId, plantId = PlantId,
                    wishId = WishId, newId = Allocated, now = RoundNow, personId = RoundPerson, role = role.ToString(),
                    didNotCome, form, lines, removed, opened = new { orders = (opened ?? os ?? []).Where(r => !r.TryGetProperty("orderId", out _)),
                        orderItems = (opened ?? its ?? []).Where(r => r.TryGetProperty("orderId", out _)) }, stored = new { orders = os, orderItems = its, plants = ps, wishes = ws, sellers = ss } },
                    new { refused, result, writes }));
            }

            await Example("A new order and its item are saved in service order.", "save", form: draft, lines: [line]);
            await Example("An edit keeps both unknown fields and an item another device added.", "save",
                [order], [item, hidden, other], form: draft, lines: [line], removed: [LineId]);
            JsonElement Deleted(JsonElement raw)
            {
                var node = JsonNode.Parse(raw.GetRawText())!.AsObject();
                node["deletedAt"] = JsonNode.Parse(Json(RoundNow.AddMinutes(-1)).GetRawText());
                return Json(node);
            }
            await Example("The open form restores the deleted order while preserving its raw extensions.", "save",
                [Deleted(order)], [item], form: draft, lines: [line], opened: [order, item]);
            await Example("The open form restores a deleted line without dropping its raw extensions.", "save",
                [order], [Deleted(item)], form: draft, lines: [line], opened: [order, item]);
            // The server keeps only the id and the dates of a deleted record
            JsonElement Stripped(JsonElement raw) => Json(new { id = raw.GetProperty("id"),
                updatedAt = RoundNow.AddMinutes(-1), deletedAt = RoundNow.AddMinutes(-1) });
            await Example("A stripped order and line come back with what the form had.", "save",
                [Stripped(order)], [Stripped(linked)], [plant], form: Json(new { id = OrderId, notes = "Take indoors" }),
                lines: [Json(new { id = LineId, genus = "Hoya" })], opened: [order, linked]);
            await Example("Only an explicitly removed live item of this order is deleted.", "save",
                [order], [item, hidden, other, gone], form: draft, removed: [LineId, Id(203), Id(205)]);
            await Example("A new linked plant gets a seller and then a price in two writes.", "save",
                [order], ps: [plant], form: draft, lines: [newLinked]);
            await Example("An unchanged item price leaves the price edited on the plant untouched.", "save",
                [order], [linked], [plant], form: draft, lines: [Json(new { id = LineId, price = 3.00m })]);
            await Example("A changed item price updates the linked plant first.", "save", [order], [linked], [plant], form: draft, lines: [line]);
            await Example("Clearing the item price does not clear the plant price.", "save", [order], [linked], [plant], form: draft,
                lines: [Json(new { id = LineId, price = (decimal?)null })]);
            await Example("A negative item price refuses even the first write.", "save", [order], [item], form: draft,
                lines: [line, Json(new { id = Id(202), name = "Other", price = -1 })]);
            await Example("A nameless unlinked item is refused.", "save", [order], form: draft, lines: [Json(new { id = Id(202) })]);
            await Example("An order without a seller is refused.", "save", form: Json(new { id = OrderId, orderedOn = RoundDay }));
            await Example("A negative shipping cost is refused.", "save", form: Json(new { id = OrderId, sellerId = Id(501), shipping = -1 }));
            await Example("An expected date before the order date is refused.", "save", form: Json(new { id = OrderId,
                sellerId = Id(501), orderedOn = RoundDay, expectedOn = RoundDay.AddDays(-1) }));
            await Example("Add a wish without changing its unknown data.", "addWish", [order], [hidden], ws: [wish]);
            await Example("Adding a wish twice returns the original item.", "addWish", [order], [wishItem], ws: [wish]);
            await Example("A missing wish writes nothing.", "addWish", [order]);
            await Example("A missing order does not add a wish.", "addWish", ws: [wish]);
            await Example("The seller is found from the order name and copied to the plant.", "addPlant", [order], ps: [plant], ss: [seller]);
            // Deleted under a newer name than the order's: the plant gets that name and no link
            var bare = Json(new { id = PlantId, nickname = "Little leaf", sellerId = (Guid?)null, createdAt = Old, updatedAt = Old });
            var linkedOrder = Json(new { id = OrderId, sellerId = Id(501), sellerName = "  Moss   House ", orderedOn = RoundDay, updatedAt = Old });
            await Example("A deleted seller gives the plant its last name and no link.", "addPlant", [linkedOrder], ps: [bare],
                ss: [Json(new { id = Id(501), name = "Moss Cellar", createdAt = Old, deletedAt = Old })]);
            await Example("A seller merged into a deleted one gives the plant that one's last name.", "addPlant", [linkedOrder], ps: [bare],
                ss: [Json(new { id = Id(501), name = "Moss House", mergedIntoId = (Guid?)Id(502), createdAt = Old, deletedAt = Old }),
                    Json(new { id = Id(502), name = "Moss Cellar", createdAt = Old, deletedAt = Old })]);
            await Example("A plant keeps its own source.", "addPlant", [order], ps: [Json(new { id = PlantId, nickname = "Leaf",
                source = "Elsewhere", updatedAt = Old, future = 1 })]);
            await Example("A plant already in the order returns its earliest item.", "addPlant", [order],
                [Json(new { id = Id(211), orderId = OrderId, plantId = PlantId, createdAt = RoundNow }), linked], [plant]);
            await Example("A missing plant writes nothing.", "addPlant", [order]);
            await Example("Mark a live item as missing without losing future fields.", "setDidNotCome", its: [item]);
            await Example("A plant that arrived cannot be marked missing.", "setDidNotCome", its: [linked]);
            await Example("Clearing the mark also works on an item that now links a cutting.", "setDidNotCome",
                its: [Json(new { id = LineId, orderId = OrderId, propagationId = Id(771), didNotCome = true, future = 2 })], didNotCome: false);
            await Example("An unchanged mark writes nothing.", "setDidNotCome", its: [item], didNotCome: false);
            await Example("An absent item cannot be marked.", "setDidNotCome");
            await Example("Deletion leaves plants wishes and other orders untouched.", "delete", [order], [linked, other, Json(new { id = Id(210), orderId = OrderId, name = "Pink", wishId = WishId, future = 2 }), hidden, gone], [plant], [wish]);
            await Example("Deletion still clears orphan items if the order is absent.", "delete", its: [item, other]);
            foreach (var action in new[] { "save", "addWish", "addPlant", "setDidNotCome", "delete" })
                foreach (var role in new[] { CollectionRole.Helper, CollectionRole.Viewer })
                    await Example($"A {role} cannot run {action}.", action, [order], [item], [plant], [wish], form: draft, role: role);
            Check("order-writes.json", "Synthetic order forms, existing plants and wishes. Compare each service write in order, the returned item ID and refusals.", cases);
        }
    }
}
