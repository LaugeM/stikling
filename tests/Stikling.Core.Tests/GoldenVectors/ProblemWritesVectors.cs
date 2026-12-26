using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Pests;
using Stikling.Core.Problems;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task ProblemsAndPestsWriteTheSameRecordsOnBothDevices() => ProblemWritesSupport.Run();

    private static class ProblemWritesSupport
    {
        private sealed class Problems(RoundWorld w)
            : RoundRepo<Problem>(w, p => p.Validate(RoundDay)), IProblemRepository;
        private sealed class Updates(RoundWorld w)
            : RoundRepo<ProblemUpdate>(w, p => p.Validate(RoundDay), newId: true), IProblemUpdateRepository;
        private sealed class Treatments(RoundWorld w)
            : RoundRepo<PestTreatment>(w, p => p.Validate(RoundDay), newId: true), IPestTreatmentRepository;

        public static async Task Run()
        {
            var cases = new List<Case>();
            async Task Example(string name, string action, int days = 0, CollectionRole role = CollectionRole.Editor,
                bool deleted = false, bool closed = false, string? note = null, string? what = null,
                int? eatingWait = null, int? next = null, ProblemTrend? trend = null, string[]? did = null,
                bool photo = false, ProblemOutcome outcome = ProblemOutcome.WentAway)
            {
                var pest = action is "check" or "treat";
                var id = Id(22);
                var day = RoundDay.AddDays(days);
                var due = next is int n ? RoundDay.AddDays(n) : (DateOnly?)null;
                var before = RoundNow.AddDays(-4);
                var deletedAt = deleted ? before : (DateTimeOffset?)null;
                var futureInfo = new { figures = new object[] { 9, new { text = "untouched" } } };
                var source = pest
                    ? Whole<PestCase>(Json(new { id, startedOn = RoundDay.AddDays(-4), status = closed ? "Resolved" : "Monitoring",
                        createdAt = before, updatedAt = before, deletedAt, futureInfo }))
                    : Whole<Problem>(Json(new { id, subjectId = Id(1), subjectType = "Plant", startedOn = RoundDay.AddDays(-4),
                        signs = new[] { "YellowLeaves", "FutureSign" }, closedOn = closed ? RoundDay : (DateOnly?)null,
                        createdAt = before, updatedAt = RoundNow.AddMinutes(2), deletedAt, futureInfo }));
                var newIds = new[] { Id(110), Id(111) };
                var world = new RoundWorld(RoundPerson, newIds, Json(new { }));
                var logs = new Treatments(world);
                var problems = new Problems(world);
                var updates = new Updates(world);
                var service = new ProblemService(problems, updates, world.Timeline, world.Time);
                var photoInputs = photo ? new[] { Id(33).ToString().ToUpperInvariant() } : Array.Empty<string>();
                var photos = photoInputs.Select(Guid.Parse).ToArray();
                var member = new MemberAccess(RoundPerson, role, false, false);
                var rows = new List<object>();
                var accepted = false;
                var parentAfter = source;
                // The screen offers writes only on open, non-deleted cases and only to editors.
                var kind = pest ? "pestTreatments" : action == "update" ? "problemUpdates" : "problems";
                if (HelperSync.MaySend(kind, source, member))
                {
                    if (pest)
                    {
                        var item = Read<PestCase>(source);
                        if (!item.IsDeleted && item.IsOpen)
                        {
                            var draft = action == "check" ? PestService.StartCheck(item, day) : PestService.StartTreatment(item, [], day);
                            draft.What = Stikling.Core.Text.Format.Clean(what);
                            draft.Notes = Stikling.Core.Text.Format.Clean(note);
                            draft.DaysBeforeEating = eatingWait;
                            draft.NextDueOn = action == "treat" && due == day.AddDays(item.IntervalDays) ? null : due;
                            if (draft.Validate(RoundDay).Count == 0)
                            {
                                await logs.SaveAsync(draft);
                                rows.Add(new { kind, record = logs.Written.Single() });
                                accepted = true;
                            }
                        }
                        parentAfter = Json(item);
                    }
                    else
                    {
                        var item = Read<Problem>(source);
                        problems.Stored[item.Id] = Read<Problem>(source);
                        if (!item.IsDeleted && item.IsOpen)
                        {
                            try
                            {
                                if (action == "update")
                                    await service.AddUpdateAsync(item, new ProblemUpdate { OccurredOn = day, Note = note, Trend = trend,
                                        Did = [.. did ?? []], LookAgainOn = due }, photos);
                                else
                                    await service.CloseAsync(item, outcome, day);
                                accepted = true;
                            }
                            catch (ArgumentException) { }
                        }
                        // The problem is written with the id of its line before the line is, and the world picks ids as lines are written
                        JsonElement WithLineId(JsonElement record) => item.ClosedTimelineEntryId is { } made
                            ? JsonDocument.Parse(record.GetRawText().Replace(made.ToString(), newIds[0].ToString(), StringComparison.Ordinal)).RootElement
                            : record;
                        parentAfter = WithLineId(Json(item));
                        rows.AddRange(world.Timeline.Written.Select(record => new { kind = "timeline", record }));
                        rows.AddRange(updates.Written.Select(record => new { kind = "problemUpdates", record }));
                        rows.AddRange(problems.Written.Select(WithLineId).Select(record => new { kind = "problems", record }));
                    }
                }
                Assert.Equal(source.GetProperty("futureInfo").GetRawText(), parentAfter.GetProperty("futureInfo").GetRawText());
                if (!accepted) Assert.Empty(rows);
                cases.Add(new(name, new { action, role = role.ToString(), now = RoundNow, personId = RoundPerson, newIds, source,
                    day, note, what, eatingWait, due, trend, did = did ?? [], photos = photoInputs, outcome },
                    new { accepted, parentAfter, writes = rows }));
            }
            await Example("A check keeps a trimmed observation", "check", -1, note: "   No new marks.  ");
            await Example("An empty check is valid", "check");
            await Example("A check cannot carry a treatment", "check", what: "Wiped");
            await Example("A hand entered treatment has a next day and label wait", "treat", what: "Wiped", eatingWait: 3, next: 2);
            await Example("The usual interval is implicit and free text is trimmed", "treat", what: "  Wiped  ", next: 4);
            await Example("A treatment refuses a negative label wait", "treat", eatingWait: -1);
            await Example("A treatment refuses an excessive label wait", "treat", eatingWait: 366);
            await Example("A treatment cannot be due before it happened", "treat", next: -1);
            await Example("A check on a future day is refused", "check", 1);
            await Example("An update links the photos and deduplicates actions", "update", -1, note: "  Synthetic note.  ",
                trend: ProblemTrend.Same, did: ["MovedIt", "WateredLess", "MovedIt"], next: 2, photo: true);
            await Example("An update can be only a photo", "update", photo: true);
            await Example("A note is sufficient without a trend", "update", note: "  A new leaf  ");
            await Example("A trend is sufficient", "update", trend: ProblemTrend.Worse);
            await Example("An action is sufficient", "update", did: ["Repotted"]);
            await Example("A next line character alone is white space in Core", "update", note: "\u0085");
            await Example("A file separator alone is user text in Core", "update", note: "\u001c");
            await Example("Whitespace alone is not an update", "update", note: "  ");
            await Example("An update cannot be earlier than the problem", "update", -5, note: "Too early");
            await Example("An update cannot be dated tomorrow", "update", 1, trend: ProblemTrend.Better);
            await Example("Looking again before an update is invalid", "update", next: -1, photo: true);
            foreach (var outcome in Enum.GetValues<ProblemOutcome>())
                await Example($"Close a problem with outcome {outcome}", "close", -2, outcome: outcome);
            await Example("Tomorrow cannot be the closing day", "close", 1);
            await Example("A closing date cannot come before the problem", "close", -5);
            foreach (var action in new[] { "check", "treat", "update", "close" })
            {
                await Example($"A viewer cannot {action}", action, role: CollectionRole.Viewer, note: "Note");
                await Example($"A helper cannot {action}", action, role: CollectionRole.Helper, note: "Note");
                await Example($"A deleted case is not available for {action}", action, deleted: true, note: "Note");
                await Example($"A closed case is not available for {action}", action, closed: true, note: "Note");
            }
            var casesToRead = new[] { (1, 3, "Active", false), (2, 0, "Monitoring", false),
                (3, 0, "Resolved", false), (4, 0, "Active", true) }
                .Select(x => Whole<PestCase>(Json(new { id = Id(x.Item1), startedOn = RoundDay.AddDays(-x.Item2), status = x.Item3,
                    createdAt = RoundNow, updatedAt = RoundNow, deletedAt = x.Item4 ? RoundNow : (DateTimeOffset?)null,
                    futureInfo = new { synthetic = true } }))).ToArray();
            var places = new FakePlaceRepository().Current;
            var open = PestService.Describe(casesToRead.Select(Read<PestCase>), [], [], places, RoundDay).Where(v => v.Case.IsOpen)
                .Select(v => new { id = v.Case.Id, nextDue = v.NextDue, v.CleanDays }).ToArray();
            cases.Add(new("Only open cases are described in their sorted order", new { action = "describe", casesToRead, day = RoundDay }, open));
            Check("problem-writes.json", "Synthetic open cases, pest logs and problem changes. Accepted writes are in service order. " +
                "Each stored parent has an unknown nested field.", cases);
        }
    }
}
