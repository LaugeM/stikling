using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    // All ids and photos here are synthetic. Photos are metadata, never image bytes.
    [Fact]
    public async Task PlantLogWritesMatchTheRecordsSavedByTheServices()
    {
        var cases = new List<Case>();
        var plants = new[] { Id(1), Id(2) };
        var first = RoundNow.AddDays(-1);
        var second = RoundNow.AddHours(-8); // Yesterday in UTC but today in the device zone.
        var photos = new[] { new Photo { Id = Id(101), TakenAt = second }, new Photo { Id = Id(102), TakenAt = first },
            new Photo { Id = Id(103), TakenAt = RoundNow } };
        var storedReading = new CareLog { Id = Id(21), PlantId = plants[0], CreatedBy = RoundPerson, Kind = CareKind.MoistureReading,
            Moisture = 4, Notes = "old", OccurredOn = RoundDay.AddDays(-1), CreatedAt = first, UpdatedAt = first };
        async Task Run(string name, string action, string? text = null, int reading = 6, int days = 0,
            bool deleted = false, bool asNotes = false, bool usePhotos = true, bool anonymous = false, bool backdate = false, bool skew = false, bool unstamped = false)
        {
            var stored = storedReading.Copy();
            if (skew) stored.UpdatedAt = RoundNow.AddSeconds(1).ToOffset(TimeSpan.FromHours(-4));
            if (unstamped) { stored.CreatedAt = default; stored.CreatedBy = null; }
            if (deleted) stored.DeletedAt = stored.UpdatedAt;
            // The test repository supplies the id on first stamp; an existing row keeps its id in the real IndexedDB repository.
            var ids = new[] { unstamped ? stored.Id : Id(201), Id(202), Id(203) };
            var author = anonymous ? (Guid?)null : RoundPerson;
            var w = new RoundWorld(author, ids, Json(new { careLogs = new[]{ stored } }));
            var day = RoundDay.AddDays(days);
            var photoRows = usePhotos ? photos : [];
            var at = backdate ? (DateTimeOffset?)first.ToOffset(RoundOffset) : null;
            bool rejected = false;
            try
            {
                switch (action)
                {
                    case "note":
                        await new PlantService(w.Plants, w.Timeline, w.Time)
                            .AddNoteAsync(plants.Select(id => new Plant { Id = id }), text!, at);
                        break;
                    case "photos":
                        await new TimelineService(w.Timeline, new FakePhotoRepository(), new FakeMeasurementRepository(), w.Time)
                            .AddPhotosAsync(SubjectType.Plant, plants[0], photoRows, text, asNotes: asNotes);
                        break;
                    case "createReading":
                        // The care form saves through LogManyAsync, which tidies the note
                        await w.Care().LogManyAsync([plants[0]], CareKind.MoistureReading, day, text, e => e.ToString(), moisture: reading);
                        break;
                    case "correctReading":
                        var changed = stored.Copy();
                        changed.OccurredOn = day;
                        changed.Moisture = reading;
                        changed.Notes = text;
                        await w.Care().UpdateAsync(w.CareLogs, changed, RoundDay);
                        break;
                    case "delete":
                        await w.Care().DeleteAsync(stored.Id);
                        break;
                    default: throw new ArgumentOutOfRangeException(nameof(action));
                }
            }
            catch (Exception ex) when (ex is ArgumentException or InvalidOperationException) { rejected = true; }
            cases.Add(new Case(name, new { action, plants, text, at, asNotes, person = author, now = RoundNow,
                day, reading, ids, stored = Json(stored), photos = photoRows.Select(p => new { p.Id, p.TakenAt }) },
                new { rejected, timeline = w.Timeline.Written, careLogs = w.CareLogs.Written }));
        }

        await Run("Two plants each get the trimmed note.", "note", "  New side leaf.  ");
        await Run("An anonymous older note keeps its explicit offset.", "note", "New bud.", anonymous:true, backdate:true);
        await Run("A blank note is rejected.", "note", " \t ");
        await Run("A next-line separator alone is a blank note.", "note", "\u0085");
        await Run("A file separator is ordinary note text to Core.", "note", "\u001C");
        await Run("Photos without text keep first-seen local day order.", "photos", "   ");
        await Run("A note keeps photos together in selection order.", "photos", "  One set. ");
        await Run("A helper's photos are notes even with no text.", "photos", asNotes:true);
        await Run("No photo creates no timeline entry.", "photos", usePhotos:false);
        await Run("A past reading stores the trimmed note.", "createReading", "  Old reading. ", days:-1);
        await Run("A blank note on a reading is not stored.", "createReading", "  ");
        await Run("Zero is a valid reading.", "createReading", reading:0);
        await Run("Ten is a valid reading.", "createReading", reading:10);
        await Run("A future reading is rejected.", "createReading", days:1);
        await Run("An out-of-range reading is rejected.", "createReading", reading:11);
        await Run("A correction trims the note without changing the owner.", "correctReading", "  Corrected. ", days:-2);
        await Run("A blank correction clears the note.", "correctReading", "  ");
        await Run("A next-line-only correction clears the saved note.", "correctReading", "\u0085");
        await Run("A deleted reading cannot be corrected.", "correctReading", deleted:true);
        await Run("A negative reading correction is rejected.", "correctReading", reading:-1);
        await Run("Deleting an entry writes a tombstone.", "delete");
        await Run("Deleting an already deleted entry is a no-op.", "delete", deleted:true);
        await Run("A correction keeps the offset of a slightly fast clock.", "correctReading", skew:true);
        await Run("A tombstone keeps the offset of a slightly fast clock.", "delete", skew:true);
        await Run("Correcting an unstamped legacy row sets its creator and creation time without changing its id.", "correctReading", unstamped:true);
        await Run("Deleting an unstamped row does not backfill the creation date or creator.", "delete", unstamped:true);
        Check("plant-log-writes.json", "Plant log records and rejections from Stikling.Core with synthetic photo metadata.", cases);
    }
}
