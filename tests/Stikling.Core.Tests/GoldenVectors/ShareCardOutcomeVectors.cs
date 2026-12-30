using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Propagations;
using Stikling.Core.Sharing;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task ShareCardOutcomes()
    {
        var cases = new List<Case>();
        var start = Today.AddDays(-30);
        void Add(string name, string stage, int initial = 1, int potted = 0, int given = 0, int failed = 0,
            int split = 0, bool seed = false, int? sign = null, int? end = 12)
        {
            var data = Json(new
            {
                type = seed ? "Seed" : "Cutting", stage, medium = "Water", startedOn = start,
                initialCount = initial, pottedUpCount = potted, givenAwayCount = given, failedCount = failed, splitOffCount = split,
                firstRootOn = !seed && sign is { } r ? start.AddDays(r) : (DateOnly?)null,
                firstGerminatedOn = seed && sign is { } g ? start.AddDays(g) : (DateOnly?)null,
                finishedOn = end is { } e ? start.AddDays(e) : (DateOnly?)null
            });
            Record(name, data);
        }
        void Record(string name, JsonElement data)
        {
            var p = Read<Propagation>(data);
            foreach (var lang in new[] { "en", "da" })
            {
                var old = CultureInfo.CurrentUICulture;
                try
                {
                    CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(lang);
                    var card = ShareCardText.ForPropagation(p, null, Today);
                    cases.Add(new Case(name + " (" + lang + ")", new { lang, data, today = Today },
                        new { card.Line, number = card.Figure?.Value, caption = card.Figure?.Caption }));
                }
                finally { CultureInfo.CurrentUICulture = old; }
            }
        }
        Add("one cutting handed on", "Done", given: 1, end: 1);
        Add("seeds handed on", "Done", seed: true, given: 1);
        Add("seeds after first shoot", "Done", seed: true, given: 1, sign: 3);
        Add("handover without a finish date", "Done", given: 1, end: null);
        Add("a split is not a handover", "Rooting", initial: 4, split: 1, given: 1, end: null);
        Add("a mixed finish is not a potting date", "Done", initial: 4, potted: 1, given: 2, failed: 1);
        Add("rooted batch partly handed on and partly lost", "Done", initial: 3, given: 2, failed: 1, sign: 2);
        Add("all the seeds were handed on", "Done", seed: true, initial: 4, given: 4);
        Add("one rooted cutting lost", "Failed", failed: 1, sign: 5);
        Add("two seedlings lost after coming up", "Failed", seed: true, initial: 2, failed: 2, sign: 4);
        Add("failed sowing", "Failed", seed: true, initial: 4, failed: 4);
        Add("one potted up", "Done", potted: 1);
        Add("partly potted up, partly lost", "Done", initial: 2, potted: 1, failed: 1);
        Add("only the old done stage is known", "Done");
        Record("older numeric seed and mixed-case fields", Json(new Dictionary<string, object>
        {
            ["TYPE"] = 3, ["Stage"] = "dOnE", ["StartedOn"] = start, ["GivenAwayCount"] = "1", ["FinishedOn"] = start.AddDays(1)
        }));
        foreach (var sold in new[] { true, false })
        {
            // These are the fields the card actually gets, after an actual sale or gift.
            var batches = new FakePropagationRepository();
            var service = new PropagationService(batches, new FakePlantRepository(), new FakeTimelineRepository(),
                new FakePropagationCareLogRepository(), new FakeCareLogRepository(), new FakePhotoRepository(), Time);
            var batch = new Propagation { Nickname = "Mint", StartedOn = start, InitialCount = 2 };
            await batches.SaveAsync(batch);
            await service.GiveAwayAsync(batch, 2, "Synthetic recipient", soldFor: sold ? 97m : null);
            var stored = batches.Propagations[batch.Id];
            Record(sold ? "whole batch sold" : "whole batch given as a gift", Json(new
            {
                stored.Type, stored.Medium, stored.Stage, stored.StartedOn, stored.FinishedOn,
                stored.InitialCount, stored.PottedUpCount, stored.GivenAwayCount, stored.FailedCount, stored.SplitOffCount
            }));
        }
        Check("share-card-outcomes.json", "Share card sentence and figure for synthetic cutting and seed outcomes, in both languages.", cases);
    }
}
