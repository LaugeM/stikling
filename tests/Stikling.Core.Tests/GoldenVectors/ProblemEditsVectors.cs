using System.Text.Json;
using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Problems;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task ProblemsAndTheirUpdatesAreCorrectedAndRemovedAlikeOnBothDevices() => ProblemEditsSupport.Run();

    private static class ProblemEditsSupport
    {
        private static readonly DateTimeOffset Before = RoundNow.AddDays(-4);

        private sealed class Problems(RoundWorld w) : RoundRepo<Problem>(w, p => p.Validate(RoundDay)), IProblemRepository
        {
            public Task<Problem?> GetWithDeletedAsync(Guid id) => Task.FromResult(Stored.GetValueOrDefault(id)?.Copy());
        }

        private sealed class Updates(RoundWorld w)
            : RoundRepo<ProblemUpdate>(w, u => u.Validate(RoundDay), newId: true), IProblemUpdateRepository
        {
            public Task<ProblemUpdate?> GetWithDeletedAsync(Guid id) => Task.FromResult(Stored.GetValueOrDefault(id)?.Copy());
        }

        /// <summary>The history. A line keeps the id it was made with in the app, and here it gets the next one from the case.</summary>
        private sealed class Lines(RoundWorld world) : ITimelineRepository
        {
            public Dictionary<Guid, TimelineEntry> Stored { get; } = [];
            public HashSet<Guid> Written { get; } = [];
            public Dictionary<Guid, Guid> Renamed { get; } = [];

            public Task AddAsync(TimelineEntry entry)
            {
                var id = world.NextId();
                Renamed[entry.Id] = id;
                entry.Id = id;
                entry.CreatedAt = world.Time.GetUtcNow();
                entry.TouchUpdatedAt(entry.CreatedAt);
                entry.CreatedBy ??= world.Person;
                return Put(entry);
            }

            public Task UpdateAsync(TimelineEntry entry)
            {
                entry.TouchUpdatedAt(world.Time.GetUtcNow());
                return Put(entry);
            }

            public Task DeleteAsync(Guid id)
            {
                if (!Stored.TryGetValue(id, out var entry) || entry.IsDeleted)
                    return Task.CompletedTask;
                entry.TouchUpdatedAt(world.Time.GetUtcNow());
                entry.DeletedAt = entry.UpdatedAt;
                return Put(entry);
            }

            private Task Put(TimelineEntry entry)
            {
                Stored[entry.Id] = entry;
                Written.Add(entry.Id);
                return Task.CompletedTask;
            }

            public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid subjectId) =>
                Task.FromResult<IReadOnlyList<TimelineEntry>>(Stored.Values.Where(e => !e.IsDeleted && e.SubjectId == subjectId).ToList());

            public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(
                int count, IReadOnlySet<Guid> subjectIds, DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null) =>
                throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) =>
                throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) => throw new NotSupportedException();
        }

        private static readonly object Unknown = new { figures = new object[] { 9, new { text = "untouched" } } };

        private static JsonElement ProblemRow(
            bool deleted = false, bool closed = false, string note = "Lower leaves", string[]? signs = null, DateOnly? again = null, int changed = 0) => Whole<Problem>(Json(new
        {
            id = Id(22), subjectId = Id(1), subjectType = "Plant", startedOn = RoundDay.AddDays(-10), signs = signs ?? ["YellowLeaves", "BrownTips"],
            note, lookAgainOn = again, closedOn = closed ? RoundDay.AddDays(-1) : (DateOnly?)null, outcome = closed ? "GotBetter" : null,
            timelineEntryId = Id(60), closedTimelineEntryId = closed ? Id(61) : (Guid?)null, createdAt = Before,
            updatedAt = Before.AddMinutes(changed), deletedAt = deleted ? RoundNow.AddDays(-1) : (DateTimeOffset?)null, futureInfo = Unknown
        }));

        private static JsonElement UpdateRow(bool deleted = false, string note = "Two leaves", string trend = "Same", string[]? did = null, DateOnly? again = null, int changed = 0) =>
            Whole<ProblemUpdate>(Json(new
            {
                id = Id(23), problemId = Id(22), occurredOn = RoundDay.AddDays(-3), trend, did = did ?? ["MovedIt"], note,
                lookAgainOn = again, timelineEntryId = Id(62), createdAt = Before, updatedAt = Before.AddMinutes(changed),
                deletedAt = deleted ? RoundNow.AddDays(-1) : (DateTimeOffset?)null, futureInfo = Unknown
            }));

        private static JsonElement Line(int id, bool photo = false, int plant = 1) => Whole<TimelineEntry>(Json(new
        {
            id = Id(id), subjectType = "Plant", subjectId = Id(plant), kind = "Change", @event = "Problem", occurredAt = Before,
            text = "About the same", lines = new[] { new { key = "ProblemUpdateTrend", args = new[] { new { @enum = "ProblemTrend.Same" } } } },
            photoIds = photo ? new[] { Id(90) } : [], createdAt = Before, updatedAt = Before, futureInfo = Unknown
        }));

        public static async Task Run()
        {
            var cases = new List<Case>();

            async Task Example(string name, string action, Action<ProblemUpdate>? change = null, bool bringBack = false,
                JsonElement? problem = null, JsonElement? update = null, JsonElement[]? lines = null, JsonElement? openedUpdate = null,
                bool photo = false, Action<Problem>? changeProblem = null, JsonElement? openedProblem = null)
            {
                var newIds = Enumerable.Range(110, 4).Select(Id).ToArray();
                var world = new RoundWorld(RoundPerson, newIds, Json(new { }));
                var (problems, updates, history) = (new Problems(world), new Updates(world), new Lines(world));
                var storedProblem = problem ?? ProblemRow();
                var storedUpdate = update ?? UpdateRow();
                var rows = lines ?? [Line(60), Line(62)];
                problems.Stored[Id(22)] = Read<Problem>(storedProblem);
                updates.Stored[Id(23)] = Read<ProblemUpdate>(storedUpdate);
                foreach (var line in rows.Select(Read<TimelineEntry>)) history.Stored[line.Id] = line;
                var service = new ProblemService(problems, updates, history, world.Time);

                // Both forms were opened before anything was changed somewhere else
                var opened = Read<Problem>(openedProblem ?? storedProblem);
                opened.DeletedAt = null;
                var was = openedUpdate is { } from ? Read<ProblemUpdate>(from) : Read<ProblemUpdate>(storedUpdate);
                was.DeletedAt = null;
                var problemEdit = new RecordEdit<Problem>(opened);
                var draft = action == "add" ? new ProblemUpdate() : was.Copy();
                if (action == "add") draft.OccurredOn = RoundDay;
                change?.Invoke(draft);
                var form = new { occurredOn = draft.OccurredOn, trend = draft.Trend, did = draft.Did.ToArray(), note = draft.Note, lookAgainOn = draft.LookAgainOn };
                var problemDraft = opened.Copy();
                changeProblem?.Invoke(problemDraft);
                var problemForm = new
                {
                    startedOn = problemDraft.StartedOn, signs = problemDraft.Signs.ToArray(), note = problemDraft.Note,
                    lookAgainOn = problemDraft.LookAgainOn
                };
                Guid[] photos = photo ? [Id(91)] : [];

                async Task<string> Save()
                {
                    if (action == "remove")
                    {
                        await service.RemoveUpdateAsync(Read<ProblemUpdate>(storedUpdate));
                        return "saved";
                    }
                    if (action == "removeProblem")
                    {
                        await service.RemoveAsync(Read<Problem>(storedProblem));
                        return "saved";
                    }
                    var edit = new RecordEdit<ProblemUpdate>(was);
                    async Task<EditOutcome> Try() => action switch
                    {
                        "add" => await service.AddUpdateAsync(opened, draft, photos, problemEdit),
                        "editProblem" => await service.EditAsync(problemDraft, problemEdit),
                        _ => await service.EditUpdateAsync(opened, draft, edit, problemEdit)
                    };
                    try
                    {
                        var outcome = await Try();
                        if (!outcome.Saved && bringBack)
                        {
                            if (problemEdit.IsGone) problemEdit.BringBack();
                            if (edit.IsGone) edit.BringBack();
                            outcome = await Try();
                        }
                        return outcome.Saved ? "saved" : outcome.Errors.Count > 0 ? "refused" : "asked";
                    }
                    catch (ArgumentException)
                    {
                        return "refused";
                    }
                }

                var result = await Save();
                // The records are written with the ids their lines had then
                JsonElement Final(object record)
                {
                    var text = Json(record).GetRawText();
                    foreach (var (made, id) in history.Renamed)
                        text = text.Replace(made.ToString(), id.ToString(), StringComparison.Ordinal);
                    return JsonDocument.Parse(text).RootElement;
                }
                var written = history.Written.Select(id => new { kind = "timeline", record = Final(history.Stored[id]) })
                    .Concat(problems.Written.Count > 0 ? [new { kind = "problems", record = Final(problems.Stored[Id(22)]) }] : [])
                    .Concat(updates.Written.Count > 0 ? [new { kind = "problemUpdates", record = Final(updates.Stored.Values.Last()) }] : [])
                    .ToArray();
                cases.Add(new(name, new
                {
                    action, now = RoundNow, personId = RoundPerson, newIds, bringBack, photos, form, problemForm,
                    openedProblem = Json(opened), openedUpdate = Json(was),
                    stored = new { problems = new[] { storedProblem }, problemUpdates = action == "add" ? [] : new[] { storedUpdate }, timeline = rows }
                }, new { result, written = result == "saved" ? written : [] }));
            }

            await Example("changing everything in an update", "edit", u =>
            {
                u.OccurredOn = RoundDay.AddDays(-2);
                u.Trend = ProblemTrend.Better;
                u.Did = ["WateredLess", "Repotted"];
                u.Note = "  A new leaf  ";
                u.LookAgainOn = RoundDay.AddDays(5);
            });
            await Example("moving an update to today", "edit", u => u.OccurredOn = RoundDay, lines: [Line(60), Line(62, photo: true)]);
            await Example("an action from a newer version stays", "edit", u => u.Trend = ProblemTrend.Worse,
                update: UpdateRow(did: ["FutureAction", "MovedIt"]));
            await Example("clearing the look again day", "edit", u => u.LookAgainOn = null, update: UpdateRow(again: RoundDay));
            await Example("only the photos are left", "edit", u => (u.Trend, u.Did, u.Note) = (null, [], " "),
                lines: [Line(60), Line(62, photo: true)]);
            await Example("nothing is left", "edit", u => (u.Trend, u.Did, u.Note) = (null, [], " "));
            await Example("a day before the problem", "edit", u => u.OccurredOn = RoundDay.AddDays(-11));
            await Example("a day to come", "edit", u => u.OccurredOn = RoundDay.AddDays(1));
            await Example("looking again before the update", "edit", u => u.LookAgainOn = RoundDay.AddDays(-4));
            await Example("an update whose line is gone", "edit", u => u.Note = "Three leaves", lines: [Line(60)]);
            await Example("an update on a closed problem", "edit", u => u.Note = "Three leaves", problem: ProblemRow(closed: true));
            await Example("another field was changed somewhere else", "edit", u => u.Note = "Three leaves",
                update: UpdateRow(trend: "Worse", changed: 60), openedUpdate: UpdateRow());
            await Example("the same field was changed somewhere else", "edit", u => u.Note = "Three leaves",
                update: UpdateRow(note: "Four leaves", changed: 60), openedUpdate: UpdateRow());
            await Example("an update deleted somewhere else", "edit", u => u.Note = "Three leaves", update: UpdateRow(deleted: true), lines: [Line(60)]);
            await Example("a deleted update comes back with a new line", "edit", u => u.Note = "Three leaves", bringBack: true,
                update: UpdateRow(deleted: true), lines: [Line(60)]);
            await Example("a deleted problem comes back with the update", "edit", u => u.Note = "Three leaves", bringBack: true,
                problem: ProblemRow(deleted: true), update: UpdateRow(deleted: true), lines: []);
            await Example("a deleted closed problem comes back with the update", "edit", u => u.Note = "Three leaves", bringBack: true,
                problem: ProblemRow(deleted: true, closed: true), update: UpdateRow(deleted: true), lines: []);

            await Example("the opening line of a problem that comes back kept its photos", "edit", u => u.Note = "Three leaves", bringBack: true,
                problem: ProblemRow(deleted: true, closed: true), update: UpdateRow(deleted: true), lines: [Line(60, photo: true)]);

            await Example("adding to a problem that was closed meanwhile", "add", u => u.Trend = ProblemTrend.Better, problem: ProblemRow(closed: true));
            await Example("adding only a photo", "add", photo: true);
            await Example("adding to a problem that was deleted meanwhile", "add", u => u.Trend = ProblemTrend.Better, problem: ProblemRow(deleted: true), lines: []);
            await Example("a deleted problem comes back with a new update", "add", u => u.Trend = ProblemTrend.Better, bringBack: true,
                problem: ProblemRow(deleted: true), lines: [], photo: true);

            await Example("a problem that comes back with a new update kept the photos on its opening line", "add",
                u => u.Trend = ProblemTrend.Better, bringBack: true, problem: ProblemRow(deleted: true), lines: [Line(60, photo: true)]);

            await Example("removing an update and its line", "remove");
            await Example("a line with photos stays on the history", "remove", lines: [Line(60), Line(62, photo: true)]);
            await Example("removing an update whose line is gone", "remove", lines: [Line(60)]);

            Task Changed(string name, Action<Problem> change, bool bringBack = false, JsonElement? problem = null,
                JsonElement? opened = null, JsonElement[]? lines = null) =>
                Example(name, "editProblem", bringBack: bringBack, problem: problem, lines: lines, changeProblem: change, openedProblem: opened);

            await Changed("changing everything that was seen", p =>
            {
                p.StartedOn = RoundDay.AddDays(-6);
                p.Signs = ["Spots", "BrownTips", "Spots"];
                p.Note = "  Also the new ones  ";
                p.LookAgainOn = RoundDay.AddDays(8);
            }, lines: [Line(60, photo: true), Line(62)]);
            await Changed("a problem that began today", p => (p.StartedOn, p.Note) = (RoundDay, " "));
            await Changed("a sign from a newer version stays", p => p.Note = "Two leaves", problem: ProblemRow(signs: ["FutureSign", "BrownTips"]));
            await Changed("clearing the day to look at a problem again", p => p.LookAgainOn = null, problem: ProblemRow(again: RoundDay));
            await Changed("changing a problem whose line is gone", p => p.Note = "Two leaves", lines: [Line(62)]);
            await Changed("an opening line belonging to a different plant is not rewritten", p => p.Note = "Two leaves",
                lines: [Line(60, photo: true, plant: 2), Line(62)]);
            await Changed("no signs are left", p => p.Signs = []);
            await Changed("a problem that begins on a day to come", p => p.StartedOn = RoundDay.AddDays(1));
            await Changed("looking again before the problem began", p => p.LookAgainOn = RoundDay.AddDays(-11));
            await Changed("a closed problem is changed", p => p.Note = "Two leaves", problem: ProblemRow(closed: true));
            await Changed("a closed problem that begins after it ended", p => p.StartedOn = RoundDay, problem: ProblemRow(closed: true));
            await Changed("another field of the problem was changed somewhere else", p => p.StartedOn = RoundDay.AddDays(-9),
                problem: ProblemRow(note: "Two leaves", changed: 60), opened: ProblemRow());
            await Changed("signs were added both here and somewhere else", p => p.Signs = ["YellowLeaves", "BrownTips", "Spots"],
                problem: ProblemRow(signs: ["YellowLeaves", "BrownTips", "Drooping"], changed: 60), opened: ProblemRow());
            await Changed("the same field of the problem was changed somewhere else", p => p.Note = "Three leaves",
                problem: ProblemRow(note: "Four leaves", changed: 60), opened: ProblemRow());
            await Changed("a problem deleted somewhere else while it was changed", p => p.Note = "Three leaves",
                problem: ProblemRow(deleted: true), lines: []);
            await Changed("a deleted problem comes back with what was changed", p => (p.Note, p.StartedOn) = ("Three leaves", RoundDay.AddDays(-9)),
                bringBack: true, problem: ProblemRow(deleted: true, closed: true), lines: []);
            await Changed("a deleted problem comes back changed on the line that kept its photos", p => p.Signs = ["Spots"],
                bringBack: true, problem: ProblemRow(deleted: true), lines: [Line(60, photo: true)]);

            await Example("deleting a problem with its update and lines", "removeProblem");
            await Example("deleting a closed problem keeps the photos on the history", "removeProblem", problem: ProblemRow(closed: true),
                lines: [Line(60, photo: true), Line(61), Line(62, photo: true)]);
            await Example("deleting a problem whose update and lines are gone", "removeProblem", update: UpdateRow(deleted: true), lines: []);

            Check("problem-edits.json", "Changing and deleting a problem, and correcting, adding and removing its updates, also when the records were changed or " +
                "deleted somewhere else while the form was open.", cases);
        }
    }
}
