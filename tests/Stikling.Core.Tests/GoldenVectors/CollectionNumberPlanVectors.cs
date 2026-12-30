using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Plants;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Collection_number_previews_match_the_number_all_plan()
    {
        JsonElement PlantRow(int n, string? code = null, string? acquired = null, int status = 0,
            bool elsewhere = false, int? potted = null, bool deleted = false, string? at = null) =>
            Json(new { id = Id(n), nickname = $"Plant {n}", collectionNumber = code, acquiredOn = acquired,
                status, livesElsewhere = elsewhere, pottedWithPlantId = potted is int id ? Id(id) : (Guid?)null,
                createdAt = at ?? "2026-04-04T12:00:00Z", deletedAt = deleted ? Now : (DateTimeOffset?)null });
        JsonElement Batch(int n, int? parent, string? code = null, int stage = 0, bool deleted = false) =>
            Json(new { id = Id(n), nickname = $"Batch {n}", collectionNumber = code,
                parentPlantId = parent is int id ? Id(id).ToString().ToUpperInvariant() : null, stage,
                startedOn = Today, createdAt = Now, deletedAt = deleted ? Now : (DateTimeOffset?)null });
        var plants = new[] {
            PlantRow(8, acquired: "2026-01"), PlantRow(3, acquired: "2026"), PlantRow(2, at: "2025-12-31T23:55:00-03:00"),
            PlantRow(1, at: "2026-01-01T00:02:00+05:00"), PlantRow(4, " #37A "), PlantRow(5, "53c", status: 1),
            PlantRow(6, "99", deleted: true), PlantRow(7, elsewhere: true), PlantRow(9, potted: 3)
        };
        var cuttings = new[] { Batch(11, 3), Batch(12, 3), Batch(13, 4), Batch(14, 3, "56A", stage: 3),
            Batch(15, 3, "56b", deleted: true), Batch(16, 5), Batch(17, 7), Batch(18, null), Batch(19, 3, stage: 4) };
        var samples = new List<Case>();
        foreach (var language in new[] { "en", "da" })
        {
            CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
            foreach (var (name, p, c) in new (string, JsonElement[], JsonElement[])[] {
                ("empty", [], []), ("both", plants, cuttings), ("reverse", [.. plants.Reverse()], [.. cuttings.Reverse()]),
                ("one plant", [PlantRow(1)], []),
                ("only cuttings", [PlantRow(1, "7")], [Batch(21, 1), Batch(22, 1)]) })
            {
                var plan = CollectionNumbers.Plan(p.Select(Read<Plant>), c.Select(Read<Propagation>));
                samples.Add(new Case($"{name} {language}", new { language, plants = p, propagations = c },
                    new { plants = plan.Plants.Select(i => new { i.Plant.Id, name = i.Plant.DisplayName, i.Code }),
                        propagations = plan.Cuttings.Select(i => new { i.Propagation.Id, name = i.Propagation.DisplayName, i.Code }),
                        plan.Summary }));
            }
        }
        Check("collection-number-plan.json", "Number unnumbered plants oldest first and give active batches their parent's unused letters.", samples);
    }
}
