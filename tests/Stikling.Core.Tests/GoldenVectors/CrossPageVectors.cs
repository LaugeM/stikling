using Stikling.Core.Crosses;
using Stikling.Core.Models;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void The_cross_pages_show_live_parents_and_count_split_seedlings_once()
    {
        Check("crosses-seeds-pages.json", "The cross log, seed lot, tests and parent names read from a synthetic collection.", CrossPageExamples.Build());
    }

    private static class CrossPageExamples
    {
        public static List<Case> Build()
        {
            var day = new DateOnly(2026, 12, 12);
            var pod = new Plant { Id = Id(101), Nickname = "Fern" };
            var cross = new Cross { Id = Id(102), PodParentPlantId = pod.Id, PodParentName = "Old name", PollenParentName = "Other", PollinatedOn = day };
            var lot = new SeedLot { Id = Id(103), CrossId = cross.Id, CollectedOn = day };
            var p = new Propagation { Id = Id(104), SeedLotId = lot.Id, InitialCount = 8, SeedsGerminated = 5, SplitOffCount = 2, StartedOn = day };
            var split = new Propagation { Id = Id(105), SeedLotId = lot.Id, SplitFromId = p.Id, InitialCount = 2, StartedOn = day.AddDays(1), Verdict = KeepVerdict.Keep };
            var test = new GerminationTest { Id = Id(106), SeedLotId = lot.Id, TestedOn = day, Sown = 8, CameUp = 5 };
            var cases = new List<Case>();
            foreach (var missing in new[] { false, true })
            {
                var plants = missing ? Array.Empty<Plant>() : new[] { pod };
                var book = new CrossBook([cross], [lot], [p, split], plants, [test]);
                var row = Assert.Single(book.Log(CrossLogFilter.NotKnown));
                var lv = book.LotView(lot);
                cases.Add(new Case(missing ? "The missing parent falls back to the saved name." : "The plant name replaces the old label.",
                    new { crosses = new[] { Json(cross) }, seedLots = new[] { Json(lot) }, plants = plants.Select(v => Json(v)).ToList(),
                        propagations = new[] { Json(p), Json(split) }, germinationTests = new[] { Json(test) } },
                    new { parent = row.View.Pod.Name, row.View.Title, row.Seedlings.Sown, row.Seedlings.CameUp, row.Seedlings.Growing,
                        row.Seedlings.Alive, row.Seedlings.Kept, lotTitle = lv.Title, seedsSown = lv.Sowings.SeedsSown, percent = lv.LatestTest!.Percent, pollenAge = PollenService.Age(day.AddDays(-60), day),
                        errors = new Cross { PollinatedOn = day.AddDays(1), SeedRipeOn = day, FlowersPollinated = 0, SeedAmount = -1m }.Validate(day) }));
            }
            return cases;
        }
    }
}
