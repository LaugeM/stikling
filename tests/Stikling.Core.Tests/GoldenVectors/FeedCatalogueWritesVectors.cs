using System.Text.Json;
using Stikling.Core.Feeds;
using Stikling.Core.Models;
using Stikling.Core.Stock;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Feed_catalogue_writes_match_the_models_and_the_mixing_service() => FeedCatalogue.Run();

    private static class FeedCatalogue
    {
        private static readonly DateTimeOffset Before = Now.AddDays(-2);
        private static Dictionary<string, JsonElement> Extra() => new() { ["future"] = Json(new { ver = 3, flags = new[] { "ø", "x" } }) };
        private static string? Clean(string? value) => string.IsNullOrWhiteSpace(value) ? null : value.Trim();
        private static Product[] Products() =>
        [
            new() { Id = Id(2), Name = " New name ", ExtensionData = Extra() },
            new() { Id = Id(3), Name = "Gone", DeletedAt = Before },
            new() { Id = Id(4), Name = "  " }
        ];
        private static ProductDose[] Doses() =>
        [
            new() { ProductId = Id(2), Name = "Old name", Amount = 0.125m, ExtensionData = Extra() },
            new() { ProductId = Id(3), Name = "Saved deleted product", Per = 7 },
            new() { ProductId = Id(4), Name = "Saved blank product" },
            new() { ProductId = Id(5), Name = "Saved missing product", Unit = DoseUnit.Drops },
            new() { Name = "Typed" }
        ];

        // Products.razor reads these as text controls before it asks the product repository to save.
        public static async Task NutrientInputs()
        {
            var cases = new List<Case>();
            foreach (var text in new[] { " 1,25 ", "0", "100", "100.0001", "-0.1", "+0012,2500", "4-", "1e1", " ", "1,2.3", ".5", "\u00852\u0085" })
            {
                var form = new Product { Id = Id(1), Name = " Label ", ExtensionData = Extra() };
                var fields = new[] { new { nutrient = Nutrient.Iron, text }, new { nutrient = Nutrient.Calcium, text = "2" } };
                var input = new { now = Now, id = Id(1), form = Json(form), fields };
                var rows = new List<NutrientAmount>();
                var refused = false;
                foreach (var f in fields)
                {
                    var token = f.text.Trim().Replace(',', '.');
                    if (token.Length == 0) continue;
                    if (!decimal.TryParse(token, System.Globalization.NumberStyles.Number, System.Globalization.CultureInfo.InvariantCulture, out var pct)) { refused = true; break; }
                    rows.Add(new() { Nutrient = f.nutrient, Percent = pct });
                }
                form.Name = form.Name.Trim(); form.Nutrients = rows;
                if (!refused)
                {
                    try { await new FakeProductRepository().SaveAsync(form); }
                    catch (InvalidOperationException) { refused = true; }
                }
                form.CreatedAt = form.UpdatedAt = Now;
                cases.Add(new($"Nutrient text [{text}]",input,new { refused, record = refused ? (JsonElement?)null : Json(form) }));
            }
            Check("feed-product-nutrient-writes.json","Product page nutrient text inputs saved through Core, with the page's localized number preparation.",cases);
        }

        // Deserialise the exact incoming JSON, not an already-typed object: missing and null differ.
        private static async Task ReviewInputs()
        {
            var cases = new List<Case>();
            async Task CheckInput<T>(string label, string kind, object raw, FakeRepository<T> repo) where T : Entity
            {
                var form = Json(raw);
                var input = new { now = Now, id = Id(1), kind, form };
                try
                {
                    var model = Read<T>(form);
                    model.Id = Id(1);
                    model.CreatedAt = model.UpdatedAt = Now;
                    await repo.SaveAsync(model);
                    cases.Add(new(label,input,new { refused = false, record = Json(model) }));
                }
                catch (Exception e) when (e is JsonException or InvalidOperationException)
                {
                    cases.Add(new(label,input,new { refused = true }));
                }
            }

            foreach (var (label, present, value) in new (string,bool,object?)[]
            { ("missing",false,null),("null",true,null),("zero",true,0),("text zero",true,"0"),
              ("invalid text",true,"bad"),("fraction",true,0.5),("positive",true,2) })
            {
                var step = new Dictionary<string,object?> { ["id"] = Id(2), ["what"] = "Look" };
                if (present) step["daysAfter"] = value;
                await CheckInput($"Days after: {label}","treatmentPlans",new { name = "P", steps = new[] { step } },new FakeTreatmentPlanRepository());
            }
            foreach (var text in new[] { "CalMag", "Stimulant, Silica", " silica, Stimulant ", "CalMag, Ph", "Unknown", "Stimulant, Unknown", "Stimulant,", "Stimulant,,Silica", "1, 2", "7", "" })
                await CheckInput($"Product kind [{text}]","products",new { name = "P", kind = text },new FakeProductRepository());
            await CheckInput("Dose unit combined","products",new { name = "P", unit = "Grams, Drops" },new FakeProductRepository());
            await CheckInput("Water unit combined","products",new { name = "P", perUnit = "Litres, Millilitres" },new FakeProductRepository());
            await CheckInput("Nutrient combined","products",new { name = "P", nutrients = new[] { new { nutrient = "Phosphorus, Potassium", percent = 2 } } },new FakeProductRepository());
            await CheckInput("Soil unit combined","soilMixes",new { name = "M", unit = "Parts, Percent", ingredients = new[] { new { name = "Bark", amount = 5 } } },new FakeSoilMixRepository());
            Check("feed-review-inputs.json","Raw catalogue inputs decoded and saved by Core: non-nullable day offsets and enum name lists.",cases);
        }

        public static async Task Run()
        {
            await NutrientInputs();
            await ReviewInputs();
            var cases = new List<Case>();
            async Task Catalogue<T>(string kind, string label, T item, FakeRepository<T> repo, Action<T> prepare, string op = "save", bool existing = false) where T : Entity
            {
                item.Id = Id(1);
                item.ExtensionData = Extra();
                var form = Json(item);
                T? old = null;
                if (existing)
                {
                    old = Read<T>(form);
                    old.CreatedAt = old.UpdatedAt = Before;
                    typeof(T).GetProperty("Name")!.SetValue(old, "Before");
                    prepare(old); await repo.SaveAsync(old);
                }
                var stored = old is null ? (JsonElement?)null : Json(old);
                var input = new { op, kind, now = Now, id = Id(1), form, stored, products = Products() };
                try
                {
                    if (op == "delete")
                    {
                        await repo.DeleteAsync(item.Id);
                        if (old is not null) { old.UpdatedAt = Now; old.DeletedAt = Now; }
                        cases.Add(new(label, input, new { refused = false, rows = old is null ? Array.Empty<object>() : [new { kind, record = Json(old) }] }));
                        return;
                    }
                    var draft = Read<T>(form);
                    prepare(draft);
                    await repo.SaveAsync(draft);
                    draft.CreatedAt = old?.CreatedAt ?? Now;
                    draft.UpdatedAt = old?.UpdatedAt ?? default;
                    draft.TouchUpdatedAt(Now);
                    cases.Add(new(label, input, new { refused = false, rows = new[] { new { kind, record = Json(draft) } } }));
                }
                catch (InvalidOperationException) { cases.Add(new(label, input, new { refused = true })); }
            }
            static void Prepare(Feed f) { f.Name = f.Name?.Trim(); f.Notes = Clean(f.Notes); f.Products = f.Doses(Products()); }
            static void PrepareProduct(Product p) { p.Name = p.Name?.Trim(); p.Notes = Clean(p.Notes); }
            static void PrepareRecipe(TreatmentRecipe r) { r.Name = r.Name?.Trim(); r.Method = Clean(r.Method); foreach (var i in r.Ingredients) i.Name = i.Name.Trim(); r.Ingredients.RemoveAll(i => i.Name.Length == 0 && i.Amount is null); }
            static void PreparePlan(TreatmentPlan p) { p.Name = p.Name?.Trim(); p.Notes = Clean(p.Notes); foreach (var s in p.Steps) { s.What = Clean(s.What); s.Notes = Clean(s.Notes); } }
            Feed Feed() => new() { Name = "  Ordered  ", Notes = "  ", KeepsMonths = 120, Products = [.. Doses()] };
            Product Product() => new() { Name = "  Label  ", Notes = "  text  ", DefaultDose = 0.25m, Nutrients = [new() { Nutrient = Nutrient.Iron, Percent = 0.25m, ExtensionData = Extra() }] };
            TreatmentRecipe Recipe() => new() { Name = "  Recipe  ", Method = "  Mix  ", KeepsMonths = 1, DaysBeforeEating = 365, Ingredients = [new() { Name = " ingredient ", Amount = 1, ExtensionData = Extra() }, new() { Name = " " }] };
            SoilMix Soil() => new() { Name = " Not trimmed ", Notes = "  ", Ingredients = [new() { Name = "bark ", Amount = 12, SupplyId = Id(3), ExtensionData = Extra() }, new() { Name = " " }] };
            TreatmentPlan Plan() => new() { Name = "  Plan  ", RepeatAfterDays = 1, Steps = [new() { Id = Id(20), What = "  Look  ", Notes = " ", ExtensionData = Extra() }, new() { Id = Id(21), DaysAfter = 2, RecipeId = Id(3) }] };
            foreach (var (op, exists) in new[] { ("save", false), ("save", true), ("delete", true), ("delete", false) })
            {
                string Label(string kind) => $"{kind}: {op}, existing={exists}";
                await Catalogue("feeds",Label("feed"),Feed(),new FakeFeedRepository(),Prepare,op,exists);
                await Catalogue("products",Label("product"),Product(),new FakeProductRepository(),PrepareProduct,op,exists);
                await Catalogue("treatmentRecipes",Label("recipe"),Recipe(),new FakeTreatmentRecipeRepository(),PrepareRecipe,op,exists);
                await Catalogue("soilMixes",Label("soil"),Soil(),new FakeSoilMixRepository(),s => s.Tidy(),op,exists);
                await Catalogue("treatmentPlans",Label("plan"),Plan(),new FakeTreatmentPlanRepository(),PreparePlan,op,exists);
            }
            async Task Bad<T>(string kind,string label,T model,FakeRepository<T> repo,Action<T> prepare,Action<T> breakIt) where T : Entity
            { breakIt(model); await Catalogue(kind,label,model,repo,prepare); }
            foreach (var n in new[] { 0, 121 }) await Bad("feeds",$"Feed keeps {n}",Feed(),new FakeFeedRepository(),Prepare,x => x.KeepsMonths = n);
            await Bad("feeds","Needs a product",Feed(),new FakeFeedRepository(),Prepare,x => x.Products.Clear());
            await Bad("feeds","Negative dose",Feed(),new FakeFeedRepository(),Prepare,x => x.Products[0].Amount = -0.01m);
            await Bad("feeds","No denominator",Feed(),new FakeFeedRepository(),Prepare,x => x.Products[0].Per = 0);
            await Bad("products","Negative default dose",Product(),new FakeProductRepository(),PrepareProduct,x => x.DefaultDose = -1);
            await Bad("products","Duplicate nutrient",Product(),new FakeProductRepository(),PrepareProduct,x => x.Nutrients.Add(x.Nutrients[0]));
            await Bad("products","Percent over 100",Product(),new FakeProductRepository(),PrepareProduct,x => x.Nutrients[0].Percent = 100.001m);
            await Bad("treatmentRecipes","Unnamed ingredient with amount",Recipe(),new FakeTreatmentRecipeRepository(),PrepareRecipe,x => x.Ingredients[1].Amount = 1);
            await Bad("treatmentRecipes","Unsafe day range",Recipe(),new FakeTreatmentRecipeRepository(),PrepareRecipe,x => x.DaysBeforeEating = 366);
            var pct = Soil(); pct.Unit = MixUnit.Percent; await Catalogue("soilMixes","Partial percentage is allowed",pct,new FakeSoilMixRepository(),s => s.Tidy());
            await Bad("soilMixes","Negative parts",Soil(),new FakeSoilMixRepository(),s => s.Tidy(),x => { x.Unit = MixUnit.Parts; x.Ingredients[0].Amount = -1; });
            await Bad("soilMixes","No named ingredient",Soil(),new FakeSoilMixRepository(),s => s.Tidy(),x => x.Ingredients.Clear());
            await Bad("treatmentPlans","First step starts later",Plan(),new FakeTreatmentPlanRepository(),PreparePlan,x => x.Steps[0].DaysAfter = 1);
            await Bad("treatmentPlans","Second step starts today",Plan(),new FakeTreatmentPlanRepository(),PreparePlan,x => x.Steps[1].DaysAfter = 0);
            await Bad("treatmentPlans","No step action",Plan(),new FakeTreatmentPlanRepository(),PreparePlan,x => x.Steps[0].What = " ");
            await Bad("treatmentPlans","Repeat must be positive",Plan(),new FakeTreatmentPlanRepository(),PreparePlan,x => x.RepeatAfterDays = 0);

            foreach (var op in new[] { "can", "bottle", "undo", "undoMissing" })
            foreach (var amount in op.StartsWith("undo", StringComparison.Ordinal) ? new[] { 1m } : new[] { 2.125m, 0m, -1m })
            {
                var supplies = new FakeSupplyRepository(); var entries = new FakeSupplyEntryRepository();
                var products = new FakeProductRepository(); var mixes = new FakeFeedMixingRepository();
                foreach (var p in Products()) products.Products[p.Id] = p;
                var service = new FeedMixingService(mixes,products,supplies,new StockService(supplies,entries,new FakeShoppingItemRepository(),products,new FakePotRepository(),Time));
                var feed = Feed(); feed.Id = Id(1); feed.ExtensionData = Extra();
                var recipe = Recipe(); recipe.Id = Id(1); recipe.ExtensionData = Extra();
                var mixing = new FeedMixing { Id = Id(7), FeedId = Id(1), Litres = 1, CreatedAt = Before, UpdatedAt = Before, ExtensionData = Extra() };
                if (op == "undo") mixes.Mixings[mixing.Id] = mixing;
                foreach (var i in new[] { 40,41,42,43 }) entries.Entries[Id(i)] = new SupplyEntry { Id = Id(i), UsedForId = i == 42 ? Id(8) : Id(7), SupplyId = Id(6), CreatedAt = Before, UpdatedAt = Before, DeletedAt = i == 43 ? Before : null, ExtensionData = Extra() };
                var input = new { op, now = Now, id = Id(7), feed, recipe, products = Products(), amount, day = Today, mixing = op == "undo" ? Json(mixing) : (JsonElement?)null, entries = entries.Entries.Values.Select(e => Json(e)).ToArray() };
                var rows = new List<object>(); var label = $"{op} {amount}";
                try
                {
                    if (op.StartsWith("undo", StringComparison.Ordinal))
                    {
                        await service.DeleteAsync(Id(7));
                        foreach (var e in entries.Entries.Values.Where(e => e.IsDeleted && e.DeletedAt != Before))
                        { e.UpdatedAt = Now; e.DeletedAt = Now; rows.Add(new { kind = "supplyEntries", record = Json(e) }); }
                        if (mixing.IsDeleted) { mixing.UpdatedAt = Now; mixing.DeletedAt = Now; rows.Add(new { kind = "feedMixings", record = Json(mixing) }); }
                    }
                    else
                    {
                        var result = op == "can" ? await service.MixAsync(feed,amount,Today) : await service.MixBottleAsync(recipe,amount,Today);
                        result.Id = Id(7); result.CreatedAt = result.UpdatedAt = Now;
                        rows.Add(new { kind = "feedMixings", record = Json(result) });
                    }
                    cases.Add(new(label,input,new { refused = false, rows }));
                }
                catch (InvalidOperationException) { cases.Add(new(label,input,new { refused = true })); }
            }
            Check("feed-catalogue-writes.json","Web save preparation, model/repository validation and FeedMixingService writes; deterministic ids and clock. Products receive parsed nutrient rows.",cases);
        }
    }
}
