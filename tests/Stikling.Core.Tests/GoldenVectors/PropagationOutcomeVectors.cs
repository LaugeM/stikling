using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Propagations;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Propagation_outcomes_match_the_web_services() =>
        Check("propagation-outcomes.json", "Outcomes, splits, reminders and history deletion through PropagationService.", await OutcomeExamples.Run());

    private static class OutcomeExamples
    {
        private sealed class Batches(RoundWorld w) : RoundRepo<Propagation>(w, p => p.Validate(RoundDay)), IPropagationRepository
        {
            public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(Stored.TryGetValue(id, out var item) && item.IsDeleted);
        }

        public static async Task<List<Case>> Run()
        {
            var cases = new List<Case>();
            async Task Add(string name, string action, int? count = null, string? value = null, string? text = null,
                int? day = null, decimal? price = null, Action<JsonObject>? vary = null,
                Action<JsonObject>? varyEntry = null, CollectionRole role = CollectionRole.Editor)
            {
                var seed = JsonNode.Parse(Json(new { id = Id(101), nickname = "Cutting", initialCount = 3,
                    startedOn = RoundDay.AddDays(-12), createdAt = RoundNow.AddDays(-12), updatedAt = RoundNow.AddDays(-2),
                    laterClient = new { unknown = new[] { "kept" } } }).GetRawText())!.AsObject();
                vary?.Invoke(seed);
                var inputRow = Whole<Propagation>(Json(seed));
                var w = new RoundWorld(RoundPerson, [Id(151), Id(152)], Json(new { }));
                var batches = new Batches(w);
                var p = Read<Propagation>(inputRow);
                batches.Stored[p.Id] = p;
                var entrySeed = JsonNode.Parse(Json(new { id = Id(129), subjectType = "Propagation", subjectId = p.Id,
                    kind = "Change", text = "First root on day 2", occurredAt = RoundNow.AddDays(-5), createdAt = RoundNow.AddDays(-5),
                    updatedAt = RoundNow.AddDays(-2), futureTimelineField = "retained" }).GetRawText())!.AsObject();
                varyEntry?.Invoke(entrySeed);
                var entryRow = Whole<TimelineEntry>(Json(entrySeed));
                var e = Read<TimelineEntry>(entryRow);
                w.Timeline.Stored[e.Id] = e;
                var s = new PropagationService(batches, w.Plants, w.Timeline, new FakePropagationCareLogRepository(),
                    w.CareLogs, new FakePhotoRepository(), w.Time);
                DateOnly? on = day is null ? null : RoundDay.AddDays(day.Value);
                var refused = false;
                string[] undone = [];
                try
                {
                    if (!HelperSync.MaySend("propagations", inputRow, new(RoundPerson, role, false, false)))
                        throw new InvalidOperationException("Not an editor.");
                    if (action is not ("delete" or "deleteEntry") && p.IsDeleted) throw new InvalidOperationException("Not live.");
                    switch (action)
                    {
                        case "fail": await s.MarkFailedAsync(p, count!.Value, value == null ? null : Enum.Parse<FailReason>(value), text, on); break;
                        case "give": await s.GiveAwayAsync(p, count!.Value, text, on, price); break;
                        case "split": await s.SplitOffAsync(p, count!.Value, Enum.Parse<PropagationStage>(value!), on, Id(150)); break;
                        case "dormant": await s.SetDormantAsync(p, on, n => n.ToString()); break;
                        case "verdict": await s.SetVerdictAsync(p, value == null ? null : Enum.Parse<KeepVerdict>(value), text, count, n => n.ToString()); break;
                        case "attention":
                            LooseDate.TryParse(value, out var from); await s.SetAttentionAsync(p, text, from); break;
                        case "spare": await s.SetSpareAsync(p, count); break;
                        case "hidden": await s.SetHiddenFromPublicPageAsync(p, value == "yes"); break;
                        case "delete": await s.DeleteAsync(p.Id); break;
                        case "deleteEntry": undone = (await s.DeleteEntryAsync(e)).Select(m => m.ToString()).ToArray(); break;
                    }
                }
                catch (Exception ex) when (ex is InvalidOperationException or ArgumentException) { refused = true; }
                cases.Add(new Case(name, new { record = inputRow, entry = entryRow, action, count, value, text, on, price,
                    role = role.ToString(), now = RoundNow, person = RoundPerson, splitId = Id(150), nextIds = new[]{Id(151), Id(152)} },
                    new { refused, propagations = batches.Written, timeline = w.Timeline.Written, undone }));
            }

            await Add("Lost one", "fail", 1);
            await Add("Reason and trimmed note", "fail", 2, "Rotted", "  brown  ", -4);
            await Add("Only a note", "fail", 1, text:" spotted ");
            await Add("Only a reason", "fail", 1, "DriedOut");
            await Add("All lost clears waiting and dormancy", "fail", 3, vary:p=>{p["dormantSince"]="2026-12-10";p["attention"]=new JsonObject{["reason"]="Watch",["since"]="2026-12-11"};});
            await Add("All outcomes in last line", "fail", 1, vary:p=>{p["pottedUpCount"]=1;p["givenAwayCount"]=1;});
            await Add("Zero cannot be lost", "fail", 0);
            await Add("Over-allocated failure", "fail", 4);
            await Add("Failed in future", "fail", 1, day:1);
            await Add("Gift unnamed", "give", 1);
            await Add("Gift takes spares first", "give", 2, text:"  Ada  ", vary:p=>p["spareCount"]=1);
            await Add("Whole batch sold", "give", 3, text:" Ada ", price:123.4567m, day:-4);
            await Add("Anonymous sale", "give", 1, price:0m);
            await Add("Negative sale price", "give", 1, price:-0.01m);
            await Add("Gift before starting", "give", 1, day:-13);
            await Add("Finished plant cannot donate", "give", 1, vary:p=>p["stage"]="Done");
            await Add("Split off a rooted cutting", "split", 1,"Rooted", day:-2);
            await Add("Split off a germinating seed", "split", 2,"Rooting", vary:p=>p["type"]="Seed");
            await Add("Split started leaves source milestones behind", "split", 1, "Started", vary:p=>{p["firstRootOn"]="2026-12-10";p["firstLeafOn"]="2026-12-14";});
            await Add("Never split whole batch", "split", 3,"Rooting");
            await Add("No finished split", "split", 1,"Done");
            await Add("No future split", "split", 1,"Started", day:1);
            await Add("New resting day", "dormant", day:-3);
            await Add("Wake up", "dormant", vary:p=>p["dormantSince"]="2026-12-09");
            await Add("Already awake", "dormant");
            await Add("Future rest rejected", "dormant", day:1);
            await Add("Updated dormancy date", "dormant", day:-4, vary:p=>p["dormantSince"]="2026-12-09");
            await Add("Verdict rated, with reason", "verdict", 4, "Keep","  leaves  ");
            await Add("Verdict without reason", "verdict", 8,"Pass"," ");
            await Add("Undecided without stars", "verdict", value:"Undecided");
            await Add("Clear verdict and stars", "verdict", vary:p=>{p["verdict"]="Keep";p["verdictRating"]=4;});
            await Add("Identical verdict no-op", "verdict", 4, "Keep"," a ",vary:p=>{p["verdict"]="Keep";p["verdictRating"]=4;p["verdictReason"]="a";});
            await Add("Rate previously decided", "verdict", 3,"Keep",vary:p=>p["verdict"]="Keep");
            await Add("Flag for next month", "attention", value:"2027-01", text:"  Check roots  ");
            await Add("Reword existing flagged day and keep future field", "attention", text:" Roots ",vary:p=>p["attention"]=new JsonObject{["reason"]="old",["since"]="2026-12-01",["futureFlagCode"]=42});
            await Add("Clear both reminder fields", "attention", text:" ",vary:p=>{p["attention"]=new JsonObject{["reason"]="old",["since"]="2026-12-01"};p["attentionLater"]=new JsonObject{["flagSince"]="2026-12-01",["from"]="2027"};});
            await Add("Blank flag still saves", "attention");
            await Add("Offer capped by remaining", "spare", 99,vary:p=>p["pottedUpCount"]=1);
            await Add("Same amount no-op", "spare", 2,vary:p=>p["spareCount"]=2);
            await Add("Clear offer for exhausted batch", "spare", 2,vary:p=>{p["failedCount"]=3;p["spareCount"]=1;});
            await Add("Nonpositive offer clears", "spare", -1,vary:p=>p["spareCount"]=1);
            await Add("Hide public plant", "hidden", value:"yes");
            await Add("Already public", "hidden", value:"no");
            await Add("Soft delete", "delete");
            await Add("Already deleted", "delete", vary:p=>p["deletedAt"]="2026-12-10T00:00:00Z");
            await Add("Legacy root observation", "deleteEntry",vary:p=>p["firstRootOn"]="2026-12-08");
            await Add("Leave a corrected root", "deleteEntry",vary:p=>p["firstRootOn"]="2026-12-09");
            await Add("Notes are not observations", "deleteEntry",vary:p=>p["firstRootOn"]="2026-12-08",varyEntry:e=>e["kind"]="Note");
            await Add("Another propagation does not change", "deleteEntry",vary:p=>p["firstRootOn"]="2026-12-08",varyEntry:e=>e["subjectId"]=Id(180).ToString());
            foreach (var kind in new[] { "Note", "Photo", "Change" })
            {
                await Add($"Ignore milestone lines on a correctable {kind}", "deleteEntry",
                    vary: p => p["firstRootOn"] = "2026-12-08", varyEntry: e =>
                    {
                        e["kind"] = kind;
                        if (kind == "Change")
                            e["event"] = "Measured";
                        e["lines"] = JsonNode.Parse("""[{"key":"FirstRootOnDay","args":[{"number":2}]}]""");
                    });
            }
            await Add("Structured milestone dates", "deleteEntry",vary:p=>{p["firstRootOn"]="2026-12-08";p["firstLeafOn"]="2026-12-09";},
                varyEntry:e=>e["lines"]=JsonNode.Parse("""[{"key":"FirstLeafOnDay","args":[{"number":3}]},{"key":"FirstRootOnDay","args":[{"number":2}]},{"key":"FirstRootOnDay","args":[{"number":2}]}]"""));
            await Add("Viewer cannot delete", "delete",role:CollectionRole.Viewer);
            await Add("Helper cannot set reminder", "attention",text:"check",role:CollectionRole.Helper);
            return cases;
        }
    }
}
