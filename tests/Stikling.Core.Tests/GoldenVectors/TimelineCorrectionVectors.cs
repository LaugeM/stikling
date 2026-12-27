using System.Text.Json;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task TimelineCorrectionsMatchTheRecordsSavedByTheServices()
    {
        var cases = new List<Case>();
        var written = RoundNow.AddDays(-3);

        object Mention(int n, string name) => new { kind = "Plant", id = Id(n), name };
        Dictionary<string, object?> Entry(string kind, string? text, int[]? photos = null, object[]? mentions = null) => new()
        {
            ["id"] = Id(40), ["createdBy"] = RoundPerson, ["subjectType"] = "Plant", ["subjectId"] = Id(1),
            ["occurredAt"] = written.ToOffset(RoundOffset), ["kind"] = kind, ["text"] = text,
            ["photoIds"] = (photos ?? []).Select(Id), ["mentions"] = mentions,
            ["createdAt"] = written, ["updatedAt"] = written
        };
        object StoredPhoto(int n, bool deleted = false, int? ahead = null) => new
        {
            id = Id(n), createdBy = RoundPerson, subjectType = "Plant", subjectId = Id(1), takenAt = written.ToOffset(RoundOffset),
            width = 1200, height = 900, createdAt = written, updatedAt = ahead is { } minutes ? RoundNow.AddMinutes(minutes) : written, deletedAt = deleted ? written : (DateTimeOffset?)null
        };
        object StoredMeasurement(int n, int entry) => new
        {
            id = Id(n), subjectType = "Plant", subjectId = Id(1), entryId = Id(entry), measuredAt = written.ToOffset(RoundOffset),
            kind = "Height", value = 34.5m, createdAt = written, updatedAt = written
        };

        async Task Run(string name, string action, Dictionary<string, object?> entry, string? text = null, int days = -3,
            object[]? photos = null, object[]? measurements = null, int? cover = null)
        {
            // Read and written once, so the input has every field a stored record has
            var world = new RoundWorld(RoundPerson, [], Json(new { timeline = new[] { entry } }));
            var photoRepo = new RoundPhotos(world);
            var measureRepo = new RoundMeasurements(world);
            foreach (var photo in (photos ?? []).Select(p => Read<Photo>(Json(p))))
                photoRepo.Stored[photo.Id] = photo;
            foreach (var measurement in (measurements ?? []).Select(m => Read<Measurement>(Json(m))))
                measureRepo.Stored[measurement.Id] = measurement;
            var plant = new Plant { Id = Id(1), Nickname = "Fern", CoverPhotoId = cover is { } n ? Id(n) : null, CreatedAt = written, UpdatedAt = written };
            world.Plants.Stored[plant.Id] = plant;
            var stored = world.Timeline.Stored[Id(40)];
            var day = RoundDay.AddDays(days);
            var input = new
            {
                action, text, day, now = RoundNow, person = RoundPerson,
                entry = Json(stored), photos = photoRepo.Stored.Values.Select(p => Json(p)).ToList(),
                measurements = measureRepo.Stored.Values.Select(m => Json(m)).ToList(), plant = Json(plant)
            };
            var service = new TimelineService(world.Timeline, photoRepo, measureRepo, world.Time);
            var rejected = false;
            try
            {
                if (action == "correct")
                {
                    await service.CorrectAsync(stored, text, day);
                }
                else
                {
                    // The steps of Timeline.razor's DeleteEntryAsync for a plant
                    foreach (var id in stored.PhotoIds)
                    {
                        await photoRepo.DeleteAsync(id);
                        if (plant.CoverPhotoId == id)
                        {
                            plant.CoverPhotoId = null;
                            await world.Plants.SaveAsync(plant);
                        }
                    }
                    await world.Timeline.DeleteAsync(stored.Id);
                    await service.SetSameDeletionAsync([stored.Id], stored.PhotoIds);
                    await service.RemoveMeasurementsAsync(stored.Id);
                }
            }
            catch (Exception ex) when (ex is ArgumentException or InvalidOperationException) { rejected = true; }
            cases.Add(new Case(name, input, new
            {
                rejected, timeline = LastWrites(world.Timeline.Written), photos = LastWrites(photoRepo.Written),
                measurements = measureRepo.Written, plants = world.Plants.Written
            }));
        }

        var note = "New side leaf.";
        await Run("New text on the same day keeps the time and the version before.", "correct", Entry("Note", note), "  Two side leaves. ");
        await Run("The same text on the same day changes nothing.", "correct", Entry("Note", note), " New side leaf. ");
        await Run("Moving to today uses the time now.", "correct", Entry("Note", note), note, days: 0);
        await Run("Moving to an earlier day uses noon.", "correct", Entry("Note", note), note, days: -10);
        await Run("A future day is refused.", "correct", Entry("Note", note), note, days: 1);
        await Run("A note can't be emptied when it has no photos.", "correct", Entry("Note", note), "  ");
        await Run("A note with a photo can be emptied and becomes a photo.", "correct", Entry("Note", note, [101]), " ", photos: [StoredPhoto(101)]);
        await Run("A deleted photo doesn't keep an empty note.", "correct", Entry("Note", note, [101]), "", photos: [StoredPhoto(101, deleted: true)]);
        await Run("A photo with new text becomes a note.", "correct", Entry("Photo", null, [101]), "Unrolling.", photos: [StoredPhoto(101)]);
        await Run("Photos and measurements move to the new day.", "correct", Entry("Note", note, [101, 102, 103]), "Moved.", days: -5,
            photos: [StoredPhoto(101), StoredPhoto(102), StoredPhoto(103, deleted: true)],
            measurements: [StoredMeasurement(61, 40), StoredMeasurement(62, 41)]);
        await Run("A mention stays while its name is in the text.", "correct",
            Entry("Note", "From @Fern and @Fern Two, not @Fernando.", mentions: [Mention(2, "Fern"), Mention(3, "Fern Two"), Mention(4, "Fernando")]),
            "From @Fern Two, x@Fern and @Fernando");
        await Run("The last mention taken out leaves none.", "correct", Entry("Note", "From @Fern.", mentions: [Mention(2, "Fern")]), "From a friend.");
        await Run("The same text with a mention changes nothing.", "correct", Entry("Note", "From @Fern.", mentions: [Mention(2, "Fern")]), "From @Fern.");
        var corrected = Entry("Note", note);
        corrected["edits"] = new[] { new { text = "First", occurredAt = written.AddDays(-1), replacedAt = written } };
        corrected["comesBackOn"] = RoundDay.AddDays(4);
        corrected["futureField"] = new { kept = true };
        await Run("Earlier versions, the day it comes back and unknown fields stay.", "correct", corrected, "Second.");
        var ahead = Entry("Note", note);
        ahead["updatedAt"] = RoundNow.AddSeconds(1).ToOffset(TimeSpan.FromHours(-4));
        await Run("A correction keeps the offset of a slightly fast clock.", "correct", ahead, "Second.");
        var measured = Entry("Change", "Measured: 34.5 cm tall");
        measured["event"] = "Measured";
        await Run("An entry of measurements only changes its day.", "correct", measured, "Ignored", days: -4, measurements: [StoredMeasurement(61, 40)]);
        await Run("A line the app wrote can't be corrected.", "correct", Entry("Change", "Status set to Sold"), "Mine");
        var gone = Entry("Note", note);
        gone["deletedAt"] = written;
        await Run("A deleted note can't be corrected.", "correct", gone, "Again.");

        await Run("Deleting a note writes a tombstone.", "delete", Entry("Note", note));
        await Run("Deleting a note takes its photos, the cover and its measurements with it.", "delete", Entry("Note", note, [101, 102]),
            photos: [StoredPhoto(101), StoredPhoto(102)], measurements: [StoredMeasurement(61, 40), StoredMeasurement(62, 41)], cover: 102);
        await Run("Another photo stays the cover.", "delete", Entry("Photo", null, [101]), photos: [StoredPhoto(101), StoredPhoto(102)], cover: 102);
        // Dated by a clock that was hours ahead, and deleted together when it is right again
        foreach (var (name, entryAhead, photoAhead) in new[] { ("photo", 160, 180), ("entry", 180, 160) })
        {
            var fast = Entry("Note", note, [101, 102]);
            fast["updatedAt"] = RoundNow.AddMinutes(entryAhead);
            await Run($"Deleted together, they all get the time of the {name} when that is the latest.", "delete", fast,
                photos: [StoredPhoto(101, ahead: photoAhead), StoredPhoto(102)], measurements: [StoredMeasurement(61, 40)]);
        }
        Check("timeline-corrections.json", "Correcting and deleting an entry in a plant's history, with synthetic photo metadata.", cases);
    }

    /// <summary>A record written twice in one action counts once, as it was last written.</summary>
    private static List<JsonElement> LastWrites(List<JsonElement> written) =>
        [.. written.GroupBy(r => r.GetProperty("id").GetGuid()).Select(g => g.Last())];

    private sealed class RoundMeasurements(RoundWorld world) : RoundRepo<Measurement>(world, m => m.Validate()), IMeasurementRepository
    {
        public Task<IReadOnlyList<Measurement>> GetStoredAsync() => Task.FromResult<IReadOnlyList<Measurement>>([.. Stored.Values]);
    }

    private sealed class RoundPhotos(RoundWorld world) : RoundRepo<Photo>(world, p => []), IPhotoRepository
    {
        public Task<Photo?> GetWithDeletedAsync(Guid id) => Task.FromResult(Stored.GetValueOrDefault(id));
        public Task AddAsync(Photo photo) => SaveAsync(photo);
        public Task UpdateAsync(Photo photo) => SaveAsync(photo);
        public Task<IReadOnlyList<Photo>> GetForAsync(Guid subjectId) => throw new NotSupportedException();
        public Task<IReadOnlyList<Photo>> GetOfKindAsync(SubjectType subjectType) => throw new NotSupportedException();
        public Task<IReadOnlyDictionary<Guid, Photo>> GetNewestPerSubjectAsync() => throw new NotSupportedException();
        public Task<IReadOnlySet<Guid>> GetDeletedIdsAsync() => throw new NotSupportedException();
    }
}
