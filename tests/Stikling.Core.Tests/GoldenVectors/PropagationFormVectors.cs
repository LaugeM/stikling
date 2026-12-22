using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Propagations;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Propagation_form_creates_match_the_web_writes()
    {
        Check("propagation-form-create.json",
            "PropagationService.CreateAsync saves the batch, photo groups and any parent history.",
            await PropagationFormCases.Cases());
    }

    [Fact]
    public async Task Propagation_form_edits_match_the_web_writes()
    {
        Check("propagation-form-edit.json", "PropagationService.UpdateAsync stamps the batch and appends the changed lines in order.", await PropagationFormCases.Edits());
    }

    private static class PropagationFormCases
    {
        private sealed class Batches(RoundWorld w) : RoundRepo<Propagation>(w, p => p.Validate(RoundDay)), IPropagationRepository
        {
            public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(Stored.TryGetValue(id, out var p) && p.IsDeleted);
        }

        // A retry reads the history that was saved before the batch was counted.
        private sealed class History(RoundTimeline entries) : ITimelineRepository
        {
            public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid subjectId) =>
                Task.FromResult<IReadOnlyList<TimelineEntry>>(
                    entries.Stored.Values.Where(e => !e.IsDeleted && e.SubjectId == subjectId).ToList());

            public Task AddAsync(TimelineEntry entry) => entries.AddAsync(entry);
            public Task UpdateAsync(TimelineEntry entry) => throw new NotSupportedException();
            public Task DeleteAsync(Guid id) => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(int count, IReadOnlySet<Guid> subjectIds,
                DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) =>
                throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) => throw new NotSupportedException();
        }

        // These are the English labels that Labels.For passes to PotUpAsync.
        private static string Label(Enum value) => value switch
        {
            PropagationType.AirLayer => "Air layer",
            PropagationType.Offset => "Offset / pup",
            RootingAid.HeatMat => "Heat mat",
            RootingAid.RootingGel => "Rooting gel",
            GrowingMedium.Leca => "LECA",
            GrowingMedium.Pon => "PON",
            GrowingMedium.OrchidBark => "Orchid bark",
            GrowingMedium.Sphagnum => "Sphagnum moss",
            GrowingMedium.CormRiser => "Corm riser",
            _ => value.ToString()
        };

        public static async Task<List<Case>> Edits()
        {
            var cases = new List<Case>();
            async Task Run(string name, object changes, Action<Propagation>? setup = null, bool refused = false)
            {
                var old = Read<Propagation>(Json(new { id = Id(101), nickname = "Cuttings", genus = "Ficta",
                    species = "testii", startedOn = RoundDay.AddDays(-12), initialCount = 5, createdAt = RoundNow.AddDays(-12),
                    updatedAt = RoundNow.AddMinutes(-1), futureField = new { unseen = true } }));
                setup?.Invoke(old);
                var before = Json(old);
                var fields = Json(changes);
                var obj = System.Text.Json.Nodes.JsonNode.Parse(before.GetRawText())!.AsObject();
                foreach (var change in fields.EnumerateObject()) obj[change.Name] = System.Text.Json.Nodes.JsonNode.Parse(change.Value.GetRawText());
                var after = Read<Propagation>(Json(obj));
                var ids = Enumerable.Range(201, 5).Select(Id).ToArray();
                var w = new RoundWorld(RoundPerson, ids, Json(new { plants = Array.Empty<object>(), timeline = Array.Empty<object>() }));
                var repo = new Batches(w);
                repo.Stored[old.Id] = old;
                bool rejected = false;
                Guid? entry = null;
                try
                {
                    entry = await new PropagationService(repo, w.Plants, new History(w.Timeline),
                        new FakePropagationCareLogRepository(), w.CareLogs, new FakePhotoRepository(), w.Time)
                        .UpdateAsync(old, after, Label);
                }
                catch (Exception e) when (e is ArgumentException or InvalidOperationException) { rejected = true; }
                Assert.Equal(refused, rejected);
                cases.Add(new Case(name, new { before, fields, now = RoundNow, offset = "+01:00", person = RoundPerson,
                    ids = ids.Take(w.Timeline.Written.Count) }, new { rejected, batches = repo.Written, history = w.Timeline.Written, entry }));
            }
            await Run("Saving an unchanged form touches the batch without history.", new { });
            await Run("Notes and nickname change without a history line.", new { nickname = "New name", notes = "New note" });
            await Run("A rename preserves a future numeric type and the unknown extension field.",
                new { nickname = "Renamed" }, b => b.Type = (PropagationType)99);
            await Run("Other future numeric enum fields also survive an unrelated edit without new history.",
                new { nickname = "Renamed" }, b => { b.Stage = (PropagationStage)98; b.Medium = (GrowingMedium)97;
                    b.RootingAids = [(RootingAid)96, RootingAid.HeatMat, (RootingAid)(-1)]; b.WaterChangeDays = 300; });
            await Run("Changing an unknown stage and medium includes the structured previous values.",
                new { stage = "Rooted", medium = "Water" }, b => { b.Stage = (PropagationStage)98; b.Medium = (GrowingMedium)97; });
            await Run("An edited list keeps unknown aids in their underlying numeric order.",
                new { rootingAids = new object[] { 95, "HeatMat", -1 }, futureNumber = 4 });
            await Run("A plant identified while changing counts has two separate entries.", new { initialCount = 7, nameQualifier = (string?)null }, b => b.NameQualifier = NameQualifier.Cf);
            await Run("All finished units end dormancy and attention.", new { givenAwayCount = 3, pottedUpCount = 2 }, b => { b.DormantSince = RoundDay; b.Attention = new("Move", RoundDay); });
            await Run("Correcting a finished batch reopens it at the stage indicated by the dates.", new { failedCount = 3 }, b => { b.Stage = PropagationStage.Failed; b.FailedCount = 5; b.FirstRootOn = RoundDay; b.FinishedOn = RoundDay; });
            await Run("A root and first leaf get their relative dates.", new { firstRootOn = RoundDay.AddDays(-3), firstLeafOn = RoundDay.AddDays(-1) });
            await Run("Rooted gets today's date, and setup and medium are recorded.", new { stage = "Rooted", container = " Glass ", medium = "OrchidBark" }, b => { b.Medium = GrowingMedium.Soil; b.SoilMixId = Id(9); });
            await Run("Seeds, corms, aids and drying are recorded in the web order.", new { seedsGerminated = 2, cormSizeMm = 1.275m, rootingAids = new[] { "HeatMat", "RootingGel" }, driedForHours = 48 });
            await Run("Removing signs and amounts records each removal.", new { seedsGerminated = (int?)null, cormSizeMm = (decimal?)null, rootingAids = Array.Empty<string>(), driedForHours = (int?)null, firstRootOn = (DateOnly?)null, firstLeafOn = (DateOnly?)null }, b => { b.SeedsGerminated = 1; b.CormSizeMm = 1; b.RootingAids.Add(RootingAid.HeatMat); b.DriedForHours = 24; b.FirstRootOn = b.FirstLeafOn = RoundDay; });
            await Run("Verdict, stars and dormancy each have a line.", new { verdict = "Keep", verdictReason = "  Good  ", verdictRating = 5, dormantSince = RoundDay });
            await Run("Moving out of a place records an unnamed removal.", new { placeId = (Guid?)null }, b => b.PlaceId = Id(13));
            await Run("Removing the parent clears a tentative match.", new { parentPlantId = (Guid?)null }, b => { b.ParentPlantId = Id(1); b.ParentIsGuess = true; });
            await Run("A future sign cannot be saved.", new { firstLeafOn = RoundDay.AddDays(1) }, refused: true);
            return cases;
        }

        public static async Task<List<Case>> Cases()
        {
            var cases = new List<Case>();
            async Task Run(string name, object draft, bool retry = false, bool parent = false,
                bool photos = false, bool overlap = false, bool refused = false, CollectionRole role = CollectionRole.Editor)
            {
                var fields = Json(draft);
                var batch = Read<Propagation>(fields);
                batch.Id = Id(101);
                var ids = Enumerable.Range(201, 12).Select(Id).ToArray();
                var parents = parent ? new[] { Json(new { id = Id(1), nickname = "Parent" }) } : [];
                var timeline = new List<JsonElement>();
                var pictures = photos ? new Photo[] {
                    new() { Id = Id(31), TakenAt = RoundNow.AddDays(-1) },
                    new() { Id = Id(32), TakenAt = RoundNow.AddMinutes(-2).ToOffset(TimeSpan.FromHours(-4)) },
                    new() { Id = Id(33), TakenAt = RoundNow.AddMinutes(1) }
                } : [];
                if (retry)
                {
                    timeline.Add(Json(new { id = Id(41), subjectId = batch.Id, kind = "Created" }));
                    timeline.Add(Json(new { id = Id(42), subjectId = batch.Id, kind = "Photo", photoIds = new[] { Id(31) } }));
                    if (overlap)
                    {
                        timeline.Add(Json(new { id = Id(43), subjectId = Id(1), kind = "Propagated", relatedId = batch.Id }));
                        timeline.Add(Json(new { id = Id(44), subjectId = batch.Id, kind = "Photo", photoIds = new[] { Id(32) } }));
                    }
                }
                var w = new RoundWorld(RoundPerson, ids, Json(new { plants = parents, timeline }));
                var repo = new Batches(w);
                JsonElement? old = null;
                if (retry)
                {
                    batch.CreatedAt = RoundNow.AddDays(-2); batch.UpdatedAt = RoundNow.AddDays(-1);
                    repo.Stored[batch.Id] = batch.Copy();
                    old = Json(batch);
                }
                bool rejected = false;
                try
                {
                    if (!HelperSync.MaySend("propagations", Json(batch), new MemberAccess(RoundPerson, role, false, false)))
                        throw new InvalidOperationException();
                    await new PropagationService(repo, w.Plants, new History(w.Timeline),
                        new FakePropagationCareLogRepository(), w.CareLogs, new FakePhotoRepository(), w.Time)
                        .CreateAsync(batch, Label, pictures);
                }
                catch (Exception e) when (e is ArgumentException or InvalidOperationException) { rejected = true; }
                Assert.Equal(refused, rejected);
                cases.Add(new Case(name, new { fields, batch.Id, old, parents, timeline,
                    photos = pictures.Select(p => new { p.Id, p.TakenAt }), role, now = RoundNow, offset = "+01:00",
                    person = RoundPerson, ids = ids.Take(w.Timeline.Written.Count) },
                    new { rejected, batches = repo.Written, history = w.Timeline.Written }));
            }

            var all = new { nickname = "Garden sample", collectionNumber = "#4a", genus = "Ficta", species = "testii",
                cultivar = "Moon", nameQualifier = "Cf", nameNote = "Check", parentPlantId = Id(1), parentIsGuess = true,
                source = "Friend", seedLotId = Id(12), sellerId = Id(13), arrivedIn = "Good", verdict = "Keep",
                verdictReason = "A reason", verdictRating = 2, arrivalProblems = new[] {"Pests"}, arrivalNote = "Isolated",
                type = "Seed", medium = "Soil", soilMixId = Id(14), soilBatchId = Id(15), container = "Tall cup",
                containerPotId = Id(16), placeId = Id(17), experiment = "Light", startedOn = RoundDay,
                seedsGerminated = 1, firstGerminatedOn = RoundDay, rootingAids = new[] {"HeatMat"}, initialCount = 3,
                notes = "Label", traits = new[] {"Round"}, sitterNote = "Check moisture", hiddenFromPublicPage = true,
                spareCount = 1, futureField = new { x = 9 } };
            await Run("All fields and new pictures are saved with both histories.", all, parent: true, photos: true);
            await Run("A retry only adds missing groups and the parent entry.", all, retry: true, parent: true, photos: true);
            await Run("A partially shown group keeps all its photos when retried.", all, retry: true, parent: true, photos: true, overlap: true);
            await Run("A missing parent does not receive history.", all);
            await Run("Non-soil batches clear both mixes and a missing parent clears the guess.",
                new { nickname = "Root", parentIsGuess = true, soilMixId = Id(14), soilBatchId = Id(15),
                    startedOn = RoundDay.AddDays(-2), coverPhotoId = Id(44), futureField = 7 }, photos: true);
            await Run("An exact size of two hundred is allowed.", new { nickname = "Root", cormSizeMm = 200m });
            await Run("A decimal just over the upper limit is not rounded down.",
                new { nickname = "Root", cormSizeMm = 200.00000000000000000000000001m }, refused: true);
            await Run("The batch needs a name.", new { startedOn = RoundDay }, refused: true);
            await Run("Unknown is allowed without a name.", new { nameQualifier = "Unknown" });
            await Run("A signed date cannot precede the start.", new { nickname = "Root", startedOn = RoundDay, firstRootOn = RoundDay.AddDays(-1) }, refused: true);
            await Run("Counts cannot exceed the batch size.", new { nickname = "Root", failedCount = 2 }, refused: true);
            await Run("A reader cannot create a batch.", all, refused: true, role: CollectionRole.Viewer);
            await Run("A genus is needed for an unnamed species.", new { nickname = "Test", nameQualifier = "Sp" }, refused: true);
            await Run("An uncertain identification needs the species.", new { genus = "Ficta", nameQualifier = "Aff" }, refused: true);
            await Run("An invalid collection number is refused.", new { nickname = "Test", collectionNumber = "#5??" }, refused: true);
            await Run("A zero starting count is refused.", new { nickname = "Test", initialCount = 0 }, refused: true);
            await Run("A negative split count is refused.", new { nickname = "Test", splitOffCount = -1 }, refused: true);
            await Run("The rooted date cannot be before sowing.", new { nickname = "Test", startedOn = RoundDay, rootedOn = RoundDay.AddDays(-1) }, refused: true);
            await Run("The number germinated cannot exceed the starting count.", new { nickname = "Test", seedsGerminated = 2 }, refused: true);
            await Run("A future germination is refused.", new { nickname = "Test", firstGerminatedOn = RoundDay.AddDays(1) }, refused: true);
            await Run("A future dormancy is refused.", new { nickname = "Test", dormantSince = RoundDay.AddDays(1) }, refused: true);
            await Run("Spare units cannot be negative.", new { nickname = "Test", spareCount = -1 }, refused: true);
            await Run("A corm riser needs an interval within the allowed range.", new { nickname = "Test", medium = "CormRiser", waterChangeDays = 61 }, refused: true);
            await Run("Soil leaves an unused interval untouched.", new { nickname = "Test", medium = "Soil", waterChangeDays = 90 });
            await Run("A future numeric type and medium survive a create and appear in both structured histories.",
                new { nickname = "Stored", type = 99, medium = 97, parentPlantId = Id(1) }, parent: true);
            await Run("Quoted form numbers use the web reader and retain decimal scale on first save.",
                new { nickname = "Test", cormSizeMm = "2.50", initialCount = "2", waterChangeDays = "3" });
            await Run("Tolerant choices are case sensitive and drop repeated arrival problems.",
                new { nickname = "Test", arrivedIn = "good", verdict = 0, arrivalProblems = new object[] { "Pests", "pests", 1, "Damaged", "Pests" } });
            await Run("Both before-midnight and next-day photos on a retry retain their day group order.",
                new { nickname = "Test", startedOn = RoundDay.AddDays(-1), type = "Offset", medium = "Leca" }, photos: true);
            return cases;
        }
    }
}
