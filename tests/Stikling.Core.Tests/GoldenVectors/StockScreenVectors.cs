using Stikling.Core.Models;
using Stikling.Core.Stock;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Stock_screen_reference_examples() =>
        Check("stock-screen.json", "Read stock and shopping rows on a fixed local day, including an ignored source.", StockScreenExamples.Build());

    private static class StockScreenExamples
    {
        public static List<Case> Build()
        {
            var day = new DateOnly(2026, 12, 21);
            var at = new DateTimeOffset(2026, 12, 21, 12, 0, 0, TimeSpan.Zero);
            var cases = new List<Case>();
            for (int scenario = 0; scenario < 5; scenario++)
            {
                var supplies = new[] {
                    new Supply { Id = Id(1), Name = " First ", ProductId = Id(11), Kind = SupplyKind.Water, OpenedOn = day.AddMonths(-1), KeepsMonths = 1 },
                    new Supply { Id = Id(2), Name = "Other", OpenedOn = day.AddMonths(-1).AddDays(-1), KeepsMonths = 1 }
                };
                SupplyEntry E(int n, int hour, SupplyEntryKind k, decimal? amount, int supply = 1) =>
                    new() { Id = Id(100+n), SupplyId = Id(supply), Kind = k, Amount = amount, At = at.AddHours(hour), CreatedAt = at.AddMinutes(n) };
                var entries = new List<SupplyEntry> { E(3, -1, SupplyEntryKind.Bought, 0.02m), E(1, -3, SupplyEntryKind.Counted, 0.10m),
                    E(2, -2, SupplyEntryKind.Used, 0.01m), E(4, -1, SupplyEntryKind.RunningLow, null, 2) };
                if (scenario == 1) entries.Add(E(5, -4, SupplyEntryKind.Out, null));
                if (scenario == 2) entries.Add(E(6, 0, SupplyEntryKind.Counted, null));
                if (scenario == 3) entries.Add(E(7, 0, SupplyEntryKind.Used, 0.50m));
                entries[2].UsedForId = Id(20);
                var gone = scenario == 4 ? new HashSet<Guid> { Id(20) } : [];
                var items = new[] { new ShoppingItem { Id = Id(8), Text = "Tray", CreatedAt = at }, new ShoppingItem {
                    Id = Id(9), Text = "Twine", CreatedAt = at, BoughtAt = at }, new ShoppingItem { Id = Id(10), Text = "Old", DeletedAt = at } };
                var products = new[] { new Product { Id = Id(11), Name = "Bottle" } };
                var stock = StockView.Build(supplies, entries, items, products, [], t => DateOnly.FromDateTime(t.UtcDateTime), day, gone);
                var use = UseUpSoon.Build(stock.Supplies, [], [], [], day);
                cases.Add(new Case($"stock {scenario}", new { day, supplies, entries, items, products, gone },
                    new { rows = stock.Supplies.Select(s => new { s.Name, s.Level, s.Amount, s.CountedOn }), toBuy = stock.ToBuy.Select(r => r.Name),
                        boughtToday = stock.BoughtToday.Select(r => r.Name), due = use.Select(l => new { l.Name, l.Day, l.IsPast }) }));
            }
            return cases;
        }
    }
}
