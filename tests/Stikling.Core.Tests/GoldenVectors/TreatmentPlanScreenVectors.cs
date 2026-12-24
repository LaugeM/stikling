using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Pests;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void The_treatment_plan_pages_match_the_core_rules() =>
        Check("treatment-plan-screen.json", "Plan errors, days and group ticks as computed by Core.", TreatmentPageExamples.Build());

    private static class TreatmentPageExamples
    {
        public static List<Case> Build()
        {
            var result = new List<Case>();
            foreach (var lang in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(lang);
                var names = new[] { "a-b", "a b", "ab", "Ål", "Aal", "aA", "Å", "Œuf", "Oeuf", "Gross", "Groß", "Aeble", "Æble" };
                result.Add(new Case($"The {lang} choices keep their stable name order.", new { lang, names },
                    names.OrderBy(n => n, StringComparer.CurrentCultureIgnoreCase).ToArray()));
                foreach (var which in Enumerable.Range(0, 4))
                {
                    var plan = new TreatmentPlan { Name = which == 0 ? "\u0085" : "Plan", RepeatAfterDays = which == 0 ? 0 : which == 3 ? 5 : null };
                    if (which > 0) plan.Steps.Add(new PlanStep { Id = Id(2), DaysAfter = which == 1 ? 2 : 0, What = which == 1 ? " " : "Check" });
                    if (which == 3) plan.Steps.Add(new PlanStep { Id = Id(3), DaysAfter = 4, RecipeId = Id(8) });
                    result.Add(new Case($"Plan {which} in {lang} shows its summary and errors.", new { lang, plan.Name, plan.Steps, plan.RepeatAfterDays },
                        new { summary = plan.Summary(), errors = plan.Validate() }));
                }
            }
            var plants = new[] { Id(10), Id(11), Id(12) };
            foreach (var on in new[] { false, true })
            {
                var treatment = new PestTreatment { TreatedPlantIds = [plants[2], plants[0], plants[0]] };
                var group = new ChecklistGroup("Room", false, [new(new Plant { Id = plants[0] }, true), new(new Plant { Id = plants[1] }, false)]);
                var before = treatment.TreatedPlantIds.ToArray();
                TreatmentRound.TickAll(treatment, group, on);
                var groupResult = treatment.TreatedPlantIds!.ToArray();
                TreatmentChecklist.Toggle(treatment, plants[0]);
                result.Add(new Case($"Ticking a group {on} retains unrelated ids.", new { before, plants, on }, new { groupResult, toggled = treatment.TreatedPlantIds }));
            }

            foreach (var scenario in new[] { "carry", "step", "existing", "whole", "closed", "wrong" })
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo("en");
                var caseId = Id(101); var recipe = new TreatmentRecipe { Id = Id(102), Name = " Mix ", Method = " Method ", DaysBeforeEating = 3 };
                var step = new PlanStep { Id = Id(103), RecipeId = recipe.Id, What = "Previous label", Notes = "Only on paper" };
                var item = new PestCase { Id = caseId, FoundOnPlantIds = [Id(105)] };
                if (scenario == "step") { item.PlanSteps = [step]; item.PlanName = "Series"; item.PlanStartedOn = Today; }
                if (scenario == "closed") item.Status = PestCaseStatus.Resolved;
                var before = new PestTreatment { Id = Id(104), CaseId = caseId, OccurredOn = Today.AddDays(-1), What = "Old", DaysBeforeEating = 6 };
                var recent = new PestTreatment { Id = Id(106), CaseId = caseId, OccurredOn = Today, CreatedAt = Now, UpdatedAt = Now,
                    TreatedPlantIds = [Id(105),Id(111)], RecipeId = recipe.Id, What = "Saved", Notes = "Saved note" };
                var room = new Place { Id = Id(108), Name = "Shelf" };
                var plantsForPage = new[] { new Plant { Id = Id(105), Nickname = "B" }, new Plant { Id = Id(109), Nickname = "A", PlaceId = room.Id }, new Plant { Id = Id(110), Nickname = "D" } };
                var rows = new List<PestTreatment> { before };
                if (scenario is "existing" or "whole" or "wrong") rows.Add(recent);
                if (scenario == "whole") recent.TreatedPlantIds = null;
                if (scenario == "wrong") recent.CaseId = Id(111);
                Guid? target = scenario is "whole" or "wrong" ? recent.Id : null;
                PestTreatment? chosen = target is not null ? rows.SingleOrDefault(r => r.Id == target && r.CaseId == caseId && r.Kind == PestTreatmentKind.Treated) :
                    item.IsOpen ? TreatmentRound.Start(item, PestService.TreatmentsFor(rows, caseId), Today, [recipe], scenario == "step" ? step : null) : null;
                var input = new { scenario, day = Today, target, caseId, pestCase = item, pestTreatments = rows, treatmentRecipes = new[] { recipe }, plants = plantsForPage, places = new[] { room } };
                object? expected = null;
                if (chosen is not null)
                {
                    var groups = TreatmentChecklist.Rows(item, chosen, plantsForPage, new Stikling.Core.Rooms.Places([room]));
                    var progress = TreatmentChecklist.Progress(groups);
                    expected = new { persisted = rows.Any(r => r.Id == chosen.Id), chosen.RecipeId, chosen.What, chosen.Notes, chosen.PlanStepId, chosen.PlanRound,
                        chosen.DaysBeforeEating, ticks = chosen.TreatedPlantIds, groups = groups.Select(g => g.Rows.Select(r=>r.Plant.Id).ToArray()).ToArray(),
                        progress.Ticked, progress.Total };
                }
                result.Add(new Case($"Opening the {scenario} round chooses the same treatment and plants.", input, expected));
            }
            AddReviewCases(result);
            return result;
        }

        private static void AddReviewCases(List<Case> result)
        {
            CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo("en");
            // Do not put an unpredictable GUID in a golden vector. Compare the model's automatic
            // non-empty, distinct ids and preserve the values that the wire explicitly supplies.
            foreach (var (name, steps) in new (string, string)[]
            {
                ("Missing", "[{\"what\":\"Water\",\"futureStep\":true},{\"daysAfter\":7,\"what\":\"Check\"}]"),
                ("Null", "[{\"id\":null,\"what\":\"Water\"}]"),
                ("Invalid", "[{\"id\":\"not-a-guid\",\"what\":\"Water\"}]"),
                ("Explicit", $$"""[{"ID":"{{Id(130)}}","what":"Water"}]"""),
                ("Empty", $$"""[{"id":"{{Guid.Empty}}","what":"Water"}]""")
            })
            {
                var planWire = $$"""{"id":"{{Id(128)}}","name":"Plan","futurePlan":42,"steps":{{steps}}}""";
                var caseWire = $$"""{"id":"{{Id(129)}}","status":"Active","scope":"Everywhere","planStartedOn":"{{Today:yyyy-MM-dd}}","planName":"Plan","planSteps":{{steps}}}""";
                static object ReadIds(string wire, Func<string, IReadOnlyList<PlanStep>> read, bool missing)
                {
                    try
                    {
                        var ids = read(wire).Select(s => s.Id).ToArray();
                        return new { readable = true, count = ids.Length, distinct = ids.Distinct().Count() == ids.Length,
                            nonEmpty = ids.All(id => id != Guid.Empty), supplied = missing ? null : ids };
                    }
                    catch (JsonException)
                    {
                        return new { readable = false };
                    }
                }
                var plan = ReadIds(planWire, wire => JsonSerializer.Deserialize<TreatmentPlan>(wire, JsonSerializerOptions.Web)!.Steps, name == "Missing");
                var checklist = ReadIds(caseWire, wire => JsonSerializer.Deserialize<PestCase>(wire, JsonSerializerOptions.Web)!.PlanSteps, name == "Missing");
                result.Add(new Case($"A step with {name} id follows the two Core wire models.", new { planWire, caseWire, day = Today }, new { plan, checklist }));
            }
            foreach (var value in new string?[] { null, "٣", "３", "3", "+003", "-3", " 3 ", "\t+3\r", "\u00a03", "3\0", "3 \0", "3.0", "1,000", "2147483648", "-2147483648" })
            {
                var repeat = int.TryParse(value, out var days) ? days : 4;
                var step = int.TryParse(value, out days) ? days : 7;
                result.Add(new Case($"The integer form value {JsonSerializer.Serialize(value)} updates only when C# parses it.", new { formNumber = value }, new { repeat, step }));
            }
            foreach (var wireNumber in new[] { "\"٣\"", "\"３\"", "3", "\"3\"", "\"+003\"", "\"-3\"", "\" 3 \"", "\"\\t3\"", "\"3\\u0000\"", "3.0", "3e0", "\"1,000\"", "2147483648", "-2147483648", "null", "false", "[]" })
            {
                static object ReadInt(string wire, Func<TreatmentPlan, int?> value)
                {
                    try { return new { readable = true, value = value(JsonSerializer.Deserialize<TreatmentPlan>(wire, JsonSerializerOptions.Web)!) }; }
                    catch (JsonException) { return new { readable = false }; }
                }
                var repeatWire = $$"""{"repeatAfterDays":{{wireNumber}}}""";
                var dayWire = $$"""{"steps":[{"id":"{{Id(131)}}","daysAfter":{{wireNumber}}}]}""";
                result.Add(new Case($"The wire integer {wireNumber} follows the JSON reader.", new { repeatWire, dayWire },
                    new { repeat = ReadInt(repeatWire, p => p.RepeatAfterDays), step = ReadInt(dayWire, p => p.Steps[0].DaysAfter) }));
            }
        }
    }
}
