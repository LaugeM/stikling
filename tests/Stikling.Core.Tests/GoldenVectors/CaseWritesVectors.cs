using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Problems;
using Stikling.Core.Rooms;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task CasePagesWriteTheSameRecordsOnBothDevices() => CaseWritesSupport.Run();

    private static class CaseWritesSupport
    {
        private static readonly DateTimeOffset Before = RoundNow.AddDays(-20);
        private static readonly Guid CaseId = Id(22);

        private sealed class Cases(RoundWorld w)
            : RoundRepo<PestCase>(w, c => c.Validate(RoundDay)), IPestCaseRepository;
        private sealed class Treatments(RoundWorld w)
            : RoundRepo<PestTreatment>(w, t => t.Validate(RoundDay), newId: true), IPestTreatmentRepository;
        private sealed class Problems(RoundWorld w)
            : RoundRepo<Problem>(w, p => p.Validate(RoundDay), newId: true), IProblemRepository;
        private sealed class Updates(RoundWorld w)
            : RoundRepo<ProblemUpdate>(w, p => p.Validate(RoundDay), newId: true), IProblemUpdateRepository;

        /// <summary>Mirrors IndexedDbTimelineRepository, for the writes and the reads these pages use.</summary>
        private sealed class Lines(RoundWorld world, List<(string Kind, Guid Id)> order) : ITimelineRepository
        {
            public Dictionary<Guid, TimelineEntry> Stored { get; } = [];

            public Task AddAsync(TimelineEntry entry)
            {
                entry.Id = world.NextId();
                entry.CreatedAt = world.Time.GetUtcNow();
                entry.TouchUpdatedAt(entry.CreatedAt);
                entry.CreatedBy ??= world.Person;
                Put(entry);
                return Task.CompletedTask;
            }

            public Task UpdateAsync(TimelineEntry entry)
            {
                entry.TouchUpdatedAt(world.Time.GetUtcNow());
                Put(entry);
                return Task.CompletedTask;
            }

            public Task DeleteAsync(Guid id)
            {
                var entry = Stored[id];
                if (entry.IsDeleted)
                    return Task.CompletedTask;
                entry.TouchUpdatedAt(world.Time.GetUtcNow());
                entry.DeletedAt = entry.UpdatedAt;
                Put(entry);
                return Task.CompletedTask;
            }

            private void Put(TimelineEntry entry)
            {
                Stored[entry.Id] = entry;
                order.Add(("timeline", entry.Id));
            }

            public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid subjectId) =>
                Task.FromResult<IReadOnlyList<TimelineEntry>>(Stored.Values.Where(e => !e.IsDeleted && e.SubjectId == subjectId).ToList());

            public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() =>
                Task.FromResult<IReadOnlyList<TimelineEntry>>(Stored.Values.Where(e => !e.IsDeleted).ToList());

            public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(
                int count, IReadOnlySet<Guid> subjectIds, DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null) =>
                throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) =>
                throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) => throw new NotSupportedException();
        }

        /// <summary>The records one case reads, and the ones it writes in the order they were first written.</summary>
        private sealed class World
        {
            private readonly List<(string Kind, Guid Id)> order = [];
            public RoundWorld Round { get; }
            public Cases Cases { get; }
            public Treatments Treatments { get; }
            public Problems Problems { get; }
            public Updates Updates { get; }
            public Lines Lines { get; }

            public World(Guid[] newIds, IEnumerable<PestCase> cases, IEnumerable<PestTreatment> treatments,
                IEnumerable<TimelineEntry> lines, IEnumerable<Problem> problems)
            {
                Round = new RoundWorld(RoundPerson, newIds, Json(new { }));
                Cases = new(Round);
                Treatments = new(Round);
                Problems = new(Round);
                Updates = new(Round);
                Lines = new(Round, order);
                foreach (var item in cases) Cases.Stored[item.Id] = item;
                foreach (var item in treatments) Treatments.Stored[item.Id] = item;
                foreach (var item in lines) Lines.Stored[item.Id] = item;
                foreach (var item in problems) Problems.Stored[item.Id] = item;
            }

            public void Wrote(string kind, Guid id) => order.Add((kind, id));

            public async Task SaveCase(PestCase item)
            {
                await Cases.SaveAsync(item);
                Wrote("pestCases", item.Id);
            }

            public object[] Written() => order.Distinct().Select(w => (object)new
            {
                kind = w.Kind,
                record = w.Kind switch
                {
                    "pestCases" => Json(Cases.Stored[w.Id]),
                    "pestTreatments" => Json(Treatments.Stored[w.Id]),
                    "problems" => Json(Problems.Stored[w.Id]),
                    _ => Json(Lines.Stored[w.Id])
                }
            }).ToArray();
        }

        public static async Task Run()
        {
            var plantA = Id(1);
            var plantB = Id(2);
            var recipe = new TreatmentRecipe
            {
                Id = Id(30), Name = "  Soap spray ", Method = "Shake well", DaysBeforeEating = 3, CreatedAt = Before, UpdatedAt = Before,
                Ingredients = [new() { Name = "Soft soap", Amount = 10, Unit = DoseUnit.Millilitres, Per = 1, PerUnit = WaterUnit.Litres }]
            };
            var plan = new TreatmentPlan
            {
                Id = Id(40), Name = " Mite plan ", RepeatAfterDays = 14, CreatedAt = Before, UpdatedAt = Before,
                Steps = [new() { Id = Id(41), What = "Shower", RecipeId = Id(30) }, new() { Id = Id(42), DaysAfter = 4, What = "Spray", Notes = "Undersides" }]
            };

            PestCase Case(PestCaseStatus status = PestCaseStatus.Active, bool following = false, PestScope scope = PestScope.PickedPlants,
                bool found = true) => new()
            {
                Id = CaseId, Pest = Pest.SpiderMites, StartedOn = RoundDay.AddDays(-10), Status = status, Scope = scope,
                PlantIds = scope == PestScope.PickedPlants ? [plantA] : [], FoundOnPlantIds = found ? [plantA] : [], IntervalDays = 4,
                ResolvedOn = status == PestCaseStatus.Resolved ? RoundDay.AddDays(-1) : null,
                PlanId = following ? Id(40) : null, PlanName = following ? "Mite plan" : null,
                PlanSteps = following ? [new() { Id = Id(43), What = "Shower" }, new() { Id = Id(44), DaysAfter = 4, What = "Spray" }] : [],
                PlanStartedOn = following ? RoundDay.AddDays(-8) : null, CreatedAt = Before, UpdatedAt = Before
            };

            PestTreatment Treatment(int id, Guid? step = null, int round = 0) => new()
            {
                Id = Id(id), CaseId = CaseId, OccurredOn = RoundDay.AddDays(-8), What = "Water", PlanStepId = step, PlanRound = round,
                CreatedAt = Before, UpdatedAt = Before
            };

            TimelineEntry Line(int id, Guid plant, Guid? treatment = null, bool photo = false) => new()
            {
                Id = Id(id), SubjectType = SubjectType.Plant, SubjectId = plant, Kind = TimelineKind.Change, Event = TimelineEvent.Pest,
                PestCaseId = CaseId, PestTreatmentId = treatment, OccurredAt = Before, Text = "Spider mites found",
                Lines = [HistoryText.Line("PestFound", HistoryArg.Of(Pest.SpiderMites))], PhotoIds = photo ? [Id(33)] : [],
                CreatedAt = Before, UpdatedAt = Before
            };

            var cases = new List<Case>();

            async Task Example(string name, string action, object input, Func<World, Task> run, int ids = 6,
                PestCase? item = null, PestTreatment[]? treatments = null, TimelineEntry[]? lines = null, Problem[]? problems = null)
            {
                var newIds = Enumerable.Range(110, ids).Select(Id).ToArray();
                // The inputs are written before the case runs, since the services change the objects they are given
                var stored = Json(new
                {
                    pestCases = item is null ? [] : new[] { Json(item) },
                    pestTreatments = (treatments ?? []).Select(Json),
                    timeline = (lines ?? []).Select(Json),
                    problems = (problems ?? []).Select(Json),
                    treatmentRecipes = new[] { Json(recipe) },
                    treatmentPlans = new[] { Json(plan) }
                });
                var world = new World(newIds, item is null ? [] : [item], treatments ?? [], lines ?? [], problems ?? []);
                await run(world);
                cases.Add(new Case(name, new { action, now = RoundNow, personId = RoundPerson, day = RoundDay, newIds, stored, args = input },
                    new { written = world.Written() }));
            }

            async Task Log(string name, PestCase item, PestTreatment draft, object args)
            {
                await Example(name, "treat", args, async w =>
                {
                    await w.Treatments.SaveAsync(draft);
                    w.Wrote("pestTreatments", draft.Id);
                }, item: item);
            }

            // The treatment form: what StartStep or a picked recipe fills in, then what the form sets itself
            {
                var item = Case(following: true);
                var draft = PlanProgress.StartStep(item, plan.Steps[0], RoundDay, [recipe], 1);
                draft.PlanStepId = item.PlanSteps[0].Id;
                draft.PlanRound = 1;
                draft.Notes = "Done outside";
                await Log("a plan step with a recipe", item, draft,
                    new { recipe = Id(30), step = Id(43), round = 1, note = "Done outside", eating = 3 });
            }
            {
                var draft = new PestTreatment { CaseId = CaseId, OccurredOn = RoundDay.AddDays(-1), NextDueOn = RoundDay.AddDays(6) };
                draft.Use(recipe);
                draft.DaysBeforeEating = 5;
                await Log("a recipe off the plan with its own next date and wait", Case(), draft,
                    new { recipe = Id(30), occurred = RoundDay.AddDays(-1), due = RoundDay.AddDays(6), eating = 5 });
            }
            await Log("released natural enemies", Case(),
                new PestTreatment { CaseId = CaseId, OccurredOn = RoundDay, What = "Predatory mites", IsRelease = true },
                new { what = " Predatory mites ", release = true });

            await Example("a skipped step in the second round", "skip", new { step = Id(43), round = 2 }, async w =>
            {
                var item = (await w.Cases.GetAsync(CaseId))!;
                var draft = PlanProgress.Skip(item, item.PlanSteps[0], RoundDay, 2);
                await w.Treatments.SaveAsync(draft);
                w.Wrote("pestTreatments", draft.Id);
            }, item: Case(following: true));

            await Example("a trap count with a new trap", "trap", new { onTrap = 12, newTrap = true, note = "Yellow card" }, async w =>
            {
                var draft = PestService.StartTrapCount((await w.Cases.GetAsync(CaseId))!, RoundDay.AddDays(-2));
                draft.OnTrap = 12;
                draft.NewTrap = true;
                draft.Notes = "Yellow card";
                await w.Treatments.SaveAsync(draft);
                w.Wrote("pestTreatments", draft.Id);
            }, item: Case());

            await Example("following a plan from an earlier day", "follow", new { plan = Id(40), on = RoundDay.AddDays(-3) }, async w =>
            {
                var item = (await w.Cases.GetAsync(CaseId))!;
                item.StartPlan(plan, RoundDay.AddDays(-3));
                // The web gives each step a new random id, which a vector can't hold
                for (var i = 0; i < item.PlanSteps.Count; i++)
                    item.PlanSteps[i].Id = w.Round.NextId();
                await w.SaveCase(item);
            }, item: Case());

            await Example("stopping a plan", "stop", new { }, async w =>
            {
                var item = (await w.Cases.GetAsync(CaseId))!;
                item.PlanStoppedOn = RoundDay;
                await w.SaveCase(item);
            }, item: Case(following: true));

            await Example("resolving a watched case", "resolve", new { }, async w =>
            {
                var item = (await w.Cases.GetAsync(CaseId))!;
                item.Status = PestCaseStatus.Resolved;
                item.ResolvedOn = RoundDay;
                await w.SaveCase(item);
            }, item: Case(PestCaseStatus.Monitoring, following: true));

            foreach (var finished in new[] { false, true })
            {
                var done = finished ? new[] { Treatment(50, Id(43), 1), Treatment(51, Id(44), 1) } : [Treatment(50, Id(43), 1)];
                await Example(finished ? "treating again after a finished plan" : "treating again after a plan left midway", "treatAgain",
                    new { }, async w =>
                    {
                        var item = (await w.Cases.GetAsync(CaseId))!;
                        item.Status = PestCaseStatus.Active;
                        PestService.StatusChanged(item, PestCaseStatus.Monitoring, RoundDay, done);
                        await w.SaveCase(item);
                    }, item: Case(PestCaseStatus.Monitoring, following: true), treatments: done);
            }

            async Task Mark(string name, PestCase item) => await Example(name, "mark", new { plant = plantB }, async w =>
            {
                var service = new PestFoundService(w.Cases, w.Lines, w.Round.Time);
                var found = (await w.Cases.GetAsync(CaseId))!;
                await service.MarkAsync(found, new Plant { Id = plantB }, RoundDay, [], EnglishPest);
                w.Wrote("pestCases", CaseId);
            }, item: item);
            await Mark("seeing a pest on another plant", Case());
            await Mark("seeing a pest again on a watched case", Case(PestCaseStatus.Monitoring, following: true));
            await Mark("seeing a pest on a case for all plants", Case(scope: PestScope.Everywhere));

            foreach (var photo in new[] { false, true })
                await Example(photo ? "taking a mark off a line with photos" : "taking a mark off", "unmark", new { plant = plantA }, async w =>
                {
                    var service = new PestFoundService(w.Cases, w.Lines, w.Round.Time);
                    await service.UnmarkAsync((await w.Cases.GetAsync(CaseId))!, plantA);
                    w.Wrote("pestCases", CaseId);
                }, item: Case(), lines: [Line(60, plantA, photo: photo)]);

            await Example("removing a treatment with history lines", "remove", new { treatment = Id(50) }, async w =>
            {
                var service = new PestPhotoService(w.Lines, w.Treatments, w.Cases, w.Round.Time);
                await service.RemoveTreatmentAsync((await w.Treatments.GetAsync(Id(50)))!);
                w.Wrote("pestTreatments", Id(50));
            }, item: Case(), treatments: [Treatment(50)],
                lines: [Line(60, plantA, Id(50), photo: true), Line(61, plantB, Id(50))]);

            await Example("deleting a case", "delete", new { }, async w =>
            {
                var service = new PestPhotoService(w.Lines, w.Treatments, w.Cases, w.Round.Time);
                await service.DeleteCaseAsync((await w.Cases.GetAsync(CaseId))!);
                w.Wrote("pestTreatments", Id(50));
                w.Wrote("pestCases", CaseId);
            }, item: Case(), treatments: [Treatment(50)], lines: [Line(60, plantA, Id(50), photo: true), Line(61, plantA)]);

            async Task Open(string name, PestCase draft, bool follow, Guid? photoPlant = null) => await Example(name, "open", new
            {
                pest = draft.Pest, startedOn = draft.StartedOn, scope = draft.Scope, placeId = draft.PlaceId,
                plantIds = draft.PlantIds.ToArray(), found = draft.FoundOnPlantIds.ToArray(), intervalDays = draft.IntervalDays,
                notes = draft.Notes, plan = follow ? (Guid?)Id(40) : null,
                photoPlant, photos = photoPlant is null ? Array.Empty<Guid>() : [Id(33), Id(34)]
            }, async w =>
            {
                draft.Id = w.Round.NextId();
                // The form marks the plant on the photos as seen
                if (photoPlant is { } shown && !draft.FoundOnPlantIds.Contains(shown))
                    draft.FoundOnPlantIds.Add(shown);
                if (follow)
                {
                    draft.StartPlan(plan, draft.StartedOn);
                    for (var i = 0; i < draft.PlanSteps.Count; i++)
                        draft.PlanSteps[i].Id = w.Round.NextId();
                }
                var service = new PestFoundService(w.Cases, w.Lines, w.Round.Time);
                w.Wrote("pestCases", draft.Id);
                await service.SaveAsync(draft, [], [new Plant { Id = plantA }, new Plant { Id = plantB }], EnglishPest);
                if (photoPlant is not { } plant)
                    return;
                await new PestPhotoService(w.Lines, w.Treatments, w.Cases, w.Round.Time)
                    .AddToFoundLineAsync(draft, plant, [Id(33), Id(34)], EnglishPest);
                // The app writes the line once, together with its photos
                foreach (var line in w.Lines.Stored.Values)
                    line.UpdatedAt = line.CreatedAt;
            });
            await Open("a new case on picked plants with a plan", new PestCase
            {
                Id = Guid.Empty, Pest = Pest.Thrips, StartedOn = RoundDay.AddDays(-2), Scope = PestScope.PickedPlants,
                PlantIds = [plantA, plantB], FoundOnPlantIds = [plantB, Id(9)], IntervalDays = 5, Notes = "On the new leaves"
            }, follow: true);
            await Open("a new case for a room", new PestCase
            {
                Id = Guid.Empty, Pest = Pest.FungusGnats, StartedOn = RoundDay, Scope = PestScope.Room, PlaceId = Id(70),
                FoundOnPlantIds = [plantA], IntervalDays = 7
            }, follow: false);
            await Open("a new case with photos of a plant that wasn't marked", new PestCase
            {
                Id = Guid.Empty, Pest = Pest.SpiderMites, StartedOn = RoundDay.AddDays(-1), Scope = PestScope.PickedPlants,
                PlantIds = [plantA, plantB], FoundOnPlantIds = [plantA], IntervalDays = 4
            }, follow: false, photoPlant: plantB);
            await Open("a new case with photos of a plant that was marked", new PestCase
            {
                Id = Guid.Empty, Pest = Pest.Mealybugs, StartedOn = RoundDay, Scope = PestScope.Everywhere,
                FoundOnPlantIds = [plantA, plantB], IntervalDays = 7
            }, follow: false, photoPlant: plantA);

            async Task Edit(string name, PestCase item, Action<PestCase> change, object args, PestTreatment[]? done = null) =>
                await Example(name, "edit", args, async w =>
                {
                    var draft = (await w.Cases.GetAsync(CaseId))!.Copy();
                    var from = draft.Status;
                    var before = draft.FoundOnPlantIds.ToList();
                    change(draft);
                    PestService.StatusChanged(draft, from, RoundDay, done ?? []);
                    var service = new PestFoundService(w.Cases, w.Lines, w.Round.Time);
                    w.Wrote("pestCases", CaseId);
                    await service.SaveAsync(draft, before, [new Plant { Id = plantA }, new Plant { Id = plantB }], EnglishPest);
                }, item: item, treatments: done, lines: [Line(60, plantA)]);
            await Edit("watching a case and changing who it was seen on", Case(following: true), d =>
            {
                d.Status = PestCaseStatus.Monitoring;
                d.PlantIds = [plantB];
                d.FoundOnPlantIds = [plantB];
                d.IntervalDays = 6;
            }, new { status = "Monitoring", plantIds = new[] { plantB }, found = new[] { plantB }, intervalDays = 6 });
            await Edit("opening a resolved case again", Case(PestCaseStatus.Resolved), d =>
            {
                d.Status = PestCaseStatus.Active;
                d.ResolvedOn = null;
                d.Notes = "Back again";
            }, new { status = "Active", notes = "Back again" });

            await Example("a plant looked over with no signs", "checkPlant",
                new { plant = plantA, on = RoundDay.AddDays(-2), note = " Under the leaves " },
                async w =>
                {
                    var check = PestService.StartPlantCheck(new Plant { Id = plantA }, RoundDay.AddDays(-2));
                    // The sheet cleans the note before it saves
                    check.Notes = "Under the leaves";
                    await w.Treatments.SaveAsync(check);
                    w.Wrote("pestTreatments", check.Id);
                });

            await Example("a new problem", "openProblem",
                new { plant = plantA, signs = new[] { "BrownTips", "YellowLeaves" }, note = " Lower leaves ", lookAgain = RoundDay.AddDays(7) },
                async w =>
                {
                    var service = new ProblemService(w.Problems, w.Updates, w.Lines, w.Round.Time);
                    var draft = new Problem
                    {
                        Id = Guid.Empty, StartedOn = RoundDay, Signs = ["BrownTips", "YellowLeaves"], Note = " Lower leaves ",
                        LookAgainOn = RoundDay.AddDays(7)
                    };
                    await service.OpenAsync(new Plant { Id = plantA }, draft, []);
                    w.Wrote("problems", draft.Id);
                });

            await Example("a problem that came back", "reopen", new { }, async w =>
            {
                var service = new ProblemService(w.Problems, w.Updates, w.Lines, w.Round.Time);
                await service.ReopenAsync((await w.Problems.GetAsync(Id(80)))!);
                w.Wrote("problems", Id(80));
            }, problems:
            [
                new Problem
                {
                    Id = Id(80), SubjectType = SubjectType.Plant, SubjectId = plantA, StartedOn = RoundDay.AddDays(-9), Signs = ["Spots"],
                    ClosedOn = RoundDay.AddDays(-2), Outcome = ProblemOutcome.WentAway, ClosedTimelineEntryId = Id(81),
                    LookAgainOn = RoundDay, CreatedAt = Before, UpdatedAt = Before
                }
            ]);

            // The list and the case page also describe resolved cases, which have no next date
            foreach (var status in new[] { PestCaseStatus.Active, PestCaseStatus.Monitoring, PestCaseStatus.Resolved })
            {
                var item = Case(status, following: true);
                var done = new[] { Treatment(50, Id(43), 1) };
                var view = PestService.Describe(item, [new Plant { Id = plantA }], done, Places.None, RoundDay);
                cases.Add(new Case($"describing a {status} case",
                    new
                    {
                        action = "describe", day = RoundDay,
                        stored = new { pestCases = new[] { Json(item) }, pestTreatments = done.Select(Json) }
                    },
                    new
                    {
                        nextDue = view.NextDue, daysUntilDue = view.DaysUntilDue, cleanDays = view.CleanDays,
                        stepNumber = view.StepNumber, stepCount = view.StepCount, plants = view.Plants.Count
                    }));
            }

            // What the next update's "Look again" starts on
            foreach (var (name, again, updates) in new (string, int?, (int On, int? Again)[])[]
            {
                ("nothing planned", null, []),
                ("the gap from the start", 5, []),
                ("the gap from the newest update", 3, [(-6, 2), (-2, 14)]),
                ("an update that asks for nothing", 7, [(-2, null)])
            })
            {
                var item = new Problem
                {
                    Id = Id(80), SubjectId = plantA, StartedOn = RoundDay.AddDays(-9), Signs = ["Spots"],
                    LookAgainOn = again is { } a ? RoundDay.AddDays(-9 + a) : null, CreatedAt = Before, UpdatedAt = Before
                };
                var rows = updates.Select((u, i) => new ProblemUpdate
                {
                    Id = Id(90 + i), ProblemId = Id(80), OccurredOn = RoundDay.AddDays(u.On),
                    LookAgainOn = u.Again is { } days ? RoundDay.AddDays(u.On + days) : null,
                    CreatedAt = Before.AddMinutes(i), UpdatedAt = Before
                }).ToArray();
                cases.Add(new Case($"look again, {name}",
                    new
                    {
                        action = "lookAgain", day = RoundDay,
                        stored = new { problems = new[] { Json(item) }, problemUpdates = rows.Select(Json) }
                    },
                    new { gap = ProblemService.LookAgainGap(item, rows) }));
            }

            Check("case-writes.json", "The records the pest case pages and the new problem sheet write.", cases);
        }
    }

    private static string EnglishPest(Enum value) => value switch
    {
        Pest.SpiderMites => "Spider mites",
        Pest.FungusGnats => "Fungus gnats",
        Pest.Mealybugs => "Mealybugs",
        _ => value.ToString()
    };
}
