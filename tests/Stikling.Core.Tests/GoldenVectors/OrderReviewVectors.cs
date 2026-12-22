using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.Orders;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Order_writes_review_keeps_the_same_links_and_prices()
    {
        var cases = new List<Case>();
        foreach (var (action, price) in new (string, string?)[]
        {
            ("delete", null), ("remove", null), ("missing", "6.25"), ("missing", "6.2500e+1"),
            ("missing", "broken"), ("missing", "-3.1"), ("missing", "+6.25"),
            ("missing", ".25"), ("missing", "7."), ("missing", "1e-29"),
            ("missing", "79228162514264337593543950335"), ("missing", "79228162514264337593543950336"),
            ("missing", "7.92281625142643375935439503354"), ("missing", " 6.25 "), ("missing", "0006.00")
        })
        {
            var oid = Id(101);
            var lid = Id(201);
            var orders = new FakeOrderRepository();
            var items = new FakeOrderItemRepository();
            var service = new OrderService(orders, items, null!, null!, null!, null!, null!, null!, null!);
            var order = new Order { Id = oid, SellerName = "Leaf", OrderedOn = RoundDay };
            orders.Orders[oid] = order;
            var raw = new JsonObject
            {
                ["id"] = lid.ToString(), ["OrDeRiD"] = oid.ToString().ToUpperInvariant(),
                ["NAME"] = "Leaf", ["futureShape"] = "keep"
            };
            if (price is not null) raw["pRiCe"] = price;
            var removedId = lid.ToString().ToUpperInvariant();
            var refused = false;
            decimal? typed = null;
            try
            {
                var item = Read<OrderItem>(Json(raw));
                typed = item.Price;
                items.Items[lid] = item;
                if (action == "delete") await service.DeleteAsync(oid);
                else if (action == "remove") await service.SaveAsync(order, [], [Guid.Parse(removedId)]);
                else await service.SetDidNotComeAsync(lid, true);
            }
            catch (Exception ex) when (ex is JsonException or InvalidOperationException) { refused = true; }
            cases.Add(new Case($"Review the {action} action with price {price ?? "absent"}.",
                new { action, orderId = oid, itemId = lid, removedId, order = new { id = oid, sellerName = "Leaf", orderedOn = RoundDay }, item = Json(raw) },
                new { refused, typed, itemDeleted = items.Items.TryGetValue(lid, out var saved) && saved.IsDeleted,
                    orderDeleted = order.IsDeleted, missing = !refused && saved?.DidNotCome == true }));
        }
        Check("order-review.json", "Synthetic mixed-case links, string decimals, and an uppercase removed GUID through the order service.", cases);
    }
}
