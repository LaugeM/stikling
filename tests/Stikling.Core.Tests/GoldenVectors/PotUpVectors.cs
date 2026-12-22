using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Propagations;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Potting_up_and_batch_notes_match_the_web_writes()
    {
        Check("pot-up-and-notes.json",
            "PropagationService pots up the batch. Plain notes follow EntryComposer. Each store lists the complete records in write order.",
            await PotUpSupport.Cases());
    }

    private static class PotUpSupport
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
            GrowingMedium.Leca => "LECA",
            GrowingMedium.Pon => "PON",
            GrowingMedium.OrchidBark => "Orchid bark",
            GrowingMedium.Sphagnum => "Sphagnum moss",
            GrowingMedium.CormRiser => "Corm riser",
            _ => value.ToString()
        };

        public static async Task<List<Case>> Cases()
        {
            var cases = new List<Case>();
            async Task Run(string name, int count = 1, bool shared = false, bool into = false, int? days = null,
                GrowingMedium medium = GrowingMedium.Soil, bool emptyIds = false, string? note = null,
                CollectionRole role = CollectionRole.Editor, bool deleted = false, bool latestWater = false,
                string? nick = "  Sprig  ", Action<Propagation>? change = null, Action<Plant>? targetChange = null,
                bool retry = false, bool refused = false, bool signedOut = false)
            {
                var old = RoundNow.AddDays(-12);
                var batch = Read<Propagation>(Json(new
                {
                    id = Id(101), nickname = "Cuttings", genus = "Ficta", species = "scripta",
                    collectionNumber = " #14A ", initialCount = 4, source = "Practice",
                    parentPlantId = Id(1), sellerId = Id(83), parentIsGuess = true, startedOn = RoundDay.AddDays(-12),
                    deletedAt = deleted ? (DateTimeOffset?)old : null, createdAt = old, updatedAt = old,
                    futureField = new { label = "not changed" }
                }));
                change?.Invoke(batch);
                var original = Json(batch);
                var plants = new List<JsonElement>();
                if (note is null && batch.ParentPlantId == Id(1))
                    plants.Add(Json(new
                    {
                        id = Id(1), nickname = "Parent", eatsIt = true, lowestTemperature = 9,
                        likesLight = "BrightIndirect", likesWater = "DryPartly", likesHumidity = "High",
                        growingSeason = "Summer", restHow = "Drier", createdAt = old, updatedAt = old,
                        goodMonths = new Dictionary<string, int[]> { ["Cuttings"] = [6, 2, 6, 13], ["Pruning"] = [8], ["LaterKind"] = [3] }
                    }));
                if (into)
                {
                    var target = Read<Plant>(Json(new
                    {
                        id = Id(2), nickname = "Housemate", count = 2, medium = "Leca", innerPotId = Id(71),
                        outerPotId = Id(72), placeId = Id(73), futureField = 42, createdAt = old, updatedAt = old
                    }));
                    targetChange?.Invoke(target);
                    plants.Add(Json(target));
                }
                var timeline = new List<JsonElement>();
                if (retry)
                {
                    plants.Add(Json(new { id = Id(41), fromPropagationId = batch.Id, nickname = "Sprig", createdAt = old }));
                    timeline.Add(Json(new { id = Id(92), subjectId = Id(41), kind = "Created" }));
                    plants.Add(Whole<Plant>(Json(new { id = Id(93), nickname = "Small", pottedWithPlantId = Id(41),
                        createdAt = old, updatedAt = old, futureField = true })));
                }
                Guid? person = signedOut ? null : RoundPerson;
                var ids = Enumerable.Range(201, 10).Select(Id).ToArray();
                var w = new RoundWorld(person, ids, Json(new { plants, timeline }));
                var batches = new Batches(w);
                batches.Stored[batch.Id] = batch;
                var day = RoundDay.AddDays(days ?? 0);
                var request = new PotUpRequest(count, day, nick, Id(82), medium, Id(81), Id(75),
                    shared, into ? Id(2) : null, emptyIds ? [] : [Id(41), Id(42), Id(43), Id(44)], Id(76));
                var photos = new FakePhotoRepository();
                var care = new FakePropagationCareLogRepository();
                if (note is null)
                {
                    void Photo(int n, DateTimeOffset at, bool reference = false, bool removed = false) =>
                        photos.Photos[Id(n)] = new Photo { Id = Id(n), SubjectId = batch.Id, TakenAt = at,
                            IsReference = reference, DeletedAt = removed ? RoundNow : null };
                    Photo(61, old.AddDays(6), reference: true);
                    Photo(62, old.AddDays(1));
                    Photo(63, old.AddDays(7), removed: true);
                    Photo(64, RoundNow.AddDays(1));
                    Photo(65, new DateTimeOffset(old.Date.AddDays(2).AddHours(23.5), TimeSpan.Zero));
                    void Log(int n, PropagationCareKind kind, bool removed = false) =>
                        care.Logs.Add(new() { Id = Id(n), PropagationId = batch.Id, Kind = kind, CreatedAt = old.AddMinutes(n),
                            OccurredOn = RoundDay.AddDays(-4), DeletedAt = removed ? RoundNow : null });
                    Log(67, PropagationCareKind.Watered);
                    Log(68, PropagationCareKind.ChangedWater);
                    if (latestWater) Log(69, PropagationCareKind.Watered);
                    Log(70, PropagationCareKind.MoistureReading);
                    Log(71, PropagationCareKind.ChangedWater, removed: true);
                }

                var rejected = false;
                var access = new MemberAccess(RoundPerson, role, false, false);
                try
                {
                    if (await batches.GetAsync(batch.Id) is null) throw new InvalidOperationException();
                    if (note is null)
                    {
                        if (!HelperSync.MaySend("propagations", original, access)) throw new InvalidOperationException();
                        await new PropagationService(batches, w.Plants, new History(w.Timeline), care, w.CareLogs, photos, w.Time)
                            .PotUpAsync(batch, request, Label);
                    }
                    else
                    {
                        // EntryComposer uses UTC for an undated note and local time for a chosen day.
                        var entry = new TimelineEntry
                        {
                            SubjectType = SubjectType.Propagation, SubjectId = batch.Id, Kind = TimelineKind.Note,
                            OccurredAt = days is null ? RoundNow : w.Time.MomentOn(day), Text = note.Trim(), CreatedBy = person
                        };
                        if (string.IsNullOrWhiteSpace(note) || day > RoundDay || !HelperSync.MaySend("timeline", Json(entry), access))
                            throw new InvalidOperationException();
                        await w.Timeline.AddAsync(entry);
                    }
                }
                catch (Exception e) when (e is ArgumentException or InvalidOperationException) { rejected = true; }

                Assert.True(rejected == refused, name);
                cases.Add(new Case(name, new
                {
                    batch = original, request = note is null ? request : null, plants, timeline,
                    photos = photos.Photos.Values.Select(p => new { p.Id, p.SubjectId, p.TakenAt, p.IsReference, p.DeletedAt }),
                    propagationCareLogs = care.Logs.Select(p => new { p.Id, p.PropagationId, p.Kind, p.CreatedAt, p.OccurredOn, p.DeletedAt }),
                    now = RoundNow, offset = "+01:00", person, role, ids = ids.Take(w.Timeline.Written.Count + w.CareLogs.Written.Count),
                    note, noteDay = days is null ? (DateOnly?)null : day
                }, new { rejected, propagations = batches.Written, plants = w.Plants.Written,
                    careLogs = w.CareLogs.Written, timeline = w.Timeline.Written }));
            }

            await Run("One unit leaves the other cuttings in the batch.", signedOut: true);
            await Run("Two separate pots continue numbering and inherit the parent's needs.", 2,
                change: b => b.PottedUpCount = 1, latestWater: true);
            await Run("The last units share one new pot and keep the selected cover.", 3, shared: true, days: -2,
                change: b =>
                {
                    b.PottedUpCount = 1;
                    b.CoverPhotoId = Id(64);
                    b.DormantSince = RoundDay.AddDays(-6);
                    b.Attention = new("Move", RoundDay);
                    b.AttentionLater = new(RoundDay, LooseDate.Of(RoundDay.AddDays(3)));
                    b.UpdatedAt = RoundNow.ToOffset(RoundOffset);
                });
            await Run("The whole batch gets separate pots and a watering each.", 4, latestWater: true);
            await Run("Multiple units join an existing plant and update both histories.", 2, into: true, days: -1);
            await Run("An existing pot supplies its wick, reservoir and mix.", into: true, latestWater: true,
                targetChange: p =>
                {
                    p.PlaceId = p.InnerPotId = null;
                    p.Medium = GrowingMedium.Soil;
                    p.SoilMixId = Id(5);
                    p.SoilBatchId = Id(6);
                    p.WaterInOuterPot = true;
                    p.OuterPotWatering = PotWatering.Wick;
                    p.ReservoirFillCm = 2.5m;
                    p.Count = null;
                    p.UpdatedAt = RoundNow.AddMinutes(1).ToOffset(RoundOffset);
                });
            await Run("A retry skips the existing creation entry and moves a companion.", into: true, retry: true,
                medium: GrowingMedium.Pon);
            await Run("A seed keeps its name and verdict but no soil mix outside soil.", days: -10, medium: GrowingMedium.Water,
                nick: null, change: b =>
                {
                    b.Type = PropagationType.Seed;
                    b.Cultivar = " 'Pearl' ";
                    b.NameQualifier = NameQualifier.Cf;
                    b.NameNote = "North";
                    b.Verdict = KeepVerdict.Keep;
                    b.VerdictRating = 4;
                    b.VerdictReason = "Compact";
                    b.CoverPhotoId = Id(61);
                    b.ParentPlantId = null;
                    b.ParentIsGuess = false;
                    b.CollectionNumber = null;
                });
            await Run("The start day has no eligible cover.", days: -12, change: b => b.CoverPhotoId = Id(63));
            await Run("The outcome counts gifts and losses but leaves out splits.", change: b =>
            {
                b.GivenAwayCount = b.FailedCount = b.SplitOffCount = 1;
                b.ParentPlantId = Id(99);
            });
            await Run("The outcome includes gifts.", 3, change: b => b.GivenAwayCount = 1);
            await Run("The outcome includes failures.", 3, shared: true, change: b => b.FailedCount = 1);
            await Run("A missing child id is refused.", emptyIds: true, refused: true);
            await Run("Too many units cannot be taken.", 5, shared: true, refused: true);
            await Run("Zero units cannot be taken.", 0, refused: true);
            await Run("A plant cannot be acquired in the future.", days: 1, refused: true);
            await Run("A date before the batch was started is refused.", days: -13, refused: true);
            await Run("A plant no longer in the collection is not a target.", into: true,
                targetChange: p => p.Status = PlantStatus.Died, refused: true);
            await Run("A deleted target is refused.", into: true, targetChange: p => p.DeletedAt = RoundNow, refused: true);
            await Run("A finished batch cannot be potted up.", change: b => b.Stage = PropagationStage.Done, refused: true);
            await Run("A deleted batch cannot be potted up.", deleted: true, refused: true);
            await Run("A new plant needs a name.", nick: "\u0085", change: b => b.Genus = null, refused: true);
            await Run("Numbering cannot produce an invalid code.", 2, change: b => b.CollectionNumber = "123456", refused: true);
            await Run("A helper cannot pot up a cutting.", role: CollectionRole.Helper, refused: true);
            await Run("A viewer cannot pot up a cutting.", role: CollectionRole.Viewer, refused: true);
            await Run("An undated note trims next-line whitespace.", note: "\u0085First leaf.\u0085");
            await Run("A note with today selected uses the local offset.", note: "Roots.", days: 0, signedOut: true);
            await Run("A helper can add a dated note in their own name.", note: "A second leaf.", role: CollectionRole.Helper, days: -1);
            await Run("A viewer cannot add a note.", note: "A leaf.", role: CollectionRole.Viewer, refused: true);
            await Run("A blank note cannot be added.", note: "\u0085 ", refused: true);
            await Run("A deleted batch cannot receive a note.", note: "A leaf.", deleted: true, refused: true);
            await Run("A note cannot be dated in the future.", note: "A leaf.", days: 1, refused: true);
            return cases;
        }
    }
}
