using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.SoilMixes;
using Stikling.Core.Stock;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Soil_mix_page_reads_the_same_recipes_counts_batches_and_stock() => SoilMixPageCases.Run();

    [Fact]
    public void Soil_mix_page_reads_wire_values_like_core() => SoilMixPageCases.CheckWire();

    private static class SoilMixPageCases
    {
        public static void CheckWire()
        {
            var cases = new List<Case>();
            var mix = new SoilMix { Id = Id(10), Name = "Bark" };
            foreach (var (kind, field, value, present) in new (string, string, object?, bool)[]
            {
                ("plants", "status", null, false),
                ("plants", "livesElsewhere", null, true),
                ("plants", "livesElsewhere", false, true),
                ("plants", "livesElsewhere", true, true),
                ("plants", "livesElsewhere", "false", true),
                ("plants", "status", "٠", true),
                ("plants", "status", null, true),
                ("plants", "status", 100, true),
                ("plants", "status", "2147483647", true),
                ("plants", "status", "2147483648", true),
                ("plants", "status", "active", true),
                ("propagations", "stage", null, false),
                ("propagations", "stage", null, true),
                ("propagations", "stage", "٠", true),
                ("propagations", "stage", "2147483647", true),
                ("propagations", "stage", "2147483648", true),
                ("propagations", "stage", "Rooting, Failed", true),
                ("propagations", "stage", "done", true)
            })
            {
                var plant = new Dictionary<string, object?> { ["id"] = Id(60), ["soilMixId"] = mix.Id };
                var cutting = new Dictionary<string, object?> { ["id"] = Id(61), ["soilMixId"] = mix.Id };
                if (present)
                    (kind == "plants" ? plant : cutting)[field] = value;
                var inputPlants = new[] { Json(plant) };
                var inputCuttings = new[] { Json(cutting) };
                object expected;
                try
                {
                    var plants = inputPlants.Select(Read<Plant>).ToArray();
                    var cuttings = inputCuttings.Select(Read<Propagation>).ToArray();
                    expected = new { refused = false, count = MixUse.List([mix], plants).Single().Plants,
                        plants = MixUse.PlantsIn(mix.Id, plants).Select(p => p.Id),
                        cuttings = SoilMixService.CuttingsIn(mix.Id, cuttings) };
                }
                catch (JsonException)
                {
                    expected = new { refused = true };
                }
                cases.Add(new($"{kind} {field} {(present ? Json(value).ToString() : "missing")}",
                    new { mixes = new[] { mix }, plants = inputPlants, propagations = inputCuttings }, expected));
            }
            Check("soil-mix-page-wire.json", "Read counts with missing or unusual enum and boolean fields using the real Core models.", cases);
        }

        public static void Run()
        {
            var cases = new List<Case>();
            var culture = CultureInfo.CurrentCulture;
            var ui = CultureInfo.CurrentUICulture;
            try
            {
                foreach (var language in new[] { "en-US", "da-DK" })
                {
                    CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                    string[] names = ["aA", "Å", "Aa", "a-b", "ab", "a b", "Oeuf", "Œuf", "Gross", "Groß"];
                    var bark = new Supply { Id = Id(80), Name = " Bark ", Kind = SupplyKind.Mixing, Unit = SupplyUnit.Millilitres };
                    var soil = new Supply { Id = Id(81), Name = "Soil", Unit = SupplyUnit.Kilograms };
                    Supply[] supplies = [soil, new() { Id = Id(79), Name = "BARK", Kind = SupplyKind.Other }, bark,
                        new() { Id = Id(82), Name = "Gone", DeletedAt = Now }];
                    foreach (var (unit, first, second, volume) in new (MixUnit, decimal?, decimal?, decimal)[]
                             { (MixUnit.Parts, 1, 2, 1), (MixUnit.Percent, 10.505m, 20, 1.05m),
                               (MixUnit.Parts, null, 2, 0.0005m), (MixUnit.None, 8, 2, 12),
                               (MixUnit.Parts, 0, 0, 0), (MixUnit.Parts, 1, -0.5m, 0.9995m) })
                    {
                        var mix = new SoilMix { Id = Id(10), Name = "Z", Unit = unit, Ingredients = [
                            new() { Name = " Bark ", Amount = first, SupplyId = bark.Id },
                            new() { Name = "Soil", Amount = second, SupplyId = soil.Id },
                            new() { Name = "  ", Amount = 2 }] };
                        var mixes = names.Select((name, i) => new SoilMix { Id = Id(20+i), Name = name,
                            RetiredOn = i == 9 ? Today : null }).Append(mix).ToArray();
                        Plant[] plants = [new() { Id = Id(60), Nickname = "B", SoilMixId = mix.Id },
                            new() { Id = Id(61), Nickname = "Gone", Status = PlantStatus.Sold, SoilMixId = mix.Id },
                            new() { Id = Id(62), LivesElsewhere = true, SoilMixId = mix.Id },
                            new() { Id = Id(63), PottedWithPlantId = Id(60), SoilMixId = mix.Id }];
                        Propagation[] props = [new() { Id = Id(64), SoilMixId = mix.Id },
                            new() { Id = Id(65), Stage = PropagationStage.Done, SoilMixId = mix.Id }];
                        var batch = new SoilBatch { Id = Id(70), SoilMixId = mix.Id, MixedOn = Today };
                        BatchMixing[] mixings = [new() { Id = Id(71), BatchId = batch.Id, Litres = .52m, MixedOn = Today },
                            new() { Id = Id(72), BatchId = batch.Id, Litres = .75m, MixedOn = Today.AddDays(-1) },
                            new() { Id = Id(73), BatchId = batch.Id, Litres = 34, DeletedAt = Now }];
                        var batches = new[] { batch };
                        static string? Num(decimal? n) => n?.ToString("0.############################", CultureInfo.InvariantCulture);
                        cases.Add(new($"{language}:{unit}, {first}/{second}, {volume}",
                            new { language, mixes, plants, propagations = props, supplies, batches, mixings, volume, mixId = mix.Id,
                                common = SoilMixIngredients.Common },
                            new { order = MixUse.List(mixes, plants).Select(u => u.Mix.Id),
                                count = MixUse.List(mixes, plants).Single(u => u.Mix.Id == mix.Id).Plants,
                                plants = MixUse.PlantsIn(mix.Id, plants).Select(p => p.Id),
                                cuttings = SoilMixService.CuttingsIn(mix.Id, props), suggestions = SoilMixIngredients.Suggestions(mixes),
                                mix.Recipe, total = Num(mix.Total), mix.PercentAddsUp, mix.CanMeasureOut,
                                shares = mix.Batch(volume)?.Select(s => Num(s.Litres)), volumeText = SoilMix.Volume(volume),
                                links = mix.Ingredients.Select(i => i.SupplyId ?? Takeoff.Suggest(i.Name, supplies)?.Id),
                                suggested = Takeoff.Suggest("bark", supplies)?.Id,
                                takeoff = Takeoff.ForMixing(mix, volume, supplies).Select(l => Num(l.Amount)),
                                takeoffNames = Takeoff.ForMixing(mix, volume, supplies).Select(l => l.SupplyName),
                                batchTotal = Num(SoilBatches.Options(batches, mixings).Single().Litres) }));
                    }
                }
            }
            finally { CultureInfo.CurrentCulture = culture; CultureInfo.CurrentUICulture = ui; }
            Check("soil-mix-page.json", "Read the mixes page, recipes, ingredient shares, batch totals and stock check in English and Danish.", cases);
        }
    }
}
