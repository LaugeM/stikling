using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Batch_form_suggestions_and_drying_match_the_web()
    {
        Check("batch-form-screen.json", "CollectionNumbers.NextLetter and Drying fill in the batch form.", BatchFormScreen.Cases());
    }

    private static class BatchFormScreen
    {
        public static List<Case> Cases()
        {
            var cases = new List<Case>();
            foreach (var number in new string?[] { null, " #117 ", "117a" })
            {
                var parent = new Plant { CollectionNumber = number };
                var used = new[] { "117A", "117b", "117a-a" };
                var batches = used.Select(code => new Propagation { CollectionNumber = code }).ToList();
                cases.Add(new Case($"Next letter from {number ?? "no number"}", new { action = "next", number, used },
                    CollectionNumbers.NextLetter(parent, batches, [])));
            }
            foreach (var hours in new[] { 1, 23, 24, 25, 48, 23976 })
            {
                var (amount, days) = Drying.Split(hours);
                cases.Add(new Case($"Open drying of {hours} hours", new { action = "split", hours }, new { amount, days }));
            }
            foreach (var amount in new int?[] { null, -1, 0, 1, 999, 1000 })
                foreach (var days in new[] { true, false })
                    cases.Add(new Case($"Enter {amount?.ToString() ?? "empty"} in {(days ? "days" : "hours")}",
                        new { action = "store", amount, days }, Drying.ToHours(amount, days)));
            return cases;
        }
    }
}
