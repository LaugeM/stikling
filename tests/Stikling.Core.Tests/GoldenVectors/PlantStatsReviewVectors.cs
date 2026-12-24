using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Propagations;
using Stikling.Core.Timeline;
using Stikling.Core.Year;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Plant_stats_pages_follow_web_rounding_number_reading_and_history_order() =>
        Check("plant-stats-review.json", "Compare the web's percentage, stored batch counts and tied loss entries.", StatsReviewExamples.Cases());

    private static class StatsReviewExamples
    {
        private static readonly DateOnly Day = new(2024, 1, 1);
        private static readonly CultureInfo En = CultureInfo.GetCultureInfo("en-US");
        private sealed class UtcClock : TimeProvider { public override TimeZoneInfo LocalTimeZone => TimeZoneInfo.Utc; }

        public static List<Case> Cases()
        {
            var results = new List<Case>();
            // Include every half percent. Binary approximations fall above, below, or exactly on the midpoint.
            var fractions = Enumerable.Range(0, 100).Select(i => (Won: 2 * i + 1, Total: 200))
                .Concat<(int Won, int Total)>([(1, 40), (3, 40), (1, 8), (3, 8), (0, 40), (40, 40), (1, 3), (2, 3)])
                .ToList();
            var percentages = fractions.Select(f => {
                var batch = new Propagation { InitialCount = f.Total, FailedCount = f.Total - f.Won, Stage = PropagationStage.Rooted };
                var rate = PropagationResults.Overall([batch])!.SuccessRate!.Value;
                return int.Parse(rate.ToString("P0", En).TrimEnd('%'), En);
            }).ToArray();
            results.Add(new("Format the percentage as on the results page",
                new { kind = "percent", fractions = fractions.Select(f => new { f.Won, f.Total }) }, percentages));

            foreach (var spelling in new[] { "+2", "002", "-0", " 2", "2 ", "2.0", "٢", "2147483648" })
            {
                var row = Json(new { id = Id(501), initialCount = spelling, stage = "Rooted", startedOn = Day });
                object expected;
                try
                {
                    var batch = Read<Propagation>(row);
                    var overall = PropagationResults.Overall([batch])!;
                    var year = PlantYear.For(2024, [], [batch], [], [], Day, m => DateOnly.FromDateTime(m.UtcDateTime), "Died");
                    expected = new { overall.Batches, overall.Succeeded, yearSucceeded = year.Propagations.Succeeded };
                }
                catch (JsonException) { expected = new { rejected = true }; }
                results.Add(new($"Read the stored initial count '{spelling}'", new { kind = "number", row }, expected));
            }

            var batchRow = Json(new { id = Id(501), initialCount = 2, failedCount = 1, startedOn = Day });
            var failed = Read<Propagation>(batchRow);
            var events = new[] { ("Rotted", 1), ("DriedOut", 2) }.Select(e => Json(new {
                id = Id(600 + e.Item2), subjectId = failed.Id, subjectType = "Propagation", kind = "Change",
                occurredAt = "2024-02-01T12:00:00Z", createdAt = $"2024-01-0{e.Item2}T00:00:00Z",
                text = "1 failed", failReason = e.Item1, count = 1
            })).ToArray();
            foreach (var reverse in new[] { false, true })
            {
                var order = reverse ? events.Reverse().ToArray() : events;
                // The web repository supplies this order before FailureResults examines the adjusted count.
                var timeline = new Dictionary<Guid, IReadOnlyList<TimelineEntry>> {
                    [failed.Id] = TimelineOrder.NewestFirst(order.Select(Read<TimelineEntry>))
                };
                var why = FailureResults.Overall([failed], timeline, new UtcClock())!.Reasons.Single();
                results.Add(new($"Correct tied losses when supplied in order {(reverse ? 2 : 1)}",
                    new { kind = "tiedLoss", row = batchRow, entries = order }, new { why.Reason, why.Units }));
            }
            return results;
        }
    }
}
