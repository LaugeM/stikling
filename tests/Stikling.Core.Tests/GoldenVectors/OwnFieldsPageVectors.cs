using System.Globalization;
using System.Text.Json;
using Stikling.Core.Fields;
using Stikling.Core.Models;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Own_fields_page_reads_order_and_counts_from_the_service() => OwnFieldsPageExamples.Run();

    private static class OwnFieldsPageExamples
    {
        public static async Task Run()
        {
            var definitions = new List<JsonElement>();
            void Field(int id, string name, object kind, bool deleted = false)
            {
                definitions.Add(Json(new { id = Id(id), name, kind, isLink = id == 10, severalPicks = id == 11,
                    choices = id == 11 ? new[] { "East", "West" } : [], future = 43,
                    deletedAt = deleted ? Now : (DateTimeOffset?)null }));
            }
            Field(10, "Ål", "FutureKind");
            Field(11, "Aal", "Choice");
            Field(12, "Zen", "Number");
            Field(13, "Removed", "Date", true);
            Field(14, "Date", "2");
            Field(15, "Ål", 2);
            // Punctuation carries primary weight in the service, accents are secondary,
            // and ties (including case/canonical equivalents) keep their input order.
            string[] nameCases = ["Sorta", "Sort-z", "Sort z", "Type-1", "Type A",
                "Rosé-frø", "Rose-jord", "Rosé z", "Rose a", "Rose-j", "Rosé-j",
                "Rose\u0301-j", "ROSE-J", "Sort_z", "Sort.z", "Sort,z", "Sort/z"];
            for (int i = 0; i < nameCases.Length; ++i) Field(20 + i, nameCases[i], "Text");
            var samples = new[] { " 2,50 ", "2024-02-29", "2025-02-29", "", " \u0085", "East\n\nWest", "East\nEast", "79228162514264337593543950336" };
            var plants = samples.Select((v, i) => Json(new { id = Id(101 + i),
                ownFields = new Dictionary<Guid, string> { [Id(10)] = v, [Id(11)] = v }, nickname = "Test plant" })).ToList();
            plants.Add(Json(new { id = Id(201), ownFields = new Dictionary<Guid,string> { [Id(10)] = "unused" }, deletedAt = Now }));
            var fs = new FakeOwnFieldRepository();
            var ps = new FakePlantRepository();
            foreach (var raw in definitions) { var field = Read<OwnField>(raw); fs.Fields.Add(field.Id, field); }
            foreach (var raw in plants) { var plant = Read<Plant>(raw); ps.Plants.Add(plant.Id, plant); }
            var service = new OwnFieldService(fs, ps);
            List<Case> cases = [];
            var original = CultureInfo.CurrentCulture;
            try
            {
                foreach (var culture in new[] { "da-DK", "en-US" })
                {
                    CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(culture);
                    var rows = new List<object>();
                    foreach (var field in await service.GetAllAsync())
                    {
                        rows.Add(new { field.Id, field.Name, kind = field.Kind.ToString(), field.HoldsLink,
                            field.TakesSeveral, field.Choices, uses = await service.UseCountAsync(field.Id),
                            multiple = await service.SeveralPicksCountAsync(field.Id),
                            notNumber = await service.NotFittingCountAsync(field.Id, OwnFieldKind.Number),
                            notDate = await service.NotFittingCountAsync(field.Id, OwnFieldKind.Date) });
                    }
                    cases.Add(new Case(culture, new { culture, fields = definitions, plants }, rows));
                }
            }
            finally { CultureInfo.CurrentCulture = original; }
            Check("own-fields-page.json", "Compare the live field list, order, choices and counts produced by OwnFieldService.", cases);
        }
    }
}
