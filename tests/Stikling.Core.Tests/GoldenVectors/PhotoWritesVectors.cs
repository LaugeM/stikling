using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Photo_dates_match_the_ones_the_web_picks()
    {
        var cases = new List<Case>();
        void Add(string name, string? cameraDate, string? fileName, DateTimeOffset? fileDate = null, string? zone = null, DateTimeOffset? at = null)
        {
            var now = at ?? RoundNow;
            var time = zone is null ? new FixedTime(now, RoundOffset) : new FixedTime(now, zone: TimeZoneInfo.FindSystemTimeZoneById(zone));
            var file = fileDate ?? now.AddMinutes(-1);
            var (takenAt, source) = PhotoDates.Pick(cameraDate, fileName, file, time);
            cases.Add(new Case(name, new { cameraDate, fileName, fileDate = file, now, offset = "+01:00", zone },
                new { takenAt, source = source.ToString() }));
        }

        Add("The camera date comes first and keeps its local time.", "2023:05:14 23:40:00", "IMG_20220101_120000.jpg");
        Add("Some apps write the camera date with hyphens.", "2023-05-14 10:22:31", null);
        Add("Spaces around the camera date are ignored.", " 2023:05:14 10:22:31 ", null);
        Add("An empty camera date gives way to the file name.", "    :  :     :  :  ", "IMG_20230514_102231.jpg");
        Add("A camera date of zeroes gives way to the file name.", "0000:00:00 00:00:00", "IMG_20230514_102231.jpg");
        Add("A camera date that isn't a day gives way to the file name.", "2023:02:30 10:00:00", "IMG_20230514_102231.jpg");
        Add("A camera date with an hour too many is not a time.", "2023:05:14 24:00:00", null);
        Add("A camera date in the future is passed over.", "2031:01:01 10:00:00", "IMG_20230514_102231.jpg");
        Add("A file name with thousandths keeps the whole second.", null, "PXL_20230514_102231123.jpg");
        Add("A screenshot named with hyphens is read.", null, "Screenshot_2023-05-14-10-22-31-123_com.example.jpg");
        Add("A screenshot named with at is read.", null, "Screenshot 2023-05-14 at 10.22.31.png");
        Add("A file name with only a day is placed at noon.", null, "IMG-20230514-WA0003.jpg");
        Add("A file name from today with only a day is dated now.", null, "IMG-20261218-WA0003.jpg");
        Add("A time that isn't one still gives the day.", null, "IMG_20230514_996622.jpg");
        Add("A day that doesn't exist is no date.", null, "IMG_20231399_120000.jpg");
        Add("A later date in the name is used when the first isn't one.", null, "IMG_20231399_copy_20230514.jpg");
        Add("Separators that differ are not a date.", null, "photo_2023-05.14.jpg");
        Add("A long number is not a date.", null, "1695123456789.jpg");
        Add("Digits of other scripts are not a date.", null, "IMG_٢٠٢٣٠٥١٤.jpg");
        Add("A file name in the future is passed over.", null, "IMG_20310101_100000.jpg");
        Add("Without either the file date is used as it is.", null, "image.jpg", new DateTimeOffset(2024, 2, 29, 12, 30, 0, 250, TimeSpan.Zero));
        Add("A file date in the future becomes now.", null, "image.jpg", RoundNow.AddDays(3));
        Add("No name at all leaves the file date.", null, null);
        Add("A winter photo keeps winter time when it is added in summer.", "2024:03:01 09:15:00", null,
            zone: "Europe/Copenhagen", at: new DateTimeOffset(2026, 7, 1, 12, 0, 0, TimeSpan.Zero));
        Add("A summer photo keeps summer time when it is added in winter.", "2025:07:01 00:30:00", null, zone: "Europe/Copenhagen");
        Add("The hour that comes twice is read as winter time.", "2025:10:26 02:30:00", null, zone: "Europe/Copenhagen");
        Add("The hour before the one that comes twice is summer time.", "2025:10:26 01:30:00", null, zone: "Europe/Copenhagen");
        Add("The hour that is skipped is read with winter time.", "2025:03:30 02:30:00", null, zone: "Europe/Copenhagen");
        Check("photo-dates.json", "When a photo was taken, from the camera's date, the file name and the file's own date.", cases);
    }

    [Fact]
    public async Task Photo_writes_match_the_records_the_web_saves() =>
        Check("photo-writes.json", "Photos added to a plant or a propagation: the photo records, the history entries and the cover.",
            await PhotoWriteSupport.Cases());

    [Fact]
    public void Photo_destinations_match_the_add_photos_page()
    {
        object[] plants =
        [
            new { id = Id(1), nickname = "Zebra", collectionNumber = "12a" },
            new { id = Id(2), nickname = "fern", genus = "nephrolepis", tags = new[] { "shade" } },
            new { id = Id(3), nickname = "Café", genus = "coffea", species = "arabica" },
            new { id = Id(4), nickname = "Blåbær", collectionNumber = "#120" },
            new { id = Id(5), genus = "monstera", species = "deliciosa", cultivar = "Thai Constellation" },
            new { id = Id(6), nickname = "Died", status = "Died" },
            new { id = Id(7), nickname = "Elsewhere", livesElsewhere = true },
            new { id = Id(8), nickname = "Same pot", pottedWithPlantId = Id(1) },
            new { id = Id(9), nickname = "Deleted", deletedAt = Now },
            new { id = Id(11), nickname = "Fern" }
        ];
        object[] propagations =
        [
            new { id = Id(21), genus = "monstera", type = "Cutting" },
            new { id = Id(22), nickname = "Rooted", stage = "Rooted" },
            new { id = Id(23), nickname = "Done", stage = "Done" },
            new { id = Id(24), nickname = "Failed", stage = "Failed" },
            new { id = Id(25), type = "Seed", source = "A friend" },
            new { id = Id(26), nickname = "Rød", nameNote = "from the red one", collectionNumber = "120-a" }
        ];
        var cases = new List<Case>();
        void Add(string name, string? search)
        {
            var found = PhotoDestinations.Pick(plants.Select(p => Read<Plant>(Json(p))), propagations.Select(p => Read<Propagation>(Json(p))), search);
            cases.Add(new Case(name, new { plants, propagations, search }, found.Select(f => f.Id)));
        }

        Add("Plants in the collection and propagations still going come in one list by name.", null);
        Add("A blank search lists everything.", " \t ");
        Add("Every word has to match.", "THAI monstera");
        Add("A botanical name pasted with a nonbreaking space has two search words.", "MONSTERA\u00a0deliciosa");
        Add("A word that is nowhere leaves nothing.", "thai pothos");
        Add("Accents don't count.", "cafe");
        Add("Danish letters are found without them.", "blabaer");
        Add("An o finds a crossed one.", "rod");
        Add("A number finds the ones that start with it.", "#12");
        Add("A number with a letter finds one.", "12A");
        Add("The note on a name is searched.", "red one");
        Add("Tags and sources are not searched.", "shade");
        Add("The words cutting of are not part of a name.", "cutting");
        Check("photo-destinations.json", "The plants and propagations photos can be added to, for each search.", cases);
    }

    private static class PhotoWriteSupport
    {
        private sealed class Batches(RoundWorld w) : RoundRepo<Propagation>(w, p => p.Validate(RoundDay)), IPropagationRepository
        {
            public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(Stored.TryGetValue(id, out var batch) && batch.IsDeleted);
        }

        /// <summary>Mirrors IndexedDbPhotoRepository.AddAsync and UpdateAsync. Only the last version of a photo is kept.</summary>
        private sealed class SavedPhotos(RoundWorld w) : IPhotoRepository
        {
            private readonly List<Photo> saved = [];
            public IEnumerable<JsonElement> Written => saved.Select(p => Json(p));

            public Task AddAsync(Photo photo)
            {
                photo.CreatedAt = w.Time.GetUtcNow();
                photo.TouchUpdatedAt(photo.CreatedAt);
                photo.CreatedBy ??= w.Person;
                saved.Add(photo);
                return Task.CompletedTask;
            }

            public Task UpdateAsync(Photo photo)
            {
                photo.TouchUpdatedAt(w.Time.GetUtcNow());
                return Task.CompletedTask;
            }

            public Task<IReadOnlyList<Photo>> GetForAsync(Guid subjectId) => throw new NotSupportedException();
            public Task<Photo?> GetAsync(Guid id) => throw new NotSupportedException();
            public Task<IReadOnlyList<Photo>> GetOfKindAsync(SubjectType subjectType) => throw new NotSupportedException();
            public Task<IReadOnlyList<Photo>> GetAllAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, Photo>> GetNewestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlySet<Guid>> GetDeletedIdsAsync() => throw new NotSupportedException();
            public Task DeleteAsync(Guid id) => throw new NotSupportedException();
        }

        private sealed record File(Guid Id, int Width, int Height, string? CameraDate, string? FileName, DateTimeOffset FileDate);

        private static readonly File Yesterday = new(Id(101), 1600, 1200, "2026:12:17 21:05:00", "IMG_1.jpg", RoundNow.AddMinutes(-2));
        private static readonly File Older = new(Id(102), 1200, 1600, null, "IMG-20261102-WA0003.jpg", RoundNow.AddMinutes(-2));
        private static readonly File Undated = new(Id(103), 900, 900, null, "image.png", RoundNow.AddMinutes(-3));
        private static readonly File YesterdayToo = new(Id(104), 1600, 900, "2026:12:17 08:00:00", null, RoundNow);

        public static async Task<List<Case>> Cases()
        {
            var cases = new List<Case>();
            async Task Add(string name, SubjectType type, File[] files, string? note = null, int? daysAgo = null,
                CollectionRole role = CollectionRole.Editor, bool cover = false, bool deleted = false, bool anonymous = false)
            {
                var created = RoundNow.AddDays(-20);
                var row = Json(new
                {
                    id = Id(1), nickname = "Paper plant", startedOn = RoundDay.AddDays(-20), initialCount = 2,
                    coverPhotoId = cover ? Id(90) : (Guid?)null, createdAt = created, updatedAt = created,
                    deletedAt = deleted ? created : (DateTimeOffset?)null, futureField = new { labels = new[] { "untouched" } }
                });
                var subject = type == SubjectType.Plant ? Whole<Plant>(row) : Whole<Propagation>(row);
                Guid[] ids = [Id(201), Id(202), Id(203)];
                var person = anonymous ? (Guid?)null : RoundPerson;
                var w = new RoundWorld(person, ids, Json(new { }));
                var photos = new SavedPhotos(w);
                var batches = new Batches(w);
                if (type == SubjectType.Plant)
                    w.Plants.Stored[Id(1)] = Read<Plant>(subject);
                else
                    batches.Stored[Id(1)] = Read<Propagation>(subject);

                Entity? live = type == SubjectType.Plant ? await w.Plants.GetAsync(Id(1)) : await batches.GetAsync(Id(1));
                DateOnly? day = daysAgo is { } n ? RoundDay.AddDays(-n) : null;
                var refused = live is null || !HelperSync.MaySend("photos", Json(new { createdBy = person }), new(person ?? Guid.Empty, role, false, false));
                var undated = 0;
                if (!refused && files.Length > 0)
                {
                    // PhotoService.RecordAsync, which lives in the web project because it also stores the images
                    var saved = new List<Photo>();
                    foreach (var file in files)
                    {
                        var (takenAt, source) = PhotoDates.Pick(file.CameraDate, file.FileName, file.FileDate, w.Time);
                        if (source != PhotoDateSource.Camera)
                            undated++;
                        var photo = new Photo { Id = file.Id, SubjectType = type, SubjectId = Id(1), TakenAt = takenAt, Width = file.Width, Height = file.Height };
                        await photos.AddAsync(photo);
                        saved.Add(photo);
                    }

                    // EntryComposer.SaveAsync and SubjectPhotos.FinishAsync
                    var canEdit = role == CollectionRole.Editor;
                    await new TimelineService(w.Timeline, photos, new FakeMeasurementRepository(), w.Time)
                        .AddPhotosAsync(type, Id(1), saved, note, day, asNotes: !canEdit);
                    if (canEdit && live is Plant { CoverPhotoId: null } plant)
                    {
                        plant.CoverPhotoId = PhotoEntries.Cover(saved).Id;
                        await w.Plants.SaveAsync(plant);
                    }
                    if (canEdit && live is Propagation { CoverPhotoId: null } batch)
                    {
                        batch.CoverPhotoId = PhotoEntries.Cover(saved).Id;
                        await batches.SaveAsync(batch);
                    }
                }

                cases.Add(new Case(name, new { type = type.ToString(), subject, files, note, day, role = role.ToString(), person, now = RoundNow, offset = "+01:00", ids },
                    new { refused, undated, photos = photos.Written, timeline = w.Timeline.Written,
                        subject = type == SubjectType.Plant ? w.Plants.Written : batches.Written }));
            }

            foreach (var type in new[] { SubjectType.Plant, SubjectType.Propagation })
            {
                var one = type == SubjectType.Plant ? "plant" : "propagation";
                await Add($"One photo of a {one} becomes its cover.", type, [Yesterday]);
                await Add($"Photos of a {one} from several days get an entry a day and the newest is the cover.", type, [Older, Yesterday, Undated, YesterdayToo]);
                await Add($"A note keeps the photos of a {one} on one entry.", type, [Older, Yesterday], note: "  New roots. ");
                await Add($"A picked day dates every photo of a {one} at noon.", type, [Older, Yesterday], daysAgo: 4);
                await Add($"A picked day and a note go on one entry of a {one}.", type, [Older, Yesterday], note: "Repotted.", daysAgo: 4);
                await Add($"Today as the picked day of a {one} means now.", type, [Older], daysAgo: 0);
                await Add($"A {one} with a cover keeps it.", type, [Yesterday], cover: true);
                await Add($"A helper's photo of a {one} goes on a note and leaves the cover.", type, [Yesterday, Older], role: CollectionRole.Helper);
                await Add($"A helper can write a note with the photo of a {one}.", type, [Yesterday], note: "Drooping.", role: CollectionRole.Helper);
                await Add($"A viewer can't add photos to a {one}.", type, [Yesterday], role: CollectionRole.Viewer);
                await Add($"A deleted {one} takes no photos.", type, [Yesterday], deleted: true);
                await Add($"Nobody signed in leaves no name on the photo of a {one}.", type, [Yesterday], anonymous: true);
                await Add($"No photos write nothing on a {one}.", type, []);
            }
            return cases;
        }
    }
}
