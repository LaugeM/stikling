using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Promises;
using Stikling.Core.Sellers;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Promise_and_seller_pages_follow_the_core_records()
    {
        var day = new DateOnly(2024, 04, 01);
        var sellers = new Seller[] {
            new() { Id = Id(101), Name = "Fern house", Kind = SellerKind.Person },
            new() { Id = Id(102), Name = "Old name", DeletedAt = Now, MergedIntoId = Id(101) },
            new() { Id = Id(103), Name = "Fern House", CreatedAt = Now }
        };
        var plants = new Plant[] {
            new() { Id = Id(201), SellerId = Id(102), Nickname = "Zed", AcquiredOn = LooseDate.Of(day), PricePaid = 2.75m,
                ArrivedIn = ArrivalRating.Poor, ArrivalProblems = [ArrivalProblem.Damaged] },
            new() { Id = Id(202), Source = " Fern  House ", Nickname = "Ash", AcquiredOn = LooseDate.Of(day),
                PricePaid = 0m, Status = PlantStatus.GivenAway, ArrivedIn = ArrivalRating.Good },
            new() { Id = Id(203), SellerId = Id(404), Source = "Fern house" },
            new() { Id = Id(204), SellerId = Id(101), DeletedAt = Now }
        };
        var batches = new Propagation[] { new() { Id = Id(301), Source = "Fern house", Nickname = "Bud", ArrivedIn = ArrivalRating.Poor,
            ArrivalProblems = [ArrivalProblem.Damaged, ArrivalProblem.RootRot] } };
        var pests = new PestCase[] {
            new() { Id = Id(401), StartedOn = day.AddDays(30), Scope = PestScope.PickedPlants, PlantIds = [Id(201), Id(202)] },
            new() { Id = Id(402), StartedOn = day.AddDays(31), Scope = PestScope.PickedPlants, PlantIds = [Id(201)] },
            new() { Id = Id(403), StartedOn = day, Scope = PestScope.Everywhere }
        };
        var promises = new Promise[] {
            new() { Id = Id(501), Of = PromiseOf.Plant, SubjectId = Id(201), To = "P", State = PromiseState.Dropped, MadeOn = day.AddDays(1) },
            new() { Id = Id(502), Of = PromiseOf.Plant, SubjectId = Id(201), To = "Q", Price = 3.125m, Note = "Note", MadeOn = day },
            new() { Id = Id(503), Of = PromiseOf.Plant, SubjectId = Id(201), To = "R", State = PromiseState.Asked, MadeOn = day.AddDays(2) },
            new() { Id = Id(504), Of = null, SubjectId = Id(201), To = "S", MadeOn = day },
            new() { Id = Id(505), Of = PromiseOf.Plant, SubjectId = Id(201), DeletedAt = Now }
        };
        var directory = new SellerList(sellers);
        var s = SellerSummary.For(sellers[0], directory, plants, batches, pests);
        Check("promise-seller-pages.json", "Read a merged seller, its outcomes and open and settled promises.", [
            new Case("A merge, a legacy name and an early case on two plants.", new {sellers, plants, batches, pests, promises},
                new { plants = s.Plants.Select(p => p.Id), batches = s.Propagations.Select(p => p.Id),
                    s.Total, s.StillHere, s.GivenAway, s.PestCases, s.PlantsWithPests, s.ArrivedGood, s.ArrivedPoor,
                    s.PaidCount, s.PaidTotal, s.PaidAverage,
                    promises = PromiseRules.For(promises, PromiseOf.Plant, Id(201)).Select(p => p.Id) })
        ]);
    }

    [Fact]
    public void Seller_review_examples_keep_different_names_and_future_plant_states_separate()
    {
        List<Case> cases = [];
        var previous = CultureInfo.CurrentCulture;
        try
        {
            foreach (var language in new[] { "en-US", "da-DK" })
            {
                CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(language);
                var cmp = StringComparer.CurrentCultureIgnoreCase;
                string[] words = ["Plant!Co", "Plant Co", "Plant\"Co", "Plant-Co", "PlantCo", "Plañt Co", "Plánt!Co",
                    "Ac", "Áb", "AB", "Ål", "Aal", "Åland", "Aaland"];
                string[] ligatures = ["Groß", "Gross", "GROSS", "Größ", "Gröss", "Große", "Grosse", "Grossé",
                    "Großd", "Grosst", "Æble", "Aeble", "AEBLE", "Äeble", "Aéble", "Aeblé", "Æblé", "Æbla", "Aeblz",
                    "sß", "ßs", "sss", "Straße", "Strasse", "STRASSE", "aÆ", "Æa",
                    "aAl", "Aal", "Ål", "ål", "AAL", "aam", "ab", "AB"];
                var forward = ligatures.OrderBy(t => t, cmp).ToArray();
                var reverse = ligatures.Reverse().OrderBy(t => t, cmp).ToArray();
                var ordered = words.OrderBy(t => t, cmp).ToArray();
                var punctuation = Enumerable.Range(32,95).Select(i => (char)i).Where(c => !char.IsAsciiLetterOrDigit(c)).ToArray();
                var marks = punctuation.OrderBy(c => $"p{c}z", cmp).Select(c => c.ToString()).ToArray();
                cases.Add(new Case($"Seller names in {language}.", new { language, words, ligatures },new { ordered, marks, forward, reverse,
                    doubleA = Math.Sign(cmp.Compare("Aal","Ål")), space = Math.Sign(cmp.Compare("Plant Co","Plant!Co")),
                    dash = Math.Sign(cmp.Compare("Plant-Co","Plant\"Co")) }));
            }
        }
        finally { CultureInfo.CurrentCulture = previous; }
        JsonElement[] values = [Json(101), Json("101"), Json(" 101 "), Json(" -27 "), Json("Died"), Json(1), Json(" 1 "), Json("Active")];
        var seller = new Seller { Id = Id(101), Name = "Synthetic" };
        var plants = values.Select((v,n) => new Plant { Id = Id(201+n), SellerId = seller.Id, Nickname = $"Plant {n}",
            Status = v.Deserialize<PlantStatus>(JsonSerializerOptions.Web) }).ToList();
        var summary = SellerSummary.For(seller,new SellerList([seller]),plants,[],[]);
        cases.Add(new Case("Numeric and named plant statuses.", new { values }, new { summary.Died,summary.StillHere,
            states = plants.Select(v=>v.Status.ToString()),
            notes = plants.Select(v=>v.InCollection ? null : Enum.IsDefined(v.Status) ? $"Status{v.Status}" : v.Status.ToString()) }));
        Check("seller-review-examples.json", "Language-specific seller, merge and plant ordering and future plant statuses.", cases);
    }
}
