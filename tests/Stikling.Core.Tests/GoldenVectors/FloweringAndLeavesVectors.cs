using System.Text.Json;
using Stikling.Core.Flowering;
using Stikling.Core.Leaves;
using Stikling.Core.Models;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Flowering_and_leaves_match_what_the_plant_page_shows() => GrowthExamples.Run();

    private static class GrowthExamples
    {
        private static readonly Guid Plant = Id(1);
        private static readonly Guid Cutting = Id(2);

        public static async Task Run()
        {
            var cases = new List<Case>();
            var next = 100;

            JsonElement Mark(string stage, string? on, bool deleted = false) => Json(new
            {
                id = Id(next++), plantId = Plant, stage, on, createdAt = Now.AddMinutes(next), deletedAt = deleted ? Now : (DateTimeOffset?)null
            });

            void Usual(string name, DateOnly today, params JsonElement[] marks)
            {
                var usual = UsualStart.Of(Flowerings.Of(marks.Select(Read<FloweringMark>), Plant, today), today);
                cases.Add(new(name, new { rule = "usualStart", plant = Plant, today, marks }, usual));
            }

            var autumn = new DateOnly(2026, 11, 1);
            Usual("No marks say nothing about when it usually starts.", autumn);
            Usual("One year is not enough to say when it usually starts.", autumn, Mark("Buds", "2025-03-04"), Mark("Done", "2025-05-01"));
            Usual("Two years give the latest month any of them started in.", new(2026, 4, 30),
                Mark("Buds", "2024-03-04"), Mark("Done", "2024-05-01"), Mark("InFlower", "2025-04"), Mark("Done", "2025-06"));
            Usual("It is late from the first day of the month after.", new(2026, 5, 1),
                Mark("Buds", "2024-03-04"), Mark("Done", "2024-05-01"), Mark("InFlower", "2025-04"), Mark("Done", "2025-06"));
            Usual("December is never late in the same year.", new(2026, 12, 31),
                Mark("InFlower", "2023-12-10"), Mark("Done", "2023-12-20"), Mark("InFlower", "2024-12-10"), Mark("Done", "2024-12-20"));
            Usual("A leap day ends February.", new(2028, 2, 29),
                Mark("InFlower", "2025-02-10"), Mark("Done", "2025-02-20"), Mark("InFlower", "2026-01"), Mark("Done", "2026-02"));
            Usual("A year alone does not count as a start.", autumn,
                Mark("InFlower", "2023"), Mark("Done", "2023"), Mark("InFlower", "2025-04"), Mark("Done", "2025-06"));
            Usual("A year alone that is this year still means it has started.", autumn,
                Mark("InFlower", "2024-03"), Mark("Done", "2024-04"), Mark("InFlower", "2025-04"), Mark("Done", "2025-06"), Mark("InFlower", "2026"));
            Usual("A lone done has no start, but its year is not late.", autumn,
                Mark("InFlower", "2024-03"), Mark("Done", "2024-04"), Mark("InFlower", "2025-04"), Mark("Done", "2025-06"), Mark("Done", "2026-02-01"));
            Usual("Two flowerings in the same year are one year.", autumn,
                Mark("InFlower", "2025-02"), Mark("Done", "2025-03"), Mark("InFlower", "2025-08"), Mark("Done", "2025-09"));
            Usual("Deleted marks, unknown stages and marks with no day are left out.", autumn,
                Mark("InFlower", "2024-03", deleted: true), Mark("Seedpods", "2024-04"), Mark("InFlower", null), Mark("InFlower", "2025-04"), Mark("Done", "2025-06"));

            var service = new FloweringService(null!, null!, Time);
            LooseDate? Loose(string? text) => text is null ? null : LooseDate.TryParse(text, out var date) ? date : throw new ArgumentException(text);
            void Past(string name, string? buds, string flower, string? until)
            {
                var budsFrom = Loose(buds);
                var from = Loose(flower)!;
                var end = Loose(until);
                var messages = service.PastErrors(budsFrom, from, end);
                var errors = messages.Select(m => m switch
                {
                    "A flowering can't be dated in the future." => "InFuture",
                    "The buds have to come before the flowers." => "BudsAfterFlowers",
                    "The flowering can't end before it began." => "EndBeforeBegin",
                    _ => throw new InvalidOperationException(m)
                }).ToList();
                cases.Add(new(name, new { rule = "pastErrors", today = Today, buds, flower, until }, errors));
            }

            Past("A month alone is enough for a past flowering.", null, "2025-04", null);
            Past("All three in order are fine.", "2025-03-02", "2025-04", "2025");
            Past("All three in order with days are fine.", "2025-03-02", "2025-04-02", "2025-05-02");
            Past("The same day for all three is fine.", "2025-03-02", "2025-03-02", "2025-03-02");
            Past("Today is not in the future.", null, "2026-11-01", null);
            Past("Tomorrow is in the future.", null, "2026-11-02", null);
            Past("An end next month is in the future.", null, "2026-10", "2026-12");
            Past("Buds after the flowers are wrong.", "2025-05", "2025-04", null);
            Past("An end before the flowers is wrong.", null, "2025-04", "2025-03-31");
            Past("Everything wrong is said in one order.", "2026-12", "2026-11-20", "2026-01");

            JsonElement Leaf(Guid subject, string on, string rating, int minutes = 0, bool deleted = false) => Json(new
            {
                id = Id(next++), subjectType = subject == Plant ? "Plant" : "Propagation", subjectId = subject, on, rating,
                createdAt = Now.AddMinutes(minutes), deletedAt = deleted ? Now : (DateTimeOffset?)null
            });

            async Task Leaves(string name, string? acquiredOn, bool fromCutting, params JsonElement[] leaves)
            {
                var plant = Json(new { id = Plant, acquiredOn, fromPropagationId = fromCutting ? Cutting : (Guid?)null });
                var repository = new FakeLeafRepository();
                foreach (var leaf in leaves.Select(Read<Leaf>))
                    repository.Leaves[leaf.Id] = leaf;
                var log = new LeafService(repository, null!, Time);
                var onPlant = await log.ForPlantAsync(Read<Plant>(plant));
                var onCutting = await log.ForPropagationAsync(Cutting);
                cases.Add(new(name, new { rule = "leaves", plant, cutting = Cutting, leaves }, new
                {
                    plant = onPlant.Select(l => new { l.Leaf.Id, l.AsCutting }),
                    plantTrend = LeafTrends.Of(onPlant.Select(l => l.Leaf)),
                    cutting = onCutting.Select(l => new { l.Leaf.Id, l.AsCutting }),
                    cuttingTrend = LeafTrends.Of(onCutting.Select(l => l.Leaf))
                }));
            }

            await Leaves("A plant without leaves has no trend.", null, false);
            await Leaves("The newest day comes first, then the one logged last.", null, false,
                Leaf(Plant, "2026-10-01", "High", 5), Leaf(Plant, "2026-10-20", "Low"), Leaf(Plant, "2026-10-01", "Medium", 9),
                Leaf(Plant, "2026-10-25", "High", deleted: true), Leaf(Id(77), "2026-10-26", "Reverted"));
            await Leaves("A reverted newest leaf is said first.", null, false,
                Leaf(Plant, "2026-10-01", "High"), Leaf(Plant, "2026-10-02", "Medium"), Leaf(Plant, "2026-10-03", "Reverted"));
            await Leaves("Two steps down in a row are a trend.", null, false,
                Leaf(Plant, "2026-10-01", "High"), Leaf(Plant, "2026-10-02", "Medium"), Leaf(Plant, "2026-10-03", "Low"));
            await Leaves("A step down from an all white leaf does not count.", null, false,
                Leaf(Plant, "2026-10-01", "AllWhite"), Leaf(Plant, "2026-10-02", "High"), Leaf(Plant, "2026-10-03", "Medium"));
            await Leaves("The same twice is not a step down.", null, false,
                Leaf(Plant, "2026-10-01", "High"), Leaf(Plant, "2026-10-02", "Medium"), Leaf(Plant, "2026-10-03", "Medium"));
            await Leaves("An unknown rating is listed but left out of the trend.", null, false,
                Leaf(Plant, "2026-10-01", "High"), Leaf(Plant, "2026-10-02", "Medium"), Leaf(Plant, "2026-10-03", "Speckled"), Leaf(Plant, "2026-10-04", "Low"));
            JsonElement[] Both() =>
            [
                Leaf(Cutting, "2026-02-10", "High"), Leaf(Cutting, "2026-03-31", "Medium"), Leaf(Cutting, "2026-04-01", "Low"),
                Leaf(Cutting, "2027-01-01", "Reverted"), Leaf(Plant, "2026-05-01", "Low")
            ];
            await Leaves("The cutting's leaves count until the day it was potted up.", "2026-03-31", true, Both());
            await Leaves("A month reaches to its last day.", "2026-03", true, Both());
            await Leaves("A year reaches to its last day.", "2026", true, Both());
            await Leaves("All of the cutting's leaves count when the day is not known.", null, true, Both());
            await Leaves("Only the plant's own leaves count when it was not potted up from a cutting.", "2026-03", false, Both());

            Check("flowering-and-leaves.json", "Synthetic flowering marks and leaves with what a plant's or a propagation's page works out from them: when it usually starts to flower, what is wrong with a past flowering, and which leaves are listed with which trend.", cases);
        }
    }
}
