using System.Text.Json;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.People;
using Stikling.Core.Pots;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Settings;
using Stikling.Core.Timeline;
using Stikling.Core.Wishlist;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Propagation_form_creates_match_the_web_writes()
    {
        Check("propagation-form-create.json",
            "PropagationForm.SaveAsync saves a new batch, photo groups and any parent history.",
            await PropagationFormCases.Cases());
    }

    [Fact]
    public async Task Propagation_form_edits_match_the_web_writes()
    {
        Check("propagation-form-edit.json", "PropagationForm.SaveAsync clears what the type and the parent rule out, stamps the batch and appends the changed lines in order.", await PropagationFormCases.Edits());
    }

    [Fact]
    public async Task Propagation_form_creates_on_the_days_the_clock_changes_match_the_web_writes()
    {
        Check("propagation-form-zones.json",
            "PropagationForm.SaveAsync dates a batch started on a day the clock changes, at noon or just before its first photo.",
            await PropagationFormCases.ClockChanges());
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

        private static FakePlaceRepository Rooms(params Guid?[] ids)
        {
            var places = new FakePlaceRepository();
            foreach (var id in ids.OfType<Guid>())
                places.Places[id] = new Place { Id = id, Name = "Room " + id.ToString()[^2..] };
            return places;
        }

        // The real form over the same stores. It is given values that were already looked up, so it makes no seller, pot or room.
        private static PropagationForms Forms(RoundWorld w, Batches batches, FakePlaceRepository places, FakeGrowLightRepository lights)
        {
            var photos = new FakePhotoRepository();
            return new PropagationForms(w.Plants, batches, new FakeSoilMixRepository(),
                new PropagationService(batches, w.Plants, new History(w.Timeline), new FakePropagationCareLogRepository(), w.CareLogs, photos, w.Time),
                new WishService(new FakeWishRepository(), photos, w.Time),
                new PlantNameService(new FakePlantNameSource(PlantNameData.Empty), w.Plants, batches,
                    new SettingsService(new FakeSettingsRepository()), new FakeDeviceLanguages()),
                new RoomService(places, w.Plants, batches), new SellerService(new FakeSellerRepository(), w.Plants, batches),
                new PotService(new FakePotRepository(), w.Plants, photos, batches), w.Time,
                new GrowLightService(lights, places: places));
        }

        private static void Fill(PropagationForm form, Propagation values, FakePlaceRepository places)
        {
            foreach (var property in typeof(Propagation).GetProperties().Where(p => p.CanWrite && p.CanRead))
                property.SetValue(form.Propagation, property.GetValue(values));
            form.Location = places.Current.NameOf(values.PlaceId);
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
            async Task Run(string name, object changes, Action<Propagation>? setup = null, bool refused = false,
                int plantsFromIt = 0, string? deletedAs = null, bool named = false)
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
                // The last plant is deleted, so it doesn't count
                var plants = Enumerable.Range(0, plantsFromIt == 0 ? 0 : plantsFromIt + 1).Select(n => Json(new { id = Id(60 + n), nickname = "Young",
                    fromPropagationId = old.Id, deletedAt = n == plantsFromIt ? RoundNow : (DateTimeOffset?)null })).ToArray();
                var w = new RoundWorld(RoundPerson, ids, Json(new { plants, timeline = Array.Empty<object>() }));
                var repo = new Batches(w);
                repo.Stored[old.Id] = old;
                var places = Rooms(after.PlaceId);
                var lights = new FakeGrowLightRepository();
                if (named)
                {
                    places = Rooms(Id(13), Id(14));
                    foreach (var (id, name2, place) in new[] { (Id(71), "Panel", Id(13)), (Id(72), "Strip", Id(14)) })
                        await lights.SaveAsync(new GrowLight { Id = id, Name = name2, PlaceId = place });
                }
                var form = (await Forms(w, repo, places, lights).EditAsync(old.Id, _ => Label))!;
                Fill(form, after, places);
                // Another device deleted it while the form was open. The server keeps only its id and dates.
                JsonElement? stored = null;
                if (deletedAs is not null)
                {
                    var gone = RoundNow.AddSeconds(-20);
                    var row = Read<Propagation>(deletedAs == "stripped"
                        ? Json(new { id = old.Id, createdAt = old.CreatedAt }) : before);
                    row.DeletedAt = row.UpdatedAt = gone;
                    repo.Stored[old.Id] = row;
                    stored = deletedAs == "stripped"
                        ? Json(new { id = old.Id, createdAt = old.CreatedAt, updatedAt = gone, deletedAt = gone }) : Json(row);
                }
                var result = await form.SaveAsync([]);
                Assert.Equal(deletedAs is not null, result.NeedsAnswer);
                if (result.NeedsAnswer)
                {
                    // Nothing is written until the person wants it back
                    Assert.Empty(repo.Written);
                    Assert.Empty(w.Timeline.Written);
                    form.Edit!.BringBack();
                    result = await form.SaveAsync([]);
                }
                Assert.Null(result.LaterError);
                var rejected = result.Errors.Count > 0;
                Assert.Equal(refused, rejected);
                var entry = w.Timeline.Written.Count == 0 ? (Guid?)null : w.Timeline.Written[^1].GetProperty("id").GetGuid();
                cases.Add(new Case(name, new { before, stored, fields, plants, places = places.Places.Values.Select(p => new { p.Id, p.Name }),
                    lights = lights.Lights.Values.Select(l => new { l.Id, l.Name, l.PlaceId }), now = RoundNow, offset = "+01:00",
                    person = RoundPerson, ids = ids.Take(w.Timeline.Written.Count) },
                    new { rejected, batches = repo.Written, history = w.Timeline.Written, entry }));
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
            await Run("Seeds, aids and drying are recorded in the web order.", new { seedsGerminated = 2, rootingAids = new[] { "HeatMat", "RootingGel" }, driedForHours = 48 }, b => b.Type = PropagationType.Seed);
            await Run("A corm's size is recorded.", new { cormSizeMm = 1.275m }, b => b.Type = PropagationType.Corm);
            await Run("What only seeds and corms have is cleared for a cutting, even when it couldn't be saved.",
                new { seedsGerminated = 99, firstGerminatedOn = RoundDay.AddDays(5), cormSizeMm = 900m });
            await Run("A finished cutting opens at Started when its germination date is cleared with the type.",
                new { failedCount = 3, type = "Cutting" }, b => { b.Type = PropagationType.Seed; b.Stage = PropagationStage.Failed; b.FailedCount = 5;
                    b.FirstGerminatedOn = RoundDay.AddDays(-2); b.FinishedOn = RoundDay; });
            await Run("A finished batch of seeds opens at Rooting when one had come up.", new { failedCount = 3 },
                b => { b.Type = PropagationType.Seed; b.Stage = PropagationStage.Failed; b.FailedCount = 5;
                    b.FirstGerminatedOn = RoundDay.AddDays(-2); b.FinishedOn = RoundDay; });
            await Run("A batch with a parent has no seller of its own, and its number is written the short way.",
                new { collectionNumber = " #12B ", parentPlantId = Id(1) }, b => { b.Source = "Friend"; b.SellerId = Id(13); });
            await Run("The seller stays without a parent.", new { nickname = "Bought" }, b => { b.Source = "Friend"; b.SellerId = Id(13); b.CollectionNumber = "#4a"; });
            await Run("The potted up count can't go below the plants made from the batch.", new { pottedUpCount = 1 },
                b => b.PottedUpCount = 2, refused: true, plantsFromIt: 2);
            await Run("The potted up count can match the plants that are left.", new { pottedUpCount = 1 },
                b => b.PottedUpCount = 2, plantsFromIt: 1);
            await Run("A move between two named rooms with lights names both and the lights.", new { placeId = Id(14) },
                b => b.PlaceId = Id(13), named: true);
            await Run("A batch deleted elsewhere while its form was open comes back.", new { notes = "Kept", stage = "Rooting" },
                b => { b.Source = "Friend"; b.PlaceId = null; }, deletedAs: "whole");
            await Run("A batch the server has stripped comes back with everything the form had.", new { notes = "Kept", medium = "Soil" },
                b => { b.Source = "Friend"; b.InitialCount = 9; b.RootingAids.Add(RootingAid.HeatMat); }, deletedAs: "stripped");
            await Run("Removing signs and amounts records each removal.", new { seedsGerminated = (int?)null, cormSizeMm = (decimal?)null, rootingAids = Array.Empty<string>(), driedForHours = (int?)null, firstRootOn = (DateOnly?)null, firstLeafOn = (DateOnly?)null }, b => { b.SeedsGerminated = 1; b.CormSizeMm = 1; b.RootingAids.Add(RootingAid.HeatMat); b.DriedForHours = 24; b.FirstRootOn = b.FirstLeafOn = RoundDay; });
            await Run("Verdict, stars and dormancy each have a line.", new { verdict = "Keep", verdictReason = "  Good  ", verdictRating = 5, dormantSince = RoundDay });
            await Run("Moving out of a place records an unnamed removal.", new { placeId = (Guid?)null }, b => b.PlaceId = Id(13));
            await Run("Removing the parent clears a tentative match.", new { parentPlantId = (Guid?)null }, b => { b.ParentPlantId = Id(1); b.ParentIsGuess = true; });
            await Run("A future sign cannot be saved.", new { firstLeafOn = RoundDay.AddDays(1) }, refused: true);
            return cases;
        }

        public static async Task<List<Case>> ClockChanges()
        {
            const string name = "Europe/Copenhagen";
            var zone = TimeZoneInfo.FindSystemTimeZoneById(name);
            var cases = new List<Case>();
            foreach (var (season, day) in new[] { ("summer", new DateOnly(2026, 3, 29)), ("winter", new DateOnly(2026, 10, 25)) })
            {
                foreach (var (what, clock) in new[] { ("without photos", (TimeOnly?)null), ("with a photo right after midnight", new(0, 0, 0, 400)),
                    ("with a photo half a minute after midnight", new(0, 0, 30)), ("with a photo half an hour before noon", new(11, 30)),
                    ("with a photo half an hour after noon", new(12, 30)) })
                {
                    var ids = Enumerable.Range(201, 3).Select(Id).ToArray();
                    var parents = new[] { Json(new { id = Id(1), nickname = "Parent" }) };
                    var w = new RoundWorld(RoundPerson, ids, Json(new { plants = parents, timeline = Array.Empty<object>() }), zone);
                    var repo = new Batches(w);
                    Photo[] pictures = clock is { } at
                        ? [new() { Id = Id(31), TakenAt = new(day.ToDateTime(at), zone.GetUtcOffset(day.ToDateTime(at))) }] : [];
                    var fields = Json(new { nickname = "Root", parentPlantId = Id(1), startedOn = day });
                    var batch = Read<Propagation>(fields);
                    batch.Id = Id(101);
                    var places = Rooms();
                    var form = await Forms(w, repo, places, new FakeGrowLightRepository()).NewAsync(null, null, _ => Label);
                    Fill(form, batch, places);
                    var result = await form.SaveAsync(pictures);
                    Assert.Null(result.LaterError);
                    Assert.Empty(result.Errors);
                    cases.Add(new Case($"Started the day {season} time begins, {what}.".Replace("winter time begins", "summer time ends"),
                        new { fields, batch.Id, old = (object?)null, parents, timeline = Array.Empty<object>(),
                            photos = pictures.Select(p => new { p.Id, p.TakenAt }), role = CollectionRole.Editor, now = RoundNow, zone = name,
                            person = RoundPerson, ids = ids.Take(w.Timeline.Written.Count) },
                        new { rejected = false, batches = repo.Written, history = w.Timeline.Written }));
                }
            }
            return cases;
        }

        public static async Task<List<Case>> Cases()
        {
            var cases = new List<Case>();
            async Task Run(string name, object draft, bool retry = false, bool parent = false,
                bool photos = false, bool overlap = false, bool refused = false, CollectionRole role = CollectionRole.Editor, bool deleted = false)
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
                    if (deleted)
                    {
                        var gone = RoundNow.AddHours(-1);
                        repo.Stored[batch.Id] = new Propagation { Id = batch.Id, CreatedAt = batch.CreatedAt, UpdatedAt = gone, DeletedAt = gone };
                        old = Json(new { id = batch.Id, createdAt = batch.CreatedAt, updatedAt = gone, deletedAt = gone });
                    }
                }
                bool rejected = false;
                try
                {
                    if (!HelperSync.MaySend("propagations", Json(batch), new MemberAccess(RoundPerson, role, false, false)))
                        throw new InvalidOperationException();
                    var places = Rooms(batch.PlaceId);
                    var form = await Forms(w, repo, places, new FakeGrowLightRepository()).NewAsync(null, null, _ => Label);
                    Fill(form, batch, places);
                    var result = await form.SaveAsync(pictures);
                    Assert.Null(result.LaterError);
                    rejected = result.Errors.Count > 0;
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
            await Run("A try again after the batch was deleted elsewhere saves it with all its history.", all, retry: true, parent: true, photos: true, deleted: true);
            await Run("A partially shown group keeps all its photos when retried.", all, retry: true, parent: true, photos: true, overlap: true);
            await Run("A missing parent does not receive history.", all);
            await Run("Non-soil batches clear both mixes and a missing parent clears the guess.",
                new { nickname = "Root", parentIsGuess = true, soilMixId = Id(14), soilBatchId = Id(15),
                    startedOn = RoundDay.AddDays(-2), coverPhotoId = Id(44), futureField = 7 }, photos: true);
            await Run("An exact size of two hundred is allowed.", new { nickname = "Root", type = "Corm", cormSizeMm = 200m });
            await Run("A decimal just over the upper limit is not rounded down.",
                new { nickname = "Root", type = "Corm", cormSizeMm = 200.00000000000000000000000001m }, refused: true);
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
            await Run("The number germinated cannot exceed the starting count.", new { nickname = "Test", type = "Seed", seedsGerminated = 2 }, refused: true);
            await Run("A future germination is refused.", new { nickname = "Test", type = "Seed", firstGerminatedOn = RoundDay.AddDays(1) }, refused: true);
            await Run("A future dormancy is refused.", new { nickname = "Test", dormantSince = RoundDay.AddDays(1) }, refused: true);
            await Run("Spare units cannot be negative.", new { nickname = "Test", spareCount = -1 }, refused: true);
            await Run("A corm riser needs an interval within the allowed range.", new { nickname = "Test", medium = "CormRiser", waterChangeDays = 61 }, refused: true);
            await Run("Soil leaves an unused interval untouched.", new { nickname = "Test", medium = "Soil", waterChangeDays = 90 });
            await Run("A future numeric type and medium survive a create and appear in both structured histories.",
                new { nickname = "Stored", type = 99, medium = 97, parentPlantId = Id(1) }, parent: true);
            await Run("Quoted form numbers use the web reader and retain decimal scale on first save.",
                new { nickname = "Test", type = "Corm", cormSizeMm = "2.50", initialCount = "2", waterChangeDays = "3" });
            await Run("Tolerant choices are case sensitive and drop repeated arrival problems.",
                new { nickname = "Test", arrivedIn = "good", verdict = 0, arrivalProblems = new object[] { "Pests", "pests", 1, "Damaged", "Pests" } });
            await Run("Both before-midnight and next-day photos on a retry retain their day group order.",
                new { nickname = "Test", startedOn = RoundDay.AddDays(-1), type = "Offset", medium = "Leca" }, photos: true);
            return cases;
        }
    }
}
