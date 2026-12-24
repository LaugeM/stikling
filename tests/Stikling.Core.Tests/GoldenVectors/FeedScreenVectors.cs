using Stikling.Core.Feeds;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Products;
using Stikling.Core.Stock;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Feed_screen_counts_and_history_match_the_collection()
    {
        var product = new Product
        {
            Id = Id(2), Name = "Ficta A", Kind = ProductKind.Silica, DefaultDose = 0.251m, Unit = DoseUnit.Grams,
            Per = 500, PerUnit = WaterUnit.Millilitres,
            Nutrients = [new() { Nutrient = Nutrient.Zinc, Percent = 0.123m }, new() { Nutrient = Nutrient.Phosphorus, Percent = 3 }]
        };
        var supply = new Supply { Id = Id(8), Name = "Ficta bag", Unit = SupplyUnit.Kilograms, ProductId = product.Id };
        var entries = new[] {
            new SupplyEntry { Id = Id(12), SupplyId = supply.Id, At = Now, CreatedAt = Now, Kind = SupplyEntryKind.Counted, Amount = 0.01m },
            new SupplyEntry { Id = Id(13), SupplyId = supply.Id, At = Now, CreatedAt = Now, Kind = SupplyEntryKind.Used, Amount = 0.01m }
        };
        var feed = new Feed { Id = Id(1), Name = "Ficta B", Products = [ProductDose.From(product)] };
        var recipe = new TreatmentRecipe { Id = Id(3), Name = "Ficta C" };
        var plant = new Plant { Id = Id(4), Nickname = "Ficta D", Status = PlantStatus.Died };
        var removed = new Plant { Id = Id(5), Nickname = "Ficta E", DeletedAt = Now };
        var logs = Enumerable.Range(0, 9).Select(i => new CareLog
        {
            Id = Id(100 + i), PlantId = i == 7 ? removed.Id : plant.Id, OccurredOn = Today.AddDays(-i / 2),
            FeedId = feed.Id, Products = [ProductDose.From(product)], DeletedAt = i == 8 ? Now : null
        }).ToList();
        var treatments = Enumerable.Range(0, 3).Select(i => new PestTreatment
        {
            Id = Id(200 + i), RecipeId = recipe.Id, OccurredOn = Today.AddDays(-i), DeletedAt = i == 0 ? Now : null
        }).ToList();
        var plants = new[] { plant, removed };
        var fu = FeedUse.List([feed], logs).Single();
        var pu = ProductUse.List([product], logs).Single();
        var ru = RecipeUse.List([recipe], treatments).Single();
        var fp = FeedPlant.For(feed.Id, logs, plants).Single();
        var dose = feed.Doses([product]).Single();
        var takeoff = Takeoff.ForCan([dose], 1, [supply]).Single();
        var stock = StockView.Build([supply], entries, [], [product], [], v => DateOnly.FromDateTime(v.UtcDateTime), Today);
        var order = new Feed { Products = [new() { Name = "Loose" }, dose] };
        var measure = Doses.Number(dose.For(1)!.Value);
        Check("feed-screen.json", "Plant counts, treatment counts and the five latest recorded feed dates.", [new Case(
            "Repeated days, a plant which died, a removed plant and deleted entries.",
            new { feeds = new[] { feed }, products = new[] { product }, treatmentRecipes = new[] { recipe },
                careLogs = logs, plants, pestTreatments = treatments, supplies = new[] { supply }, supplyEntries = entries },
            new { feedPlants = fu.Plants, feedLast = fu.LastUsed, productPlants = pu.Plants, productLast = pu.LastUsed,
                times = ru.Times, recipeLast = ru.LastUsed, plantId = fp.Plant.Id, fp.Dates, fp.More, product.NutrientText, measure, takeoff.Amount,
                stockLevel = stock.ForProduct(product.Id)!.Level.ToString(),
                showsSilicaWarning = order.OrderNote([product]) is not null, monthEnd = ((int?)1).UseByFrom(new DateOnly(2028, 1, 31)) })]);
    }
}

