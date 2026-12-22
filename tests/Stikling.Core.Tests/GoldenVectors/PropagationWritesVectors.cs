using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Propagations;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Propagation_writes_match_the_records_saved_by_the_service()
    {
        Check("propagation-writes.json", "Stage changes, dated milestones and carried name notes use the web service and its repository stamps.",
            await PropagationWriteSupport.Cases());
    }

    private static class PropagationWriteSupport
    {
        private sealed class Batches(RoundWorld w)
            : RoundRepo<Propagation>(w, p => p.Validate(RoundDay)), IPropagationRepository
        {
            public Task<bool> IsDeletedAsync(Guid id) =>
                Task.FromResult(Stored.TryGetValue(id, out var batch) && batch.IsDeleted);
        }

        // The words the web saves in the history's text, from Labels.Stage in the Web project: seeds have their own
        private static Func<Enum, string> Label(Propagation batch) => value => (value, batch.Type) switch
        {
            (PropagationStage.Started, PropagationType.Seed) => "Sown",
            (PropagationStage.Rooting, PropagationType.Seed) => "Germinating",
            (PropagationStage.Rooted, PropagationType.Seed) => "Sprouted",
            _ => value.ToString()
        };

        public static async Task<List<Case>> Cases()
        {
            var cases = new List<Case>();
            async Task Add(string name, string action, string value, Action<JsonObject>? vary = null,
                CollectionRole role = CollectionRole.Editor, bool seen = false, int? day = null)
            {
                var seed = JsonNode.Parse(Json(new { id = Id(101), nickname = "Paper cutting",
                    initialCount = 3, startedOn = RoundDay.AddDays(-12), createdAt = RoundNow.AddDays(-12),
                    updatedAt = RoundNow.AddDays(-2), futureField = new { labels = new[] { "untouched" } } }).GetRawText())!.AsObject();
                vary?.Invoke(seed);
                var inputRow = Whole<Propagation>(Json(seed));
                var w = new RoundWorld(RoundPerson, [Id(151)], Json(new { }));
                var batches = new Batches(w);
                var p = Read<Propagation>(inputRow);
                batches.Stored[p.Id] = p;
                var service = new PropagationService(batches, w.Plants, w.Timeline, new FakePropagationCareLogRepository(),
                    w.CareLogs, new FakePhotoRepository(), w.Time);
                DateOnly? on = day is null ? null : RoundDay.AddDays(day.Value);
                var refused = false;
                try
                {
                    if (!HelperSync.MaySend("propagations", inputRow, new(RoundPerson, role, false, false)))
                        throw new InvalidOperationException("The role cannot change the batch.");
                    if (action == "nameNote")
                        await service.SetNameNoteAsync(p.Id, value);
                    else
                    {
                        var live = await batches.GetAsync(p.Id) ?? throw new InvalidOperationException("The batch is deleted.");
                        if (action == "stage")
                            await service.SetStageAsync(live, Enum.Parse<PropagationStage>(value), Label(live), seen);
                        else
                            await service.RecordMilestoneAsync(live, Enum.Parse<Milestone>(value), Label(live), on);
                    }
                }
                catch (Exception ex) when (ex is InvalidOperationException or ArgumentException) { refused = true; }
                cases.Add(new Case(name, new { record = inputRow, action, value, seen, day = on, role = role.ToString(),
                    now = RoundNow, offset = "+01:00", person = RoundPerson, nextId = Id(151) },
                    new { refused, propagations = batches.Written, timeline = w.Timeline.Written }));
            }

            await Add("A root seen today changes stage and adds two lines.", "stage", "Rooting", seen: true);
            await Add("A form stage does not invent a first root.", "stage", "Rooting");
            await Add("A seed records germination rather than a root.", "stage", "Rooting", p => p["type"] = "Seed", seen: true);
            await Add("An existing germination date stays.", "stage", "Rooting",
                p => {p["type"] = "Seed"; p["firstGerminatedOn"] = "2026-12-10";}, seen: true);
            await Add("A seed that has sprouted has its own words in the history.", "stage", "Rooted", p => p["type"] = "Seed", seen: true);
            await Add("Rooted gets a day and clears a mix outside soil.", "stage", "Rooted",
                p => {p["soilMixId"] = Id(81).ToString(); p["parentIsGuess"] = true;});
            await Add("Stepping back does not invent a sign.", "stage", "Rooting", p => p["stage"] = "Rooted", seen: true);
            await Add("The same stage is a no-op.", "stage", "Started");
            await Add("Done cannot be selected in the form.", "stage", "Done");
            await Add("A finished batch cannot move.", "stage", "Started", p => {p["stage"]="Done"; p["pottedUpCount"]=3;});
            await Add("A deleted batch cannot change stage.", "stage", "Rooting", p => p["deletedAt"]="2026-12-16T00:00:00Z");
            await Add("Negative counts cannot be saved.", "stage", "Rooting", p => p["failedCount"]=-1);
            await Add("A helper cannot change a stage.", "stage", "Rooting", role: CollectionRole.Helper);
            await Add("A viewer cannot record a milestone.", "milestone", "FirstLeaf", role: CollectionRole.Viewer);
            await Add("The first root can be backdated.", "milestone", "FirstRoot", day: -6);
            await Add("The first leaf can be recorded today.", "milestone", "FirstLeaf");
            await Add("A corrected leaf date replaces the old one.", "milestone", "FirstLeaf", p => p["firstLeafOn"]="2026-12-10", day: -1);
            await Add("The same leaf date still saves without a new line.", "milestone", "FirstLeaf", p=>p["firstLeafOn"]="2026-12-17", day: -1);
            await Add("A future day cannot be recorded.", "milestone", "FirstRoot", day: 1);
            await Add("A day before the start cannot be recorded.", "milestone", "FirstLeaf", day: -13);
            await Add("A carried name note trims whitespace.", "nameNote", "  Glasshouse B  ");
            await Add("A blank carried note does nothing.", "nameNote", "    ");
            await Add("An existing carried note wins.", "nameNote", "New", p=>p["nameNote"]="Original");
            await Add("A deleted batch ignores a carried note.", "nameNote", "New", p=>p["deletedAt"]="2026-12-16T00:00:00Z");
            await Add("A helper cannot change the name note.", "nameNote", "New", role: CollectionRole.Helper);
            await Add("A note keeps a slightly fast clock's offset.", "nameNote", "Origin",
                p => p["updatedAt"] = RoundNow.AddSeconds(1).ToOffset(TimeSpan.FromHours(-4)).ToString("O"));
            await Add("A wholly consumed batch finishes instead of becoming rooted.", "stage", "Rooted",
                p => {p["givenAwayCount"]=3; p["dormantSince"]="2026-12-10";});
            await Add("Failed counts can close the batch without a surviving plant.", "milestone", "FirstLeaf",
                p => p["failedCount"]=3);
            await Add("The first save supplies the missing creation date.", "nameNote", "Origin",
                p => p["createdAt"]="0001-01-01T00:00:00+00:00");
            await Add("A file separator in a carried note is meaningful.", "nameNote", "New", p => p["nameNote"]="\u001c");
            await Add("A next-line separator does not block a carried note.", "nameNote", "New", p => p["nameNote"]="\u0085");
            await Add("A next-line separator around a new note is trimmed.", "nameNote", "\u0085Origin\u0085");
            await Add("A next-line-only nickname cannot be saved.", "stage", "Rooting", p => p["nickname"]="\u0085");
            await Add("A numeric collection code can have next-line whitespace.", "milestone", "FirstLeaf",
                p => p["collectionNumber"]="\u0085#\u008512\u0085");
            return cases;
        }
    }
}
