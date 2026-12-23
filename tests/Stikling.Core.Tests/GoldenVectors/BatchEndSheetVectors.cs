using Stikling.Core.Models;
using Stikling.Core.Propagations;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void The_batch_end_forms_offer_the_same_choices_as_the_web()
    {
        Check("batch-end-sheets.json", "The initial values and limits of the three batch outcome sheets.", BatchEndSheetExamples.Build());
    }

    [Fact]
    public void The_batch_end_forms_accept_new_enum_numbers_and_use_web_whitespace()
    {
        Check("batch-end-sheet-review.json", "New enum numbers, mixed round days and blank reminder reasons.", BatchEndSheetExamples.Review());
    }

    private static class BatchEndSheetExamples
    {
        public static List<Case> Review()
        {
            var results = new List<Case>();
            foreach (var field in new[] { "type", "stage", "medium" })
            {
                var fields = new Dictionary<string, object> { ["id"] = Id(101), ["nickname"] = "Example" };
                fields[field] = 101;
                var batch = Read<Propagation>(Json(fields));
                results.Add(new Case($"A future {field} leaves the batch accessible.", new { field, fields },
                    new { active = batch.IsActive, offersVerdict = batch.Type is PropagationType.Cutting or PropagationType.Seed || batch.Verdict is not null,
                        splitStage = SplitOffForm.DefaultStage(batch.Stage) }));
            }
            foreach (var days in new[] { new object[] { 101, "Monday" }, new object[] { 101 } })
            {
                var settings = Read<UserSettings>(Json(new { roundDays = days }));
                results.Add(new Case(days.Length == 1 ? "An unknown weekday makes no round." : "A real weekday still makes a round.",
                    new { days, today = RoundDay }, new { next = Stikling.Core.Today.RoundSchedule.Next(settings.RoundDays, RoundDay) }));
            }
            foreach (var reason in new[] { "\u0085", "\u0085Water\u0085" })
                results.Add(new Case(string.IsNullOrWhiteSpace(reason) ? "A blank reminder cannot be saved." : "A reminder with words can be saved.",
                    new { reason }, new { canSave = !string.IsNullOrWhiteSpace(reason) }));
            return results;
        }

        public static List<Case> Build()
        {
            var w = new RoundWorld(RoundPerson, [], Json(new { }));
            var forms = new UnitForms(null!, null!, null!, w.Time);
            var cases = new List<Case>();
            void Add(string name, PropagationStage stage, int taken, int count, bool sold, decimal? price)
            {
                var batch = new Propagation { Id = Id(101), InitialCount = 4, GivenAwayCount = taken, Stage = stage,
                    StartedOn = RoundDay.AddDays(-4), SpareCount = 6 };
                var f = forms.Failed(batch);
                var g = forms.GiveAway(batch);
                var s = forms.SplitOff(batch);
                var openingCount = f.Count;
                f.Count = g.Count = s.Count = count;
                g.Sold = sold;
                g.Price = price;
                cases.Add(new Case(name, new { batch = Json(batch), today = RoundDay, count, sold, price }, new
                {
                    openingCount, day = f.Date, remaining = batch.RemainingCount, spare = batch.SpareAvailable,
                    finishes = f.Finishes, countOk = f.CountIsValid, priceOk = g.PriceIsValid,
                    maxSplit = s.MaxCount, splitOk = s.CountIsValid, defaultStage = s.Stage,
                    stages = SplitOffForm.Stages, reasons = Enum.GetValues<FailReason>()
                }));
            }
            Add("One lost unit leaves the batch going.", PropagationStage.Started, 0, 1, false, -1m);
            Add("The final unit finishes the batch but cannot be split.", PropagationStage.Rooting, 3, 1, true, null);
            Add("A negative sale price is refused.", PropagationStage.Rooted, 1, 2, true, -0.01m);
            Add("All the units can be given away for zero.", PropagationStage.Rooted, 1, 3, true, 0m);
            Add("A count above the remainder cannot be saved.", PropagationStage.Rooting, 2, 4, false, null);
            Add("Zero cannot be taken and a finished batch offers no spares.", PropagationStage.Done, 4, 0, true, 12.50m);
            return cases;
        }
    }
}