public partial class GoldenVectors
{
    [Fact]
    public void Feed_screen_review_edges_follow_the_web_pages()
    {
        var cases = new List<Case>();
        var culture = System.Globalization.CultureInfo.CurrentCulture;
        try
        {
            foreach (var language in new[] { "en-US", "da-DK" })
            {
                System.Globalization.CultureInfo.CurrentCulture = System.Globalization.CultureInfo.GetCultureInfo(language);
                string[] names = ["Plant Co","Plant!Co","Plant-Co","PlantCo","Groß","Gross","Æble","Aeble",
                    "Zoë","Zoe","rosa","Rosa","áda","adz","ad-a","ád-a","ad-z","ad!a","øko","Oko","Åbo","Aalborg",
                    "Œuf","Oeuf","œuf","Oe","Oez","Orange","Øl","aA","Å","Aal","Ål","aAl","ab","a","aa","AA",
                    "aAbo","Aabo","aAA","Großz","Grossa","Chloé","Chloe\u0301","Ö","Ø","Rose","rose"];
                foreach (var reversed in new[] { false, true })
                {
                    var items = (reversed ? names.Reverse() : names.AsEnumerable()).ToList();
                    var products = items.Select((n,i) => new Product { Id = Id(i+1), Name = n }).ToList();
                    var ordered = ProductUse.List(products, []).Select(p => p.Product.Name).ToList();
                    cases.Add(new Case($"sort {language} {reversed}", new { language, names = items },new { ordered }));
                }
            }
        }
        finally { System.Globalization.CultureInfo.CurrentCulture = culture; }
        var options = new System.Text.Json.JsonSerializerOptions(System.Text.Json.JsonSerializerDefaults.Web);
        foreach (var spelling in new[] { "1", "\"1\"", "\"Millilitres\"" })
        {
            var json = "{\"name\":\"Ficta\",\"amount\":2,\"per\":500,\"perUnit\":"+spelling+"}";
            var ing = System.Text.Json.JsonSerializer.Deserialize<RecipeIngredient>(json,options)!;
            cases.Add(new Case("measure "+spelling,new { ingredient = System.Text.Json.JsonDocument.Parse(json).RootElement },
                new { amount = ing.For(1m), unit = ing.PerUnit.ToString() }));
        }
        var original = new Product { Id=Id(3), Name="Ficta", Nutrients=[new() { Nutrient=(Nutrient)99,Percent=2m }] };
        var changed = original.Copy();
        changed.Name = "Ficta B";
        cases.Add(new Case("rename", new { original },new { changed.Name, id=(int)changed.Nutrients.Single().Nutrient,
            percent=changed.Nutrients.Single().Percent, errors=changed.Validate().Count }));
        // Counted, used up and then bought without saying how much: what was said last decides the level
        var bought = new Product { Id = Id(5), Name = "Ficta bought again" };
        var bottle = new Supply { Id = Id(6), Name = "Ficta bottle", Unit = SupplyUnit.Litres, ProductId = bought.Id };
        SupplyEntry Said(int n, SupplyEntryKind kind, decimal? amount) => new()
            { Id = Id(n), SupplyId = bottle.Id, At = Now.AddHours(n), CreatedAt = Now.AddHours(n), Kind = kind, Amount = amount };
        List<SupplyEntry> history = [Said(20, SupplyEntryKind.Counted, 1m), Said(21, SupplyEntryKind.Used, 1m), Said(22, SupplyEntryKind.Bought, null)];
        foreach (var (name, entries) in new[]
        {
            ("bought without an amount", history),
            ("running low after a purchase without an amount", [.. history, Said(23, SupplyEntryKind.RunningLow, null)])
        })
        {
            var view = StockView.Build([bottle], entries, [], [bought], [], v => DateOnly.FromDateTime(v.UtcDateTime), Today);
            cases.Add(new Case("stock " + name, new { products = new[] { bought }, supplies = new[] { bottle }, supplyEntries = entries },
                new { stockLevel = view.ForProduct(bought.Id)!.Level.ToString() }));
        }
        Check("feed-screen-review.json","Feed display spellings, localized stable sorting, an existing newer nutrient and the stock level after a purchase without an amount.",cases);
    }
}
