using System.Globalization;
using System.Text.Json;
using Stikling.Core.Away;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void The_sitter_sheet_review_cases_keep_the_web_order_and_accept_wire_enum_values()
    {
        var cases = new List<Case>();
        foreach (var language in new[] { "en", "da" })
        {
            CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
            void Add(string group, string label, IEnumerable<JsonElement> plantRows, object? defaultMethod = null)
            {
                var rows = plantRows.ToList();
                var template = defaultMethod is null ? new SitterSheet() : Read<SitterSheet>(Json(new { defaultMethod }));
                var view = SitterSheetBuilder.Build(template, [], rows.Select(Read<Plant>).ToList(), [], [], [], null, [], Places.None,
                    Hemisphere.Northern, Time);
                cases.Add(new Case(language + " " + group + " " + label, new { language, group, rows, sheet = Json(template) },
                    new { cards = view.Subjects.Select(s => new { s.Name, rain = s.Water != null, special = s.How != null }),
                        steps = view.Box.Steps.Count, labels = view.Box.Steps.Select(s => s.Name != null) }));
            }
            JsonElement P(int n, string name, string field, object? value) =>
                Json(new Dictionary<string, object?> { ["id"] = Id(n), ["nickname"] = name, [field] = value });
            foreach (var (label, water) in new (string, object?)[] { ("exact", "Rain"), ("lower", "rain"), ("numeric", 2),
                ("number string", "2"), ("future", "Future"), ("blank", null) })
                Add("water", label, [P(101, "Plant", "waterType", water)]);
            foreach (var (label, field, value) in new (string,string,object)[] { ("active", "status", 0), ("future status", "status", 101),
                ("known reservoir", "medium", 2), ("future medium", "medium", 101), ("quoted active", "status", "0") })
                Add("plant", label, [P(101, "Plant", field, value)]);
            Add("method", "not said", [P(101,"Plant","waterBy",null)]);
            Add("method", "future number", [P(101,"Plant","waterBy",101)]);
            Add("method", "same future number", [P(101,"Plant","waterBy",101)],101);
            Add("method", "different future numbers", [P(101,"Plant","waterBy",101)],102);
            foreach (var names in new[] { new[] { "Aal", "Ål" }, new[] { "Ål", "Aal" }, new[] { "ab", "a-b" },
                new[] { "Æ", "Ae" }, new[] { "Æble", "Aeble" }, new[] { "ø", "ö", "o" },
                new[] { "Glasa", "Glas A" }, new[] { "Sorta", "Sort z" }, new[] { "Ål", "aAl" },
                new[] { "aAl", "Ål" }, new[] { "aa", "Aa", "AA", "aA", "Å" },
                new[] { "Á ø", "A z" }, new[] { "Glasa", "Glas-A", "Glas A", "Glas_A", "Glas.A" } })
                Add("order", string.Join("/",names), names.Select((n,j) => P(101+j,n,"waterBy",null)));
        }
        Check("sitter-sheet-review.json","Wire choices and the stable order on the English and Danish sheets.",cases);
    }
}
