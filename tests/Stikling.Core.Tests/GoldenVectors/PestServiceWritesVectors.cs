using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task PestServiceWritesMatchTheStoredRecords() => PestServiceWrites.Run();

    private static class PestServiceWrites
    {
        private sealed class Cases(RoundWorld w) : RoundRepo<PestCase>(w, item => item.Validate(RoundDay)), IPestCaseRepository;
        private sealed class Treatments(RoundWorld w) : RoundRepo<PestTreatment>(w, _ => []), IPestTreatmentRepository;

        // Forward writes to the web-shaped repository and return the same order as GetForAsync.
        private sealed class Lines(RoundWorld w) : ITimelineRepository
        {
            public Task AddAsync(TimelineEntry row) => w.Timeline.AddAsync(row);
            public Task UpdateAsync(TimelineEntry row) => w.Timeline.UpdateAsync(row);
            public Task DeleteAsync(Guid id) => w.Timeline.DeleteAsync(id);
            public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid subjectId) =>
                Task.FromResult(TimelineOrder.NewestFirst(w.Timeline.Stored.Values.Where(x => x.SubjectId == subjectId)));
            public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(int count, IReadOnlySet<Guid> subjects,
                DateTimeOffset since, IReadOnlySet<Guid>? photos = null) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) =>
                throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) => throw new NotSupportedException();
        }

        public static async Task Run()
        {
            var vectors = new List<Case>();
            var past = RoundNow.AddDays(-5);
            var plant = Id(2);
            var photo = Id(111);
            var otherPhoto = Id(112);
            var itemId = Id(20);
            var treatmentId = Id(30);
            Dictionary<string, JsonElement> Future() => new() { ["futureField"] = Json(new { a = "kept" }) };
            TimelineEntry Entry(int n) => new()
            {
                Id = Id(n), CreatedAt = past.AddHours(n), UpdatedAt = past, OccurredAt = past,
                CreatedBy = RoundPerson, SubjectType = SubjectType.Plant, SubjectId = plant, Event = TimelineEvent.Pest,
                Kind = TimelineKind.Change, PestCaseId = itemId, ExtensionData = Future()
            };

            async Task Example(string name, string action, string setup = "", bool sameDay = false)
            {
                var day = sameDay ? RoundDay : RoundDay.AddDays(-3);
                var item = new PestCase { Id = itemId, CreatedAt = past, UpdatedAt = past, StartedOn = RoundDay.AddDays(-5),
                    Pest = Pest.SpiderMites, PlantIds = [Id(1)], IntervalDays = 4, ExtensionData = Future() };
                var treatment = new PestTreatment { Id = treatmentId, CaseId = itemId, CreatedAt = past, UpdatedAt = past,
                    OccurredOn = day, ExtensionData = Future() };
                Guid[] photos = [photo, otherPhoto, photo];
                Guid[] wanted = [plant];
                Guid[] before = [];
                var plants = new List<Plant> { new() { Id = plant } };
                bool isNew = false;
                var entries = new List<TimelineEntry>();
                switch (setup)
                {
                    case "already": item.FoundOnPlantIds = [plant]; break;
                    case "monitor": item.Status = PestCaseStatus.Monitoring; item.Scope = PestScope.PickedPlants;
                        item.PlanStartedOn = RoundDay.AddDays(-4); break;
                    case "finished": item.Status = PestCaseStatus.Resolved; break;
                    case "empty": photos = []; break;
                    case "checked": treatment.Kind = PestTreatmentKind.Checked; break;
                    case "trim": treatment.What = "   Wipe   "; break;
                    case "space": treatment.What = "   "; break;
                    case "trap": treatment.Kind = PestTreatmentKind.TrapCount; break;
                    case "old": case "duplicates": case "orphan": case "mixed": case "save":
                        var a = Entry(41); var b = Entry(42); var c = Entry(43); var d = Entry(44);
                        var e = Entry(45); var f = Entry(46);
                        a.PhotoIds = []; b.PhotoIds = [photo]; c.PestTreatmentId = treatmentId;
                        d.DeletedAt = past; e.SubjectId = Id(9); f.PestCaseId = Id(27);
                        entries.AddRange([a,b,c,d,e,f]);
                        if (setup == "duplicates") photos = [photo,photo];
                        if (setup == "mixed") item.FoundOnPlantIds = [plant, plant, Id(3)];
                        if (setup == "save") { before = [plant,Id(4),plant]; wanted = [Id(4),Id(3),Id(3),Id(8)];
                            item.Scope = PestScope.PickedPlants; item.PlantIds = [Id(3),Id(4),Id(8)];
                            plants.Add(new() { Id = Id(3) }); plants.Add(new() { Id = Id(8), DeletedAt = past }); }
                        break;
                    case "new": isNew = true; item.CreatedAt = default; item.UpdatedAt = default; break;
                    case "unchanged": before = [plant]; break;
                    case "bad-interval": item.IntervalDays = 0; break;
                    case "bad-room": item.Scope = PestScope.Room; item.PlaceId = null; break;
                    case "bad-date": item.ResolvedOn = item.StartedOn.AddDays(-1); break;
                    case "unknown": item.Pest = (Pest)105; break;
                }
                var stored = Json(new { timeline = entries });
                var ids = Enumerable.Range(800, 4).Select(Id).ToArray();
                var w = new RoundWorld(RoundPerson, ids, stored);
                var cases = new Cases(w);
                if (!isNew) cases.Stored[item.Id] = item;
                var lines = new Lines(w);
                var found = new PestFoundService(cases, lines, w.Time);
                var pictures = new PestPhotoService(lines, new Treatments(w), cases, w.Time);
                if (action == "save") item.FoundOnPlantIds = [.. wanted];
                var input = Json(new { action, now = RoundNow, person = RoundPerson, newIds = ids,
                    item, treatment, plant, day, photos, before, plants, isNew, timeline = entries });
                if (setup.StartsWith("bad-", StringComparison.Ordinal))
                {
                    await Assert.ThrowsAsync<InvalidOperationException>(() => found.SaveAsync(item, before, plants, EnglishPest));
                    Assert.Empty(cases.Written);
                    Assert.Empty(w.Timeline.Written);
                    vectors.Add(new(name, input, new { rejected = true }));
                    return;
                }
                switch (action)
                {
                    case "mark": await found.MarkAsync(item, new() { Id = plant }, day, english: EnglishPest); break;
                    case "unmark": await found.UnmarkAsync(item, plant); break;
                    case "resume": await found.ResumeAsync(item); break;
                    case "save": await found.SaveAsync(item, before, plants, EnglishPest); break;
                    case "treatmentPhotos": await pictures.AddLineAsync(item, treatment, plant, photos, EnglishPest); break;
                    case "foundPhotos": await pictures.AddToFoundLineAsync(item, plant, photos, EnglishPest); break;
                }
                vectors.Add(new(name, input, new { cases = cases.Written, lines = w.Timeline.Written }));
            }

            await Example("A sighting uses the chosen earlier day.", "mark");
            await Example("A sighting today uses the current time.", "mark", sameDay: true);
            await Example("An already marked plant writes nothing.", "mark", "already");
            await Example("A new sighting extends a picked case and resumes its stopped treatment.", "mark", "monitor");
            await Example("Unmarking removes only the first duplicate and keeps photos.", "unmark", "mixed");
            await Example("Unmarking repairs orphaned history even without a mark.", "unmark", "orphan");
            await Example("Unmarking saves a case even without history.", "unmark");
            await Example("Resuming a monitored case stops the old plan.", "resume", "monitor");
            await Example("Resuming an active case writes nothing.", "resume");
            await Example("Resuming a resolved case writes nothing.", "resume", "finished");
            await Example("Saving reconciles picked and deleted plants without duplicate lines.", "save", "save");
            await Example("A new case dates first sightings from its start.", "save", "new");
            await Example("Saving unchanged sightings still touches the case.", "save", "unchanged");
            await Example("A treatment retains repeated photos.", "treatmentPhotos");
            await Example("A check today has its own sentence.", "treatmentPhotos", "checked", true);
            await Example("A named treatment trims what was used.", "treatmentPhotos", "trim");
            await Example("A blank treatment name uses the short sentence.", "treatmentPhotos", "space");
            await Example("A trap count uses the treatment wording.", "treatmentPhotos", "trap");
            await Example("A treatment without photos writes nothing.", "treatmentPhotos", "empty");
            await Example("Found photos without a line create a dated line once.", "foundPhotos");
            await Example("New photos go to the newest eligible line.", "foundPhotos", "old");
            await Example("Photos already on the line write nothing.", "foundPhotos", "duplicates");
            await Example("An empty found photo list does nothing.", "foundPhotos", "empty");
            await Example("An invalid interval prevents the whole save.", "save", "bad-interval");
            await Example("A room case requires a place.", "save", "bad-room");
            await Example("The resolved day cannot precede the start.", "save", "bad-date");
            await Example("An unknown numeric pest keeps its enum id on a new found line.", "foundPhotos", "unknown");
            // Keep the original wire input. Constructing only typed objects would hide binding failures and defaults.
            async Task Wire(string name, bool rejects, string action = "save", string? key = null, object? value = null,
                bool treatmentField = false, bool stepWithoutId = false)
            {
                var caseFields = new Dictionary<string, object?> { ["id"] = itemId, ["futureField"] = "case preserved" };
                var treatmentFields = new Dictionary<string, object?> { ["id"] = treatmentId, ["caseId"] = itemId };
                if (key is not null) (treatmentField ? treatmentFields : caseFields)[key] = value;
                var ids = Enumerable.Range(800, 4).Select(Id).ToArray();
                var w = new RoundWorld(RoundPerson, ids, Json(new { }));
                var repo = new Cases(w);
                var lines = new Lines(w);
                var found = new PestFoundService(repo, lines, w.Time);
                var pictures = new PestPhotoService(lines, new Treatments(w), repo, w.Time);
                Guid[] photos = [photo];
                var input = Json(new { action, now = RoundNow, person = RoundPerson, newIds = ids,
                    item = caseFields, treatment = treatmentFields, plant, day = RoundDay, photos, before = Array.Empty<Guid>(),
                    plants = Array.Empty<Plant>(), isNew = true, timeline = Array.Empty<TimelineEntry>() });
                async Task Apply()
                {
                    var item = Read<PestCase>(Json(caseFields));
                    var treatment = Read<PestTreatment>(Json(treatmentFields));
                    // PlanStep.Id has Guid.NewGuid() as initializer. Supply the same fresh id as the Android fixture.
                    if (stepWithoutId) item.PlanSteps.Single().Id = w.NextId();
                    if (action == "treatmentPhotos") await pictures.AddLineAsync(item, treatment, plant, photos, EnglishPest);
                    else await found.SaveAsync(item, [], [], EnglishPest);
                }
                if (rejects)
                {
                    await Assert.ThrowsAsync<JsonException>(Apply);
                    Assert.Empty(repo.Written);
                    Assert.Empty(w.Timeline.Written);
                    vectors.Add(new(name, input, new { rejected = true }));
                }
                else
                {
                    await Apply();
                    vectors.Add(new(name, input, new { cases = repo.Written, lines = w.Timeline.Written }));
                }
            }

            await Wire("An absent start day uses the minimum day.", false);
            await Wire("An explicit null start day cannot be read.", true, key: "STARTEDON", value: null);
            await Wire("An absent treatment day uses the minimum day.", false, "treatmentPhotos");
            await Wire("An explicit null treatment day cannot be read.", true, "treatmentPhotos", "occurredOn", null, true);
            await Wire("A number cannot be a plan step.", true, key: "planSteps", value: new object[] { 3 });
            await Wire("A malformed step id cannot be read.", true, key: "planSteps", value: new[] { new { id = "not-a-guid" } });
            await Wire("An explicit null step id is not a new id.", true, key: "planSteps", value: new[] { new { id = (string?)null } });
            await Wire("A malformed recipe id cannot be read.", true, key: "planSteps", value: new[] { new { id = Id(80), recipeId = "bad-id" } });
            await Wire("A null step duration cannot be read.", true, key: "planSteps", value: new[] { new { id = Id(80), daysAfter = (int?)null } });
            await Wire("A nonintegral step duration cannot be read.", true, key: "planSteps", value: new[] { new { id = Id(80), daysAfter = "2.5" } });
            await Wire("A non-string step note cannot be read.", true, key: "planSteps", value: new[] { new { id = Id(80), notes = 12 } });
            await Wire("A non-string step action cannot be read.", true, key: "planSteps", value: new[] { new { id = Id(80), what = new { unexpected = 5 } } });
            await Wire("Step fields bind by their web spelling and unknown metadata survives.", false, key: "planSteps",
                value: new[] { new { ID = Id(80).ToString().ToUpperInvariant(), daysAfter = "2", What = (string?)null,
                    RECIPEID = Id(81).ToString().ToUpperInvariant(), notes = "Observed", meta = new { tags = new[] { "local" } } } });
            await Wire("A step without an id receives a fresh one.", false, key: "planSteps",
                value: new[] { new { notes = (string?)null, extra = 7 } }, stepWithoutId: true);
            await Wire("A null step is retained when the typed list permits it.", false, key: "planSteps", value: new object?[] { null });
            await Wire("A null step list can round-trip through the typed case.", false, key: "planSteps", value: null);
            Check("pest-service-writes.json", "The found and photo services write sightings and attach photos without losing history.", vectors);
        }
    }
}
