using System.Globalization;
using Stikling.Core.Models;
using Stikling.Core.Stock;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Stock_screen_reference_examples() =>
        Check("stock-screen.json", "Read stock and shopping rows on a fixed local day, including an ignored source.", StockScreenExamples.Build());

    [Fact]
    public void Stock_screen_review_reference_examples()
    {
        var old = CultureInfo.CurrentCulture;
        var oldUi = CultureInfo.CurrentUICulture;
        var cases = new List<Case>();
        try
        {
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                string[] words = ["Neemoil", "Neem-oil", "Neem oil", "NEEMOIL", "Åle", "Aale", "Oil",
                    "Rosé-frø", "Rose-jord", "Rosé frø", "Rose jord", "Rose-frø", "Rose frø", "Rosé-frø A", "Rose-frø B"];
                var supplies = words.Select((name, i) => new Supply { Id = Id(i + 1), Name = name, Kind = SupplyKind.Pests }).ToList();
                var recipe = new TreatmentRecipe { Id = Id(101), Ingredients = [.. words.Select(w => new RecipeIngredient { Name = w })] };
                var day = new DateOnly(2026, 12, 21);
                var view = StockView.Build(supplies, [], [], [], [], d => DateOnly.FromDateTime(d.UtcDateTime), day);
                string[] stocked = ["NEEMOIL", "Åle"];
                string[] spaces = ["\u0085", "\u001c", "\u0085Keep\u0085"];
                var spaceResults = spaces.Select((name, i) =>
                {
                    var product = new Product { Id = Id(30 + i), Name = name };
                    var supply = new Supply { Id = Id(60 + i), Name = "fallback", ProductId = product.Id };
                    var label = StockView.Build([supply], [], [], [product], [], t => DateOnly.FromDateTime(t.UtcDateTime), day).Supplies.Single().Name;
                    return new { name, valid = new Supply { Name = name }.Validate(day).Count == 0,
                        canAdd = !string.IsNullOrWhiteSpace(name), savedName = name.Trim(), label };
                }).ToList();
                cases.Add(new Case(language, new { language, words, stocked, commonPests = SupplySuggestions.Pests([]) },
                    new { sorted = view.Supplies.Select(v => v.Supply.Id).ToList(),
                        suggestions = SupplySuggestions.For(SupplyKind.Pests, [], [recipe], stocked), spaceResults }));
            }
        }
        finally { CultureInfo.CurrentCulture = old; CultureInfo.CurrentUICulture = oldUi; }
        Check("stock-screen-review.json", "Compare recipes and stock in English and Danish and check whitespace in the form, shopping list and product names.", cases);
    }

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
                cases.Add(Case($"stock {scenario}", day, supplies, entries, items, products, gone));
            }
            // Nothing left of what was counted, and then a purchase that may not say how much
            (string Name, (SupplyEntryKind Kind, decimal? Amount)[] History)[] histories =
            [
                ("counted none, bought", [(SupplyEntryKind.Counted, 0), (SupplyEntryKind.Bought, null)]),
                ("used up, bought", [(SupplyEntryKind.Counted, 5), (SupplyEntryKind.Used, 5), (SupplyEntryKind.Bought, null)]),
                ("counted none, bought an amount", [(SupplyEntryKind.Counted, 0), (SupplyEntryKind.Bought, 2.5m)]),
                ("bought, running low", [(SupplyEntryKind.Counted, 0), (SupplyEntryKind.Bought, null), (SupplyEntryKind.RunningLow, null)]),
                ("bought, out", [(SupplyEntryKind.Counted, 0), (SupplyEntryKind.Bought, null), (SupplyEntryKind.Out, null)]),
                ("one of two amounts covers the use", [(SupplyEntryKind.Counted, 5), (SupplyEntryKind.Bought, null),
                    (SupplyEntryKind.Bought, 2), (SupplyEntryKind.Used, 6)]),
                ("one of two amounts doesn't", [(SupplyEntryKind.Counted, 5), (SupplyEntryKind.Bought, null),
                    (SupplyEntryKind.Bought, 2), (SupplyEntryKind.Used, 8)])
            ];
            foreach (var (name, history) in histories)
            {
                var supplies = new[] { new Supply { Id = Id(1), Name = "Perlite", Kind = SupplyKind.Mixing } };
                var entries = history.Select((h, i) => new SupplyEntry { Id = Id(200 + i), SupplyId = Id(1), Kind = h.Kind,
                    Amount = h.Amount, At = at.AddHours(i - 10), CreatedAt = at.AddMinutes(i) }).ToList();
                cases.Add(Case(name, day, supplies, entries, [], [], []));
            }
            return cases;
        }

        private static Case Case(string name, DateOnly day, Supply[] supplies, List<SupplyEntry> entries,
            ShoppingItem[] items, Product[] products, HashSet<Guid> gone)
        {
            var stock = StockView.Build(supplies, entries, items, products, [], t => DateOnly.FromDateTime(t.UtcDateTime), day, gone);
            var use = UseUpSoon.Build(stock.Supplies, [], [], [], day);
            return new Case(name, new { day, supplies, entries, items, products, gone },
                new { rows = stock.Supplies.Select(s => new { s.Name, s.Level, s.Amount, s.CountedOn }), toBuy = stock.ToBuy.Select(r => r.Name),
                    boughtToday = stock.BoughtToday.Select(r => r.Name), due = use.Select(l => new { l.Name, l.Day, l.IsPast }) });
        }
    }
}
