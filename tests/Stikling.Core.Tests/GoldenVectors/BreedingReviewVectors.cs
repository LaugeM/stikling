using System.Globalization;
using System.Text.Json;
using Stikling.Core.Crosses;
using Stikling.Core.Models;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void The_breeding_forms_use_the_same_stored_values_and_choices_as_the_web()
    {
        Check("breeding-review.json", "Stored decimals, optional methods and ordered choices for the eight breeding pages.", BreedingReviewExamples.Build());
    }

    private static class BreedingReviewExamples
    {
        public static List<Case> Build()
        {
            var day = new DateOnly(2026, 12, 12);
            var results = new List<Case>();
            foreach (var raw in new[] { "0.00000000000000000000000000015", "1.00000000000000000000000000005",
                "4e-29", "5e-29", "6e-29", "-6e-29", "1e6", "1000000.000000000000000000000004",
                "1000000.000000000000000000000005", "1000000.00000000000000000000005", "999999.99999999999999999999999",
                "1000000.0000000000000000000000499", "1000000.0000000000000000000000500", "1000000.0000000000000000000000501",
                "100000000000000000000000000005e-23" })
            foreach (var quoted in new[] { false, true })
            {
                var value = quoted ? JsonSerializer.Serialize(raw) : raw;
                var cross = JsonSerializer.Deserialize<Cross>("{\"podParentName\":\"A\",\"pollenParentName\":\"B\",\"seedAmount\":" + value + "}", JsonSerializerOptions.Web)!;
                var lot = JsonSerializer.Deserialize<SeedLot>("{\"genus\":\"A\",\"amount\":" + value + "}", JsonSerializerOptions.Web)!;
                results.Add(new Case($"Seed amount {raw} as " + (quoted ? "text." : "a number."), new { type = "amount", value = JsonDocument.Parse(value).RootElement.Clone() },
                    new { cross.HasSeed, crossValid = cross.Validate(day).Count == 0, lotValid = lot.Validate(day).Count == 0 }));
            }
            foreach (var method in new[] { "FutureBrush", "Brush", "brush", "0", "Other" })
            {
                var row = JsonSerializer.Deserialize<Cross>(JsonSerializer.Serialize(new { method }), JsonSerializerOptions.Web)!;
                results.Add(new Case("Stored method " + method + ".", new { type = "method", method }, row.Method.HasValue));
            }
            var early = new Cross { Id = Id(101), CreatedAt = Now, PollinatedOn = day };
            var late = new Cross { Id = Id(102), CreatedAt = Now.AddHours(1), PollinatedOn = day };
            var book = new CrossBook([early,late],[],[],[]);
            results.Add(new Case("A tie on the lot form is not a tie in the log.",new { type = "crossOptions", rows = new[] {Json(early),Json(late)} },
                new { form = book.Crosses.OrderByDescending(c => c.PollinatedOn).Select(c=>c.Id).ToArray(), log = book.Log().Select(r=>r.View.Cross.Id).ToArray() }));
            var names = new[] { "Owire","E-la","Éla","O-wire","Ela","O wire","E\u0301la","eLA","É-a","E-b", "O_wire", "Aa", "Å", "Aal", "Ål" };
            foreach (var lang in new[] {"en","da"})
            {
                var culture = CultureInfo.GetCultureInfo(lang);
                results.Add(new Case("The three pickers sort whole names in " + lang + ".", new { type = "names", lang, names },
                    names.OrderBy(n=>n,StringComparer.Create(culture,true)).ToArray()));
            }
            // The picker compares whole names, including punctuation and the case-sensitive
            // Danish aa contractions. Reversed inputs also check stability when names tie.
            var marks = Enumerable.Range(32, 95).Select(i => (char)i).Where(c => !char.IsAsciiLetterOrDigit(c))
                .Select(c => $"Plant{c}Co").ToArray();
            string[] words = ["Plant/Co", "Plant.Co", "Plánt.Co", "Plánt/Co", "Áb", "Ab", "Ac",
                "aAl", "Aal", "Ål", "AAL", "aAA", "AaA", "Aaa", "AAA", "aam", "Søren", "Soren", "Zoe", "Zoë",
                "A\u030al", "P A", "P-A", "P.A", "p-a"];
            foreach (var lang in new[] { "en", "da" })
            foreach (var group in new[] { ("punctuation", marks), ("words", words) })
            foreach (var reversed in new[] { false, true })
            {
                var input = reversed ? group.Item2.Reverse().ToArray() : group.Item2;
                var comparer = StringComparer.Create(CultureInfo.GetCultureInfo(lang), true);
                results.Add(new Case($"The {lang} {group.Item1} picker keeps {(reversed ? "reversed" : "forward")} ties.",
                    new { type = "names", lang, names = input }, input.OrderBy(n => n, comparer).ToArray()));
            }
            return results;
        }
    }
}
