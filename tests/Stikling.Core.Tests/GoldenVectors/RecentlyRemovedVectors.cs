using System.Text.Json;
using Stikling.Core.Examples;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Sync;
using Stikling.Core.Tidy;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task RecentlyRemovedListsAndPutsBackTheSameOnBothDevices() => RecentlyRemovedSupport.Run();

    private static class RecentlyRemovedSupport
    {
        // An unknown field on every stored record, which must survive being put back.
        private static readonly object FutureInfo = new { figures = new object[] { 9, new { text = "untouched" } } };

        /// <summary>
        /// The records one case reads and the ones written. The store and the repositories share the
        /// lists, the repositories stamp what they save the way the browser's do, and the writes are
        /// kept in the order the service makes them.
        /// </summary>
        private sealed class World
        {
            public World(JsonElement[] plants, JsonElement[] propagations, JsonElement[] photos, JsonElement[] entries, Guid[] withImages)
            {
                Time = new FixedTime(RoundNow);
                Plants = plants.Select(Read<Plant>).ToList();
                Propagations = propagations.Select(Read<Propagation>).ToList();
                Photos = photos.Select(Read<Photo>).ToList();
                Entries = entries.Select(Read<TimelineEntry>).ToList();
                WithImages = withImages.ToHashSet();
                Store = new RemovedStore(this);
                PlantRepo = new RemovedPlants(this);
                PropagationRepo = new RemovedPropagations(this);
                PhotoRepo = new RemovedPhotos(this);
                TimelineRepo = new RemovedTimeline(this);
                Images = new RemovedImages(this);
            }

            public FixedTime Time { get; }
            public List<Plant> Plants { get; }
            public List<Propagation> Propagations { get; }
            public List<Photo> Photos { get; }
            public List<TimelineEntry> Entries { get; }
            public HashSet<Guid> WithImages { get; }
            public RemovedStore Store { get; }
            public RemovedPlants PlantRepo { get; }
            public RemovedPropagations PropagationRepo { get; }
            public RemovedPhotos PhotoRepo { get; }
            public RemovedTimeline TimelineRepo { get; }
            public RemovedImages Images { get; }
            public List<(string Kind, JsonElement Record)> Written { get; } = [];
            public List<Guid> Queued { get; } = [];

            public RecentlyRemovedService Service =>
                new(Store, PlantRepo, PropagationRepo, PhotoRepo, TimelineRepo, Images, Time);
        }

        private sealed class RemovedStore(World world) : IRecordStore
        {
            public Task<List<T>> GetAllAsync<T>(RecordKind<T> kind) where T : Entity =>
                Task.FromResult(List<T>(kind).ToList());

            public Task<T?> GetAsync<T>(RecordKind<T> kind, Guid id) where T : Entity =>
                Task.FromResult(List<T>(kind).FirstOrDefault(e => e.Id == id));

            public Task<long> CountAsync<T>(RecordKind<T> kind) where T : Entity =>
                Task.FromResult((long)List<T>(kind).Count());

            public Task PutAsync<T>(RecordKind<T> kind, T value) where T : Entity =>
                throw new NotSupportedException();

            private IEnumerable<T> List<T>(RecordKind<T> kind) where T : Entity
            {
                if (ReferenceEquals(kind, RecordKinds.Plants)) return world.Plants.Cast<T>();
                if (ReferenceEquals(kind, RecordKinds.Propagations)) return world.Propagations.Cast<T>();
                if (ReferenceEquals(kind, RecordKinds.Photos)) return world.Photos.Cast<T>();
                if (ReferenceEquals(kind, RecordKinds.Timeline)) return world.Entries.Cast<T>();
                throw new NotSupportedException();
            }
        }

        // The same steps as IndexedDbEntityRepository.SaveAsync, with the records kept in memory.
        private sealed class RemovedPlants(World world) : IPlantRepository
        {
            public Task<IReadOnlyList<Plant>> GetAllAsync() =>
                Task.FromResult<IReadOnlyList<Plant>>(world.Plants.Where(p => !p.IsDeleted).ToList());

            public Task<Plant?> GetAsync(Guid id) =>
                Task.FromResult(world.Plants.FirstOrDefault(p => p.Id == id && !p.IsDeleted));

            public Task<bool> IsDeletedAsync(Guid id) =>
                Task.FromResult(world.Plants.Any(p => p.Id == id && p.IsDeleted));

            public Task DeleteAsync(Guid id) => throw new NotSupportedException();

            public Task SaveAsync(Plant plant)
            {
                var errors = plant.Validate(world.Time.Today());
                if (errors.Count > 0)
                    throw new InvalidOperationException(string.Join(" ", errors));
                var now = world.Time.GetUtcNow();
                if (plant.CreatedAt == default)
                    plant.CreatedAt = now;
                plant.TouchUpdatedAt(now);
                world.Written.Add((RecordKinds.Plants.Name, Json(plant)));
                return Task.CompletedTask;
            }
        }

        private sealed class RemovedPropagations(World world) : IPropagationRepository
        {
            public Task<IReadOnlyList<Propagation>> GetAllAsync() =>
                Task.FromResult<IReadOnlyList<Propagation>>(world.Propagations.Where(p => !p.IsDeleted).ToList());

            public Task<Propagation?> GetAsync(Guid id) =>
                Task.FromResult(world.Propagations.FirstOrDefault(p => p.Id == id && !p.IsDeleted));

            public Task<bool> IsDeletedAsync(Guid id) =>
                Task.FromResult(world.Propagations.Any(p => p.Id == id && p.IsDeleted));

            public Task DeleteAsync(Guid id) => throw new NotSupportedException();

            public Task SaveAsync(Propagation propagation)
            {
                var errors = propagation.Validate(world.Time.Today());
                if (errors.Count > 0)
                    throw new InvalidOperationException(string.Join(" ", errors));
                var now = world.Time.GetUtcNow();
                if (propagation.CreatedAt == default)
                    propagation.CreatedAt = now;
                propagation.TouchUpdatedAt(now);
                world.Written.Add((RecordKinds.Propagations.Name, Json(propagation)));
                return Task.CompletedTask;
            }
        }

        // The same steps as IndexedDbPhotoRepository.UpdateAsync.
        private sealed class RemovedPhotos(World world) : IPhotoRepository
        {
            public Task UpdateAsync(Photo photo)
            {
                photo.TouchUpdatedAt(world.Time.GetUtcNow());
                world.Written.Add((RecordKinds.Photos.Name, Json(photo)));
                return Task.CompletedTask;
            }

            public Task<IReadOnlyList<Photo>> GetForAsync(Guid subjectId) => throw new NotSupportedException();
            public Task<Photo?> GetAsync(Guid id) => throw new NotSupportedException();
            public Task<IReadOnlyList<Photo>> GetOfKindAsync(SubjectType subjectType) => throw new NotSupportedException();
            public Task<IReadOnlyList<Photo>> GetAllAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, Photo>> GetNewestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlySet<Guid>> GetDeletedIdsAsync() => throw new NotSupportedException();
            public Task AddAsync(Photo photo) => throw new NotSupportedException();
            public Task DeleteAsync(Guid id) => throw new NotSupportedException();
        }

        // The same steps as IndexedDbTimelineRepository.UpdateAsync.
        private sealed class RemovedTimeline(World world) : ITimelineRepository
        {
            public Task UpdateAsync(TimelineEntry entry)
            {
                entry.TouchUpdatedAt(world.Time.GetUtcNow());
                world.Written.Add((RecordKinds.Timeline.Name, Json(entry)));
                return Task.CompletedTask;
            }

            public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid subjectId) => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(
                int count, IReadOnlySet<Guid> subjectIds, DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null) =>
                throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) =>
                throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) => throw new NotSupportedException();
            public Task AddAsync(TimelineEntry entry) => throw new NotSupportedException();
            public Task DeleteAsync(Guid id) => throw new NotSupportedException();
        }

        private sealed class RemovedImages(World world) : IRemovedPhotoImages
        {
            public Task<bool> HasBytesAsync(Guid id) => Task.FromResult(world.WithImages.Contains(id));

            public Task QueueUploadAsync(Guid id)
            {
                world.Queued.Add(id);
                return Task.CompletedTask;
            }
        }

        private static JsonElement[] Rows(JsonElement stored, string kind) =>
            stored.TryGetProperty(kind, out var rows) ? rows.EnumerateArray().ToArray() : [];

        // A stored record as the web app has it: every field Core knows, and an unknown one that must survive.
        private static JsonElement StoredPlant(Guid id, string? nickname, DateTimeOffset? deletedAt, DateTimeOffset? updatedAt = null) =>
            Whole<Plant>(Json(new
            {
                id, nickname, createdAt = RoundNow.AddDays(-10),
                updatedAt = updatedAt ?? deletedAt ?? RoundNow.AddDays(-10),
                deletedAt, futureInfo = FutureInfo,
            }));

        private static JsonElement StoredPropagation(Guid id, string? nickname, DateTimeOffset? deletedAt, DateTimeOffset? updatedAt = null) =>
            Whole<Propagation>(Json(new
            {
                id, nickname, createdAt = RoundNow.AddDays(-10),
                updatedAt = updatedAt ?? deletedAt ?? RoundNow.AddDays(-10),
                deletedAt, futureInfo = FutureInfo,
            }));

        private static JsonElement StoredPhoto(Guid id, string subjectType, Guid subjectId, DateTimeOffset? deletedAt,
            Guid? createdBy = null, DateTimeOffset? updatedAt = null) =>
            Whole<Photo>(Json(new
            {
                id, createdBy, subjectType, subjectId, takenAt = RoundNow.AddDays(-5),
                createdAt = RoundNow.AddDays(-5),
                updatedAt = updatedAt ?? deletedAt ?? RoundNow.AddDays(-5),
                deletedAt, futureInfo = FutureInfo,
            }));

        private static JsonElement StoredEntry(Guid id, string subjectType, Guid subjectId, string kind, string? text,
            Guid[] photoIds, DateTimeOffset? deletedAt, Guid? createdBy = null, DateTimeOffset? updatedAt = null) =>
            Whole<TimelineEntry>(Json(new
            {
                id, createdBy, subjectType, subjectId, kind, text, photoIds,
                occurredAt = RoundNow.AddDays(-5), createdAt = RoundNow.AddDays(-5),
                updatedAt = updatedAt ?? deletedAt ?? RoundNow.AddDays(-5),
                deletedAt, futureInfo = FutureInfo,
            }));

        // Core reads the name from a resource text when there is no nickname and no botanical name.
        // The app shows its own text then, so the vector says null.
        private static string? ShowName(Plant plant) =>
            string.IsNullOrWhiteSpace(plant.Nickname) && plant.BotanicalName is null ? null : plant.DisplayName;

        private static string? ShowName(Propagation propagation) =>
            string.IsNullOrWhiteSpace(propagation.Nickname) && propagation.BotanicalName is null ? null : propagation.DisplayName;

        private static object ItemRow(RemovedItem item, World world)
        {
            string? ShownName(Guid id, SubjectType type) => type == SubjectType.Plant
                ? world.Plants.FirstOrDefault(p => p.Id == id) is { } plant ? ShowName(plant) : null
                : world.Propagations.FirstOrDefault(p => p.Id == id) is { } propagation ? ShowName(propagation) : null;
            return new
            {
                kind = item.Kind.ToString(),
                id = item.Id,
                removedAt = item.RemovedAt,
                name = item.Kind is RemovedKind.Plant or RemovedKind.Propagation
                    ? ShownName(item.Id, item.Kind == RemovedKind.Plant ? SubjectType.Plant : SubjectType.Propagation)
                    : null,
                text = item.Text,
                photoId = item.PhotoId,
                owner = item.Owner is null ? null : new
                {
                    id = item.Owner.Id,
                    type = item.Owner.Type.ToString(),
                    name = ShownName(item.Owner.Id, item.Owner.Type),
                    isRemoved = item.Owner.IsRemoved,
                },
            };
        }

        public static async Task Run()
        {
            var cases = new List<Case>();

            async Task List(string name, object records, params Guid[] withImages)
            {
                var stored = Json(records);
                var world = new World(Rows(stored, "plants"), Rows(stored, "propagations"),
                    Rows(stored, "photos"), Rows(stored, "timeline"), withImages);
                var report = await world.Service.GetAsync();
                var items = report.Items.Select(item => ItemRow(item, world)).ToArray();
                cases.Add(new(name, new
                {
                    action = "list", now = RoundNow,
                    plants = Rows(stored, "plants"), propagations = Rows(stored, "propagations"),
                    photos = Rows(stored, "photos"), timeline = Rows(stored, "timeline"),
                    photosWithImages = withImages,
                }, new { items, stripped = report.Stripped }));
            }

            async Task PutBack(string name, RemovedKind kind, Guid id, CollectionRole role, Guid? personId,
                object records, params Guid[] withImages)
            {
                var stored = Json(records);
                var world = new World(Rows(stored, "plants"), Rows(stored, "propagations"),
                    Rows(stored, "photos"), Rows(stored, "timeline"), withImages);
                var putBack = await world.Service.PutBackAsync(
                    new RemovedItem(kind, id, RoundNow.AddDays(-1), null, null, null, null));
                // The device refuses a put-back whose writes the role may not send, before anything is written.
                var member = new MemberAccess(personId ?? Guid.Empty, role, false, false);
                var allowed = world.Written.All(w => HelperSync.MaySend(w.Kind, w.Record, member));
                foreach (var (writtenKind, record) in world.Written)
                    if (record.TryGetProperty("futureInfo", out var after))
                    {
                        var before = Rows(stored, writtenKind)
                            .First(r => r.GetProperty("id").GetGuid() == record.GetProperty("id").GetGuid());
                        Assert.Equal(before.GetProperty("futureInfo").GetRawText(), after.GetRawText());
                    }
                var writes = world.Written.Select(w => new { kind = w.Kind, record = w.Record }).ToArray();
                object expected = allowed
                    ? (object)new { refused = false, putBack, writes, queueUpload = world.Queued.ToArray() }
                    : new { refused = true, putBack = false, writes = new object[0], queueUpload = new Guid[0] };
                cases.Add(new(name, new
                {
                    action = "putBack", now = RoundNow, personId, role = role.ToString(), kind = kind.ToString(), id,
                    plants = Rows(stored, "plants"), propagations = Rows(stored, "propagations"),
                    photos = Rows(stored, "photos"), timeline = Rows(stored, "timeline"),
                    photosWithImages = withImages,
                }, expected));
            }

            // ---- the list ----

            await List("Every kind is listed newest first", new
            {
                plants = new object[]
                {
                    Json(new { id = Id(1), nickname = "Fern", deletedAt = RoundNow.AddDays(-1) }),
                    Json(new { id = Id(5), nickname = "Aloe" }),
                },
                propagations = new object[]
                {
                    Json(new { id = Id(2), nickname = "Cutting", deletedAt = RoundNow.AddDays(-2) }),
                },
                photos = new object[]
                {
                    Json(new { id = Id(3), subjectType = "Plant", subjectId = Id(5), deletedAt = RoundNow.AddDays(-3) }),
                },
                timeline = new object[]
                {
                    Json(new { id = Id(4), subjectType = "Plant", subjectId = Id(5), kind = "Note",
                        text = "First line\nSecond line", photoIds = new[] { Id(9) }, deletedAt = RoundNow.AddDays(-4) }),
                },
            }, Id(3));

            await List("A photo and a note whose plant is removed too", new
            {
                plants = new object[]
                {
                    Json(new { id = Id(11), nickname = "Monstera", deletedAt = RoundNow.AddDays(-1) }),
                },
                photos = new object[]
                {
                    Json(new { id = Id(12), subjectType = "Plant", subjectId = Id(11), deletedAt = RoundNow.AddDays(-2) }),
                },
                timeline = new object[]
                {
                    Json(new { id = Id(13), subjectType = "Plant", subjectId = Id(11), kind = "Note",
                        text = "Note text", deletedAt = RoundNow.AddDays(-3) }),
                },
            }, Id(12));

            await List("A photo and a note whose propagation is removed too", new
            {
                propagations = new object[]
                {
                    Json(new { id = Id(14), nickname = "Batch", deletedAt = RoundNow.AddDays(-1) }),
                },
                photos = new object[]
                {
                    Json(new { id = Id(15), subjectType = "Propagation", subjectId = Id(14), deletedAt = RoundNow.AddDays(-2) }),
                },
                timeline = new object[]
                {
                    Json(new { id = Id(16), subjectType = "Propagation", subjectId = Id(14), kind = "Note",
                        deletedAt = RoundNow.AddDays(-3) }),
                },
            }, Id(15));

            await List("An owner that is a stripped copy is not named", new
            {
                plants = new object[]
                {
                    Json(new { id = Id(21), deletedAt = RoundNow.AddDays(-1) }),
                },
                photos = new object[]
                {
                    Json(new { id = Id(22), subjectType = "Plant", subjectId = Id(21), deletedAt = RoundNow.AddDays(-2) }),
                },
                timeline = new object[]
                {
                    Json(new { id = Id(23), subjectType = "Plant", subjectId = Id(21), kind = "Note",
                        text = "Words", deletedAt = RoundNow.AddDays(-3) }),
                },
            }, Id(22));

            await List("Exactly 30 days is listed and just over is not", new
            {
                plants = new object[]
                {
                    Json(new { id = Id(31), nickname = "Edge", deletedAt = RoundNow.AddDays(-30) }),
                    Json(new { id = Id(32), nickname = "Inside", deletedAt = RoundNow.AddDays(-30).AddTicks(1) }),
                    Json(new { id = Id(33), nickname = "Outside", deletedAt = RoundNow.AddDays(-30).AddTicks(-1) }),
                },
            });

            await List("A photo without its images is counted as stripped", new
            {
                plants = new object[]
                {
                    Json(new { id = Id(41), nickname = "Aloe" }),
                },
                photos = new object[]
                {
                    Json(new { id = Id(42), subjectType = "Plant", subjectId = Id(41), deletedAt = RoundNow.AddDays(-1) }),
                    Json(new { id = Id(43), subjectType = "Plant", subjectId = Id(41), deletedAt = RoundNow.AddDays(-2) }),
                },
            }, Id(43));

            await List("Items from the example family are left out", new
            {
                plants = new object[]
                {
                    Json(new { id = ExampleFamily.MotherId, nickname = "Coleus", deletedAt = RoundNow.AddDays(-1) }),
                    Json(new { id = ExampleFamily.YoungPlantId, deletedAt = RoundNow.AddDays(-1) }),
                    Json(new { id = Id(51), nickname = "Own plant", deletedAt = RoundNow.AddDays(-1) }),
                },
                photos = new object[]
                {
                    Json(new { id = ExampleFamily.MotherPhotoId, subjectType = "Plant",
                        subjectId = ExampleFamily.MotherId, deletedAt = RoundNow.AddDays(-2) }),
                },
                timeline = new object[]
                {
                    Json(new { id = ExampleFamily.EntryIds[0], subjectType = "Plant",
                        subjectId = ExampleFamily.MotherId, kind = "Note", text = "Example",
                        deletedAt = RoundNow.AddDays(-3) }),
                },
            }, ExampleFamily.MotherPhotoId);

            await List("What belongs to something outside the collection is left out", new
            {
                plants = new object[]
                {
                    Json(new { id = Id(61), nickname = "Aloe" }),
                },
                photos = new object[]
                {
                    Json(new { id = Id(62), subjectType = "Plant", subjectId = Guid.Empty, deletedAt = RoundNow.AddDays(-1) }),
                    Json(new { id = Id(63), subjectType = "Pot", subjectId = Id(64), deletedAt = RoundNow.AddDays(-2) }),
                    Json(new { id = Id(65), subjectType = "Plant", subjectId = Id(66), deletedAt = RoundNow.AddDays(-3) }),
                },
                timeline = new object[]
                {
                    Json(new { id = Id(67), subjectType = "Plant", subjectId = Id(66), kind = "Note",
                        text = "Words", deletedAt = RoundNow.AddDays(-4) }),
                    Json(new { id = Id(68), subjectType = "Plant", subjectId = Id(61), kind = "Change",
                        text = "Words", deletedAt = RoundNow.AddDays(-5) }),
                },
            }, Id(63), Id(65));

            // A plant with no nickname and no botanical name reads its name from a resource text.
            await List("A name from a resource text is null", new
            {
                plants = new object[]
                {
                    Json(new { id = Id(71), deletedAt = RoundNow.AddDays(-1) }),
                    Json(new { id = Id(72), nameQualifier = "Unknown", deletedAt = RoundNow.AddDays(-2) }),
                    Json(new { id = Id(73), genus = "Hoya", species = "carnosa", deletedAt = RoundNow.AddDays(-3) }),
                },
            });

            // ---- putting back ----

            await PutBack("Put back a plant", RemovedKind.Plant, Id(101), CollectionRole.Editor, RoundPerson, new
            {
                plants = new object[] { StoredPlant(Id(101), "Fern", RoundNow.AddDays(-1)) },
            });

            await PutBack("Put back a plant whose stored updatedAt is ahead of the clock",
                RemovedKind.Plant, Id(102), CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[]
                    {
                        StoredPlant(Id(102), "Fern", RoundNow.AddDays(-1), RoundNow.AddMinutes(2)),
                    },
                });

            await PutBack("Put back a plant whose stored updatedAt is far ahead of the clock",
                RemovedKind.Plant, Id(103), CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[]
                    {
                        StoredPlant(Id(103), "Fern", RoundNow.AddDays(-1), RoundNow.AddMinutes(10)),
                    },
                });

            await PutBack("A plant that is already back gives no writes", RemovedKind.Plant, Id(104),
                CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(104), "Fern", null) },
                });

            await PutBack("A stripped plant copy gives no writes", RemovedKind.Plant, Id(105),
                CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(105), null, RoundNow.AddDays(-1)) },
                });

            await PutBack("A plant that is not stored gives no writes", RemovedKind.Plant, Id(106),
                CollectionRole.Editor, RoundPerson, new { });

            await PutBack("Put back a propagation", RemovedKind.Propagation, Id(107),
                CollectionRole.Editor, RoundPerson, new
                {
                    propagations = new object[] { StoredPropagation(Id(107), "Batch", RoundNow.AddDays(-1)) },
                });

            await PutBack("Put back a photo whose plant is live", RemovedKind.Photo, Id(108),
                CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(109), "Aloe", null) },
                    photos = new object[]
                    {
                        StoredPhoto(Id(108), "Plant", Id(109), RoundNow.AddDays(-1), RoundPerson),
                    },
                }, Id(108));

            await PutBack("Put back a photo whose plant is removed too", RemovedKind.Photo, Id(110),
                CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(111), "Monstera", RoundNow.AddDays(-2)) },
                    photos = new object[]
                    {
                        StoredPhoto(Id(110), "Plant", Id(111), RoundNow.AddDays(-1), RoundPerson),
                    },
                }, Id(110));

            await PutBack("Put back a photo whose propagation is removed too", RemovedKind.Photo, Id(112),
                CollectionRole.Editor, RoundPerson, new
                {
                    propagations = new object[] { StoredPropagation(Id(113), "Batch", RoundNow.AddDays(-2)) },
                    photos = new object[]
                    {
                        StoredPhoto(Id(112), "Propagation", Id(113), RoundNow.AddDays(-1), RoundPerson),
                    },
                }, Id(112));

            await PutBack("Put back a note whose plant is removed too", RemovedKind.Note, Id(114),
                CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(115), "Monstera", RoundNow.AddDays(-2)) },
                    timeline = new object[]
                    {
                        StoredEntry(Id(114), "Plant", Id(115), "Note", "Hello", [], RoundNow.AddDays(-1), RoundPerson),
                    },
                });

            await PutBack("Put back a note whose propagation is removed too", RemovedKind.Note, Id(116),
                CollectionRole.Editor, RoundPerson, new
                {
                    propagations = new object[] { StoredPropagation(Id(117), "Batch", RoundNow.AddDays(-2)) },
                    timeline = new object[]
                    {
                        StoredEntry(Id(116), "Propagation", Id(117), "Note", "Hello", [], RoundNow.AddDays(-1), RoundPerson),
                    },
                });

            await PutBack("Put back a note on a live plant", RemovedKind.Note, Id(118),
                CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(119), "Aloe", null) },
                    timeline = new object[]
                    {
                        StoredEntry(Id(118), "Plant", Id(119), "Note", "Hello", [], RoundNow.AddDays(-1), RoundPerson),
                    },
                });

            // The photo was removed at RoundNow.AddHours(-1). The entries around it were deleted in the
            // same step, 59 seconds before, 61 seconds before, with text, with several photos, of another
            // subject, without the photo, and not deleted at all.
            var removedAt = RoundNow.AddHours(-1);
            await PutBack("Put back a photo brings back the entries it emptied", RemovedKind.Photo, Id(120),
                CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(121), "Aloe", null) },
                    photos = new object[]
                    {
                        StoredPhoto(Id(120), "Plant", Id(121), removedAt, RoundPerson),
                    },
                    timeline = new object[]
                    {
                        StoredEntry(Id(122), "Plant", Id(121), "Photo", null, [Id(120)], removedAt, RoundPerson),
                        StoredEntry(Id(123), "Plant", Id(121), "Photo", null, [Id(120)], removedAt.AddSeconds(-59), RoundPerson),
                        StoredEntry(Id(124), "Plant", Id(121), "Photo", null, [Id(120)], removedAt.AddSeconds(-61), RoundPerson),
                        StoredEntry(Id(125), "Plant", Id(121), "Note", "Words", [Id(120)], removedAt, RoundPerson),
                        StoredEntry(Id(126), "Plant", Id(121), "Photo", null, [Id(120), Id(127)], removedAt, RoundPerson),
                        StoredEntry(Id(128), "Plant", Id(121), "Photo", null, [Id(127)], removedAt, RoundPerson),
                        StoredEntry(Id(129), "Plant", Id(130), "Photo", null, [Id(120)], removedAt, RoundPerson),
                        StoredEntry(Id(131), "Plant", Id(121), "Photo", null, [Id(120)], null, RoundPerson),
                    },
                }, Id(120));

            await PutBack("Put back a photo without its images gives no writes", RemovedKind.Photo, Id(132),
                CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(133), "Monstera", RoundNow.AddDays(-2)) },
                    photos = new object[]
                    {
                        StoredPhoto(Id(132), "Plant", Id(133), RoundNow.AddDays(-1), RoundPerson),
                    },
                });

            await PutBack("A photo that is already back gives no writes", RemovedKind.Photo, Id(134),
                CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(135), "Aloe", null) },
                    photos = new object[]
                    {
                        StoredPhoto(Id(134), "Plant", Id(135), null, RoundPerson),
                    },
                }, Id(134));

            await PutBack("A stripped photo gives no writes", RemovedKind.Photo, Id(136),
                CollectionRole.Editor, RoundPerson, new
                {
                    photos = new object[]
                    {
                        StoredPhoto(Id(136), "Plant", Guid.Empty, RoundNow.AddDays(-1), RoundPerson),
                    },
                }, Id(136));

            await PutBack("A note that is already back gives no writes", RemovedKind.Note, Id(137),
                CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(138), "Aloe", null) },
                    timeline = new object[]
                    {
                        StoredEntry(Id(137), "Plant", Id(138), "Note", "Hello", [], null, RoundPerson),
                    },
                });

            await PutBack("Put back a photo whose owner is a stripped copy", RemovedKind.Photo, Id(139),
                CollectionRole.Editor, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(140), null, RoundNow.AddDays(-2)) },
                    photos = new object[]
                    {
                        StoredPhoto(Id(139), "Plant", Id(140), RoundNow.AddDays(-1), RoundPerson),
                    },
                }, Id(139));

            await PutBack("Put back a photo whose owner is not stored", RemovedKind.Photo, Id(141),
                CollectionRole.Editor, RoundPerson, new
                {
                    photos = new object[]
                    {
                        StoredPhoto(Id(141), "Plant", Id(142), RoundNow.AddDays(-1), RoundPerson),
                    },
                }, Id(141));

            await PutBack("A helper puts back their own photo", RemovedKind.Photo, Id(143),
                CollectionRole.Helper, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(144), "Aloe", null) },
                    photos = new object[]
                    {
                        StoredPhoto(Id(143), "Plant", Id(144), RoundNow.AddDays(-1), RoundPerson),
                    },
                }, Id(143));

            await PutBack("A helper cannot put back a plant", RemovedKind.Plant, Id(145),
                CollectionRole.Helper, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(145), "Fern", RoundNow.AddDays(-1)) },
                });

            await PutBack("A helper cannot put back someone else's photo", RemovedKind.Photo, Id(146),
                CollectionRole.Helper, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(147), "Aloe", null) },
                    photos = new object[]
                    {
                        StoredPhoto(Id(146), "Plant", Id(147), RoundNow.AddDays(-1), Id(8)),
                    },
                }, Id(146));

            await PutBack("A viewer cannot put back a photo", RemovedKind.Photo, Id(148),
                CollectionRole.Viewer, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(149), "Aloe", null) },
                    photos = new object[]
                    {
                        StoredPhoto(Id(148), "Plant", Id(149), RoundNow.AddDays(-1), RoundPerson),
                    },
                }, Id(148));

            await PutBack("A helper puts back their own note", RemovedKind.Note, Id(150),
                CollectionRole.Helper, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(151), "Aloe", null) },
                    timeline = new object[]
                    {
                        StoredEntry(Id(150), "Plant", Id(151), "Note", "Hello", [], RoundNow.AddDays(-1), RoundPerson),
                    },
                });

            await PutBack("A helper cannot put back a photo when the emptied entry is not a note",
                RemovedKind.Photo, Id(152), CollectionRole.Helper, RoundPerson, new
                {
                    plants = new object[] { StoredPlant(Id(153), "Aloe", null) },
                    photos = new object[]
                    {
                        StoredPhoto(Id(152), "Plant", Id(153), removedAt, RoundPerson),
                    },
                    timeline = new object[]
                    {
                        StoredEntry(Id(154), "Plant", Id(153), "Photo", null, [Id(152)], removedAt, RoundPerson),
                    },
                }, Id(152));

            Check("recently-removed.json",
                "What was removed in the last 30 days and what putting back writes. list reads the raw records and " +
                "the ids of the photos whose images are on the phone at now, and compares the items in order and the " +
                "count of stripped ones; a name is null where Core reads it from a resource text. putBack puts the item " +
                "kind and id back for personId with role and compares the writes in service order, the photo ids queued " +
                "for upload again, and that a role that may not send a written kind is refused. The stored records for " +
                "putBack are whole, with an unknown field that must survive.",
                cases);
        }
    }
}
