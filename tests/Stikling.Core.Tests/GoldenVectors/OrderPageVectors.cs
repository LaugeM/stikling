using System.Globalization;
using Stikling.Core.Models;
using Stikling.Core.Orders;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Order_pages_read_prices_sellers_and_arrivals_from_the_same_records()
    {
        var cases = new List<Case>();
        foreach (var scenario in new[] { "empty", "onWay", "settled", "shippingThird", "missingPrice", "gonePlant", "mixedPrices",
            "deletedSeller", "mergedIntoDeleted", "strippedSeller" })
        {
            var orders = new FakeOrderRepository();
            var items = new FakeOrderItemRepository();
            var sellers = new FakeSellerRepository();
            var plants = new FakePlantRepository();
            var service = new OrderService(orders, items, sellers, plants, null!, null!, null!, null!, null!);
            var prior = Id(101);
            var kept = Id(102);
            sellers.Sellers[prior] = new Seller { Id = prior, Name = "Old", DeletedAt = RoundNow, MergedIntoId = kept };
            sellers.Sellers[kept] = new Seller { Id = kept, Name = "A Nursery" };
            // The order's seller was renamed and then deleted, or merged into one that was. The server strips
            // the name off a deleted record, and then the order's own is all there is
            if (scenario is "deletedSeller" or "mergedIntoDeleted" or "strippedSeller")
                sellers.Sellers[kept].DeletedAt = RoundNow;
            if (scenario == "strippedSeller")
                sellers.Sellers[kept].Name = "";
            var sellerId = scenario is "deletedSeller" or "strippedSeller" ? kept : prior;
            var order = new Order { Id = Id(301), OrderedOn = RoundDay, SellerId = sellerId, SellerName = " Old ", Shipping = 10m };
            orders.Orders[order.Id] = order;
            var plant = new Plant { Id = Id(201), Genus = "Hoya", PricePaid = scenario == "missingPrice" ? null : 8.52m };
            if (scenario == "gonePlant") plant.DeletedAt = RoundNow;
            plants.Plants[plant.Id] = plant;
            if (scenario != "empty")
            {
                var settled = scenario == "settled";
                foreach (var item in new[] {
                    new OrderItem { Id = Id(404), OrderId = order.Id, DidNotCome = true, Price = 100m, Name = "Lost" },
                    new OrderItem { Id = Id(403), OrderId = order.Id, PlantId = plant.Id, Price = 18m, Name = "Linked" },
                    new OrderItem { Id = Id(402), OrderId = order.Id, ArrivedOn = RoundDay, PropagationId = Id(209), Name = "Cutting", Price = scenario == "mixedPrices" ? 999999999999999.001m : 3.14m },
                    new OrderItem { Id = Id(401), OrderId = order.Id, DidNotCome = settled, Name = "Last", Price = 4.9m }
                }) items.Items[item.Id] = item;
            }
            var view = Assert.Single(await service.GetAllAsync());
            var detail = await service.GetAsync(order.Id);
            Assert.NotNull(detail);
            Assert.Equal(view.Total, detail.Total);
            static string? Number(decimal? d) => d?.ToString("G29", CultureInfo.InvariantCulture);
            cases.Add(new Case(scenario, new { orders = orders.Orders.Values, items = items.Items.Values,
                sellers = sellers.Sellers.Values, plants = plants.Plants.Values },
                new { view.SellerId, view.SellerName, view.IsOnTheWay, view.ArrivedOn, view.CameCount,
                    ids = view.Items.Select(i => i.Id), prices = view.Items.Select(i => Number(view.PriceOf(i))),
                    itemsTotal = Number(view.ItemsTotal), total = Number(view.Total), each = Number(view.ShippingEach) }));
        }
        Check("order-page.json", "Synthetic order pages read through OrderService.GetAllAsync and GetAsync.", cases);
    }
}
